param(
    [string]$AvdName = 'SML_API35_Tablet',
    [switch]$Headless,
    [switch]$NoAudio
)
$ErrorActionPreference = 'Stop'
$sdkRoot = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$logs = Join-Path $env:LOCALAPPDATA 'SimpleMediaLauncher\logs'
New-Item -ItemType Directory -Force $logs | Out-Null
& (Join-Path $sdkRoot 'emulator\emulator.exe') -accel-check
if ($LASTEXITCODE -ne 0) { throw 'Emulator acceleration is unavailable.' }

$argsList = @('-avd', $AvdName, '-no-snapshot', '-no-boot-anim')
if ($Headless) {
    $argsList += '-no-window'
    $argsList += '-no-audio'
} elseif ($NoAudio) {
    $argsList += '-no-audio'
} else {
    $argsList += '-audio'
    $argsList += 'winaudio'
}

Start-Process -FilePath (Join-Path $sdkRoot 'emulator\emulator.exe') -ArgumentList $argsList `
    -RedirectStandardOutput (Join-Path $logs "$AvdName-output.log") `
    -RedirectStandardError (Join-Path $logs "$AvdName-error.log")
Write-Host "Started $AvdName (cold boot). Close its window or run 'adb emu kill' after use, then run 'adb kill-server'."
