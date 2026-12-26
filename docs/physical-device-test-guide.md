# Physical-Device First-Boot Test Guide (M0/M1 Handoff)

Use this checklist when a new or factory-reset Android tablet arrives (starting with the
WXUNJA X-C30, then a budget 7-inch candidate). Do **not** complete ordinary setup or sign
into a Google account before testing QR provisioning.

## Before You Start

- Have a local Wi-Fi network name and password ready (entered manually in Android's setup
  wizard—never put Wi-Fi credentials into the QR code).
- Have a printed/displayed provisioning QR sheet generated with
  `scripts/generate-provisioning-qr.py` pointing to a reachable HTTPS URL hosting the signed
  APK (using a confirmed application ID and release key before permanent deployment).
- Keep the portable microSD card out until provisioning completes.

## Step 1 — Test Six-Tap QR Provisioning (First Boot)

1. Power on the factory-fresh tablet to the initial Welcome screen.
2. Tap one empty spot on the Welcome screen **6 times quickly**.
3. Record whether Android launches a QR code setup prompt / camera scanner:
   - **If QR scanner appears:** Select your local Wi-Fi network and enter its password in
     Android's own setup wizard (before or after scanning, depending on firmware), then scan
     the credential-free QR code and accept system disclosures.
   - **If QR fails:** Record the exact error text (network error, checksum mismatch, package
     parse error, or "unsupported") before retrying or switching to ADB fallback.
   - **If 6 taps do nothing:** Record the firmware/build fingerprint after setup; the OEM
     setup wizard likely omits QR provisioning.

## Step 2 — USB ADB Probe & Fallback (Only If QR Failed or for Diagnostics)

1. Complete minimal offline setup without signing into any Google account.
2. Enable Developer Options and USB Debugging temporarily.
3. Connect via USB and probe without modifying device data:
   ```sh
   adb devices
   adb shell getprop ro.product.model
   adb shell getprop ro.build.version.release
   adb shell getprop ro.build.version.sdk
   adb shell cat /proc/meminfo | head -n 3
   adb shell wm size && adb shell wm density
   adb shell pm list features | grep -E "device_admin|managed_users"
   ```
4. Install the APK and attempt Device Owner registration on the account-free tablet:
   ```sh
   adb install -r path/to/app.apk
   adb shell dpm set-device-owner <applicationId>/.LauncherAdminReceiver
   adb shell dpm list-owners
   ```

## Step 3 — Verify Caregiver PIN, Recovery, and Reversible Lock Task

1. Launch **Simple Media Launcher** and verify **Movies**, **Pictures**, and **YouTube**
   render cleanly in both landscape and portrait (including large font scale).
2. Tap the top-right corner **5 times within 3 seconds** to open Caregiver Settings.
3. Set a test PIN, write down the one-time recovery code, and confirm it.
4. Check the diagnostics panel: confirm `Device Owner: true`.
5. Tap **Enable managed Lock Task** and verify:
   - `Runtime Lock State: LOCKED` (not `PINNED` and not `NONE`).
   - Status bar pull-down, Quick Settings, Recents, and system Settings cannot be opened.
   - In-app **Home** buttons return to the 3-choice screen.
6. Re-enter Caregiver Settings (5 taps + PIN) -> **Enter maintenance mode (15 min)** ->
   confirm Lock Task stops cleanly (`NONE`).
7. Reboot the tablet -> confirm the launcher starts automatically and re-engages Lock Task
   on resume (maintenance must not survive a reboot).
8. Test the **Forgot PIN? Use recovery code** flow to verify offline PIN reset works.
9. Turn **Disable Lock Task (reversible)** back off if continuing development testing, and
   disable USB Debugging before handing off any tablet for ordinary use.

## Step 4 — Record Hardware Findings (Redacted)

Update `docs/validation.md` with model, Android version/API, actual physical RAM, screen
resolution/density, microSD mount/filesystem behavior (FAT32 vs exFAT), QR result, Device
Owner result, and Lock Task result. Never commit device serial numbers, Wi-Fi passwords,
PINs, or personal media.
