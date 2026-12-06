# Runs a script of this folder with Git Bash; used by the .cmd launchers of a Docker Desktop
# installation on Windows:
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File gt-bash.ps1 update.sh latest
#
# PowerShell reads this file completely before running it, so an update may replace it while it
# runs. Ends with the exit code of the script.

$ErrorActionPreference = 'Stop'

# bash.exe of Git for Windows: the installation recorded in the registry (machine-wide, then per
# user), else the default folders. 'bash --version' must name msys or mingw, which rules out the
# WSL launcher C:\Windows\System32\bash.exe.
function Find-GitBash {
  $dirs = @()
  foreach ($key in 'HKLM:\SOFTWARE\GitForWindows', 'HKCU:\SOFTWARE\GitForWindows') {
    $path = (Get-ItemProperty -Path $key -Name InstallPath -ErrorAction SilentlyContinue).InstallPath
    if ($path) { $dirs += $path }
  }
  if ($env:ProgramFiles) { $dirs += (Join-Path $env:ProgramFiles 'Git') }
  if ($env:LOCALAPPDATA) { $dirs += (Join-Path $env:LOCALAPPDATA 'Programs\Git') }
  foreach ($dir in $dirs) {
    $bash = Join-Path $dir 'bin\bash.exe'
    if (Test-Path -LiteralPath $bash -PathType Leaf) {
      $version = (& $bash --version 2>$null | Select-Object -First 1)
      if ("$version" -match 'msys|mingw') { return $bash }
    }
  }
  return $null
}

if ($args.Count -lt 1) {
  Write-Host 'Usage: gt-bash.ps1 <script.sh> [arguments]'
  exit 2
}
$bash = Find-GitBash
if (-not $bash) {
  Write-Host 'Git for Windows (Git Bash) was not found. Install it from https://git-scm.com/download/win'
  Write-Host 'or with: winget install --id Git.Git -e --source winget'
  exit 1
}
# Git Bash would otherwise rewrite arguments that look like POSIX paths before they reach native
# programs such as docker.exe; no call of the scripts relies on that rewriting.
$env:MSYS_NO_PATHCONV = '1'
# Forward slashes, so that the scripts can change into their own folder with dirname.
$script = (Join-Path $PSScriptRoot $args[0]) -replace '\\', '/'
$rest = @($args | Select-Object -Skip 1)
& $bash $script @rest
exit $LASTEXITCODE
