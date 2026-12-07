@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Pult for PC

where py >nul 2>&1 && (set PY=py) || (set PY=python)

%PY% -c "import pynput" >nul 2>&1
if errorlevel 1 (
  echo Installing pynput...
  %PY% -m pip install pynput
)

%PY% -c "import pult_pc,sys;sys.exit(0 if pult_pc.FFMPEG!='ffmpeg' else 1)" >nul 2>&1
if errorlevel 1 (
  echo FFmpeg not found. Trying to install it with winget ^(one time^)...
  winget install -e --id Gyan.FFmpeg --accept-source-agreements --accept-package-agreements
  if errorlevel 1 echo Could not install FFmpeg automatically. Install it manually from ffmpeg.org and run this file again.
)

where pyw >nul 2>&1
if not errorlevel 1 if exist pult_pc_gui.pyw (
  start "" pyw pult_pc_gui.pyw
  exit /b
)
%PY% pult_pc.py
echo.
echo Pult stopped. Press any key to close.
pause >nul
