# Validation record

All results below are from **emulators and JVM/Python tests only**. No physical tablet,
real 6-tap QR enrollment, Wi-Fi shutdown, microSD filesystem compatibility, or video/photo
playback has been validated yet.

## 2026-12-26 — M0 bootstrap, caregiver PIN/recovery, Lock Task, QR generator, and multi-AVD matrix

### Host & toolchain
- Android Studio `2026.2.3.7` (Windows) with bundled OpenJDK `25.0.4.1`; Gradle `9.4.1`,
  AGP `9.2.1`, compile/target SDK `36`, minSdk `29`.
- Windows Hypervisor Platform enabled (owner rebooted); emulator acceleration verified:
  `WHPX(10.0.26200) is installed and usable`.

### Automated build, lint, unit tests, and QR generator
- `scripts/build-windows.ps1` (`assembleDebug`, `testDebugUnitTest`, `lintDebug`): **PASS**
  - JVM unit tests: `CollectionTest`, `PinVerifierTest` (PBKDF2-HMAC-SHA256 salted verifier,
    recovery code format/normalization, 5-attempt escalating rate limit, 5-tap gate), and
    `LockTaskRulesTest` (Device Owner/PIN guardrails, timeout & `BOOT_COUNT` reboot relock,
    distinction between `LOCKED` and `PINNED`).
- `python3 -m unittest discover -s scripts -p 'test_*.py' -v`: **PASS** (5/5 tests)
  - Rejects Wi-Fi/network extras (`PROVISIONING_WIFI_*`, `PROVISIONING_USE_MOBILE_DATA`).
  - Requires `https://` unless `--allow-http-dev` is explicitly set.
  - Verifies ISO/IEC 18004 QR codeword capacities and Reed-Solomon zero-syndrome property.
- Signing certificate cross-check on `.local/app-debug.apk`:
  - `scripts/generate-provisioning-qr.py` extracted SHA-256:
    `cf082e23d1df4e9da8d2a6d258b66fda4b6acc038d3d37ef9a41e4eee9c000db`
    (URL-safe Base64: `zwguI9HfTp2o0qbSWLZv2ktqzAONPTfvmkHk7unAANs`).
  - `apksigner verify --print-certs` reported the exact same SHA-256 digest.

### Emulator matrix (`connectedDebugAndroidTest` + Device Owner probes)

| AVD Profile | Spec | Device Owner (`dpm set-device-owner`) | Instrumentation (`HomeNavigationTest` + `CaregiverAdminTest`) | Notes |
| --- | --- | --- | --- | --- |
| `SML_API35_Tablet` | API 35, 1280×800, 160 dpi, 3 GiB RAM, 8 GiB virtual SD (`google_apis` x86_64 r9) | **PASS** | **PASS (3/3)** | Verified real `LOCK_TASK_MODE_LOCKED` (not `PINNED`), 15-min Maintenance (`LOCK_TASK_MODE_NONE`), Relock (`LOCK_TASK_MODE_LOCKED`), reversible Disable Lock Task, and offline Recovery Code PIN reset. |
| `SML_API31_Budget7` | API 31 (Android 12), 1024×600, 160 dpi, 2 GiB RAM, 8 GiB virtual SD (`google_apis` x86_64 r14) | **PASS** | **PASS (3/3)** | Caught and fixed an API 31 behavior where calling `clearPackagePersistentPreferredActivities` inside `disableManagedLockTask` tore down the foreground task; removing that call kept Caregiver Settings active while clearing `setLockTaskPackages`. Verified full Lock Task + maintenance + recovery flow after fix. |
| `SML_API36_Tablet` | API 36 (Android 16), 1920×1200, 240 dpi, 4 GiB RAM, 8 GiB virtual SD (`google_apis` x86_64 r7) | **BLOCKED on AVD** | **PASS (3/3 in Basic mode)** | `dpm set-device-owner` failed with `IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device` even though `dumpsys account` showed `Accounts: 0` and `pm list users` showed only `User 0`. Instrumentation verified Home navigation, PIN setup, Basic/Unprotected mode warning, and offline Recovery Code reset. Needs investigation / physical Android 16 check before claiming API 36 ADB enrollment. |

