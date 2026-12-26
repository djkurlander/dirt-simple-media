# Simple Media Launcher — Android project specification and Codex handoff

**Revision:** 0.4 — emulator-first development and portable offline provisioning, December 26, 2026  
**Working repository name (proposed):** `simple-media-launcher`  
**Status:** Requirements agreed in discussion; implementation and hardware verification have not begun. This revision retains the offline-only design and makes user-selected Wi-Fi during QR provisioning a requirement: all three tiles display local SD-card media. No live YouTube, web browsing or online video service is in scope.

## 1. Objective and background

Build a native Android entertainment application for a disabled adult who currently uses tablets mainly to watch locally stored MP4 videos, look at pictures, and watch selected videos previously viewed on YouTube. The replacement will offer only caregiver-selected local media, not live YouTube. Tablets are broken or replaced frequently. Repeatedly buying and configuring iPads is expensive and frustrating for the family.

The goal is to make **the hardware disposable, the software portable, and the media persistent**. The user's experience should be familiar and predictable regardless of which reasonably compatible Android tablet is purchased next. The caregiver must be able to set up a replacement device independently, ideally without a computer, command line, developer knowledge, or a commercial management service.

The initial hardware is a WXUNJA X-C30 10.1-inch Android tablet, ordered for delivery around December 28, 2026. Do not hardcode to that model. A $40–50 7-inch tablet is a desirable second test target, not a requirement to purchase one immediately.

### Primary success scenario

On a supported, new or factory-reset Android tablet:

1. The caregiver turns it on and invokes Android's initial QR-code enrollment flow.
2. They scan a reusable printed provisioning QR code containing no household-specific credentials.
3. The Android setup wizard prompts the caregiver to select a local Wi-Fi network and enter its password (before or after scanning, depending on firmware). Android connects, downloads and verifies our signed APK over HTTPS, installs it, and provisions it as Device Owner. The caregiver accepts any required system disclosures or confirmation screens.
4. The application performs its guided initial checks and configures the default Home app, media permissions, accessible interface, and native Android lockdown. It does not enable or install any streaming app, browser, or Google account. After successful provisioning and any required setup checks, the application turns Wi-Fi off, prevents unauthorized re-enabling where supported, and verifies offline mode. Caregiver-controlled access is available for setup and maintenance only; re-enforce offline policy after reboot and maintenance exit.
5. The caregiver inserts the existing portable microSD card. The application automatically discovers and displays movies, pictures, and curated videos in their separate folders, and imports approved portable UI preferences when possible.
6. The device lands on the familiar three-choice home screen. The caregiver can hand it to the user.

Target: about five to ten minutes of caregiver interaction on a compatible device, excluding long downloads, first-boot updates, account authentication, or unusual manufacturer prompts. This target is aspirational until measured. QR enrollment must be tested early; not every Android tablet will implement it correctly.

## 2. Decisions made so far

- Native Android app written in Kotlin, one APK for supported devices and screen sizes. Do not build a custom firmware image, root the tablet, or depend on an unlocked bootloader.
- The app is the replacement Home launcher and contains its own video library/player, photo library/viewer, and Device Policy Controller (DPC). The YouTube tile is only a separately labeled collection of ordinary local MP4 files; it shares the Movies browser/player and never launches YouTube or a browser.
- Three large, consistent home choices: **Movies**, **Pictures**, **YouTube**. No normal app drawer, games, advertising, shopping, clutter, or exposed Android settings.
- Local video and photo content lives on a removable microSD card, not in a cloud service and not copied into internal storage unless a caregiver explicitly requests an exceptional workflow.
- Media discovery is automatic after the initial grants; caregivers should not need to individually import each new file.
- Support both 7-inch 1024 × 600 and 10.1-inch 1280 × 800 displays and other resolutions, with portrait and landscape layouts. Do not use fixed pixel coordinates or require model-specific builds.
- Initial minimum Android version: Android 10 (API 29), subject to dependency verification. Especially test Android 12 (inexpensive tablets) and 15/16 (newer tablets), and retain forward compatibility as best practicable.
- Optimize for only 2 GB **physical** RAM, modest processors and low-resolution displays. Advertised virtual RAM is not equivalent to real RAM.
- Strong system lockdown is a primary requirement because ordinary launcher installation cannot prevent all accidental Android settings changes. Use Android's native managed-device/Lock Task APIs, not third-party kiosk apps or commercial EMM.
- QR provisioning is the desired primary installation path. USB ADB is the development/advanced fallback; wireless ADB is convenient for maintenance; an APK on microSD is the computer-free fallback for basic launcher mode.
- Store the signed APK on a stable HTTPS URL controlled by the family. No external EMM service, required subscription, Play Store publication, or mandatory cloud service. No Google account, YouTube Premium or Google service is required for playback. GMS is now only a possible indicator of conventional Android firmware and provisioning compatibility, not a hard playback requirement.
- Keep the source, APKs, build instructions, and long-lived release-signing key under the owner's control. Create a GitHub repository as part of project initialization.
- Make all unverified hardware capabilities explicit. Do not claim that GMS certification alone guarantees QR enrollment or Device Owner support.

## 3. GitHub repository and development bootstrap

