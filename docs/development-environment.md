# Development tools: installation, shutdown, and removal

## Owner preferences

- A full Android Studio installation is acceptable.
- Do not add login/startup entries, scheduled background jobs, or always-on development services.
- Stop emulators, ADB, and Gradle workers after development sessions.
- Keep an inventory and an explicit uninstall path. Do not delete source or signing keys as part of tool cleanup.
- Use Android Studio's bundled JDK; avoid installing a second Windows Java distribution.
- Start with one emulator. Add SDK versions and images only as testing needs them.
- Do not add firewall openings, antivirus exclusions, or third-party IDE plugins by default.

## Installation record

Recorded December 26, 2026:

- Development shell: WSL2, repository at `/home/djk/simple-media-launcher`.
- No Linux JDK, Android SDK, ADB, or emulator found on PATH; no `/dev/kvm` available.
- Windows CPU virtualization is enabled. Windows Hypervisor Platform initially
  reported `InstallState = 2` (disabled). With owner approval, enabled it using
  elevated DISM with `/Online /Enable-Feature /FeatureName:HypervisorPlatform /All /NoRestart`.
  DISM returned `3010` (success; restart required). Owner rebooted afterward.
  Emulator check now reports `WHPX(10.0.26200) is installed and usable`.
- No Android Studio installation or SDK found at their default Windows locations before setup.
- No Android/Gradle/ADB-named startup entries found before setup.
- About 223 GiB free on Windows C: before installation.
- Android Studio package: `Google.AndroidStudio`, version `2026.2.3.7`, via winget's community source, downloading the Google-hosted installer.
- Installation status: successfully installed; winget verified the installer hash.
- Verified Studio at `C:\Program Files\Android\Android Studio\bin\studio64.exe`.
- Verified bundled Java at `C:\Program Files\Android\Android Studio\jbr\bin\java.exe`:
  OpenJDK `25.0.4.1`. Gradle 9.4.1 / AGP 9.2.1 builds and tests successfully on it;
  no second Windows or Linux JDK was needed.
- Post-install checks found no Android/Gradle/ADB-named startup entries or services,
  no AEHD/GVM/HAXM-named services, and no running Studio, ADB, or emulator process.
- SDK installed in `%LOCALAPPDATA%\Android\Sdk`: command-line tools 24.0,
  platform-tools 37.0.3, platform 36 revision 2, build-tools 36.0.0,
  emulator 37.3.10, Google APIs x86_64 API 35 image revision 9,
  Google APIs x86_64 API 31 image revision 14, and Google APIs x86_64 API 36 image revision 7.
- Created AVDs (cold boot, no snapshots, 8 GiB virtual SD):
  - `SML_API35_Tablet`: API 35, 1280×800, 160 dpi, 3 GiB RAM, 4 vCPUs, 6 GiB data.
  - `SML_API31_Budget7`: API 31, 1024×600, 160 dpi, 2 GiB RAM, 2 vCPUs, 4 GiB data.
  - `SML_API36_Tablet`: API 36, 1920×1200, 240 dpi, 4 GiB RAM, 4 vCPUs, 6 GiB data.
- SDK manager 24 uses slash-separated package names; older semicolon arguments
  silently omitted packages. The setup script now uses the current syntax and
  checks that required files exist.
- Builds use Windows Studio's JDK and SDK in isolated staging directories under
  `%LOCALAPPDATA%\SimpleMediaLauncher\builds`. Source stays in WSL. The last build
  path and debug APK are saved in the ignored project `.local` directory.
- Environment variables are process-local; no permanent PATH, startup entries,
  firewall rules, or third-party hypervisor driver were added.

Installation and data locations:

| Component | Windows location |
| --- | --- |
| Studio and bundled Java | `C:\Program Files\Android\Android Studio` |
| Android SDK | `%LOCALAPPDATA%\Android\Sdk` |
| Emulator virtual devices | `%USERPROFILE%\.android\avd` |
| Gradle distributions and caches | `%USERPROFILE%\.gradle` |
| Studio settings | `%APPDATA%\Google\AndroidStudio*` |
| Studio caches and logs | `%LOCALAPPDATA%\Google\AndroidStudio*` |
| Project build staging and emulator logs | `%LOCALAPPDATA%\SimpleMediaLauncher` |
| Local APK, screenshots, last-build pointer | Project `.local` directory in WSL |