### Emulator QR setup-wizard probe & limitations
- On `SML_API35_Tablet`, `com.android.managedprovisioning`, `android.software.device_admin`,
  and `android.software.managed_users` are present, and our `GET_PROVISIONING_MODE` and
  `ADMIN_POLICY_COMPLIANCE` activities resolve cleanly.
- However, standard SDK `google_apis` AVD images do **not** include `com.google.android.setupwizard`
  and boot pre-provisioned (`device_provisioned=1`, `user_setup_complete=1`). Therefore, the
  6-tap welcome-screen QR scanner and interactive Wi-Fi prompt cannot be completed on these
  emulators and must be validated on factory-reset physical hardware.

### Not yet validated
- Physical tablets (WXUNJA X-C30 and 7-inch candidate), real 6-tap QR enrollment,
  physical microSD exFAT/FAT32 performance, owner-signed production release APK & HTTPS
  hosting URL (awaiting owner confirmation of final `applicationId` and hosting), and
  API 29/33/34 AVDs.

## 2026-12-26 — M3 portable configuration, caregiver provisioning docs, and release tooling

### Automated checks
- `python3 -m unittest discover -s scripts -p 'test_*.py' -v`: **PASS (6/6)**
  - Validates both `examples/provisioning.example.json` (zero Wi-Fi extras) and
    `examples/config.example.json` (strict v1 non-secret preferences schema).
- `scripts/build-windows.ps1` (`assembleDebug`, `testDebugUnitTest`, `lintDebug`,
  `connectedDebugAndroidTest` on `SML_API31_Budget7`): **PASS**
  - 0 lint errors; JVM unit tests include `PortableConfigTest` (v1 round-trip, default
    filling, 16 KiB size limit, strict unknown-key & forbidden secret/security-key
    rejection).
  - **7/7 instrumentation tests PASS** (0 skipped, 0 failed) with `resumeVideos`
    preference, instant mute+pause on video exit, and PIN-protected SAF config import/export.
- Updated developer scripts: `scripts/seed-emulator-media.ps1` (`-SourceDir`, `-Clean`),
  `scripts/start-emulator.ps1` (`-audio winaudio` for interactive launches),
  `scripts/build-release-windows.ps1` (owner-controlled local `signing.properties` release
  build + `apksigner` verification), and `scripts/setup-tablet.ps1` (read-only probe default
  + explicit USB/Wi-Fi ADB fallback).

## 2026-12-26 — M2 staged lockdown, UserManager restrictions, and offline Wi-Fi enforcement

### Permissions & policy scope
- Added `ACCESS_WIFI_STATE` and `CHANGE_WIFI_STATE` (for Device Owner offline Wi-Fi shutdown
  and verification; still **zero `INTERNET` permission**).
- Enforces `LOCK_TASK_FEATURE_NONE`, package uninstall block, status bar suppression,
  8 baseline `UserManager` restrictions (`DISALLOW_UNINSTALL_APPS`, `DISALLOW_INSTALL_APPS`,
  `DISALLOW_INSTALL_UNKNOWN_SOURCES`, `DISALLOW_MODIFY_ACCOUNTS`, `DISALLOW_CONFIG_WIFI`,
  `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`, `DISALLOW_CREATE_WINDOWS`), plus Android 13+
  `DISALLOW_CHANGE_WIFI_STATE`.
- Explicitly forbids `DISALLOW_MOUNT_PHYSICAL_MEDIA` (so microSD swaps keep working) and
  keeps `DISALLOW_DEBUGGING_FEATURES` blocked in `DEBUG` builds.

### Automated checks
- `scripts/build-windows.ps1` (`assembleDebug`, `testDebugUnitTest`, `lintDebug`): **PASS**
  - 0 lint errors; JVM tests include `ManagedPolicySpecTest` (API 31 vs API 35 restriction
    sets, `VerificationLevel` honesty checks, volume cap sanitization).
- Also caught and fixed an Android 12 full-screen confirmation dialog focus issue by making
  `ImmersiveBarsHelper` strictly an opt-in Basic/Unmanaged mode control (never firing on
  Device Owner tablets).

