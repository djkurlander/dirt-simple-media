# Provisioning and QR Enrollment Guide

This project uses Android's official **Device Owner** provisioning flow with a
**credential-free, household-independent QR code**.

## Core Rules

- **No Wi-Fi credentials in the QR code:** `PROVISIONING_WIFI_SSID`,
  `PROVISIONING_WIFI_SECURITY_TYPE`, `PROVISIONING_WIFI_PASSWORD`, and related network
  extras are rejected by `scripts/generate-provisioning-qr.py`. Android's setup wizard
  prompts the caregiver to pick a local Wi-Fi network and enter its password.
- **Confirm release signing first:** Application ID is `com.kurlander.simplemedialauncher`.
  Never print permanent caregiver QR codes using a debug signing key.
- **No external EMM or Google account required:** The app itself is the self-contained
  Device Policy Controller (`LauncherAdminReceiver`, `ProvisioningModeActivity`,
  `ProvisioningComplianceActivity`).
- **Google Play Protect DPC allowlist caveat:** Google enforces an
  [Approved Android Enterprise DPC Allowlist](https://support.google.com/work/android/answer/16694822)
  during 6-tap QR setup on GMS devices. Unlisted custom DPCs can be blocked during QR
  enrollment with *"App blocked to protect your device"*. When that occurs, use the
  **WebUSB Browser Installer** (`https://djkurlander.github.io/simple-media-launcher/` in
  Chrome/Edge) or `scripts/setup-tablet.ps1` over USB — both use Google's supported ADB
  `dpm set-device-owner` path and provide identical full managed lockdown.

## Generating a Provisioning QR Sheet

From the repository root in WSL/Linux (or any Python 3 environment):

```sh
python3 scripts/generate-provisioning-qr.py \
  --apk path/to/signed-release.apk \
  --download-url https://example.invalid/android/simple-media-launcher.apk \
  --component <applicationId>/.LauncherAdminReceiver \
  --output-dir enrollment
```

Outputs (written to the gitignored `enrollment/` directory by default):

- `enrollment/provisioning.json` — validated provisioning payload
- `enrollment/provisioning-qr.png` — ISO/IEC 18004 QR code (ECC Level M)
- `enrollment/provisioning-qr.svg` — vector QR code
- `enrollment/provisioning-sheet.html` — printable caregiver sheet with instructions

You can cross-check the extracted certificate SHA-256 digest against Android SDK's `apksigner`:

```sh
apksigner verify --print-certs path/to/signed-release.apk
```

See [examples/provisioning.example.json](../examples/provisioning.example.json) for the
non-secret JSON schema, and [examples/config.example.json](../examples/config.example.json)
for the non-secret portable `Settings/config.json` preferences schema.

## Release Signing, Keystore Backup, and Hosting

Before generating permanent caregiver QR codes:

1. Application ID is set to `com.kurlander.simplemedialauncher`.
2. Generate a dedicated private release keystore (stored **outside** this repository) and back
   it up safely offline in at least two locations. Losing the signing key prevents in-place
   updates and breaks existing printed QR codes.
3. Create a local, gitignored `signing.properties` at the repository root (`storeFile`,
   `storePassword`, `keyAlias`, `keyPassword`, and `applicationId`) and run
   `scripts/build-release-windows.ps1` to produce and verify `.local/release/simple-media-launcher-release.apk`.
4. Upload the single signed release APK (not an AAB or split APK) to a stable, owner-controlled
   HTTPS URL, keeping versioned copies and `.sha256` digests for troubleshooting.
5. Run `scripts/generate-provisioning-qr.py` against that signed release APK and HTTPS URL to
   print `enrollment/provisioning-sheet.html`. Changing home Wi-Fi networks or passwords never
   requires regenerating the QR code.

## Emulator Setup-Wizard QR Attempt & Limitations

Observed on `SML_API35_Tablet` (`system-images/android-35/google_apis/x86_64`, rev 9):

- **What IS verified on the emulator:**
  - `android.software.device_admin` and `android.software.managed_users` features are present.
  - `com.android.managedprovisioning` is installed and resolves `PROVISION_MANAGED_DEVICE_FROM_TRUSTED_SOURCE` to `com.android.managedprovisioning/.PreProvisioningActivityViaTrustedApp`.
  - Our DPC manifest wiring resolves cleanly:
    - `android.app.action.GET_PROVISIONING_MODE` -> `org.example.simplemedialauncher/.ProvisioningModeActivity`
    - `android.app.action.ADMIN_POLICY_COMPLIANCE` -> `org.example.simplemedialauncher/.ProvisioningComplianceActivity`
  - Our QR generator's extracted signing-certificate SHA-256 digest (`cf082e23d1df4e9da8d2a6d258b66fda4b6acc038d3d37ef9a41e4eee9c000db`, URL-safe Base64 `zwguI9HfTp2o0qbSWLZv2ktqzAONPTfvmkHk7unAANs`) matches `apksigner verify --print-certs` byte-for-byte.
  - ADB Device Owner enrollment (`dpm set-device-owner`) + real managed Lock Task (`LOCK_TASK_MODE_LOCKED`) + caregiver PIN/recovery/maintenance flows pass end-to-end.
- **Emulator limitation (why 6-tap QR cannot be completed on standard AVDs):**
  - Standard Android SDK `google_apis` AVD images do **not** ship Google's out-of-box Setup Wizard (`com.google.android.setupwizard`); only `com.google.android.googlesdksetup` and `com.google.android.partnersetup` are present, and the AVD boots pre-provisioned (`device_provisioned=1`, `user_setup_complete=1`).
  - Consequently, the 6-tap welcome-screen QR scanner and interactive Wi-Fi selection flow **cannot be validated on standard emulator images** and must be verified on physical factory-reset hardware (see [physical-device-test-guide.md](physical-device-test-guide.md)).
