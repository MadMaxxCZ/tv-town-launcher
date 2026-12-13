@echo off
rem Installs a new TV Town on the TV over adb, and gives it back the permissions Android takes away on a reinstall.
rem   install-tv.cmd                      uses the first tv-town-launcher-*.apk next to this script
rem   install-tv.cmd C:\path\to\app.apk   uses that file
rem   install-tv.cmd C:\path\to\app.apk clean   removes the old TV Town first (its settings go too)
rem The new APK goes over the old one when it can (settings kept); when Android refuses (a different signing key,
rem e.g. a debug build over a Release) the old one is removed and the new one installed.
rem Needs adb (Android platform-tools) on the PATH, and Network debugging switched on in the TV's Developer options.
setlocal
set TV=192.168.1.132:5555
set PKG=com.nareshjagriya.tvtown

set APK=%~1
if "%APK%"=="" for %%F in ("%~dp0tv-town-launcher-*.apk") do if not defined APK set APK=%%~fF
if "%APK%"=="" (
  echo No APK given and none found next to this script.
  echo Usage: %~nx0 path\to\tv-town-launcher-1.3-debug.apk [clean]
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

if /i "%~2"=="clean" (
  echo Removing the old TV Town ...
  adb -s %TV% uninstall %PKG%
)

echo Installing "%APK%" ...
adb -s %TV% install -r "%APK%"
if errorlevel 1 (
  echo Android refused the update: removing the old TV Town and installing again ...
  adb -s %TV% uninstall %PKG%
  adb -s %TV% install "%APK%"
  if errorlevel 1 (
    echo Install failed.
    exit /b 1
  )
)

echo Giving TV Town its permissions ...
rem What Continue watching reads (your apps' Watch Next), the drive's films and songs, notifications and Bluetooth.
for %%P in (
  com.android.providers.tv.permission.READ_EPG_DATA
  android.permission.READ_TV_LISTINGS
  android.permission.READ_EXTERNAL_STORAGE
  android.permission.READ_MEDIA_AUDIO
  android.permission.READ_MEDIA_VIDEO
  android.permission.READ_MEDIA_IMAGES
  android.permission.POST_NOTIFICATIONS
  android.permission.BLUETOOTH_CONNECT
  android.permission.RECORD_AUDIO
  android.permission.WRITE_SECURE_SETTINGS
) do adb -s %TV% shell pm grant %PKG% %%P >nul 2>&1
adb -s %TV% shell appops set %PKG% ACCESS_RESTRICTED_SETTINGS allow >nul 2>&1
adb -s %TV% shell appops set %PKG% MANAGE_EXTERNAL_STORAGE allow >nul 2>&1
rem Switches the home helper (accessibility service) on, so the Home button goes to TV Town; TV Town switches it back on itself
rem after a restart. Other accessibility services already on (a lock app, say) are kept: the helper is added to the list.
set SVC=%PKG%/%PKG%.HomeKeyService
adb -s %TV% shell "cur=$(settings get secure enabled_accessibility_services); case $cur in *HomeKeyService*) ;; null|'') settings put secure enabled_accessibility_services %SVC% ;; *) settings put secure enabled_accessibility_services $cur:%SVC% ;; esac" >nul 2>&1
adb -s %TV% shell settings put secure accessibility_enabled 1 >nul 2>&1
rem Lets TV Town see what is playing in other apps (Continue watching) and keeps it the home screen.
adb -s %TV% shell cmd notification allow_listener %PKG%/%PKG%.MediaWatch >nul 2>&1

echo Checking Continue watching's permission ...
adb -s %TV% shell dumpsys package %PKG% | findstr /c:"READ_EPG_DATA"

echo Done. Open TV Town on the TV.
endlocal
