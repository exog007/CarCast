# 编译 Windows 测试接收端，产物：dist\CarCast-WinTest.jar
# 需要 JDK 17+（本机 JDK 21）

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Definition
$javaHome = 'C:\Program Files\Java\jdk-21.0.12.1'
if (-not (Test-Path $javaHome)) { $javaHome = $env:JAVA_HOME }
$javac = Join-Path $javaHome 'bin\javac.exe'
$jar = Join-Path $javaHome 'bin\jar.exe'

"javac = $javac"

$out = Join-Path $root '..\out\wintest-classes'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null

# 协议层是纯 Java，直接一起编
$proto = Join-Path $root '..\android\protocol\src\main\java\com\carcast\proto\*.java'
$app = Join-Path $root 'src\com\carcast\wintest\*.java'
$files = @(Get-ChildItem $proto, $app | ForEach-Object { $_.FullName })

& $javac --release 17 -encoding UTF-8 -d $out @files
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

$dist = Join-Path $root '..\dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$target = Join-Path $dist 'CarCast-WinTest.jar'
if (Test-Path $target) { Remove-Item $target -Force }

& $jar --create --file $target --main-class com.carcast.wintest.CarCastWinTest -C $out .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }

"OK -> $target  ($([math]::Round((Get-Item $target).Length/1KB,1)) KB)"