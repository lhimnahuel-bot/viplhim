@echo off
setlocal
pushd "%~dp0\..\.."
node server\simulate-real.js
set "result=%ERRORLEVEL%"
start "" "%CD%\web\simulator\index.html"
popd
if not "%result%"=="0" pause
exit /b %result%
