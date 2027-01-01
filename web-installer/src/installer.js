import { Adb, AdbDaemonTransport } from "@yume-chan/adb";
import AdbWebCredentialStore from "@yume-chan/adb-credential-web";
import { AdbDaemonWebUsbDeviceManager } from "@yume-chan/adb-daemon-webusb";
import { ReadableStream } from "@yume-chan/stream-extra";

const APP_ID = "com.kurlander.dirtsimplemedia";
const ADMIN_COMPONENT = `${APP_ID}/.LauncherAdminReceiver`;
const MAIN_ACTIVITY = `${APP_ID}/.MainActivity`;
const APK_URL = "./dirt-simple-media-release.apk";
const REMOTE_TMP_APK = "/data/local/tmp/dirt-simple-media-release.apk";

const el = (id) => document.getElementById(id);

const btnStart = el("btn-start");
const unsupportedBanner = el("webusb-unsupported");
const statusBox = el("usb-status");
const probePanel = el("probe-panel");
const progressWrap = el("progress-wrap");
const progressLabel = el("progress-label");
const progressBar = el("progress-bar");
const logBox = el("usb-log");

let busy = false;

function log(message) {
  logBox.classList.remove("hidden");
  const stamp = new Date().toLocaleTimeString();
  logBox.textContent += `[${stamp}] ${message}\n`;
  logBox.scrollTop = logBox.scrollHeight;
}

function setStatus(kind, html) {
  statusBox.className = `callout ${kind}`;
  statusBox.innerHTML = html;
  statusBox.classList.remove("hidden");
}

function setProgress(label, percent) {
  progressWrap.classList.remove("hidden");
  progressLabel.textContent = label;
  if (typeof percent === "number") {
    progressBar.value = Math.max(0, Math.min(100, Math.round(percent)));
  } else {
    progressBar.removeAttribute("value");
  }
}

function hideProgress() {
  progressWrap.classList.add("hidden");
}

function updateButton() {
  const webUsbAvailable = Boolean(AdbDaemonWebUsbDeviceManager.BROWSER);
  btnStart.disabled = busy || !webUsbAvailable;
  btnStart.textContent = busy
    ? "Working… (keep tablet connected)"
    : "Connect & Install / Update Tablet";
}

async function runShell(adb, command) {
  if (adb.subprocess.shellProtocol) {
    const res = await adb.subprocess.shellProtocol.spawnWaitText(command);
    return {
      stdout: (res.stdout || "").trim(),
      stderr: (res.stderr || "").trim(),
      exitCode: res.exitCode,
    };
  }
  const output = await adb.subprocess.noneProtocol.spawnWaitText(command);
  return {
    stdout: (output || "").trim(),
    stderr: "",
    exitCode: 0,
  };
}

function formatRamMb(meminfoText) {
  const match = meminfoText.match(/MemTotal:\s+(\d+)\s+kB/i);
  if (!match) return "Unknown";
  const mb = Math.round(Number(match[1]) / 1024);
  const gb = (mb / 1024).toFixed(1);
  return `${gb} GB (${mb} MB)`;
}

async function probeTablet(adb) {
  log("Checking tablet compatibility...");
  const [model, release, sdk, lowRam, meminfo, features, owners, volumes] = await Promise.all([
    runShell(adb, "getprop ro.product.model"),
    runShell(adb, "getprop ro.build.version.release"),
    runShell(adb, "getprop ro.build.version.sdk"),
    runShell(adb, "getprop ro.config.low_ram"),
    runShell(adb, "cat /proc/meminfo | head -n 3"),
    runShell(adb, "pm list features"),
    runShell(adb, "dpm list-owners"),
    runShell(adb, "sm list-volumes public"),
  ]);

  const hasDeviceAdmin = features.stdout.includes("android.software.device_admin");
  const hasManagedUsers = features.stdout.includes("android.software.managed_users");
  const isLowRam = lowRam.stdout.toLowerCase() === "true";
  const supportsDeviceOwner = hasDeviceAdmin && hasManagedUsers && !isLowRam;

  const ownerText = `${owners.stdout}\n${owners.stderr}`;
  let ownerState = "none";
  let ownerLabel = "None (ready for enrollment)";
  if (ownerText.includes(APP_ID)) {
    ownerState = "ours";
    ownerLabel = "Enrolled (Dirt Simple Media)";
  } else if (/DeviceOwner/i.test(ownerText)) {
    ownerState = "other";
    ownerLabel = "Another Device Owner is active";
  }

  const sdMounted = /public:\S+\s+mounted\s+(\S+)/i.exec(volumes.stdout);
  const sdLabel = sdMounted ? `Mounted (${sdMounted[1]})` : "Not detected yet (insert card anytime)";

  const sdkInt = Number.parseInt(sdk.stdout, 10) || 0;
  const info = {
    model: model.stdout || "Android device",
    release: release.stdout || "?",
    sdkInt,
    ram: formatRamMb(meminfo.stdout),
    isLowRam,
    supportsDeviceOwner,
    ownerState,
    ownerLabel,
    sdLabel,
  };

  el("probe-model").textContent = info.model;
  el("probe-android").textContent = `Android ${info.release} (API ${info.sdkInt || "?"})`;
  el("probe-ram").textContent = info.ram + (info.isLowRam ? " (Android Go)" : "");
  el("probe-support").textContent = info.supportsDeviceOwner
    ? "Supported (Full Android)"
    : info.isLowRam
      ? "Not supported (Android Go)"
      : "Missing device_admin / managed_users";
  el("probe-owner").textContent = info.ownerLabel;
  el("probe-sd").textContent = info.sdLabel;
  probePanel.classList.remove("hidden");

  log(`Detected ${info.model} — Android ${info.release} (API ${info.sdkInt}), RAM ${info.ram}.`);
  log(`Device Owner support: ${info.supportsDeviceOwner ? "YES" : "NO"} | Owner state: ${info.ownerState}.`);
  return info;
}