### Emulator M2 verification (`connectedDebugAndroidTest` — 7/7 tests)

| AVD Profile | Instrumentation (`7/7`: `HomeNavigationTest` + `CaregiverAdminTest` + `MediaLibraryTest` + `ManagedLockdownTest`) | Verified M2 Behaviors |
| --- | --- | --- |
| `SML_API35_Tablet` (API 35, 1280×800, 3 GiB) | **PASS (7/7, 0 skipped, 0 failed)** | Guardrail blocks lockdown before PIN setup; full lockdown verifies `LOCK_TASK_MODE_LOCKED`, uninstall block, all 9 API 35 `UserManager` restrictions (including `no_change_wifi_state`), Wi-Fi radio actually disabled (`FULLY_VERIFIED`), maintenance lifts all restrictions cleanly, Relock re-enforces everything, Disable cleans up cleanly, and internal activities are non-exported. |
| `SML_API31_Budget7` (Android 12 / API 31, 1024×600, 2 GiB) | **PASS (7/7, 0 skipped, 0 failed)** | Same full M2 verification on Android 12 (8 baseline restrictions + Wi-Fi disabled via Device Owner `setWifiEnabled(false)`, honest API 10–12 note for `DISALLOW_CHANGE_WIFI_STATE`), plus M0/M1 suite passing cleanly. |

## 2026-12-26 — M1 accessible launcher and offline removable media

### Dependencies & toolchain
- Added pinned dependencies in `app/build.gradle.kts`: `androidx.recyclerview:recyclerview:1.4.0`,
  `androidx.media3:media3-exoplayer:1.6.1`, `androidx.media3:media3-ui:1.6.1`. Still zero
  `INTERNET` permission; added versioned read-only media permissions (`READ_EXTERNAL_STORAGE`
  with `maxSdkVersion="32"`, `READ_MEDIA_VIDEO`, `READ_MEDIA_IMAGES`,
  `READ_MEDIA_VISUAL_USER_SELECTED`).

### Automated checks
- `python3 scripts/generate-sample-media.py`: **PASS** (generated 9 synthetic fixtures under
  gitignored `.local/sample-media/`: valid H.264/AAC MP4s in `Movies/`, `Movies/Family/`,
  and `YouTube/`; corrupt MP4; valid PNG/JPEG photos in `Pictures/` and `Pictures/Trips/`;
  corrupt JPEG; unrelated `DCIM/` photo).
- `scripts/build-windows.ps1` (`assembleDebug`, `testDebugUnitTest`, `lintDebug`): **PASS**
  - 0 lint errors; all JVM unit tests pass (`CollectionTest`, `PinVerifierTest`,
    `LockTaskRulesTest`, and `MediaCatalogTest`).

### Emulator M1 verification (`seed-emulator-media.ps1` + `connectedDebugAndroidTest`)

| AVD Profile | Removable SD Volume | Instrumentation (`5/5`: `HomeNavigationTest` + `CaregiverAdminTest` + `MediaLibraryTest`) | Verified Behaviors |
| --- | --- | --- | --- |
| `SML_API35_Tablet` (API 35, 1280×800, 3 GiB) | `/storage/0000-0000` | **PASS (5/5, 0 skipped, 0 failed)** | Versioned API 33+ permissions (`READ_MEDIA_VIDEO`/`READ_MEDIA_IMAGES`), strict `Movies/` vs `YouTube/` separation, `DCIM/` exclusion, subfolder navigation, Media3 MP4 playback, corrupt MP4 graceful error, sampled `PhotoViewerActivity` Next/Prev, corrupt JPEG graceful error, consistent in-app Home return, and M0 Lock Task / PIN / recovery. |
| `SML_API31_Budget7` (Android 12 / API 31, 1024×600, 2 GiB) | `/storage/0000-0000` | **PASS (5/5, 0 skipped, 0 failed)** | Versioned API 29–32 permission (`READ_EXTERNAL_STORAGE`) on 2 GiB / 7-inch profile, full media isolation, Media3 playback, sampled photo viewer, corrupt media handling, and M0 Lock Task / PIN / recovery. |
