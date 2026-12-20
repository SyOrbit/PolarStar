@echo off
chcp 65001 >nul
setlocal enabledelayedexpansion
cd /d "%~dp0"
rem ============================================================
rem  PolarStar - one-click Windows installer packager
rem
rem  Flow: read version -> build jar -> Inno Setup -> bump version by 0.1
rem
rem  The installer bundles a 32-bit JRE 8 (jre8-x86\) + PerfMonitor.jar,
rem  so it runs on both 32-bit and 64-bit Windows 7 SP1 / 8 / 10 / 11.
rem
rem  Single source of truth for the version: VERSION.txt
rem  Requires: JDK 8+ (javac/jar), Inno Setup 7, prepared 32-bit JRE 8
rem            in jre8-x86\ (bin\javaw.exe must exist)
rem
rem  NOTE: Keep this file ASCII/English only. cmd.exe parses .bat
rem        files with the system ANSI code page, so UTF-8 Chinese
rem        comments get garbled and may be executed as commands.
rem ============================================================

echo ============================================
echo  PolarStar Packager (32-bit JRE 8 installer)
echo ============================================

rem ---------- read version ----------
set "VERFILE=VERSION.txt"
if not exist "%VERFILE%" (
  echo [ERROR] Missing version file: %VERFILE%
  goto :fail
)
set "APPVER="
for /f "usebackq delims=" %%v in ("%VERFILE%") do (
  if not defined APPVER set "APPVER=%%v"
)
if not defined APPVER (
  echo [ERROR] Cannot read version from %VERFILE%
  goto :fail
)
echo [1/4] Current version: %APPVER%

rem ---------- generate Inno Setup version definition ----------
rem version_def.iss is pulled in by setup.iss via #include
>version_def.iss echo ; Auto-generated, do not edit (real version lives in VERSION.txt)
>>version_def.iss echo #define MyAppVersion "%APPVER%"

rem ---------- locate JDK (javac / jar) ----------
set "JDKBIN="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" set "JDKBIN=%JAVA_HOME%\bin"
if not defined JDKBIN (
  for /d %%D in ("%ProgramFiles%\Java\jdk-21*") do (
    if exist "%%~D\bin\javac.exe" set "JDKBIN=%%~D\bin"
  )
)
if not defined JDKBIN (
  for /d %%D in ("%ProgramFiles%\Java\jdk-*") do (
    if exist "%%~D\bin\javac.exe" set "JDKBIN=%%~D\bin"
  )
)
if not defined JDKBIN (
  echo [ERROR] JDK 8+ not found. javac and jar are required.
  goto :fail
)
echo [2/4] JDK: !JDKBIN!

rem ---------- locate Inno Setup ----------
set "ISCC="
if exist "!ProgramFiles(x86)!\Inno Setup 7\ISCC.exe" set "ISCC=!ProgramFiles(x86)!\Inno Setup 7\ISCC.exe"
if not defined ISCC if exist "%ProgramFiles%\Inno Setup 7\ISCC.exe" set "ISCC=%ProgramFiles%\Inno Setup 7\ISCC.exe"
if not defined ISCC (
  for /d %%D in ("%LOCALAPPDATA%\Programs\Inno Setup 7") do (
    if exist "%%~D\ISCC.exe" set "ISCC=%%~D\ISCC.exe"
  )
)
if not defined ISCC (
  echo [ERROR] Inno Setup 7 not found. Download: https://jrsoftware.org/isdl.php
  goto :fail
)

rem ---------- verify bundled 32-bit JRE 8 ----------
if not exist "jre8-x86\bin\javaw.exe" (
  echo [ERROR] Missing 32-bit JRE 8: jre8-x86\bin\javaw.exe
  echo         Prepare a trimmed 32-bit JRE 8 in jre8-x86\ first.
  goto :fail
)

rem ---------- build jar ----------
echo [3/4] Building jar...
set "POLARSTAR_NO_PAUSE=1"
call build.bat
set "POLARSTAR_NO_PAUSE="
if errorlevel 1 goto :fail
if not exist PerfMonitor.jar (
  echo [ERROR] PerfMonitor.jar was not produced
  goto :fail
)

rem ---------- Inno Setup ----------
echo [4/4] Building installer (Inno Setup)...
if not exist 安装包 mkdir 安装包
"%ISCC%" setup.iss
if errorlevel 1 goto :fail

rem ---------- bump version by 0.1 ----------
rem Only bump after a successful build so failures do not burn a version
for /f "tokens=1,2,3 delims=." %%a in ("%APPVER%") do (
  set "MAJ=%%a"
  set "MIN=%%b"
  set "PAT=%%c"
)
set /a MIN+=1
rem Minor keeps counting past 9 (4.17.0 -> 4.18.0 -> 4.19.0); carry only at 100
if !MIN! GEQ 100 (
  set /a MAJ+=1
  set MIN=0
)
if "!PAT!"=="" set PAT=0
> "%VERFILE%" echo !MAJ!.!MIN!.!PAT!

echo.
echo [OK] Installer: 安装包\PolarStar_Setup_%APPVER%.exe
echo [OK] Version bumped to !MAJ!.!MIN!.!PAT!  (saved in %VERFILE%)
echo.
pause
exit /b 0

:fail
echo.
echo [FAILED] Packaging failed - see messages above.
echo          Version unchanged: %APPVER%
pause
exit /b 1
