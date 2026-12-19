@echo off
setlocal
cd /d "%~dp0"
title Job Scout Dashboard

rem Find Python 3.10+. Each check runs on its own line, not inside ( ) blocks: cmd reads
rem %ERRORLEVEL% in a block before the block runs, and a ")" in an echo line ends the block early.
rem The "python" that ships with Windows only opens the Store, so it fails the check and is skipped.
set "PY_CMD="
set "PY_CHECK=import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)"
py -3 -c "%PY_CHECK%" >nul 2>nul && set "PY_CMD=py -3"
if not defined PY_CMD python -c "%PY_CHECK%" >nul 2>nul && set "PY_CMD=python"
if not defined PY_CMD python3 -c "%PY_CHECK%" >nul 2>nul && set "PY_CMD=python3"
if defined PY_CMD goto run

echo.
echo [!] Python 3.10+ was not found on your PATH.
echo     Install Python from https://www.python.org/downloads/
echo     (Make sure to check "Add python.exe to PATH" during installation.)
echo.
pause
exit /b 1

:run
%PY_CMD% "%~dp0launch.py" %*
if %ERRORLEVEL% NEQ 0 (
    echo.
    pause
)
