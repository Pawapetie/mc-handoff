@echo off
rem ---------------------------------------------------------------------------
rem  Play (Windows). Double-click this (or a shortcut to it).
rem   1. updates the tool (git pull --ff-only; skipped quietly when offline)
rem   2. finds Java 25+ (never the "java" on PATH, which may be an old Java 8)
rem   3. starts the Play window from a COPY of the jar, so the next update can
rem      replace dist\mc-handoff.jar even while a Play window is open
rem ---------------------------------------------------------------------------
setlocal EnableExtensions
set "ROOT=%~dp0..\.."
for %%I in ("%ROOT%") do set "ROOT=%%~fI"

where git >nul 2>&1
if errorlevel 1 (
  call :alert "Git is not installed. Install Git for Windows from https://git-scm.com and press Play again."
  exit /b 1
)
git -C "%ROOT%" -c core.hooksPath= pull --ff-only --quiet <nul >nul 2>&1

set "JDK="
if defined HANDOFF_JAVA_HOME if exist "%HANDOFF_JAVA_HOME%\bin\javaw.exe" set "JDK=%HANDOFF_JAVA_HOME%"
if not defined JDK if exist "%USERPROFILE%\MinecraftHandoff\state\java_home.txt" (
  for /f "usebackq delims=" %%J in ("%USERPROFILE%\MinecraftHandoff\state\java_home.txt") do (
    if exist "%%J\bin\javaw.exe" set "JDK=%%J"
  )
)
if not defined JDK (
  for /f "delims=" %%D in ('dir /b /ad /o:n "%ProgramFiles%\Eclipse Adoptium\jdk-2*" 2^>nul') do (
    if exist "%ProgramFiles%\Eclipse Adoptium\%%D\bin\javaw.exe" set "JDK=%ProgramFiles%\Eclipse Adoptium\%%D"
  )
)
if not defined JDK (
  call :alert "Java 25 is not installed. Install Eclipse Temurin 25 (JDK) from https://adoptium.net and press Play again."
  exit /b 1
)

set "RUN=%LOCALAPPDATA%\mc-handoff"
if not exist "%RUN%" mkdir "%RUN%"
rem If a Play window is already open the copy fails (file in use); the old copy then
rem starts and simply says "Play is already running".
copy /y "%ROOT%\dist\mc-handoff.jar" "%RUN%\mc-handoff-run.jar" >nul 2>&1
if not exist "%RUN%\mc-handoff-run.jar" (
  call :alert "The Play tool is missing (dist\mc-handoff.jar). Ask for help."
  exit /b 1
)
if defined HANDOFF_DRYRUN (
  echo JDK=%JDK%
  echo ROOT=%ROOT%
  echo RUN=%RUN%\mc-handoff-run.jar
  exit /b 0
)
start "" "%JDK%\bin\javaw.exe" --enable-native-access=ALL-UNNAMED "-Dhandoff.toolRoot=%ROOT%" -jar "%RUN%\mc-handoff-run.jar" play
exit /b 0

:alert
powershell -NoProfile -Command "Add-Type -AssemblyName PresentationFramework; [System.Windows.MessageBox]::Show('%~1','Play') | Out-Null"
exit /b 0
