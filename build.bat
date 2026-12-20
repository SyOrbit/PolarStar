@echo off
chcp 65001 >nul
cd /d "%~dp0"
rem ============================================================
rem  PolarStar - build script
rem  Requires: JDK 8+ (javac / jar), JNA dependency (lib\jna.jar)
rem
rem  NOTE: Keep this file ASCII/English only.
rem        cmd.exe parses .bat files using the system ANSI code page
rem        (GBK on zh-CN), so UTF-8 Chinese comments get garbled and
rem        may even be executed as commands.
rem
rem  Set POLARSTAR_NO_PAUSE=1 to skip pause (for automation).
rem ============================================================

if not exist out mkdir out

rem ---------- locate javac and jar ----------
rem NOTE: Oracle's javapath shim on PATH provides javac but NOT jar,
rem       so the two tools must be located independently.
rem
rem Only scan "jdk-*" directories. JRE installers ship a STUB javac.exe
rem (e.g. under jdk1.8.0_202) that answers "-version" but rejects every real
rem flag with "invalid flag: --release" - and because the loop overwrote
rem JAVAC on every match, that stub won whenever its name sorted last.
set "JAVAC="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" set "JAVAC=%JAVA_HOME%\bin\javac.exe"
if not defined JAVAC (
  rem Do NOT use %ProgramFiles(x86)% here: its closing paren
  rem would terminate the for block prematurely.
  for /d %%D in ("%ProgramFiles%\Java\jdk-*") do (
    if exist "%%~D\bin\javac.exe" set "JAVAC=%%~D\bin\javac.exe"
  )
)
if not defined JAVAC set "JAVAC=javac"

set "JARCMD="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jar.exe" set "JARCMD=%JAVA_HOME%\bin\jar.exe"
if not defined JARCMD (
  for /d %%D in ("%ProgramFiles%\Java\jdk-*") do (
    if exist "%%~D\bin\jar.exe" set "JARCMD=%%~D\bin\jar.exe"
  )
)
if not defined JARCMD set "JARCMD=jar"

echo [build] javac: %JAVAC%
echo [build] jar:   %JARCMD%

rem ---------- locate JNA ----------
set "JNAJAR="
if exist "lib\jna.jar" set "JNAJAR=lib\jna.jar"
if not defined JNAJAR if exist "jna.jar" set "JNAJAR=jna.jar"
if not defined JNAJAR (
  echo [ERROR] JNA dependency not found.
  echo        Download jna.jar and jna-platform.jar from
  echo        https://github.com/java-native-access/jna/releases
  echo        and place them into the lib\ folder.
  goto :fail
)

rem ---------- compile ----------
"%JAVAC%" --release 8 -encoding UTF-8 -Xlint:-options -cp "%JNAJAR%" -d out PerfMonitor.java
if errorlevel 1 goto :fail

rem ---------- copy resources ----------
if exist out\icon.png del out\icon.png
copy /y icon.png out\ >nul 2>&1

rem ---------- merge JNA and package ----------
rem JNA classes and its native library must be inside the jar,
rem otherwise jnidispatch cannot be found at runtime.
pushd out
"%JARCMD%" xf "..\%JNAJAR%"
popd
rem Build to a temp jar first, then overwrite:
rem "jar cfe" renames its temp file onto the target, and Windows refuses
rem that rename while the app is running from PerfMonitor.jar (file in use).
rem A plain copy over the same target succeeds.
"%JARCMD%" cfe PerfMonitor.new.jar PerfMonitor -C out .
if errorlevel 1 goto :fail
copy /y PerfMonitor.new.jar PerfMonitor.jar >nul
if errorlevel 1 goto :fail
del PerfMonitor.new.jar

echo [OK] PerfMonitor.jar created.
if not "%POLARSTAR_NO_PAUSE%"=="1" pause
exit /b 0

:fail
echo [FAILED] Compile or package error.
if not "%POLARSTAR_NO_PAUSE%"=="1" pause
exit /b 1