**Instructions to Codex:** Treat this document as the initial project charter. Create the local project and a GitHub repository for it; do not assume that a repo already exists. Before creating or publishing remotely, check the current directory, Git status/remotes, GitHub authentication and available GitHub tooling. Ask the owner if repository namespace, name or visibility are unclear. Proposed repo name is `simple-media-launcher`; recommend **private initially**, with a possible public/open-source release later. Do not overwrite existing repositories, choose an open-source license, or disclose family details without approval.

- Initialize Git on `main`, using a clean project directory if starting from scratch.
- If GitHub CLI is available, verify `gh auth status`, then use an approved owner/name and visibility, e.g. `gh repo create OWNER/simple-media-launcher --private --source=. --remote=origin --push` (only after the first commit and after validating the destination). If GitHub access is unavailable, initialize locally and give the owner a clear setup step rather than pretending a remote exists.
- Put this file in the repository as `docs/project-spec.md`; preserve decisions and track substantial changes in `docs/decisions/` or a decision log.
- Create a concise README with purpose, setup/build/test instructions, screenshots when available, current feature status, support matrix, and explicit limitations. Use generic language about accessibility and simple entertainment. Do not use the son's name, real photographs, personal media, account credentials, home Wi-Fi information, or family-identifying details in GitHub.
- Add an `AGENTS.md` containing repository conventions, build/test commands, privacy and signing rules, and the requirement to read this spec before changing architecture.
- Add a proper Android/Gradle .gitignore. Exclude `local.properties`, private configuration, keystores, signing properties, generated enrollment QR artifacts as appropriate, actual Wi-Fi credentials, real media, private diagnostic exports, and generated build outputs as appropriate.
- Follow standard Android Studio/Gradle conventions. Commit the Gradle wrapper and version catalog/build configuration so the project is reproducible. Choose and pin stable, mutually compatible Android Gradle Plugin, Kotlin, JDK, AndroidX/Media3 and SDK versions after checking the environment.
- Prefer a modern compile/target SDK and explicit runtime branching for older Android releases. Do not reduce targetSdk just to evade modern security or storage rules.
- Use Gradle tasks such as `./gradlew assembleDebug`, `./gradlew test`, `./gradlew lint` and, where an emulator/device is available, `./gradlew connectedAndroidTest`. Document exact verified command names and tool prerequisites.
- Set up GitHub Actions for a clean debug build, unit tests and lint. Consider emulator instrumentation in CI later; never put the private production signing key into source control. Release signing and upload should be an explicit owner-controlled step.
- Track milestones and bugs in GitHub Issues or a local backlog. A GitHub Projects board is optional; create one only if useful and authorized.
- Make small, reviewable commits with useful messages. Keep build instructions and documentation up to date. Report what actually built or ran and what remains untested.

### Suggested file layout (adapt to standard Android tooling)

```text
simple-media-launcher/
  AGENTS.md
  README.md
  .gitignore
  .github/workflows/ci.yml
  settings.gradle.kts
  build.gradle.kts
  gradle/
  gradlew
  gradlew.bat
  app/
    build.gradle.kts
    src/main/          # Kotlin sources, manifest, resources
    src/test/          # unit tests
    src/androidTest/   # device instrumentation tests
  docs/
    project-spec.md
    architecture.md
    caregiver-setup.md
    provisioning.md
    compatibility.md
    recovery.md
    decisions/
  scripts/
    setup-tablet.sh
    probe-tablet.sh
    generate-provisioning-qr.py
  examples/
    config.example.json
    provisioning.example.json
```

The name, package ID, final UI toolkit, release license and hosting URL are choices still to be confirmed. Use a stable application ID chosen with the owner before shipping or generating permanent enrollment QR codes. Prefer a single app module at first, with clear internal boundaries. Avoid unnecessary frameworks; evaluate standard lightweight Android Views/RecyclerView versus Jetpack Compose. Native Views are a reasonable starting preference due to 2 GB targets, not a hard requirement.

## 4. User interface and accessibility

### Home screen

Provide exactly these three large and recognizable primary choices (configurable labels/colors only if appropriate):

| Movies | Pictures | YouTube |
| --- | --- | --- |
| Film icon | Photo icon | Recognizable label and video icon |

- High contrast, easily understood icons, large labels, large touch areas, consistent layout and navigation. Use screen density-independent units and available window space, with no hard-coded resolution assumptions.
- Prefer landscape with three choices side-by-side; adapt to portrait and smaller available space. Support Android font scale and accessibility semantics without clipping. Do not force an orientation unless a caregiver explicitly enables that preference.
- No swipe-dependent essential navigation, drawer or distracting controls. Use simple tap targets, no accidental drag/reorder, no long-press commands in the normal interface, and debounce repeated taps where appropriate.
- Provide a large, consistently positioned in-app Home button using a recognizable house icon in all media libraries, full-screen image viewing and video playback controls. It returns directly to the three-choice launcher. Provide an explicit back path as appropriate. All user activities are under our control, so no essential action depends on Android system navigation or an external app. Test gesture and button navigation; retain system Home only if useful and safe.
- Media content should fill the available screen while respecting aspect ratio; default to fit rather than crop/stretch. Consider a caregiver-selectable fullscreen presentation.
- Default to returning to Home or the appropriate media library after an operation. Confirm behavior with the family, particularly whether resuming a movie is preferable.
- Administrative settings are not a normal fourth home button. Use a deliberate entry gesture or discreet control followed by a caregiver PIN, not a gesture as the only authentication.
- Keep feedback simple: card absent, no content, file unsupported, empty curated collection, and playback errors. No technical stack traces in the user's interface.
- The user must retain appropriate access to essential device functions and agreed accessibility accommodations. Lockdown is intended to prevent accidental misconfiguration, not to make necessary accessibility or caregiver assistance impossible.

