# Repository conventions

Read `docs/project-spec.md` before architectural changes. This is an offline-only,
native Kotlin Android launcher. Movies, Pictures, and YouTube are separate local
media collections; never add streaming, browsers, downloaders, or telemetry.

- One Android app module; native Views initially. Minimum API 29, compile/target 36.
- Application ID is provisional; confirm before release signing or permanent QR codes.
- Never enable restrictive policies until caregiver PIN/recovery and media access
  have been tested. Device Owner registration alone is not secure kiosk mode.
- Media is read-only; do not format cards or modify personal media.
- Never commit keystores, PINs, Wi-Fi credentials, personal media, private diagnostics,
  or generated enrollment artifacts. Preserve the owner's existing license.
- Do not reset tablets, disable debugging, or change accounts without explicit approval.
- Keep dependencies pinned and claims tied to actual tests. Emulator passes do not
  establish physical-device or QR setup-wizard compatibility.
- Keep SDK installations, background processes, and uninstall guidance documented
  in `docs/development-environment.md`. Do not add startup tasks or permanent
  services. Stop development processes after use. Never reboot automatically.

## Checks

Standard environment: `./gradlew --no-daemon assembleDebug testDebugUnitTest lintDebug`.
With a running test emulator: `./gradlew --no-daemon connectedDebugAndroidTest`.

This host uses Windows Studio's JDK/SDK with WSL source. Run
`scripts/build-windows.ps1` in Windows PowerShell; it stages a fresh Windows-local
build and returns the debug APK to `.local/app-debug.apk`. See the environment
guide for paths and removal. Do not assume a Linux JDK or SDK is installed.

Use meaningful unit tests for media/configuration rules and instrumentation for
navigation, accessibility, lifecycle, and policy behavior. Record incomplete tests
and failures, rather than presenting a placeholder as a completed feature.
