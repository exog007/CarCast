@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo CarCast Windows 测试接收端
echo.
java -jar CarCast-WinTest.jar %*
if errorlevel 1 (
  echo.
  echo 启动失败：请确认已安装 JDK 17 或以上（java -version 能出结果）
)
pause