### Movies

- Native in-app movie library. Display titles and video thumbnails; support folder groupings and alphabetical ordering with a predictable default.
- Use Jetpack Media3/ExoPlayer with Android hardware decoding where possible. No custom video decoder.
- Baseline format: local MP4 files, especially H.264/AVC video and AAC audio, including common 480p, 720p and 1080p sources. File extension alone does not guarantee codec support. Handle unsupported files gracefully and continue browsing.
- Simple full-screen playback with large play/pause, back/home and a seek control if appropriate. Optional resume position stored by a stable media identity; avoid hardcoding device-specific MediaStore IDs for portable progress. Exact controls and autoplay/loop behavior are to be decided with the family; no unsolicited autoplay by default.
- Work without Wi-Fi or Google account. No streaming server, transcoding service, or network dependency for local files.
- Use lazy, downsampled thumbnails, persistent bounded internal cache, and cancellable/background I/O to avoid freezing on large collections or exhausting RAM.

### Pictures

- Native in-app image gallery. Support JPEG, PNG and other common formats supported by the device; add WebP/HEIF only when tested. Use standard image decoding and honor orientation metadata.
- Thumbnail grid with adaptive column count; folder and alphabetical browsing as appropriate. Tap to view full-screen, swipe or use large next/previous buttons, with an explicit return path.
- Optional slideshow with configurable duration can be a later enhancement. No image editing, uploading or deleting in the normal user mode.
- Decode to the display/thumbnail size rather than retaining full-size photos in memory. Handle corrupt or unreadable images gracefully.

### YouTube (offline curated collection only)

- The home tile labeled **YouTube** is a local collection, not a YouTube client, not a link to the service, and not a web browser.
- Display only ordinary authorized MP4 files placed by the caregiver under the SD card's `YouTube/` folder. Use the same gallery, thumbnail cache, sorting and Media3 player as Movies; simply select a different media root/category.
- Do not automatically mix the contents of `Movies/` and `YouTube/`; the two tiles should have distinct predictable libraries. Discover additions and removals automatically.
- All content acquisition is outside this application. The owner obtains videos they have the rights and authorization to save, then copies them to the SD card using a computer. Do not implement downloads, scraping, DRM circumvention, online search, recommendations, embedded streams, a browser, or a third-party video APK.
- YouTube Premium's app-managed offline downloads are not ordinary portable MP4 files and are not supported by this player. No Google sign-in or Premium subscription is required for independently obtained local media.
- No live YouTube mode, streaming fallback or optional external-app tile. Ordinary use is completely offline. A network connection is reserved for caregiver setup/authorized maintenance only.

## 5. Removable storage and portability

Use the microSD card in **portable/removable storage mode**, not encrypted/adopted internal storage tied to one tablet. Keep an independent backup of the media on the owner's computer; a damaged tablet or card can still lose data. Never format a card, erase files, or adopt storage automatically.

Suggested portable layout (recognize existing standard folders too):

```text
microSD/
  Movies/
    ... MP4 files and subfolders ...
  Pictures/
    ... photos and subfolders ...
  YouTube/
    ... curated local MP4 files and subfolders ...
  Setup/
    launcher.apk        # optional manual-install fallback, trusted signed release
  Settings/
    config.json         # optional nonsecret portable preferences
```

- Use Android MediaStore and ContentResolver to enumerate mounted volumes via the standard APIs. Identify removable media rather than assume a single `/sdcard` path or a constant volume ID. Support recursively organized media via indexed relative paths and/or caregiver-granted document trees.
- Default to the removable card and its intended Movies/, Pictures/ and YouTube/ folders. Categorize local videos according to their containing folder. Do not automatically expose arbitrary internal photos, screenshots, messaging media, app thumbnails, or caches. An optional caregiver-selected internal media source may be added later.
- For Android 10–12, request appropriate read permissions; Android 13+ use `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO`. On Android 14+, account for selected-photo access vs full library access. Where legally supported for a fully managed device, DPC can grant relevant runtime permissions; otherwise require a guided caregiver grant. Do not bypass scoped storage or ask for broad all-files access by default.
- Use Storage Access Framework (SAF) as a fallback when MediaStore indexing is insufficient, and for selecting the portable configuration file or nonmedia folders. Persist URI grants where supported. Android 11+ can restrict selection of a volume's root; select permitted subfolders or the configuration file itself. URI grants are device-local and may need to be acquired again on a new tablet or card.
- Observe library/index changes, rescan on card mount/app resume and provide caregiver-triggered refresh. Allow for a short indexing delay; cope with card removal, unreadable files, .nomedia, duplicate listings, replacement cards and revoked access.
- Read shared content using content URIs where appropriate; never rely on direct file paths universally. Deduplicate media items and use stable folder/name-based identity or carefully bounded content identifiers where needed.
- Normal user mode is read-only with respect to personal media. Do not delete, rename, move, modify or upload media. Do not make copies of photos/videos without a specific caregiver action.
- Preferences: versioned, validated JSON with sensible defaults, e.g. UI scale, sorting, selected folder names, orientation preference, thumbnail size, initial volume/brightness settings. Treat the card/config as untrusted input; it must not contain an admin PIN, Wi-Fi password, Google credentials, signing keys, arbitrary commands, or policies that weaken lockdown. Device security policy comes from trusted application logic and authorized caregiver settings, not an editable file on removable storage. Provide PIN-protected import/export; automatic importing must be limited to approved non-security preferences. Reject invalid values/schema and retain safe defaults.
- Portable SD card file system matters: FAT32 has a roughly 4 GiB single-file limit; exFAT may accommodate large movies but must be tested on target tablets. Do not assume 1 TB advertised capacity or exFAT support across all devices. A reputable 128/256 GB microSD card (Class 10/U1 or better) is a sensible initial choice. Test actual available capacity and mount behavior.

