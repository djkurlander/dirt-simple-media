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

## M1 — local media (next)

- [ ] Removable-volume MediaStore discovery and versioned permissions.
- [ ] Separate folder-based libraries (`Movies/`, `Pictures/`, `YouTube/`); SAF fallback and removal/rescan handling.
- [ ] Bounded thumbnails, Media3 playback, sampled image viewer, Home icons and controls.
- [ ] Synthetic fixtures; offline, corrupt-media, permission, and low-memory tests.

## M2–M4

See [docs/project-spec.md](project-spec.md) for staged lockdown, Wi-Fi policies, portable
configuration, caregiver provisioning, signed updates, recovery, and physical-device acceptance.

## Owner decisions before release

Final application identity, caregiver recovery method confirmation, release signing/backup,
APK hosting URL, and verified physical-device provisioning behavior.