The SDK, emulator images, and first-run setup are separate from installing the IDE.
Use the built-in Windows Hypervisor Platform if acceleration needs it; do not install
HAXM or a separate emulator hypervisor driver. Record any Windows feature change
before making it. Do not reboot automatically.

## Reproduce setup and build

Run the checked-in PowerShell scripts from Windows, or invoke them from WSL with
`powershell.exe -NoProfile -ExecutionPolicy Bypass -File` and their Windows/UNC
path. Execution policy bypass applies only to that invocation; no machine policy
is changed.

1. `scripts/setup-windows-sdk.ps1` installs/checks the SDK and checks acceleration.
2. `scripts/create-emulator.ps1` creates the AVD, refusing to overwrite one.
3. `scripts/start-emulator.ps1` starts a cold boot with no snapshot and no audio.
4. `scripts/build-windows.ps1` builds, unit tests, and lints. Add
   `-Tasks connectedDebugAndroidTest` for instrumentation on a running AVD.
5. `scripts/probe-emulator.ps1` installs/launches and probes only the named AVD.
   `-EnrollDeviceOwner` explicitly opts into ownership registration on that AVD;
   it does not factory-reset, remove accounts, or apply restrictions.

The AVD now has the prototype registered as Device Owner and selected as default
Home for development tests. This is not a locked or caregiver-ready device.
Reports stay in each Windows staging directory. Delete old project staging builds
when no longer needed; Gradle's shared dependency cache prevents repeated downloads.

## End a development session

1. Stop any active build and close Android Studio.
2. Close running emulators; closing Studio alone may leave a separate emulator running.
3. In Windows PowerShell, stop ADB if installed:

   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" kill-server
   ```

4. Once the project has a Gradle wrapper, run `./gradlew --stop` in the environment
   used to build, or `.\gradlew.bat --stop` for Windows builds. This stops daemons
   for that wrapper's Gradle version; other projects may use different versions.
   Prefer `--no-daemon` for automated builds so their workers exit when finished.
5. Check Task Manager if needed for `studio64.exe`, `adb.exe`, `emulator.exe`,
   and `qemu-system-*`. Inspect command lines before stopping any Java process:
   unrelated applications may also use Java.

These steps stop development applications, not Windows virtualization infrastructure
already used by WSL. Do not disable WSL or shared Windows features to end a session.

## Uninstall

1. End the development session as above.
2. Uninstall **Android Studio** through Windows Settings > Apps > Installed apps,
   or run:

   ```powershell
   winget uninstall --id Google.AndroidStudio --exact
   ```

3. To reclaim SDK/image/cache space, inspect the locations in the table and remove
   only directories no longer used by other Android or Gradle projects. The IDE
   uninstaller may leave these behind. SDK packages can also be removed individually
   through SDK Manager.
4. Preserve release keystores and their backups, project source, and needed emulator
   test data. Review `.gradle/gradle.properties` and `.android` before deletion:
   they can contain configuration, debug signing keys, and device authorization keys.
5. Remove only environment variables, PATH entries, or shortcuts recorded as added
   for this installation. None have been added by this session so far.
6. If a Windows virtualization feature was enabled specifically for this project,
   review whether other tools need it before reverting it. Never disable existing
   WSL support as part of Android cleanup.
   This project enabled **Windows Hypervisor Platform**. To reverse that change,
   uncheck that feature in **Turn Windows features on or off**, then restart if
   prompted. Leave **Virtual Machine Platform** and **Windows Subsystem for Linux**
   enabled for WSL2.

The Windows uninstall does not delete this WSL project. If Linux build tools are
installed later, record and remove those separately. Deleting files inside WSL
does not necessarily immediately shrink its virtual disk on Windows.

## References

- [Install Android Studio](https://developer.android.com/studio/install)
- [Emulator hardware acceleration](https://developer.android.com/studio/run/emulator-acceleration)
- [SDK package management](https://developer.android.com/tools/sdkmanager)
