# build_apk.ps1
# CarCast 一键出包：不依赖 Android Studio / Gradle，直接用 aapt2 + javac + d8 + apksigner。
# 用法：
#   .\build_apk.ps1                 # 编译 receiver 和 sender
#   .\build_apk.ps1 -Module receiver
param(
    [string]$Module = "all",
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Android = Join-Path $Root "android"
$ProtoDir = Join-Path $Android "protocol\src\main\java"

$Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "C:\AndroidDev\sdk" }
$JavaHome = if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\javac.exe")) { $env:JAVA_HOME } else { "C:\Program Files\Java\jdk-21.0.12.1" }
# 自动挑一个可用的 build-tools（34 的 d8 有匿名类崩溃问题，优先 35+）
$BuildTools = $null
foreach ($v in @("35.0.0", "36.0.0", "34.0.0")) {
    $cand = Join-Path $Sdk "build-tools\$v"
    if (Test-Path (Join-Path $cand "d8.bat")) { $BuildTools = $cand; break }
}
if (-not $BuildTools) {
    $found = Get-ChildItem (Join-Path $Sdk "build-tools") -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Where-Object { Test-Path (Join-Path $_.FullName "d8.bat") } | Select-Object -First 1
    if ($found) { $BuildTools = $found.FullName }
}
$AndroidJar = Join-Path $Sdk "platforms\android-34\android.jar"

