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
  offline Wi-Fi disable/enforcement, removable media discovery/playback/thumbnails (M1),
  and API 29/33/34 AVDs.