async function installApk(adb) {
  setProgress("Downloading signed release APK…", 10);
  log(`Fetching ${APK_URL}...`);
  const response = await fetch(APK_URL, { cache: "no-store" });
  if (!response.ok) {
    throw new Error(`APK download failed (HTTP ${response.status}).`);
  }
  const apkBytes = new Uint8Array(await response.arrayBuffer());
  const sizeMb = (apkBytes.byteLength / (1024 * 1024)).toFixed(2);
  log(`Downloaded ${sizeMb} MB signed release APK.`);

  setProgress(`Uploading APK to tablet (${sizeMb} MB)…`, 20);
  const sync = await adb.sync();
  try {
    const chunkSize = 64 * 1024;
    let offset = 0;
    const stream = new ReadableStream({
      pull(controller) {
        if (offset >= apkBytes.byteLength) {
          controller.close();
          return;
        }
        const end = Math.min(offset + chunkSize, apkBytes.byteLength);
        controller.enqueue(apkBytes.subarray(offset, end));
        offset = end;
        const pct = 20 + (offset / apkBytes.byteLength) * 55;
        setProgress(`Uploading APK to tablet (${Math.round((offset / apkBytes.byteLength) * 100)}%)…`, pct);
      },
    });
    await sync.write({
      filename: REMOTE_TMP_APK,
      file: stream,
      permission: 0o644,
    });
  } finally {
    await sync.dispose();
  }

  setProgress("Installing APK on tablet…", 80);
  log("Running pm install -r...");
  const installRes = await runShell(adb, `pm install -r "${REMOTE_TMP_APK}"`);
  await runShell(adb, `rm -f "${REMOTE_TMP_APK}"`);

  const combined = [installRes.stdout, installRes.stderr].filter(Boolean).join("\n");
  log(`pm install output: ${combined || "(no output)"}`);
  if (installRes.exitCode !== 0 || !combined.includes("Success")) {
    if (/User restriction prevents installing/i.test(combined)) {
      throw new Error(
        "Tablet is currently locked down. Open Caregiver Settings on the tablet, tap 'Enter maintenance mode', and click the button again."
      );
    }
    throw new Error(combined || `pm install exited with code ${installRes.exitCode}`);
  }
}