## 6. Android launcher and native lockdown

This is a dedicated, family-owned device. We are **not** using a third-party kiosk app; we are using the official operating system's single-app Lock Task functionality within our app.

### Operating modes

1. **Fully managed / locked (preferred and required for safe day-to-day use if accidental system changes are a concern):** App is Device Owner. Apply and verify the intended supported policies.
2. **Basic launcher / immersive (fallback):** App is selected as default Home and can hide bars within its own activities using standard insets APIs. Android may reveal bars on swipe, and external apps may expose system UI. Screen pinning is not equivalent to managed Lock Task mode. Clearly label this mode as incomplete protection in admin UI; do not present it as a secure substitute.
3. **Caregiver maintenance:** PIN-authenticated, deliberate escape from restrictions for updates, Wi-Fi changes, permissions, diagnostics, and troubleshooting. Provide an obvious relock action and an appropriate automatic relock timeout, including on reboot. Ensure the caregiver can actually complete maintenance without being unexpectedly locked out.

### Implementation

- Declare a Home-capable activity (MAIN/HOME/DEFAULT intent filters) and the DPC's DeviceAdminReceiver with appropriate manifest metadata and bind permission. Do not build a launcher that relies on an accessibility service to intercept protected gestures.
- Use `DevicePolicyManager.isDeviceOwnerApp` and relevant feature checks; verify provisioning status and policy application. Handle missing/unsupported APIs or OEM bugs explicitly.
- Managed mode: use `addPersistentPreferredActivity` to make our app the durable Home handler. Basic mode: request the standard Home role or guide the caregiver to select the default launcher.
- Allowlist only our package for the user's ordinary activities using `setLockTaskPackages` and launch/enter the actual allowlisted Lock Task mode, checking `isLockTaskPermitted` and the actual lock task state. Do not silently fall back to user-exitable screen pinning.
- Choose `setLockTaskFeatures` deliberately. All media activities have their own Home buttons. Prefer minimal system UI and no Recents, notification shade or Quick Settings; decide during tests whether retaining system Home/Back improves usability. Do not require a particular Android navigation style. If beneficial to the caregiver, three-button navigation can be selected manually before lockdown or via ADB on compatible devices; there is no portable public Device Owner API to force it. Preserve essential emergency/recovery functionality where applicable.
- Block access to Settings and other non-allowlisted applications in user mode; restrict app uninstall, unwanted app installation, unknown sources, account modification, Wi-Fi configuration, safe boot, accidental factory reset through Settings and debugging where supported and appropriate. Use documented `UserManager` restrictions and DPM APIs; apply only after required enrollment/setup completes. Do not prevent normal tablet charging or necessary system/security updates. Some restrictions are version- or OEM-dependent; test and report failures.
- Handle overlays/external activity launches, task switching, external/browser/settings links, permissions, system prompts and input navigation. Allow necessary system infrastructure without exposing new application escape routes. Avoid disabling core system services or irreversibly altering system packages.
- Persist intended policy in app-private storage. Recover to the launcher and reapply appropriate lockdown after normal reboot, app restart or app update; account for locked/unlocked boot and setup timing. Do not assume a background service can freely start activities on all Android versions.
- Test that back, Home, long-press, repeated touches, swipes, notification pull-down, alternate rotation, force restart, external intents and safe mode do not defeat the intended mode. Hardware-level recovery/factory reset or a manufacturer flaw may remain possible; do not promise an unbrickable/escape-proof device.
- Keep a PIN-protected administration screen. Choose/change PIN during guided enrollment, use platform-backed secure storage and a suitable salted, slow verifier, rate-limit attempts, do not log PINs, and avoid a universal default PIN. Define and test caregiver recovery and factory-reset/re-enrollment instructions before enabling restrictive release defaults. Do not add an unauthenticated recovery bypass. Prevent sensitive admin activities from being invoked directly by arbitrary external intents.
- Make policy application idempotent and stage it: verify access to all three local collections, in-app Home return, and admin/recovery flow first. If lockdown fails, explicitly report the incomplete state to the caregiver rather than silently leave an apparently protected device.
- Brightness, initial/max media volume and idle screen timeout are caregiver-configurable where feasible. A device-wide hard volume cap across external apps is not assumed; test supported policies vs app-local controls. Allow caregiving override. Do not keep the screen on unnecessarily outside playback.

## 7. Primary deployment: QR enrollment

### Flow and requirements

