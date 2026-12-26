param(
    [ValidateSet('api35', 'api31', 'api36', 'api29', 'api33', 'api34')]
    [string]$Profile = 'api35'
)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$sdkRoot = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_HOME = $sdkRoot

$profiles = @{
    'api35' = @{ Name = 'SML_API35_Tablet';  Package = 'system-images;android-35;google_apis;x86_64'; Width = '1280'; Height = '800';  Density = '160'; Ram = '3072'; Cores = '4'; Data = '6G'; Desc = 'API 35, 1280x800, 160 dpi, 3 GiB RAM' }
    'api31' = @{ Name = 'SML_API31_Budget7'; Package = 'system-images;android-31;google_apis;x86_64'; Width = '1024'; Height = '600';  Density = '160'; Ram = '2048'; Cores = '2'; Data = '4G'; Desc = 'API 31, 1024x600, 160 dpi, 2 GiB RAM' }
    'api36' = @{ Name = 'SML_API36_Tablet';  Package = 'system-images;android-36;google_apis;x86_64'; Width = '1920'; Height = '1200'; Density = '240'; Ram = '4096'; Cores = '4'; Data = '6G'; Desc = 'API 36, 1920x1200, 240 dpi, 4 GiB RAM' }
    'api29' = @{ Name = 'SML_API29_MinSdk';  Package = 'system-images;android-29;google_apis;x86_64'; Width = '1024'; Height = '600';  Density = '160'; Ram = '2048'; Cores = '2'; Data = '4G'; Desc = 'API 29, 1024x600, 160 dpi, 2 GiB RAM' }
    'api33' = @{ Name = 'SML_API33_Tablet';  Package = 'system-images;android-33;google_apis;x86_64'; Width = '1280'; Height = '800';  Density = '160'; Ram = '3072'; Cores = '4'; Data = '6G'; Desc = 'API 33, 1280x800, 160 dpi, 3 GiB RAM' }
    'api34' = @{ Name = 'SML_API34_Tablet';  Package = 'system-images;android-34;google_apis;x86_64'; Width = '1280'; Height = '800';  Density = '160'; Ram = '3072'; Cores = '4'; Data = '6G'; Desc = 'API 34, 1280x800, 160 dpi, 3 GiB RAM' }
}

$cfg = $profiles[$Profile]
$avdName = $cfg.Name
$avdFolder = Join-Path $env:USERPROFILE ".android\avd\$avdName.avd"
if (Test-Path $avdFolder) { throw "AVD already exists: $avdName. Refusing to overwrite it." }

Push-Location $sdkRoot
try {
    'no' | & (Join-Path $sdkRoot 'cmdline-tools\latest\bin\avdmanager.bat') create avd --name $avdName --package $cfg.Package --device 'pixel_tablet' --sdcard 8192M
} finally { Pop-Location }
if ($LASTEXITCODE -ne 0) { throw "AVD creation failed for $avdName." }

$configPath = Join-Path $avdFolder 'config.ini'
$settings = [ordered]@{
    'hw.lcd.width' = $cfg.Width; 'hw.lcd.height' = $cfg.Height; 'hw.lcd.density' = $cfg.Density
    'hw.ramSize' = $cfg.Ram; 'hw.cpu.ncore' = $cfg.Cores; 'hw.keyboard' = 'yes'
    'hw.initialOrientation' = 'landscape'; 'hw.gpu.enabled' = 'yes'; 'hw.gpu.mode' = 'auto'
    'showDeviceFrame' = 'no'; 'skin.dynamic' = 'yes'; 'skin.name' = "$($cfg.Width)x$($cfg.Height)"
    'disk.dataPartition.size' = $cfg.Data
    'fastboot.forceColdBoot' = 'yes'; 'fastboot.forceFastBoot' = 'no'
}
$lines = Get-Content $configPath
foreach ($key in $settings.Keys) {
    $lines = @($lines | Where-Object { $_ -notmatch ('^' + [regex]::Escape($key) + '\s*=') })
    $lines += "$key=$($settings[$key])"
}
Set-Content $configPath $lines -Encoding ASCII
Write-Host "Created $avdName ($($cfg.Desc), 8 GiB virtual SD)."
