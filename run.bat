@echo off
cd /d "%~dp0"

rem Locate a Java runtime: prefer JAVA_HOME, then PATH, then bundled jre-min.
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
  echo [ERROR] Java runtime not found. Please install JDK/JRE or set JAVA_HOME.
  pause
  exit /b 1
)

start "" "%JAVAEXE%" -jar "%~dp0PerfMonitor.jar"
exit /b 0
