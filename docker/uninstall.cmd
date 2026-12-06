@echo off & setlocal EnableDelayedExpansion & (
  rem Removes Grafioschtrader from Docker Desktop. The whole file is one block, which cmd.exe reads before it
  rem runs anything, so an update may replace this file while it runs.
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0gt-bash.ps1" uninstall.sh %*
  set "rc=!errorlevel!"
  pause
  exit /b !rc!
)