async function handleOneClickSetup() {
  const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
  if (!manager) {
    setStatus("warn", "WebUSB is not supported in this browser. Open this page in Google Chrome or Microsoft Edge.");
    return;
  }

  busy = true;
  logBox.textContent = "";
  updateButton();
  let adb = null;

  try {
    setStatus(
      "info",
      "Select your tablet in the browser popup, then tap <strong>Allow</strong> on the tablet's USB debugging prompt."
    );
    setProgress("Waiting for tablet connection…", 2);
    log("Requesting WebUSB device permission...");

    const usbDevice = await manager.requestDevice();
    if (!usbDevice) {
      log("No tablet selected.");
      hideProgress();
      setStatus("info", "Canceled. Click <strong>Connect &amp; Install / Update Tablet</strong> whenever you're ready.");
      return;
    }

    log(`Opening USB connection to ${usbDevice.name || usbDevice.serial}...`);
    const connection = await usbDevice.connect();
    const credentialStore = new AdbWebCredentialStore("DirtSimpleMedia");
    log("Authenticating ADB session (check tablet screen for 'Allow USB debugging' prompt)...");
    const transport = await AdbDaemonTransport.authenticate({
      serial: usbDevice.serial,
      connection,
      credentialStore,
    });
    adb = new Adb(transport);

    setProgress("Checking tablet compatibility…", 6);
    const probe = await probeTablet(adb);
    if (probe.sdkInt > 0 && probe.sdkInt < 29) {
      throw new Error("This tablet runs Android 9 or older. Dirt Simple Media requires Android 10 (API 29) or newer.");
    }

    await installApk(adb);

    let enrollOutcome = "skipped_already_enrolled";
    let enrollNote = "";

    if (probe.ownerState === "ours") {
      log("Already enrolled as Device Owner — skipping enrollment.");
      enrollOutcome = "skipped_already_enrolled";
    } else if (probe.ownerState === "other") {
      log("Another Device Owner is active — skipping enrollment (Basic mode).");
      enrollOutcome = "other_owner";
    } else if (!probe.supportsDeviceOwner) {
      log("Device Owner not supported (Android Go / missing managed_users) — installing in Basic mode.");
      enrollOutcome = "unsupported";
    } else {
      setProgress("Enrolling Device Owner…", 90);
      log(`Running dpm set-device-owner ${ADMIN_COMPONENT}...`);
      const enrollRes = await runShell(adb, `dpm set-device-owner "${ADMIN_COMPONENT}"`);
      const enrollCombined = [enrollRes.stdout, enrollRes.stderr].filter(Boolean).join("\n");
      log(`dpm output: ${enrollCombined || "(no output)"}`);

      if (enrollRes.exitCode === 0 && /Success/i.test(enrollCombined)) {
        enrollOutcome = "enrolled_now";
        el("probe-owner").textContent = "Enrolled (Dirt Simple Media)";
      } else if (/already some accounts|already has.*account|Not allowed to set the device owner/i.test(enrollCombined)) {
        enrollOutcome = "accounts_blocked";
        enrollNote =
          "Remove any signed-in accounts in Settings → Accounts (or factory reset and skip sign-in), then click the button again to enroll Device Owner.";
      } else {
        enrollOutcome = "enroll_error";
        enrollNote = enrollCombined || `dpm exited with code ${enrollRes.exitCode}`;
      }
    }

    // Best-effort kiosk hygiene: hide the Live Caption toggle from Android's volume slider
    // so users pressing physical volume buttons cannot accidentally enable floating captions.
    setProgress("Applying tablet kiosk defaults…", 94);
    try {
      await runShell(adb, "settings put secure odi_captions_enabled 0");
      await runShell(adb, "settings put secure odi_captions_volume_ui_enabled 0");
      log("Disabled Live Caption shortcut in volume panel.");
    } catch {
      // Non-fatal on tablets without Android Live Caption.
    }

    setProgress("Launching Dirt Simple Media…", 96);
    log(`Launching ${MAIN_ACTIVITY}...`);
    const launchRes = await runShell(adb, `am start -n "${MAIN_ACTIVITY}"`);
    log(`am start output: ${launchRes.stdout || launchRes.stderr || "OK"}`);

    setProgress("Complete!", 100);

    if (enrollOutcome === "enrolled_now") {
      setStatus(
        "success",
        "<strong>All done — Installed, enrolled as Device Owner, and launched!</strong> You can safely unplug USB now, then set your Caregiver PIN and enable lockdown on the tablet."
      );
    } else if (enrollOutcome === "skipped_already_enrolled") {
      setStatus(
        "success",
        "<strong>All done — Updated in place and launched!</strong> Existing Device Owner enrollment and settings were preserved. You can unplug USB and re-lock the tablet."
      );
    } else if (enrollOutcome === "accounts_blocked") {
      setStatus(
        "warn",
        `<strong>App installed &amp; launched (Basic Mode) — Device Owner skipped:</strong> ${escapeHtml(enrollNote)}`
      );
    } else if (enrollOutcome === "unsupported") {
      setStatus(
        "warn",
        "<strong>App installed &amp; launched in Basic Launcher Mode.</strong> This tablet (Android Go / unmanaged firmware) does not support Device Owner kiosk lockdown."
      );
    } else if (enrollOutcome === "other_owner") {
      setStatus(
        "warn",
        "<strong>App installed &amp; launched in Basic Mode.</strong> Another Device Owner is already active on this tablet, so existing ownership was left untouched."
      );
    } else {
      setStatus(
        "warn",
        `<strong>App installed &amp; launched, but Device Owner enrollment returned an error:</strong> ${escapeHtml(enrollNote)}`
      );
    }
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    log(`Error: ${msg}`);
    hideProgress();
    if (/claimInterface|DeviceBusy|Unable to claim/i.test(msg)) {
      setStatus(
        "danger",
        "<strong>USB port is busy.</strong> Another program (such as local <code>adb.exe</code> or Android Studio) is holding the connection. Run <code>adb kill-server</code> (or close Android Studio) and try again."
      );
    } else {
      setStatus("danger", `<strong>Setup could not finish:</strong> ${escapeHtml(msg)}`);
    }
  } finally {
    if (adb) {
      try {
        await adb.close();
        log("USB session closed — safe to unplug.");
      } catch {
        // Ignore close errors if cable was already unplugged.
      }
    }
    busy = false;
    updateButton();
  }
}

function escapeHtml(text) {
  return String(text)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

async function loadReleaseMetadata() {
  try {
    const res = await fetch("./release-meta.json", { cache: "no-store" });
    if (!res.ok) return;
    const meta = await res.json();
    el("meta-version").textContent = `v${meta.versionName} (code ${meta.versionCode})`;
    el("meta-appid").textContent = meta.applicationId || APP_ID;
    el("meta-date").textContent = meta.builtAtUtc || "—";
  } catch {
    el("meta-version").textContent = "Latest Release";
  }
}

function init() {
  if (!AdbDaemonWebUsbDeviceManager.BROWSER) {
    unsupportedBanner.classList.remove("hidden");
  }
  btnStart.addEventListener("click", handleOneClickSetup);
  updateButton();
  loadReleaseMetadata();
}

init();
