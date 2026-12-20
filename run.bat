@echo off
chcp 65001 >nul
cd /d "%~dp0"
rem ============================================================
rem  PolarStar - launcher
rem  Looks for a Java runtime in this order:
rem    1) JAVA_HOME
rem    2) PATH (javaw.exe)
rem    3) bundled runtime in jre-min\
rem
rem  NOTE: Keep this file ASCII/English only. cmd.exe parses .bat
rem        files with the system ANSI code page, so UTF-8 Chinese
rem        comments get garbled and may be executed as commands.
rem ============================================================

set "JAVAEXE="
if defined JAVA_HOME (
  if exist "%JAVA_HOME%\bin\javaw.exe" set "JAVAEXE=%JAVA_HOME%\bin\javaw.exe"
)
if not defined JAVAEXE (
  for %%D in (javaw.exe) do (
    if not "%%~$PATH:D"=="" set "JAVAEXE=%%~$PATH:D"
  )
)
if not defined JAVAEXE (
  if exist "%~dp0jre-min\bin\javaw.exe" set "JAVAEXE=%~dp0jre-min\bin\javaw.exe"
)
if not defined JAVAEXE (
  if exist "%~dp0jre8-win7\bin\javaw.exe" set "JAVAEXE=%~dp0jre8-win7\bin\javaw.exe"
)

if not defined JAVAEXE (
  echo [ERROR] No Java runtime found.
  echo        Please install a JDK/JRE or set the JAVA_HOME environment variable.
  echo        You can also run build.bat to create a bundled runtime.
  pause
  exit /b 1
)

rem Java2D pipeline (OpenGL on Win10/11, default D3D/GDI on Win7/8) is selected
rem inside PerfMonitor.main() before AWT initializes.

if exist "%~dp0PerfMonitor.jar" (
  start "" "%JAVAEXE%" -jar "%~dp0PerfMonitor.jar"
  exit /b 0
)
if exist "%~dp0target\PerfMonitor.jar" (
  start "" "%JAVAEXE%" -jar "%~dp0target\PerfMonitor.jar"
  exit /b 0
)

echo [ERROR] PerfMonitor.jar not found. Please build it first:
echo        build.bat        (without Maven)
echo        mvn clean package
pause
exit /b 1