- Use Android's official dedicated-device enrollment on a new/factory-reset, supported tablet. At the initial welcome screen, tap six times in one place to invoke QR provisioning. The setup wizard/camera/network and Device Owner enrollment support are OEM-dependent. GMS and Google Kids Space are positive indicators, not guarantees. A QR scanner appearing is only the first test.
- Build a self-contained custom DPC rather than relying on an external EMM or Google Android Management API subscription. Implement the appropriate provisioning callbacks, including `ACTION_GET_PROVISIONING_MODE` and `ACTION_ADMIN_POLICY_COMPLIANCE` for modern admin-integrated flows (Android 12+), returning fully managed device where allowed. Follow official requirements and verify against each target API; preserve required Android disclosures and confirmations.
- The setup wizard obtains Wi-Fi configuration, retrieves the APK from the family-owned HTTPS URL, verifies the configured package/signature checksum, installs it, and establishes Device Owner. The app then runs first-time checks and setup.
- Provisioning should succeed on a freshly reset tablet without requiring a personal Google account first. No Google sign-in is needed or included in ordinary setup.
- The standard and only planned QR provisioning code must be household-independent: omit all Wi-Fi SSID, security type, passphrase and other network-specific provisioning extras. Android’s own setup wizard prompts the caregiver to select an available network and enter its password when needed. Do not collect the password in our app or generator. One QR should work in different homes and on different compatible models without regeneration; confirm this on hardware. A separate guest network is optional and is chosen in the same wizard. No network credentials in source control, logs, QR codes, SD-card configuration, screenshots or public URLs. Do not promise support for captive portals or every enterprise Wi-Fi configuration.
- Keep enrolled devices functional offline after installation. Network access is needed only for the initial QR provisioning download, authorized maintenance and optional updates. After successful enrollment, use the Device Owner exemption to WifiManager.setWifiEnabled(false), verify that Wi-Fi actually turns off, and on Android 13+ apply UserManager.DISALLOW_CHANGE_WIFI_STATE where supported. On earlier releases restrict access to Wi-Fi settings and Quick Settings and verify actual behavior. Reapply the offline policy after reboot and on caregiver maintenance exit; provide PIN-protected temporary connectivity for updates. Clearly report unsupported or unsuccessful restrictions rather than claiming offline enforcement. If Wi-Fi can be re-enabled by system behavior, test and document the limitation; do not silently assume the tablet is offline. No browsing, streaming, network playback or telemetry. The app itself should not request Internet permission for the offline MVP unless a documented essential deployment requirement proves otherwise.

### QR content (example only; not a ready-to-use enrollment code)

```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "org.example.simplemedialauncher/.DeviceAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://example.invalid/android/simple-media-launcher.apk",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "URL_SAFE_BASE64_SHA256_OF_SIGNING_CERTIFICATE",
  "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
    "configVersion": 1
  }
}
```

**Do not include Wi-Fi provisioning extras** (including `android.app.extra.PROVISIONING_WIFI_SSID`, `android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE`, or `android.app.extra.PROVISIONING_WIFI_PASSWORD`). Generate a reusable QR from only the non-secret enrollment configuration. Implement a local utility that produces JSON and printable PNG/PDF or equivalent; it must not ask for, store, or transmit household credentials.

- Derive the signing-certificate checksum from the actual signed APK/certificate using verified Android tooling, e.g. obtain the SHA-256 certificate digest via apksigner and encode digest bytes as URL-safe Base64 as required. Test the exact encoding against a real enrollment. An APK-file checksum can also be used, but would require regenerating codes for every changed APK. Prefer signature checksum to keep a durable printed code.
- A stable URL and same app-signing certificate, package ID and administrator component should allow the same printed QR to enroll future devices with newer versions of our APK. Test this instead of assuming every OEM accepts it. If the host URL, package/admin component, or signing identity changes, revise the QR as needed. A changed Wi-Fi network or password must not require a new QR.
- Host a single compatible signed release APK (not an AAB or a split-only download) at a reliable HTTPS path accessible during setup. A static file on an owner-controlled existing server is sufficient, subject to server availability. Provide historical versioned downloads and checksums for troubleshooting; keep the stable pointer current through controlled release steps. Do not deploy to an existing production site or alter its configuration before authorization.
- Never use a distributed debug signing key as the production release identity. Preserve the private release keystore securely, back it up separately, and document recovery; losing the signing key could prevent compatible updates or future enrollment using existing QR codes.
- No Google Play publication or paid kiosk/EMM product is required for our APK.

## 8. Fallback installation, updates and recovery

### USB ADB (developer/advanced caregiver path)

Create a script that probes capabilities, identifies the selected serial if multiple devices are connected, checks Android version/memory/ features, installs the signed APK, verifies package/admin component, and optionally provisions Device Owner on an eligible clean device without accounts/other users or existing conflicting ownership. Example commands (use actual names at implementation):

```bash
adb devices
adb shell pm list features
adb install -r path/to/launcher.apk
adb shell dpm set-device-owner org.example.simplemedialauncher/.DeviceAdminReceiver
```

The latter is a documented development setup path; OEMs and current setup state may reject it. Never factory-reset automatically or remove existing accounts/data without explicit approval. Show what will change, report failure clearly, and do not make a partially configured tablet appear protected. Guide the caregiver to disconnect and disable debugging after setup. Support dry-run/probe mode. Provide Linux/macOS shell instructions; Windows PowerShell or a cross-platform wrapper can be added if needed.

### Wi-Fi ADB

Android 11+ on supported devices offers wireless debugging pairing. Document one-time pairing on a trusted network and how to install a same-signed APK update. Do not leave debugging enabled for everyday use, expose ADB over the internet, or implement an unauthenticated remote shell.

