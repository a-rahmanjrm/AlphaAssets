@echo off
rem Updates every service on the home server. Double-click it, or let the daily task run it.
rem   update-server.bat         update now
rem   update-server.bat check   only show what would change
rem   update-server.bat daily   same as update, without waiting for a key (used by the task)
setlocal
set "SERVER=root@100.126.12.39"
set "RUN=%~1"
if "%RUN%"=="" set "RUN=update"
set "MODE=%RUN%"
if "%RUN%"=="daily" set "MODE=update"
set "LOGDIR=%USERPROFILE%\server-updates"
if not exist "%LOGDIR%" mkdir "%LOGDIR%"
set "LOG=%LOGDIR%\last-run.txt"
set "SSH=ssh -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=30"
set /a TRIES=0

:reach
%SSH% -n %SERVER% true > "%LOG%" 2>&1
if not errorlevel 1 goto run
set /a TRIES+=1
if %TRIES% GEQ 5 goto unreachable
echo Can't reach the server yet. Trying again in a minute...
ping -n 61 127.0.0.1 >nul
goto reach

:run
echo Working on the server. This can take several minutes, please wait...
%SSH% %SERVER% "tr -d '\r' > /usr/local/bin/update-services && chmod 755 /usr/local/bin/update-services && /usr/local/bin/update-services %MODE%" < "%~dp0..\update-services.sh" > "%LOG%" 2>&1
set "RESULT=%ERRORLEVEL%"
goto done

:unreachable
echo Could not reach %SERVER%. Is Tailscale connected on this PC, and is the server on? >> "%LOG%"
set "RESULT=1"

:done
type "%LOG%"
echo.>> "%LOGDIR%\history.txt"
echo ######## %DATE% %TIME% %RUN% result %RESULT% >> "%LOGDIR%\history.txt"
type "%LOG%" >> "%LOGDIR%\history.txt"
if "%RUN%"=="daily" goto daily
echo.
pause
exit /b %RESULT%

:daily
rem Quiet when all went well. Opens the report when something needs a look.
if not "%RESULT%"=="0" start "" notepad "%LOG%"
exit /b %RESULT%
