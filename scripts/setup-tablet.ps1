# USB / Wi-Fi ADB physical-tablet probe and fallback installer (Spec Section 8).
# Defaults to safe read-only probe mode (-DryRun). Never factory-resets or removes accounts.
param(
    [string]$Serial = '',
    [string]$ApkPath = '',
    [string]$ApplicationId = 'com.kurlander.simplemedialauncher',
    [switch]$EnrollDeviceOwner,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { throw "adb.exe not found at $adb" }

$deviceLines = (& $adb devices) | Select-Object -Skip 1 | Where-Object { $_ -match '\s+device$' }
$serials = @($deviceLines | ForEach-Object { ($_ -split '\s+')[0] })
if ($serials.Count -eq 0) { throw 'No authorized ADB device connected.' }
if ([string]::IsNullOrWhiteSpace($Serial)) {
    if ($serials.Count -gt 1) {
        throw "Multiple ADB devices connected ($($serials -join ', ')). Pass -Serial <id> explicitly."
    }
    $Serial = $serials[0]
}
if ($serials -notcontains $Serial) { throw "Requested serial '$Serial' is not connected." }

Write-Host "=== Probing device $Serial (read-only) ==="
Write-Host "Model:       $((& $adb -s $Serial shell getprop ro.product.model) -join '')"
Write-Host "Android:     $((& $adb -s $Serial shell getprop ro.build.version.release) -join '') (API $((& $adb -s $Serial shell getprop ro.build.version.sdk) -join ''))"
Write-Host "Display:     $((& $adb -s $Serial shell wm size) -join '; ') / $((& $adb -s $Serial shell wm density) -join '; ')"
Write-Host "Memory:"
& $adb -s $Serial shell cat /proc/meminfo | Select-Object -First 3
Write-Host "Device management features:"
& $adb -s $Serial shell pm list features | Select-String -Pattern 'device_admin|managed_users'
Write-Host "Storage volumes:"
& $adb -s $Serial shell sm list-volumes all
Write-Host "Existing Device Owners:"
& $adb -s $Serial shell dpm list-owners
Write-Host "Existing Users:"
& $adb -s $Serial shell pm list users

if ($DryRun -or ([string]::IsNullOrWhiteSpace($ApkPath) -and -not $EnrollDeviceOwner)) {
    Write-Host 'Probe complete (no changes made).'
    return
}

if (-not [string]::IsNullOrWhiteSpace($ApkPath)) {
    if (-not (Test-Path $ApkPath)) { throw "APK not found: $ApkPath" }
    Write-Host "Installing APK: $ApkPath"
    & $adb -s $Serial install -r $ApkPath
    if ($LASTEXITCODE -ne 0) { throw 'APK installation failed.' }
}

if ($EnrollDeviceOwner) {
    $owners = (& $adb -s $Serial shell dpm list-owners) -join "`n"
    if ($owners -match 'DeviceOwner') {
        throw "Device already has a Device Owner. Refusing to modify existing ownership.`n$owners"
    }
    $component = "$ApplicationId/.LauncherAdminReceiver"
    Write-Host "Enrolling Device Owner: $component (requires 0 signed-in accounts; no reset performed)"
    & $adb -s $Serial shell dpm set-device-owner $component
    if ($LASTEXITCODE -ne 0) {
        throw 'Device Owner enrollment failed. Ensure no Google/device accounts exist on the tablet.'
    }
    & $adb -s $Serial shell dpm list-owners
}

Write-Host 'Done. Next: launch Simple Media Launcher, set caregiver PIN + save recovery code, verify media & lockdown, then disconnect USB and disable USB Debugging.'