### SD-card APK (basic mode fallback)

If QR is unsupported and no computer is available, copy a trusted signed APK to the portable card. The caregiver opens it in the file manager, permits installation from that source, installs it, selects our default Home app, grants media/config access, and enables appropriate basic options. Turn off installation permission afterward. This cannot normally grant Device Owner by itself and does **not** provide the same lockdown as the managed mode.

### Updates

- Stable application ID, same signing certificate, increasing versionCode, documented versionName, preserved local app data and migrations. No mandatory updates or dependence on an unavailable server for playback.
- MVP: manually install signed updates via ADB/authorized caregiver workflow; verify that Device Owner, Home and lockdown survive updates. Explore authenticated, signed, owner-controlled in-app updates or device-owner package installation later; never install arbitrary APKs supplied through an untrusted URL or SD configuration.
- Recovery: test normal reboot, battery depletion, loss of Wi-Fi, card removal and app crashes. Prepare a short printed caregiver guide, including a clear way to enter maintenance, relock the device, recover if provisioning fails, and reset/re-enroll as a last resort. Warn that factory reset erases tablet-local data; preserve the portable card separately when appropriate. Do not claim that native policies prevent physical damage, recovery-mode reset, all manufacturer UI escape paths, or factory reset protection/account-lock scenarios.

## 9. Hardware compatibility and validation

### Known hardware candidates (advertised, not verified)

| Tablet | Screen | Android | Physical RAM | Storage / card | Price incl. case (listing at discussion) |
| --- | --- | --- | --- | --- | --- |
| WXUNJA X-C30 (ordered) | 10.1 in, 1280×800 | 15 | 3 GB + 18 GB virtual | 64 GB / up to 1 TB | $75.99 |
| CUPEISI | 7 in, 1024×600 | 12 | 2 GB + 2 GB virtual | 32 GB / up to 1 TB | $47.99 |
| PEICHENG | 7 in, 1024×600 | 12 | 2 GB + 2 GB virtual | 32 GB / up to 512 GB | $43.69 with coupon |
| ATOZEE 10 in | 10 in | 15 | approx. 3 GB, unverified exact variant | 32 GB / up to 1 TB | about $60–65 |

Other candidates discussed: TCL Tab 8 Gen 2, Visual Land Prestige Plus 10, Walmart onn., Lenovo, ALLDOCUBE Kido, YosaToo, Funelse, PRITOM, Nyxolaria. Prefer affordable conventional Android devices with a microSD slot and robust protective case. Avoid dependence on Fire OS/non-GMS devices for the initial target because standard provisioning is less predictable, even though offline playback itself does not require Google services. No candidate's QR/Device Owner status or actual durability has been established. The cheaper 7-inch target is particularly useful for testing UI scaling, RAM pressure, battery life and deployment.

WXUNJA listing also advertises GMS, Google Kids Space, Widevine L1, octa-core processor, 6000 mAh battery, up to six hours of video playback and 18W USB-C PD. These are marketing claims pending verification. Older inexpensive tablets may be poorly supported or have inaccurate Android/memory claims; check actual device values and Play Protect certification where practical. Do not treat Widevine L1 as Google certification.

### Emulator-first development (begin before any tablet arrives)

Use the Android Studio Android Emulator with Android Virtual Devices (AVDs). Codex should inspect the development host for Android SDK/ADB, Gradle/JDK, emulator availability and hardware virtualization acceleration; guide the caregiver through any necessary local installation rather than assuming a graphical emulator or accelerated VM is available inside the Codex environment. Favor native host acceleration where available. Use clean AVDs without signed-in accounts or conflicting administrative profiles for Device Owner development.

| Proposed AVD | Display | Resolution | RAM | OS/API | Virtual SD |
| --- | --- | --- | --- | --- | --- |
| Budget 7-inch | 7 in | 1024×600 | 2 GB | Android 12 / 31 | 8 GB |
| WXUNJA-like | 10.1 in | 1280×800 | 3 GB | Android 15 / 35 | 8 GB |
| Forward compatibility | 10 in | 1920×1200 | 4 GB | Android 16 / 36 | 8 GB |

These are representative development profiles, not exact OEM firmware simulations. Adjust display density to sensible device-equivalent dp values. Use Google APIs/compatible setup-wizard images where they support managed provisioning, and select system-image architecture appropriate to the host. Cover minimum supported API 29 and intermediate API 33/34 when feasible. AVD availability and adequate RAM are subject to host resources.

