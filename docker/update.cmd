@echo off & setlocal EnableDelayedExpansion & (
  rem Updates Grafioschtrader to the newest release. The whole file is one block, which cmd.exe reads before it
  rem runs anything, so an update may replace this file while it runs.
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0gt-bash.ps1" update.sh latest %*
  set "rc=!errorlevel!"
  pause
  exit /b !rc!
)
