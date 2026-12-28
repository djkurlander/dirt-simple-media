# Caregiver Setup, Update, and Fallback Sheet

A concise, printable reference for setting up a new or replacement Android tablet with
**Dirt Simple Media**.

---

## 1. Set Up a Replacement Tablet (Primary QR Path, ~5–10 min)

What you need:
- A new or factory-reset Android tablet (Android 10 or newer, microSD slot)
- Your printed **Provisioning QR Sheet** (contains **no** Wi-Fi passwords)
- Your local Wi-Fi network name & password
- The portable **microSD card** (`Movies/`, `Pictures/`, `YouTube/`)

Steps:
1. Keep the microSD card **out** during initial setup. Turn on the tablet to the Welcome screen.
2. Tap one empty spot on the Welcome screen **6 times quickly** to open Android's QR setup scanner.
3. Follow Android's prompts to choose your local Wi-Fi network and type its password, then scan
   your printed QR code and accept Android's managed-device prompts. *(No Google account is needed.)*
4. Once **Dirt Simple Media** opens, tap the faint square in the **top-right corner 5 times
   within 3 seconds** to open **Caregiver Settings**.
5. Choose a **4–12 digit Caregiver PIN**, then **write down the one-time recovery code**
   (`XXXX-XXXX-XXXX`) and store it safely offline.
6. Insert the portable **microSD card**.
   - Tap **Grant / check media permissions** in Caregiver Settings.
   - *(Optional)* If you keep a `Settings/config.json` on the SD card, tap
     **Import portable Settings/config.json** to load orientation, volume cap, and resume preferences.
7. Tap **Enable full managed lockdown**, scroll to **Policy verification & diagnostics**, and
   confirm:
   - `Verification: FULLY_VERIFIED`
   - `Lock Task Active (LOCKED): true`
   - `Wi-Fi Disabled: true (DISABLED)`
8. Tap **Return to Home**, open **Movies**, **Pictures**, and **YouTube** to confirm each shows
   its own SD-card files and plays offline, then hand the tablet to the user.

---

## 2. Adding or Removing Movies, Pictures, and Curated Videos

1. Pop the microSD card out of the tablet and plug it into your computer.
2. Copy files into the matching top-level folders (flat or in subfolders):
   - `Movies/` — standard MP4 videos (H.264/AAC recommended)
   - `Pictures/` — JPG, PNG, HEIC photos plus `.mov`/`.mp4`/`.m4v`/`.m4a` clips (swipe left/right)
   - `YouTube/` — caregiver-selected offline MP4 videos (kept strictly separate from `Movies/`)
3. Safely eject the card and re-insert it into the tablet. Android scans changes automatically
   within seconds—no import step required.

---

## 3. Routine Maintenance & App Updates

1. Tap the top-right corner **5 times** → enter your PIN → tap **Enter maintenance mode (15 min)**.
   - Restrictions lift temporarily (auto-relocks after 15 minutes or on any reboot).
   - Tap **Temporarily enable Wi-Fi (maintenance)** only if needed.
2. Install same-signed APK updates via the WebUSB installer
   (`https://djkurlander.github.io/dirt-simple-media/` in Chrome/Edge), USB ADB
   (`adb install -r dirt-simple-media-release.apk`), or wireless debugging on a trusted local
   network. Device Owner, Home, and PIN survive updates.
3. Turn USB/wireless debugging back **off**, tap **Relock now**, and verify `FULLY_VERIFIED`
   and `Wi-Fi Disabled: true`.

---

## 4. Fallbacks If QR Enrollment Is Unsupported on a Tablet Model

- **USB Web Installer (recommended full Device Owner lockdown):** Complete minimal offline setup
  with **no Google account**, enable USB Debugging temporarily, and open
  `https://djkurlander.github.io/dirt-simple-media/` in Chrome or Edge (or run
  `scripts/setup-tablet.ps1 -ApkPath <signed.apk> -EnrollDeviceOwner`), verify lockdown, then
  disable USB Debugging.
- **SD-Card APK (Basic / Unprotected mode only):** Copy the signed APK to `Setup/launcher.apk`
  on the microSD card, install via the tablet's file manager, then disable "Install unknown apps"
  and choose Dirt Simple Media via **Caregiver Settings → Choose default Home app**.
  *(Note: Basic mode does **not** lock out Android Settings or notification pull-down.)*

For forgotten PINs or last-resort recovery, see [recovery.md](recovery.md).