- Create reproducible setup instructions/scripts for AVD creation, sample-media fixture seeding, APK install, Device Owner enrollment via ADB, test execution and state reset. Document API/system image/ABI, RAM, screen resolution/density, SD-card configuration, and emulator version.
- Use synthetic or authorized sample MP4s and pictures in the three agreed media folders. Exercise empty/missing collections, duplicate names, changes, unsupported/corrupt files, and offline playback; use a virtual removable card where available, and distinguish emulated shared storage from real portable media mounts. No personal media or third-party copyrighted test content in the repo.
- Test UI, thumbnails, video/photo navigation, orientation, font scaling, low RAM, default Home, native Lock Task restrictions, PIN/maintenance, Wi-Fi policy, cold-boot recovery and app-update recovery. Explicitly cold boot/reboot rather than relying on Quick Boot snapshots; include battery-depletion-style restart and caregiver recovery. Verify actual managed state, not screen pinning.
- Test QR generation and schema, signing/checksum and HTTPS download separately; if a suitable fresh AVD setup wizard and simulated camera are available, attempt six-tap provisioning using the generated QR with no Wi-Fi extras (e.g. load QR into the emulator's virtual camera scene). On emulators that cannot perform the actual enrollment/network-selection flow, record that limitation and use ADB Device Owner enrollment to test the same application policies.
- Add repeatable unit and UI/instrumentation tests, with test results separated by API/profile and a record of known failures. No physical-device compatibility, battery duration, SD throughput, hardware decode performance, touch behavior or real Wi-Fi/QR certification can be inferred from an emulator pass.

### Physical-device test matrix

- Begin simulator testing immediately; do not wait for the WXUNJA delivery. When it arrives, verify the real setup wizard, microSD behavior, performance, and firmware-specific restrictions before releasing the tablet for ordinary use.
- First physical test: WXUNJA on first boot; verify six-tap QR trigger, Android network selection/password prompt using a QR containing no Wi-Fi extras, actual provisioning, role/policy application, all three local collections and in-app Home navigation. No Google account is necessary. If the scanner appears but enrollment fails, capture the actual error and test our QR/DPC separately before blaming the hardware. ADB fallback is valuable for isolating failures.
- Second physical test: a $45–50 7-inch candidate, ideally a different vendor/Android version, after first device works. Record exact model, firmware/build fingerprint, API, physical memory, navigation mode, storage volumes and feature flags. Use redacted logs and avoid device serials or personal data in published records.
- Include a caregiver-only diagnostic/probe screen (can evolve from a standalone ADB script): actual OS/API, physical memory, display/density, card mount/read and storage permission status, GMS/standard provisioning indicators, Device Owner/Lock Task status, thumbnail and playback errors, optionally simple touch and battery-discharge tests. Distinguish inferred vs measured data. No invasive telemetry or remote reporting by default.
- Battery testing: continuous SD MP4 playback from both video collections at a fixed reasonable brightness/volume, record starting/ending charge, duration and conditions, observe stutter/thermal behavior. Do not assume advertised runtime. A 7-inch 3000 mAh class device may have shorter usable life; prioritize responsive touch and endurance over tiny cost differences.

## 10. Milestones and acceptance criteria

### M0 — Emulator-first bootstrap and provisioning proof of concept (start now)

- Git project, private GitHub remote if authorized, documented toolchain, empty runnable Android build.
- Set up and document the three representative AVD profiles above as host resources permit; start with Android 15 / WXUNJA-like profile and Android 12 / low-memory 7-inch. Build and launch the APK before requiring physical hardware.
- Implement a minimal DPC/launcher with placeholder Home, modern provisioning activities, safe caregiver escape, and QR generator. Use ADB on a clean emulator to verify Device Owner and actual Lock Task mode. Attempt QR enrollment on a compatible setup-wizard image; separate emulator limitations from APK/provisioning bugs.
- Deliver an emulator-tested debug APK, sample media fixtures, reproducible commands, pass/fail evidence, and a short physical-device test guide. Continue M1 and M2 on emulators before delivery whenever practical.
- When WXUNJA arrives, verify real six-tap QR enrollment, Device Owner, native Lock Task, Wi-Fi shutdown, actual card mounts and playback; record failures and USB alternative. Do not complete ordinary setup before checking QR enrollment, or apply aggressive restrictions until caregiver recovery is tested.

### M1 — Accessible launcher and offline media

- Three choices, default Home behavior, responsive portrait/landscape design on both screen sizes.
- Automatic SD discovery, thumbnail-backed movie and photo libraries, native full-screen playback/viewer. Handle missing/removed cards, storage permission denial, unsupported files, corrupt files, and offline operation.
- The YouTube tile opens its separate SD-card MP4 collection using the same native movie browser and player. All three tiles work offline and return Home safely; no sign-in or external app is required.
- Unit tests for configuration, sort/filter rules, media identity, and error states; relevant instrumentation/manual UI tests.

### M2 — Robust managed mode

- Single-app lockdown, PIN-protected admin mode, reversible and verified policy application on real hardware.
- Pass attempts to pull down notifications/Quick Settings, open Recents, launch unapproved apps, remove launcher, modify important settings and escape via system prompts, external intents or navigation.
- Normal Back/Home and caregiver maintenance remain functional. Reboot and update preserve intended state. Test accidental/rapid taps and rotate/restart.
- Basic/unmanaged fallback is easy to install but clearly marked as not fully protected.

### M3 — Repeatable caregiver provisioning

- Stable signed APK on approved HTTPS host, local printable QR code generator, reusable network-independent QR with no Wi-Fi extras, versioned portable JSON configuration, public example with no secrets.
- On a factory-fresh verified tablet, caregiver can follow a short instruction sheet, enroll, insert SD card, grant any required access, and reach a working launcher with minimal intervention.
- All three collections discover local content automatically; ordinary Wi-Fi access is disabled and the caregiver can enable it temporarily in maintenance. No developer interaction or Google authentication required on compatible QR-supported hardware.
- USB/wireless/manual installation and recovery documentation; tested update path; no private keys or passwords leaked.

### M4 — Second tablet and long-term maintenance

- Validate same release APK (and same QR where supported) on a second, inexpensive 7-inch Android tablet. Test the identical QR on two different Wi-Fi networks without embedding credentials or regenerating the code.
- Document pass/fail per model and firmware for enrollment, device management, media, Wi-Fi restrictions, update/reboot, hardware performance and caregiver setup time.
- Try a low-memory library with many files; avoid ANRs, obvious stutter, crashes or out-of-memory failures. Choose pragmatic library size bounds with the owner and record actual test collections.
- Confirm backups for source/signing key/media and simple instructions to re-enroll after hardware loss. Consider optional diagnostics, slideshow, family-specific shortcuts, local update workflow and public release later.

### Release acceptance

Before a tablet is handed over for ordinary use, all of the following must be tested on that unit or exact verified firmware configuration:

- [ ] Correct signed APK and Device Owner status (where strong lockdown is requested).
- [ ] Wi-Fi selected and password entered in the Android setup wizard; verify QR contains no network-specific extras. After provisioning, Wi-Fi is off in normal use and after reboot or maintenance exit, with no casual user ability to enable or change it in locked mode.
- [ ] Home always presents the same three choices; no app drawer, unwanted settings or distracting launcher UI.
- [ ] Card recognized with actual personal media convention; additions and removals reflected gracefully.
- [ ] All three SD-card collections work in airplane-mode/offline test (caregiver controlled).
- [ ] The YouTube tile browses only the curated local MP4 collection; no browser or external YouTube app is launched. All screens provide an accessible in-app Home route.
- [ ] Lock Task is really managed mode, not user-exitable pinning; notification/Recents and unapproved app escapes tested.
- [ ] A caregiver can enter/exit maintenance securely and knows the recovery procedure.
- [ ] Reboot and interrupted setup do not create unexplained lockout; no unintended destructive actions.
- [ ] Debugging and unneeded installation permissions disabled in normal use.
- [ ] No personal media, account tokens, PINs, Wi-Fi credentials or signing secrets in GitHub, logs, SD preferences or public enrollment materials.

## 11. Scope boundaries and open questions

The following remain open; Codex should propose sensible defaults, make them changeable, and flag material decisions to the owner rather than silently hardcoding them:

- Final app/repo name, GitHub owner/visibility, package/application ID, copyright/license, and whether to open-source later.
- Exact appearance and placement of three choices, portrait preference, thumbnail density, title sorting, repeat/resume behavior, video transport controls, photo slideshow, accessibility requirements, and preferred default brightness/volume.
- Caregiver admin entry gesture and recovery method, subject to avoiding both accidental access and caregiver lockout.
- Which physical tablet(s) actually implement QR and full Device Owner functionality, and whether any system navigation controls should be retained alongside the in-app Home buttons.
- Which server/domain and URL to use for APK delivery; do not change the owner's existing sites or publish a private QR without permission.
- Whether an individual caregiver chooses a guest network is up to that caregiver. Wi-Fi credentials are never encoded in our QR; verify the exact supported method for disabling connectivity during user mode on each target firmware.
- Config import UX, exact media folder conventions and real-world file formats/card sizes after reviewing the owner's media collection.
- Whether future optional remote updates or diagnostics are worth maintaining. Offline operation and no tracking are the default.
- No requirement to implement a commercial kiosk/MDM product, Android firmware image, streaming platform, live YouTube app access, web browsing, built-in download service, cloud photo library, device tracking, remote surveillance, custom codecs, Google login or public app distribution.

## 12. Official technical reference starting points

Verify details against the current SDK and device before implementation:

- Android dedicated devices overview: https://developer.android.com/work/dpc/dedicated-devices
- Custom Home, dedicated-device policies: https://developer.android.com/work/dpc/dedicated-devices/cookbook
- Lock Task mode: https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode
- Build a device policy controller: https://developer.android.com/work/dpc/build-dpc
- DevicePolicyManager API, including provisioning extras and policy callbacks: https://developer.android.com/reference/android/app/admin/DevicePolicyManager
- QR enrollment flow: https://support.google.com/work/android/answer/9566881
- OEM device-management requirements: https://source.android.com/docs/devices/admin/implement
- MediaStore: https://developer.android.com/reference/android/provider/MediaStore
- Shared media storage: https://developer.android.com/training/data-storage/shared/media
- Storage Access Framework: https://developer.android.com/training/data-storage/shared/documents-files
- Media3: https://developer.android.com/media/media3/exoplayer
- USB/wireless development: https://developer.android.com/studio/run/device

## 13. Initial instruction to Codex

Start development using this specification. Inspect the environment, report the installed toolchain and missing prerequisites, initialize the Android project and version control, arrange the authorized GitHub repository, then begin M0 and the minimal launcher/media prototype. Prioritize emulator setup and an ADB-based Device Owner/Lock Task proof of concept immediately, without waiting for physical hardware. Attempt QR enrollment in a suitable emulator and validate actual QR enrollment and Device Owner support on the first tablet as soon as it arrives, before polishing the UI. Use test media and simulated configurations only. Build and test incrementally, document all actual results and blockers, and do not claim physical-device compatibility before observing it. Keep the owner informed and ask for input only on material choices or real blockers.

**Design north star:** replace a damaged tablet with a low-cost, ordinary Android device by scanning a reusable network-independent QR code, moving the SD card, choosing the local Wi-Fi network and entering its password in Android setup, and completing only essential caregiver confirmations. All three tiles work from the SD card, without internet or account dependencies. Everything else should be automated as far as Android legitimately permits.
