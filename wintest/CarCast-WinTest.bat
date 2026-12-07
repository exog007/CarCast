@echo off
cd /d "%~dp0"
where java >nul 2>nul
if errorlevel 1 goto nojava
if not exist "CarCast-WinTest.jar" goto nojar
java -jar "CarCast-WinTest.jar" %*
if errorlevel 1 goto failed
exit /b 0

:nojava
echo [ERROR] Java not found. Please install JDK 17 or newer first.
echo         Download: https://adoptium.net/temurin/releases/
goto end

:nojar
echo [ERROR] CarCast-WinTest.jar is missing. Keep all files in the same folder.
goto end

:failed
echo [ERROR] Program exited abnormally, see the message above.

:end
pause
exit /b 1