if (-not $OutDir) { $OutDir = Join-Path $Root "out" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$env:JAVA_HOME = $JavaHome
$env:Path = "$JavaHome\bin;$env:Path"

foreach ($p in @($AndroidJar, "$BuildTools\aapt2.exe", "$BuildTools\d8.bat", "$BuildTools\apksigner.bat", "$BuildTools\zipalign.exe")) {
    if (-not (Test-Path $p)) { throw "构建工具缺失: $p" }
}

# ---------- 签名密钥（首次自动生成） ----------
$KeystoreDir = Join-Path $Root "keystore"
$Keystore = Join-Path $KeystoreDir "carcast.jks"
if (-not (Test-Path $Keystore)) {
    New-Item -ItemType Directory -Force -Path $KeystoreDir | Out-Null
    & "$JavaHome\bin\keytool.exe" -genkeypair -v `
        -keystore $Keystore -alias carcast -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass carcast123 -keypass carcast123 `
        -dname "CN=CarCast, OU=DIY, O=CarCast, L=Tianjin, C=CN" | Out-Null
    Write-Host "已生成签名密钥: $Keystore"
}

function Build-Module([string]$Name) {
    $ModuleDir = Join-Path $Android $Name
    $SrcDir = Join-Path $ModuleDir "src\main\java"
    $ResDir = Join-Path $ModuleDir "src\main\res"
    $Manifest = Join-Path $ModuleDir "src\main\AndroidManifest.xml"
    $Work = Join-Path $Root "build\$Name"

    if (Test-Path $Work) { Remove-Item $Work -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $Work, "$Work\gen", "$Work\classes", "$Work\dex" | Out-Null

    Write-Host "==> [$Name] 生成临时清单（注入 package / 版本号）"
    $pkg = switch ($Name) {
        "receiver" { "com.carcast.receiver" }
        "sender" { "com.carcast.sender" }
        default { "com.carcast.$Name" }
    }
    $rawManifest = Get-Content -LiteralPath $Manifest -Raw -Encoding UTF8
    # 版本号从模块的 build.gradle 读，避免这里和 Gradle 里两套数字对不上
    $vc = "1"; $vn = "1.0"
    $gradleFile = Join-Path $ModuleDir "build.gradle"
    if (Test-Path $gradleFile) {
        $g = Get-Content -LiteralPath $gradleFile -Raw -Encoding UTF8
        if ($g -match 'versionCode\s+(\d+)') { $vc = $Matches[1] }
        if ($g -match 'versionName\s+"([^"]+)"') { $vn = $Matches[1] }
    }
    $inject = ' package="' + $pkg + '" android:versionCode="' + $vc + '" android:versionName="' + $vn + '"'
    $patched = [regex]::Replace($rawManifest, '(<manifest\b[^>]*?xmlns:android="http://schemas.android.com/apk/res/android")', ('$1' + $inject), 'None')
    if ($patched -notmatch 'package=') { throw "[$Name] 清单注入 package 失败" }
    $TempManifest = Join-Path $Work "AndroidManifest.xml"
    [System.IO.File]::WriteAllText($TempManifest, $patched, (New-Object System.Text.UTF8Encoding($false)))

    Write-Host "==> [$Name] aapt2 compile"
    & "$BuildTools\aapt2.exe" compile --dir $ResDir -o "$Work\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] aapt2 compile 失败" }

    Write-Host "==> [$Name] aapt2 link"
    & "$BuildTools\aapt2.exe" link `
        -o "$Work\base.apk" `
        -I $AndroidJar `
        --manifest $TempManifest `
        --java "$Work\gen" `
        --min-sdk-version 24 `
        --target-sdk-version 30 `
        --version-code 1 --version-name 1.0 `
        --auto-add-overlay `
        "$Work\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] aapt2 link 失败" }

    Write-Host "==> [$Name] javac"
    $sources = @()
    $sources += (Get-ChildItem $SrcDir -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $sources += (Get-ChildItem $ProtoDir -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $sources += (Get-ChildItem "$Work\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $argFile = "$Work\sources.txt"
    $sources | ForEach-Object { '"' + ($_ -replace '\\', '\\') + '"' } | Set-Content -Path $argFile -Encoding UTF8
    & "$JavaHome\bin\javac.exe" --release 17 -encoding UTF-8 -nowarn -classpath $AndroidJar -d "$Work\classes" "@$argFile"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] javac 失败" }

    Write-Host "==> [$Name] jar + d8"
    & "$JavaHome\bin\jar.exe" --create --file "$Work\classes.jar" -C "$Work\classes" .
    if ($LASTEXITCODE -ne 0) { throw "[$Name] jar 失败" }
    & "$BuildTools\d8.bat" --release --min-api 24 --lib $AndroidJar --output "$Work\dex" "$Work\classes.jar"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] d8 失败" }

    Write-Host "==> [$Name] 组装 APK"
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open("$Work\base.apk", 'Update')
    try {
        $old = $zip.GetEntry("classes.dex")
        if ($old) { $old.Delete() }
        $entry = $zip.CreateEntry("classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
        $stream = $entry.Open()
        $bytes = [System.IO.File]::ReadAllBytes("$Work\dex\classes.dex")
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Close()
    } finally {
        $zip.Dispose()
    }

    Write-Host "==> [$Name] zipalign + 签名"
    & "$BuildTools\zipalign.exe" -p -f 4 "$Work\base.apk" "$Work\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] zipalign 失败" }
    $finalApk = Join-Path $OutDir ("CarCast-" + $Name + ".apk")
    & "$BuildTools\apksigner.bat" sign --ks $Keystore --ks-pass pass:carcast123 --key-pass pass:carcast123 `
        --ks-key-alias carcast --out $finalApk "$Work\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "[$Name] 签名失败" }

    $size = [math]::Round((Get-Item $finalApk).Length / 1KB, 1)
    Write-Host "==> [$Name] 完成: $finalApk ($size KB)"
    return $finalApk
}

$targets = if ($Module -eq "all") { @("receiver", "sender") } else { @($Module) }
foreach ($m in $targets) {
    Build-Module $m | Out-Null
}
Write-Host ""
Write-Host "全部完成，输出目录: $OutDir"
Get-ChildItem $OutDir -Filter *.apk | ForEach-Object { "  " + $_.Name + "  " + [math]::Round($_.Length / 1KB, 1) + " KB" }