# Simple Media Launcher

A native Android launcher for predictable, accessible entertainment from a portable
microSD card. Its three choices are **Movies**, **Pictures**, and **YouTube**.
YouTube is only the label of a separate collection of local videos.

## Status

M0 emulator bootstrap and provisioning proof complete; moving to M1 (local media).
Not ready for ordinary use yet.

- Three large native Home buttons, responsive orientation, and in-app Home routes.
- Non-exported Caregiver Settings (5-tap corner entry + salted PBKDF2 PIN + escalating
  rate limiting + one-time offline recovery code).
- Reversible Device Owner Lock Task proof (`LOCK_TASK_MODE_LOCKED`), timed caregiver
  maintenance mode with automatic relock on timeout or reboot, and Basic/Unprotected
  fallback labeling.
- Credential-free provisioning QR generator (`scripts/generate-provisioning-qr.py`) with
  APK v2/v3 signing-certificate SHA-256 extraction and strict Wi-Fi extra rejection.
- Verified on API 35 (3 GiB), API 31 / Android 12 (2 GiB, 7-inch), and API 36 / Android 16
  emulators (with emulator QR and API 36 ADB ownership limitations documented).
- Placeholder collection pages; media discovery, thumbnails, Media3 playback, offline
  Wi-Fi enforcement, release signing, and physical-tablet tests are next.
- No Internet permission, account requirement, tracking, or external media apps.

See [project specification](docs/project-spec.md), [backlog](docs/backlog.md),
[validation record](docs/validation.md), [provisioning guide](docs/provisioning.md),
[recovery guide](docs/recovery.md), and
[physical-device test guide](docs/physical-device-test-guide.md). No physical tablet is
verified yet.

## Build & Test

Pinned toolchain: Gradle 9.4.1, Android Gradle Plugin 9.2.1 (built-in Kotlin),
Android SDK 36, Build Tools 36.0.0. Java 25 from the installed Android Studio
is the initial host runtime; app bytecode targets Java 17. Minimum Android: API 29.

With a compatible JDK and Android SDK configured:

```sh
./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug
./gradlew --no-daemon connectedDebugAndroidTest
python3 -m unittest discover -s scripts -p 'test_*.py' -v
```

On this Windows/WSL host, run `scripts/build-windows.ps1` using Windows PowerShell.
It keeps the source in WSL, stages a fresh Windows-local build, and copies the APK
to `.local/app-debug.apk`. Instrumentation needs a running emulator.

[Environment setup and uninstall](docs/development-environment.md) explains the
installed tools and how to stop them after development. No startup service is needed.

## Development emulators

`scripts/setup-windows-sdk.ps1 -Profiles @('api35','api31','api36')` installs the SDK
packages and system images. `scripts/create-emulator.ps1 -Profile <api35|api31|api36>`
creates cold-boot AVDs without overwriting existing ones:

- `SML_API35_Tablet` — API 35, 1280 × 800, 160 dpi, 3 GiB RAM, 8 GiB virtual SD
- `SML_API31_Budget7` — API 31 (Android 12), 1024 × 600, 160 dpi, 2 GiB RAM, 8 GiB virtual SD
- `SML_API36_Tablet` — API 36 (Android 16), 1920 × 1200, 240 dpi, 4 GiB RAM, 8 GiB virtual SD

The current application ID `org.example.simplemedialauncher` is provisional.
Do not use this debug build or identity for permanent enrollment materials.

## Prototype screenshots

![Landscape Home](docs/screenshots/home-landscape.png)

[Portrait Home at 200% font scale](docs/screenshots/home-portrait-large-font.png).

## License

MIT; see [LICENSE](LICENSE). Release signing keys and personal media are never
part of the repository.
