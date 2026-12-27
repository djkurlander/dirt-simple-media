# Development backlog

## M0 — build and provisioning proof

- [x] Connect existing GitHub repository and preserve its license.
- [x] Install Windows Android Studio and enable WHPX, with no automatic reboot.
- [x] Install SDK and verify WHPX acceleration.
- [x] Scaffold native launcher, DPC registration, and provisioning activities.
- [x] Build, lint, unit test, launch, and test navigation on the API 35 AVD.
- [x] Verify Device Owner registration on clean disposable AVDs (API 35 and API 31).
- [x] Implement caregiver PIN (salted PBKDF2 + rate limiting), offline recovery code, and reversible Lock Task proof (`LOCK_TASK_MODE_LOCKED` verified on API 35 & API 31).
- [x] Generate credential-free enrollment QR (`scripts/generate-provisioning-qr.py`) using actual signing certificate, cross-checked against `apksigner`.
- [x] Probe emulator setup-wizard QR support and document `google_apis` AVD limitations ([docs/provisioning.md](provisioning.md), [docs/physical-device-test-guide.md](physical-device-test-guide.md)).
- [x] Add Android 12 / 2 GiB (`SML_API31_Budget7`) and Android 16 (`SML_API36_Tablet`) AVD coverage (API 29/33/34 profiles scripted for on-demand testing; API 36 ADB Device Owner quirk recorded in [docs/validation.md](validation.md)).

## M1 — local media

- [x] Removable-volume MediaStore discovery and versioned permissions (API 29–32 vs API 33+ / API 34+ partial access).
- [x] Separate folder-based libraries (`Movies/`, `Pictures/`, `YouTube/`); SAF fallback and removal/rescan handling.
- [x] Bounded two-tier thumbnail cache, Media3 playback with portable resume, sampled `ImageDecoder` photo viewer, Home icons and consistent in-app Home controls.
- [x] Synthetic fixtures (`scripts/generate-sample-media.py`, `scripts/seed-emulator-media.ps1`); offline, corrupt-media, isolation, and 2 GiB Android 12 + API 35 instrumentation tests.

## M2 — robust managed mode

- [x] Staged, verifiable Device Owner lockdown (`LOCK_TASK_MODE_LOCKED`, `setUninstallBlocked`, `setStatusBarDisabled`, baseline `UserManager` restrictions, never blocking microSD mounts or DEBUG ADB).
- [x] Offline Wi-Fi enforcement (`setWifiEnabled(false)` verification + `DISALLOW_CONFIG_WIFI` + API 33+ `DISALLOW_CHANGE_WIFI_STATE`), lifted during caregiver maintenance with explicit temporary Wi-Fi toggle and automatic re-enforcement on relock/timeout/reboot.
- [x] Non-exported internal activities, Basic/Unprotected fallback controls (default Home chooser + opt-in immersive bars), and caregiver comfort controls (orientation lock & app-local max video volume cap).
- [x] Automated JVM (`ManagedPolicySpecTest`) and emulator (`ManagedLockdownTest`) verification on API 35 and Android 12 (2 GiB) AVDs (`7/7` passing).

## M3 — repeatable caregiver provisioning (software & tooling ready; hardware pending)

- [x] Versioned, strictly validated portable `Settings/config.json` (`PortableConfigCodec`, 16 KiB limit, rejects secrets/policy keys) + PIN-protected SAF import/export + `examples/config.example.json` + JVM unit tests (`PortableConfigTest`).
- [x] Owner-controlled release signing scaffolding (`app/build.gradle.kts` local `signing.properties`, `scripts/build-release-windows.ps1` + `apksigner` verification, never committing keys or falling back to debug signing).
- [x] Printable 1-page caregiver setup/update/fallback guide (`docs/caregiver-setup.md`) and USB/Wi-Fi ADB probe & fallback script (`scripts/setup-tablet.ps1`).
- [ ] Owner confirms final `applicationId`, generates/backs up release keystore, uploads signed release APK to HTTPS host, and prints final QR sheet.
- [ ] Verify end-to-end 6-tap QR enrollment, Wi-Fi prompt, SD card, and offline enforcement on factory-fresh WXUNJA X-C30.

## M4 — second tablet and long-term maintenance

- [ ] Validate identical signed APK & credential-free QR on a second inexpensive 7-inch Android tablet across two different Wi-Fi networks.
- [ ] Low-memory large-library stress testing and battery playback duration testing on physical tablets.
- [ ] Record final compatibility matrix per model/firmware in [docs/validation.md](validation.md).

## Owner decisions before release

Final application identity, caregiver recovery method confirmation, release signing/backup,
APK hosting URL, and verified physical-device provisioning behavior.
