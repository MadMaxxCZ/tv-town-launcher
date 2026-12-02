@echo off
rem Removes TV Town from the TV over adb and installs a new APK.
rem   install-tv.cmd                      uses the first tv-town-launcher-*.apk next to this script
rem   install-tv.cmd C:\path\to\app.apk   uses that file
rem Needs adb (Android platform-tools) on the PATH, and Network debugging switched on in the TV's Developer options.
setlocal
set TV=192.168.1.132:5555
set PKG=com.nareshjagriya.tvtown

set APK=%~1
if "%APK%"=="" for %%F in ("%~dp0tv-town-launcher-*.apk") do if not defined APK set APK=%%~fF
if "%APK%"=="" (
  echo No APK given and none found next to this script.
  echo Usage: %~nx0 path\to\tv-town-launcher-1.3-debug.apk
  exit /b 1
)
if not exist "%APK%" (
  echo Cannot find "%APK%"
  exit /b 1
)

echo Connecting to %TV% ...
adb connect %TV%
adb -s %TV% get-state >nul 2>&1
if errorlevel 1 (
  echo The TV did not answer. Check the address, that Network debugging is on, and accept the prompt on the TV.
  exit /b 1
)

echo Removing the old TV Town ...
adb -s %TV% uninstall %PKG%

echo Installing "%APK%" ...
adb -s %TV% install -r "%APK%"
if errorlevel 1 (
  echo Install failed.
  exit /b 1
)

echo Giving the home helper its permissions ...
adb -s %TV% shell pm grant %PKG% android.permission.WRITE_SECURE_SETTINGS
adb -s %TV% shell appops set %PKG% ACCESS_RESTRICTED_SETTINGS allow
adb -s %TV% shell appops set %PKG% MANAGE_EXTERNAL_STORAGE allow

echo Done.
endlocal
