# Sets up Grafioschtrader on Docker Desktop for Windows. In PowerShell:
#
#   irm https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.ps1 | iex
#
# This is a bootstrapper without installation logic: it checks that Docker Desktop runs, finds
# Git Bash (and offers to install Git for Windows with winget), downloads desktop-setup.sh and runs
# it. The installation goes to %USERPROFILE%\Grafioschtrader unless GT_HOME names another folder.
#
# Run through 'irm | iex' the code shares the session of the caller, so it never calls exit there:
# that would close the window. Started with -File it ends with the exit code of the setup.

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

function Invoke-GrafioschtraderSetup {
  $url = 'https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.sh'

  if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Host 'Docker was not found. Install Docker Desktop (https://docs.docker.com/desktop/), start it and try again.'
    return 1
  }
  & docker info *> $null
  if ($LASTEXITCODE -ne 0) {
    Write-Host 'Docker Desktop is not running. Start it, wait until it reports "Engine running", and try again.'
    return 1
  }

  $bash = Find-GitBash
  if (-not $bash) {
    if (Get-Command winget -ErrorAction SilentlyContinue) {
      $answer = Read-Host 'Git Bash is needed and was not found. Install Git for Windows with winget now? [Y/n]'
      if ($answer -match '^[nN]') { return 1 }
      & winget install --id Git.Git -e --source winget
      $bash = Find-GitBash
    } else {
      Write-Host 'Git Bash is needed and was not found. Install Git for Windows from https://git-scm.com/download/win'
      Write-Host 'and run this setup again.'
      return 1
    }
    if (-not $bash) {
      Write-Host 'Git for Windows is still not found. Open a new PowerShell window and run this setup again.'
      return 1
    }
  }

  # A new private folder under TEMP; the script path is passed as one argument, so that spaces and
  # umlauts in the user name do not split it.
  $dir = Join-Path $env:TEMP ('gt-setup-' + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $dir | Out-Null
  $file = Join-Path $dir 'desktop-setup.sh'
  try {
    Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $file
  } catch {
    Write-Host "The download of desktop-setup.sh failed: $($_.Exception.Message)"
    Remove-Item -Recurse -Force $dir
    return 1
  }
  if (-not $env:GT_HOME) { $env:GT_HOME = Join-Path $env:USERPROFILE 'Grafioschtrader' }
  $env:MSYS_NO_PATHCONV = '1'
  & $bash ($file -replace '\\', '/')
  $code = $LASTEXITCODE
  Remove-Item -Recurse -Force $dir -ErrorAction SilentlyContinue
  return $code
}

$gtSetupExitCode = Invoke-GrafioschtraderSetup
if ($PSCommandPath) { exit $gtSetupExitCode }
