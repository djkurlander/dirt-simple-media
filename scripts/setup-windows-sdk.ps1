# Run in Windows PowerShell. Installs SDK packages for the requested emulator profile(s).
# Uses Android Studio's JDK and changes environment variables only in this process.
param(
    [ValidateSet('api35', 'api31', 'api36', 'api29', 'api33', 'api34')]
    [string[]]$Profiles = @('api35')
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$sdkRoot = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$sdkManager = Join-Path $sdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'

$profileImages = @{
    'api35' = 'system-images/android-35/google_apis/x86_64'
    'api31' = 'system-images/android-31/google_apis/x86_64'
    'api36' = 'system-images/android-36/google_apis/x86_64'
    'api29' = 'system-images/android-29/google_apis/x86_64'
    'api33' = 'system-images/android-33/google_apis/x86_64'
    'api34' = 'system-images/android-34/google_apis/x86_64'
}

if (-not (Test-Path $sdkManager)) {
    $archive = Join-Path $env:TEMP 'sml-commandlinetools-17093898.zip'
    & curl.exe --fail --location --silent --show-error 'https://dl.google.com/android/repository/commandlinetools-win-17093898_latest.zip' --output $archive
    if ($LASTEXITCODE -ne 0) { throw 'Command-line tools download failed.' }
    # Integrity digest from Google's HTTPS SDK repository2-3.xml catalog.
    if ((Get-FileHash $archive -Algorithm SHA1).Hash -ne '967ec3b35648fec8bb5720e2745b04073767a1ce') {
        throw 'Command-line tools checksum mismatch.'
    }
    $extract = Join-Path $env:TEMP ('sml-sdk-' + [guid]::NewGuid())
    Expand-Archive $archive -DestinationPath $extract
    New-Item -ItemType Directory -Force (Join-Path $sdkRoot 'cmdline-tools') | Out-Null
    Move-Item (Join-Path $extract 'cmdline-tools') (Join-Path $sdkRoot 'cmdline-tools\latest')
    Remove-Item $archive
    Remove-Item $extract
}

$packages = [System.Collections.Generic.List[string]]@(
    'platform-tools', 'platforms/android-36', 'build-tools/36.0.0', 'emulator'
)
foreach ($p in $Profiles) {
    $packages.Add($profileImages[$p])
}

Write-Host "Installing Android SDK packages for profiles: $($Profiles -join ', ')."
Push-Location $sdkRoot
try {
    & $sdkManager "--sdk_root=$sdkRoot" @packages
} finally { Pop-Location }
if ($LASTEXITCODE -ne 0) { throw 'SDK installation failed or licenses were not accepted.' }

$required = [System.Collections.Generic.List[string]]@(
    'platform-tools\adb.exe', 'platforms\android-36\android.jar', 'build-tools\36.0.0\aapt2.exe'
)
foreach ($p in $Profiles) {
    $imgPath = ($profileImages[$p] -replace '/', '\') + '\system.img'
    $required.Add($imgPath)
}
foreach ($rel in $required) {
    if (-not (Test-Path (Join-Path $sdkRoot $rel))) { throw "SDK package missing: $rel" }
}
& (Join-Path $sdkRoot 'emulator\emulator.exe') -accel-check
if ($LASTEXITCODE -ne 0) { throw 'Emulator acceleration is unavailable.' }
