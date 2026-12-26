# Caregiver Maintenance and Recovery Guide

This guide covers entering caregiver settings, temporarily exiting Lock Task mode for
maintenance, recovering from a forgotten PIN, and last-resort tablet recovery.

## Entering Caregiver Settings

1. On the Home screen, tap the subtle top-right corner target **5 times within 3 seconds**.
   - Single taps do nothing, preventing accidental entry during ordinary use.
   - `CaregiverAdminActivity` is non-exported (`android:exported="false"`), so external apps
     or intents cannot invoke it directly.
2. **First time:** Choose a 4–12 digit caregiver PIN and confirm it. The app generates a
   one-time 12-character **Recovery Code** (`XXXX-XXXX-XXXX`). Write it down and store it
   offline (never on the tablet's SD card or in source control).
3. **Returning visits:** Enter the caregiver PIN. Five consecutive wrong attempts trigger
   an escalating cooldown (30s, 60s, 120s, 300s).

## Entering and Exiting Caregiver Maintenance

- Inside Caregiver Settings, tap **Enter maintenance mode (15 min)** to stop Lock Task
  temporarily so you can adjust system settings, check permissions, or install updates.
- While maintenance is active, a top banner appears on the Home screen showing remaining
  minutes. Tap it (and re-enter the PIN) or tap **Relock now** to re-engage Lock Task early.
- **Automatic relock:** Maintenance expires automatically after 15 minutes **and**
  immediately after any reboot (detected via Android's `Settings.Global.BOOT_COUNT` when
  the launcher resumes).
- For development testing, **Disable Lock Task (reversible)** turns off Lock Task and clears
  the persistent Home binding cleanly.

## Recovering From a Forgotten PIN (Offline)

There is **no unauthenticated bypass**. To recover without resetting the tablet:

1. Tap the top-right corner 5 times to open Caregiver Authentication.
2. Tap **Forgot PIN? Use recovery code**.
3. Enter the saved `XXXX-XXXX-XXXX` recovery code (case-insensitive; dashes optional).
   Recovery attempts share the same brute-force rate limiter as PIN attempts.
4. Once verified, you are prompted to set a new PIN and record a newly generated recovery code.

## Last-Resort Recovery (If Both PIN and Recovery Code Are Lost)

1. Remove the portable microSD card first so personal media stays untouched.
2. Perform an Android factory reset from hardware recovery buttons (model-specific key
   combination during boot). Factory reset erases only tablet-local data and Device Owner state.
3. Re-enroll the tablet using the printed provisioning QR code (or USB ADB fallback),
   set a fresh caregiver PIN + recovery code, and re-insert the microSD card.

## Development-Only ADB Note

On a development AVD or debug-enabled test unit, you can inspect ownership with
`adb shell dpm list-owners` or reset a disposable emulator via cold boot / AVD wipe.
Production tablets must have USB debugging disabled during ordinary use.
