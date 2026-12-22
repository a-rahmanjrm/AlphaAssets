@echo off
rem Runs update-server.bat every day at 09:00, or as soon as this PC is on after that.
rem To change the time, edit AT below and run this file again.
rem To stop it: schtasks /delete /tn "Update home server" /f
setlocal
set "AT=09:00"
set "BAT=%~dp0update-server.bat"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $a=New-ScheduledTaskAction -Execute $env:BAT -Argument 'daily'; $t=New-ScheduledTaskTrigger -Daily -At $env:AT; $s=New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RunOnlyIfNetworkAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Hours 3); Register-ScheduledTask -TaskName 'Update home server' -Description 'Updates every service on the home server' -Action $a -Trigger $t -Settings $s -Force | Out-Null"
if errorlevel 1 (
  echo.
  echo It could not be set up. Right-click this file and choose "Run as administrator".
) else (
  echo Done. The server is updated every day at %AT%.
  echo Reports are kept in %USERPROFILE%\server-updates
)
pause
