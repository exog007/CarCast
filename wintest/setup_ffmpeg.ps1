# 一次性下载 ffmpeg（走清华 PyPI 镜像，比官网快几十倍）
# 产物：本目录下 ffmpeg\bin\ffmpeg.exe，测试接收端会自动找到它

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommandDefinition
$binDir = Join-Path $root 'ffmpeg\bin'
New-Item -ItemType Directory -Force -Path $binDir | Out-Null

$target = Join-Path $binDir 'ffmpeg.exe'
if (Test-Path $target) {
    "已存在：$target"
    exit 0
}

$index = & curl.exe -s --max-time 60 'https://pypi.tuna.tsinghua.edu.cn/simple/imageio-ffmpeg/'
$line = ($index -split "`n" | Select-String -Pattern 'win_amd64\.whl' | Select-Object -Last 1).Line
$href = [regex]::Match($line, 'href="([^"]+)"').Groups[1].Value
if (-not $href) { throw '取不到下载地址，检查网络' }
$href = ($href -split '#')[0]
if ($href.StartsWith('../../')) { $href = $href.Substring(5) }
$url = if ($href.StartsWith('http')) { $href } else { 'https://pypi.tuna.tsinghua.edu.cn' + $href }

$whl = Join-Path $env:TEMP 'imageio_ffmpeg.whl'
"下载 $url"
& curl.exe -sL --max-time 300 -o $whl $url

$tmp = Join-Path $env:TEMP ('ii_' + [guid]::NewGuid().ToString('N'))
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::ExtractToDirectory($whl, $tmp)
$exe = (Get-ChildItem $tmp -Recurse -Filter 'ffmpeg*.exe' | Select-Object -First 1).FullName
Copy-Item $exe $target -Force
Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
Remove-Item $whl -Force -ErrorAction SilentlyContinue

"完成：$target"
& $target -hide_banner -version 2>&1 | Select-Object -First 1