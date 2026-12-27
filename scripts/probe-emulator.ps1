param(
    [string]$AvdName = 'SML_API35_Tablet',
    [string]$Serial = 'emulator-5554',
    [switch]$EnrollDeviceOwner
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$avd = & $adb -s $Serial emu avd name
if ($LASTEXITCODE -ne 0 -or $avd -notcontains $AvdName) {
    throw "Expected $AvdName on $Serial. Refusing to change another device."
}
$apk = Join-Path (Split-Path $PSScriptRoot -Parent) '.local\app-debug.apk'
& $adb -s $Serial install -r $apk
if ($LASTEXITCODE -ne 0) { throw 'APK installation failed.' }
& $adb -s $Serial shell am start -W -n 'com.kurlander.simplemedialauncher/.MainActivity'
if ($LASTEXITCODE -ne 0) { throw 'Activity launch failed.' }
if ($EnrollDeviceOwner) {
    # Explicit opt-in, restricted to this disposable development AVD. No reset or account removal.
    & $adb -s $Serial shell dpm set-device-owner 'com.kurlander.simplemedialauncher/.LauncherAdminReceiver'
    if ($LASTEXITCODE -ne 0) { throw 'Device Owner enrollment failed; no restrictions were applied.' }
}
& $adb -s $Serial shell getprop ro.build.version.sdk
& $adb -s $Serial shell wm size
& $adb -s $Serial shell wm density
& $adb -s $Serial shell sm list-volumes all
& $adb -s $Serial shell dpm list-owners
Write-Host 'Registration alone is not lockdown. Configure a caregiver PIN in Caregiver Settings before enabling Lock Task.'
