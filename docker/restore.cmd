@echo off & setlocal EnableDelayedExpansion & (
  rem Loads a backup set from backups\. The whole file is one block, which cmd.exe reads before it
  rem runs anything, so an update may replace this file while it runs.
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0gt-bash.ps1" restore.sh %*
  set "rc=!errorlevel!"
  pause
  exit /b !rc!
)
