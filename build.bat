@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist out mkdir out

javac --release 8 -encoding UTF-8 -Xlint:-options -d out PerfMonitor.java
if errorlevel 1 goto fail

set "JARCMD=jar"
where jar >nul 2>&1
if errorlevel 1 (
  for /d %%D in ("%ProgramFiles%\Java\jdk*" "%ProgramFiles(x86)%\Java\jdk*") do (
    if exist "%%D\bin\jar.exe" set "JARCMD=%%D\bin\jar.exe"
  )
)

%JARCMD% cfe PerfMonitor.jar PerfMonitor -C out .
if errorlevel 1 goto fail
echo [OK] PerfMonitor.jar created.
pause
exit /b 0

:fail
echo [FAILED] Compile or package error.
pause
exit /b 1
