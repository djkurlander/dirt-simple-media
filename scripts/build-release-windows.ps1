# Owner-controlled signed release APK build (never commits keystores or signing.properties).
# Expects a local gitignored signing.properties at the repo root with:
#   storeFile=C:\\path\\to\\release.jks
#   storePassword=...
#   keyAlias=...
#   keyPassword=...
#   applicationId=com.kurlander.simplemedialauncher      (optional; defaults to com.kurlander.simplemedialauncher)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$source = Split-Path $PSScriptRoot -Parent
$signingFile = Join-Path $source 'signing.properties'
if (-not (Test-Path $signingFile)) {
    throw @"
Missing local signing.properties at $signingFile.
Create it locally (it is gitignored) with storeFile, storePassword, keyAlias, keyPassword,
and your confirmed final applicationId before building a release APK.
Never use a debug keystore for production enrollment QR codes.
"@
}

$buildRoot = Join-Path $env:LOCALAPPDATA ('SimpleMediaLauncher\release-builds\' + [guid]::NewGuid())
New-Item -ItemType Directory -Force $buildRoot | Out-Null
foreach ($name in @('app','gradle','gradlew.bat','settings.gradle.kts','build.gradle.kts','gradle.properties','signing.properties')) {
    Copy-Item (Join-Path $source $name) $buildRoot -Recurse
}

$outDir = Join-Path $source '.local\release'
New-Item -ItemType Directory -Force $outDir | Out-Null

Push-Location $buildRoot
try {
    & .\gradlew.bat --no-daemon --console=plain assembleRelease testDebugUnitTest lintDebug
    if ($LASTEXITCODE -ne 0) { throw "Release build failed with exit code $LASTEXITCODE." }
    $apk = Join-Path $buildRoot 'app\build\outputs\apk\release\app-release.apk'
    if (-not (Test-Path $apk)) { throw "Signed release APK not found at $apk. Check signing.properties." }

    $apksigner = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0\apksigner.bat'
    & $apksigner verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw 'apksigner verification failed on release APK.' }

    $destApk = Join-Path $outDir 'simple-media-launcher-release.apk'
    Copy-Item $apk $destApk -Force
    $sha256 = (Get-FileHash $destApk -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content (Join-Path $outDir 'simple-media-launcher-release.apk.sha256') "$sha256  simple-media-launcher-release.apk"

    Write-Host "Release APK verified and copied to: $destApk"
    Write-Host "APK file SHA-256: $sha256"
    Write-Host "Next: upload to your HTTPS host, then run:"
    Write-Host "  python3 scripts/generate-provisioning-qr.py --apk .local/release/simple-media-launcher-release.apk --download-url https://YOUR_HOST/simple-media-launcher-release.apk --component com.kurlander.simplemedialauncher/.LauncherAdminReceiver"
} finally {
    Pop-Location
    Remove-Item (Join-Path $buildRoot 'signing.properties') -Force -ErrorAction SilentlyContinue
}
