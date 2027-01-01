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
- [x] Owner confirms final `applicationId` (`com.kurlander.dirtsimplemedia`), generates/backs up release keystore, and publishes signed release APK + multi-option WebUSB/QR installer to GitHub Releases & GitHub Pages (`https://djkurlander.github.io/dirt-simple-media/`).
- [ ] Verify end-to-end WebUSB and 6-tap QR enrollment (checking Google Play Protect DPC allowlist behavior), SD card, and offline enforcement on factory-fresh WXUNJA X-C30.

## M4 — dynamic libraries, battery benchmark, second tablet, and polish

- [x] **Auto-detected SD folders & per-folder `config.json` tile rules (`_DirtSimpleMedia/` or `Settings/`):**
  - Automatically discover top-level media folders on the microSD card (skipping OS/admin folders like `Android/`, `LOST.DIR/`, `DCIM/`, `_DirtSimpleMedia/`, `DirtSimpleMedia/`, `Settings/`, and dotfiles/underscore folders) and render color-coded Home tiles (with familiar defaults for `Movies`, `Pictures`, and `YouTube`).
  - Support optional per-folder settings inside portable `config.json` (`schemaVersion: 2`, auto-synced via the one-time SAF config folder link, zero `MANAGE_EXTERNAL_STORAGE` required): presentation `mode` (`video`, unified swipeable `gallery`, or `choice`), `sort` (`name` vs. `newest`/`oldest` by `DATE_TAKEN`/`DATE_MODIFIED`), tile `color`, caption style, and display order.
- [x] **Visual Choice Board mode (`mode: "choice"`):**
  - Folder-of-folders picture choice board for non-verbal children (e.g., `Choices/Restaurants/` containing choices or category subfolders).
  - Auto-sizing composite folder cover thumbnails built from up to 12 child images in folder sort order (`1×1`, `2×1`, `2×2`, `3×2`, `3×3`, `4×3` grid cached in `ThumbnailCache`).
  - Selecting a choice displays it clearly on a light logo-safe card without accidental swipe-away, with a large readable title underneath and optional offline TTS (`"speak": "none" | "items" | "all"` in `config.json`, plus tap-to-repeat).
- [ ] **Numeric sort-prefix stripping for manual ordering:**
  - Support manual ordering of subfolders and files via 1–3 digit prefixes (e.g., `1-Restaurants/`, `01-Panda Express.png`, `100-Item.mp4`) sorted naturally on the raw filename/folder name (`compareNatural`, so `100` sorts between `99` and `101` without zero-padding), while trimming the prefix (`^\d{1,3}[-.]\s*`) from displayed titles and offline TTS speech.
  - Preserve 4-digit year dates (`2024-06-14 ...`) and un-delimited numeric titles (`101 Dalmatians`), with an optional per-folder `config.json` opt-out (`"stripOrderPrefix": false`).
- [x] **Built-in Caregiver Battery Playback Benchmark:**
  - PIN-protected Caregiver Settings tool using the exact same Media3/ExoPlayer playback path as everyday viewing, without modifying device brightness or volume (records current battery %, brightness, adaptive brightness, volume, Wi-Fi, Bluetooth, and Battery Saver with non-blocking warnings — especially warning when adaptive brightness is enabled).
  - Deterministic automatic video selection (longest playable video in the library, preferring ≥30 min / ≥5 min H.264 720p/1080p with audio, tie-broken by filename) with optional manual caregiver override.
  - Supports **Run until battery exhaustion** (default) and optional **Fixed duration** (e.g., 3-hour quick estimate), plus **Arm while charging** (automatically starts when USB power is unplugged at 100%).
  - Loops indefinitely with screen kept awake, writing atomic 60-second checkpoints (monotonic elapsed time, battery %, battery temperature, dropped video frames, decoder hardware vs. software codec info, file metadata, completed loops, playback errors) to local storage so results survive battery shutdown.
  - Automatically detects an unfinished run on next launch after recharge, reconstructs summary milestones (100% → 75% → 50% → 25% → 10% → 5% → presumed battery exhaustion) plus full minute-by-minute discharge curve (viewable & exportable via SAF), and returns cleanly to normal launcher mode.
- [x] **Caregiver Maintenance & usability pass:** Open Android Settings shortcut in `CaregiverAdminActivity`, clear persistent Home lock during Maintenance/Disabled lockdown, 12-hour default video resume timeout, picture captions (`None`/`Title`/`Date`), adaptive multi-core background thumbnail pre-cache, editable override PIN (default `31415926`), and one-time SAF SD config folder auto-sync.
- [x] **Caregiver Settings simplification & polish:**
  - Redesigned Caregiver Settings into a grouped native settings page with rounded section cards, sticky header bar (`← Done` + live `LOCKED`/`UNLOCKED` status badge), inline `Switch` toggles (single **Kiosk lockdown** Locked ↔ Unlocked switch without the 15-minute auto-relock timer, plus unlocked **Wi-Fi** toggle), 1-tap radio picker dialogs (updating in place with zero scroll jump), collapsible SAF overrides & Diagnostics, and an unlocked reminder banner on Home.
- [ ] **Optional Maintenance additions:** Direct Android Files shortcut and optional verified same-signed SD-card APK update.
- [ ] Validate identical signed APK & installer flow on a second inexpensive 7-inch Android tablet.
- [ ] Low-memory large-library stress testing and side-by-side physical-tablet battery benchmark comparisons.
- [ ] Record final compatibility matrix and benchmark results per model/firmware in [docs/validation.md](validation.md).

## Owner decisions before release

Verify physical-device provisioning behavior (WebUSB vs. 6-tap QR / Play Protect allowlist),
confirm caregiver recovery workflow on retail hardware, and refine M4 scope from real-world use.
