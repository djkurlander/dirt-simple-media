param(
    [string]$AvdName = 'SML_API35_Tablet',
    [string]$Serial = 'emulator-5554',
    [string]$SourceDir = '',
    [switch]$Clean,
    [switch]$GrantPermissions
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$avd = & $adb -s $Serial emu avd name
if ($LASTEXITCODE -ne 0 -or $avd -notcontains $AvdName) {
    throw "Expected $AvdName on $Serial. Refusing to modify another device."
}

$sourceRoot = if ([string]::IsNullOrWhiteSpace($SourceDir)) {
    Join-Path (Split-Path $PSScriptRoot -Parent) '.local\sample-media'
} else {
    (Resolve-Path $SourceDir).Path
}
if (-not (Test-Path $sourceRoot)) {
    throw "Media source directory not found: $sourceRoot"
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
Write-Host "Seeding media from $sourceRoot to removable volume $sdRoot on $AvdName..."
if ($Clean) {
    foreach ($dir in @('Movies', 'Pictures', 'YouTube', 'DCIM')) {
        & $adb -s $Serial shell rm -rf "$sdRoot/$dir"
    }
}
foreach ($dir in @('Movies', 'Pictures', 'YouTube')) {
    & $adb -s $Serial shell mkdir -p "$sdRoot/$dir"
}

$files = Get-ChildItem $sourceRoot -Recurse -File
$createdDirs = @{}
foreach ($file in $files) {
    $rel = $file.FullName.Substring($sourceRoot.Length + 1).Replace('\', '/')
    $parentRel = [System.IO.Path]::GetDirectoryName($rel)
    if ($parentRel) {
        $parentPosix = $parentRel.Replace('\', '/')
        if (-not $createdDirs.ContainsKey($parentPosix)) {
            & $adb -s $Serial shell mkdir -p "`"$sdRoot/$parentPosix`""
            $createdDirs[$parentPosix] = $true
        }
    }
    $dest = "$sdRoot/$rel"
    & $adb -s $Serial push $file.FullName $dest | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Failed to push media file to $dest" }
}

# Trigger MediaProvider volume scan (Android 11+ content call)
$volLower = $uuid.ToLowerInvariant()
& $adb -s $Serial shell content call --uri content://media --method scan_volume --arg $volLower 2>$null | Out-Null
Start-Sleep -Seconds 3

if ($GrantPermissions) {
    $sdkInt = [int]((& $adb -s $Serial shell getprop ro.build.version.sdk) -join '').Trim()
    $pkg = 'com.kurlander.simplemedialauncher'
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    if ($sdkInt -ge 33) {
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_MEDIA_VIDEO 2>$null | Out-Null
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_MEDIA_IMAGES 2>$null | Out-Null
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_MEDIA_AUDIO 2>$null | Out-Null
    } else {
        & $adb -s $Serial shell pm grant $pkg android.permission.READ_EXTERNAL_STORAGE 2>$null | Out-Null
    }
    $ErrorActionPreference = $prevPref
}

Write-Host "Seeded $($files.Count) file(s) to $sdRoot and requested MediaStore scan."
