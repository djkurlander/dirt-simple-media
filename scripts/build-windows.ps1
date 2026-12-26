param([string[]]$Tasks = @('assembleDebug', 'testDebugUnitTest', 'lintDebug'))
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$source = Split-Path $PSScriptRoot -Parent
# Windows Gradle/aapt use a local working directory rather than a WSL UNC path.
# Fresh staging prevents deleted source files from leaking into later builds.
$buildRoot = Join-Path $env:LOCALAPPDATA ('SimpleMediaLauncher\builds\' + [guid]::NewGuid())
New-Item -ItemType Directory -Force $buildRoot | Out-Null
foreach ($name in @('app','gradle','gradlew.bat','settings.gradle.kts','build.gradle.kts','gradle.properties')) {
    Copy-Item (Join-Path $source $name) $buildRoot -Recurse
}
$resultRoot = Join-Path $source '.local'
New-Item -ItemType Directory -Force $resultRoot | Out-Null
Set-Content (Join-Path $resultRoot 'last-windows-build.txt') $buildRoot
Push-Location $buildRoot
try {
    & .\gradlew.bat --no-daemon --console=plain @Tasks
    $buildExit = $LASTEXITCODE
    if (Test-Path 'app\build\outputs\apk\debug\app-debug.apk') {
        Copy-Item 'app\build\outputs\apk\debug\app-debug.apk' (Join-Path $resultRoot 'app-debug.apk')
    }
    if ($buildExit -ne 0) { throw "Gradle failed with exit code $buildExit. Build retained at $buildRoot" }
    Write-Host "Build succeeded. Reports and outputs: $buildRoot\app\build"
} finally { Pop-Location }
