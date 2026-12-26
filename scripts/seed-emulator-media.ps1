param(
    [string]$AvdName = 'SML_API35_Tablet',
    [string]$Serial = 'emulator-5554',
    [switch]$GrantPermissions
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$avd = & $adb -s $Serial emu avd name
if ($LASTEXITCODE -ne 0 -or $avd -notcontains $AvdName) {
    throw "Expected $AvdName on $Serial. Refusing to modify another device."
}

$sourceRoot = Join-Path (Split-Path $PSScriptRoot -Parent) '.local\sample-media'
if (-not (Test-Path $sourceRoot)) {
    throw "Synthetic fixtures missing at $sourceRoot. Run 'python3 scripts/generate-sample-media.py' first."
}

$volLines = & $adb -s $Serial shell sm list-volumes public
$uuid = $null
foreach ($line in $volLines) {
    if ($line -match 'public:\S+\s+mounted\s+(\S+)') {
        $uuid = $Matches[1].Trim()
        break
    }
}
if (-not $uuid) {
    throw "No mounted public removable SD volume found on $AvdName. Output: $($volLines -join '; ')"
}

$sdRoot = "/storage/$uuid"
Write-Host "Seeding synthetic media to removable volume $sdRoot on $AvdName..."
foreach ($dir in @('Movies', 'Movies/Family', 'Pictures', 'Pictures/Trips', 'YouTube', 'DCIM')) {
    & $adb -s $Serial shell mkdir -p "$sdRoot/$dir"
}

$files = Get-ChildItem $sourceRoot -Recurse -File
foreach ($file in $files) {
    $rel = $file.FullName.Substring($sourceRoot.Length + 1).Replace('\', '/')
    $dest = "$sdRoot/$rel"
    & $adb -s $Serial push $file.FullName $dest | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Failed to push $rel to $dest" }
}

# Trigger MediaProvider volume scan (Android 11+ content call + fallback per-file scan)
$volLower = $uuid.ToLowerInvariant()
& $adb -s $Serial shell content call --uri content://media --method scan_volume --arg $volLower 2>$null | Out-Null
Start-Sleep -Seconds 3

if ($GrantPermissions) {
    $sdkInt = [int]((& $adb -s $Serial shell getprop ro.build.version.sdk) -join '').Trim()
    $pkg = 'org.example.simplemedialauncher'
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    if ($sdkInt -ge 33) {
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_MEDIA_VIDEO 2>$null | Out-Null
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_MEDIA_IMAGES 2>$null | Out-Null
    } else {
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>$null | Out-Null
    }
    $ErrorActionPreference = $prevPref
}

Write-Host "Seeded $($files.Count) files to $sdRoot and requested MediaStore scan."
