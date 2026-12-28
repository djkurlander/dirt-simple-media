import { Adb, AdbDaemonTransport } from "@yume-chan/adb";
import AdbWebCredentialStore from "@yume-chan/adb-credential-web";
import { AdbDaemonWebUsbDeviceManager } from "@yume-chan/adb-daemon-webusb";
import { ReadableStream } from "@yume-chan/stream-extra";

const APP_ID = "com.kurlander.simplemedialauncher";
const ADMIN_COMPONENT = `${APP_ID}/.LauncherAdminReceiver`;
const MAIN_ACTIVITY = `${APP_ID}/.MainActivity`;
const APK_URL = "./simple-media-launcher-release.apk";
const REMOTE_TMP_APK = "/data/local/tmp/simple-media-launcher-release.apk";

const el = (id) => document.getElementById(id);

const btnConnect = el("btn-connect");
const btnInstall = el("btn-install");
const btnEnroll = el("btn-enroll");
const btnLaunch = el("btn-launch");
const btnDisconnect = el("btn-disconnect");
const btnPrintQr = el("btn-print-qr");
const unsupportedBanner = el("webusb-unsupported");
const statusBox = el("usb-status");
const probePanel = el("probe-panel");
const progressWrap = el("progress-wrap");
const progressLabel = el("progress-label");
const progressBar = el("progress-bar");
const logBox = el("usb-log");

let activeAdb = null;
let lastProbe = null;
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

function updateButtons() {
  const connected = activeAdb !== null;
  const webUsbAvailable = Boolean(AdbDaemonWebUsbDeviceManager.BROWSER);
  btnConnect.disabled = busy || !webUsbAvailable || connected;
  btnInstall.disabled = busy || !connected;
  btnLaunch.disabled = busy || !connected;
  btnDisconnect.classList.toggle("hidden", !connected);
  btnDisconnect.disabled = busy;

  const canEnroll =
    connected &&
    lastProbe !== null &&
    lastProbe.supportsDeviceOwner &&
    !lastProbe.isLowRam &&
    lastProbe.ownerState === "none";
  btnEnroll.disabled = busy || !canEnroll;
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
  log("Running read-only tablet compatibility probe...");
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
    ownerLabel = "Already enrolled (Simple Media Launcher)";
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

  if (info.sdkInt > 0 && info.sdkInt < 29) {
    setStatus("danger", "This tablet runs Android 9 or older. Simple Media Launcher requires Android 10 (API 29) or newer.");
  } else if (info.ownerState === "ours") {
    setStatus(
      "success",
      "<strong>Already enrolled as Device Owner!</strong> To install an update, unlock <strong>Caregiver Maintenance Mode</strong> on the tablet first, then click <strong>2. Install / Update App</strong>."
    );
  } else if (info.ownerState === "other") {
    setStatus(
      "danger",
      "<strong>Another Device Owner is already active on this tablet.</strong> Refusing to modify existing ownership. You can still install the app in Basic Mode or factory-reset the tablet first."
    );
  } else if (!info.supportsDeviceOwner) {
    setStatus(
      "warn",
      "<strong>Android Go / Device Management unavailable:</strong> This tablet cannot be enrolled as Device Owner for strong kiosk lockdown. You can still click <strong>2. Install / Update App</strong> for Basic Launcher Mode."
    );
  } else {
    setStatus(
      "success",
      "<strong>Compatible for Full Managed Lockdown!</strong> Click <strong>2. Install / Update App</strong>, then click <strong>3. Enroll Device Owner</strong> (ensure 0 Google/device accounts are signed in)."
    );
  }

  return info;
}

async function disconnectTablet(silent = false) {
  const adb = activeAdb;
  activeAdb = null;
  lastProbe = null;
  if (adb) {
    try {
      await adb.close();
    } catch {
      // Ignore close errors if cable was already unplugged.
    }
  }
  if (!silent) {
    log("Disconnected from tablet.");
    setStatus("info", "Disconnected. You can safely unplug the USB cable or connect another tablet.");
  }
  updateButtons();
}

async function handleConnect() {
  const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
  if (!manager) {
    setStatus("warn", "WebUSB is not supported in this browser. Open this page in Google Chrome or Microsoft Edge.");
    return;
  }

  busy = true;
  updateButtons();
  try {
    setStatus("info", "Choose your tablet in the browser popup, then tap <strong>Allow</strong> on the tablet's USB debugging prompt.");
    log("Requesting WebUSB device permission...");
    const usbDevice = await manager.requestDevice();
    if (!usbDevice) {
      log("No tablet selected.");
      setStatus("info", "Connection canceled. Click <strong>1. Connect &amp; Check Tablet</strong> to try again.");
      return;
    }

    log(`Opening USB connection to ${usbDevice.name || usbDevice.serial}...`);
    const connection = await usbDevice.connect();
    const credentialStore = new AdbWebCredentialStore("SimpleMediaLauncher");
    log("Authenticating ADB session (check tablet screen for 'Allow USB debugging' prompt)...");
    const transport = await AdbDaemonTransport.authenticate({
      serial: usbDevice.serial,
      connection,
      credentialStore,
    });
    activeAdb = new Adb(transport);
    transport.disconnected.then(() => {
      if (activeAdb && activeAdb.transport === transport) {
        log("Tablet disconnected.");
        disconnectTablet(true);
        setStatus("warn", "USB connection to the tablet was lost. Reconnect the cable if setup is not finished.");
      }
    });

    lastProbe = await probeTablet(activeAdb);
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    log(`Connection error: ${msg}`);
    if (/claimInterface|DeviceBusy|Unable to claim/i.test(msg)) {
      setStatus(
        "danger",
        "<strong>USB port is busy.</strong> Another program (such as local <code>adb.exe</code> or Android Studio) is holding the tablet connection. Run <code>adb kill-server</code> (or close Android Studio) and try again."
      );
    } else {
      setStatus("danger", `<strong>Could not connect:</strong> ${escapeHtml(msg)}`);
    }
    await disconnectTablet(true);
  } finally {
    busy = false;
    updateButtons();
  }
}

async function handleInstall() {
  if (!activeAdb) return;
  busy = true;
  updateButtons();
  try {
    setProgress("Downloading signed release APK...", 5);
    log(`Fetching ${APK_URL}...`);
    const response = await fetch(APK_URL, { cache: "no-store" });
    if (!response.ok) {
      throw new Error(`APK download failed (HTTP ${response.status}).`);
    }
    const apkBytes = new Uint8Array(await response.arrayBuffer());
    const sizeMb = (apkBytes.byteLength / (1024 * 1024)).toFixed(2);
    log(`Downloaded ${sizeMb} MB signed release APK.`);

    setProgress(`Uploading APK to tablet (${sizeMb} MB)...`, 15);
    const sync = await activeAdb.sync();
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
          const pct = 15 + (offset / apkBytes.byteLength) * 65;
          setProgress(`Uploading APK to tablet (${Math.round((offset / apkBytes.byteLength) * 100)}%)...`, pct);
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

    setProgress("Installing APK on tablet (pm install -r)...", 88);
    log("Running pm install -r...");
    const installRes = await runShell(activeAdb, `pm install -r "${REMOTE_TMP_APK}"`);
    await runShell(activeAdb, `rm -f "${REMOTE_TMP_APK}"`);

    const combined = [installRes.stdout, installRes.stderr].filter(Boolean).join("\n");
    log(`pm install output: ${combined || "(no output)"}`);
    if (installRes.exitCode !== 0 || !combined.includes("Success")) {
      if (/User restriction prevents installing/i.test(combined)) {
        throw new Error(
          "Tablet is currently locked down. Enter Caregiver Maintenance Mode on the tablet first, then click Install / Update App again."
        );
      }
      throw new Error(combined || `pm install exited with code ${installRes.exitCode}`);
    }

    setProgress("APK installed!", 100);
    if (lastProbe && lastProbe.supportsDeviceOwner && lastProbe.ownerState === "none") {
      setStatus(
        "success",
        "<strong>App installed!</strong> Next, click <strong>3. Enroll Device Owner</strong> to enable full managed lockdown."
      );
    } else {
      setStatus(
        "success",
        "<strong>App installed / updated!</strong> Click <strong>4. Launch App</strong> to open Simple Media Launcher on the tablet."
      );
    }
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    log(`Install failed: ${msg}`);
    setStatus("danger", `<strong>Installation failed:</strong> ${escapeHtml(msg)}`);
  } finally {
    busy = false;
    updateButtons();
  }
}

async function handleEnroll() {
  if (!activeAdb) return;
  busy = true;
  updateButtons();
  try {
    setProgress("Enrolling Device Owner...", null);
    log(`Running dpm set-device-owner ${ADMIN_COMPONENT}...`);
    const res = await runShell(activeAdb, `dpm set-device-owner "${ADMIN_COMPONENT}"`);
    const combined = [res.stdout, res.stderr].filter(Boolean).join("\n");
    log(`dpm output: ${combined || "(no output)"}`);

    if (res.exitCode !== 0 || !/Success/i.test(combined)) {
      if (/already some accounts|already has.*account|Not allowed to set the device owner/i.test(combined)) {
        throw new Error(
          "Android refused Device Owner because an account or extra user exists on the tablet. Remove all accounts in Settings → Accounts (or factory reset and skip Google sign-in), then try again."
        );
      }
      throw new Error(combined || `dpm set-device-owner exited with code ${res.exitCode}`);
    }

    lastProbe = await probeTablet(activeAdb);
    setProgress("Device Owner enrolled!", 100);
    setStatus(
      "success",
      "<strong>Device Owner enrolled!</strong> Click <strong>4. Launch App</strong>, then disconnect USB, disable USB debugging, set your Caregiver PIN, and enable full managed lockdown inside the app."
    );
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    log(`Enrollment failed: ${msg}`);
    setStatus("danger", `<strong>Device Owner enrollment failed:</strong> ${escapeHtml(msg)}`);
  } finally {
    busy = false;
    updateButtons();
  }
}

async function handleLaunch() {
  if (!activeAdb) return;
  busy = true;
  updateButtons();
  try {
    log(`Launching ${MAIN_ACTIVITY}...`);
    const res = await runShell(activeAdb, `am start -n "${MAIN_ACTIVITY}"`);
    log(`am start output: ${res.stdout || res.stderr || "OK"}`);
    hideProgress();
    setStatus(
      "success",
      "<strong>Simple Media Launcher is now open on your tablet!</strong> You can click <strong>Disconnect</strong>, unplug USB, turn off USB debugging, and finish setting your Caregiver PIN on the tablet."
    );
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    log(`Launch failed: ${msg}`);
    setStatus("danger", `<strong>Could not launch app:</strong> ${escapeHtml(msg)}`);
  } finally {
    busy = false;
    updateButtons();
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
    el("meta-apk-sha256").textContent = meta.apkSha256 || "—";
    el("meta-cert-sha256").textContent = meta.certSha256 || "—";
  } catch {
    el("meta-version").textContent = "Latest Release";
  }
}

function init() {
  if (!AdbDaemonWebUsbDeviceManager.BROWSER) {
    unsupportedBanner.classList.remove("hidden");
  }
  btnConnect.addEventListener("click", handleConnect);
  btnInstall.addEventListener("click", handleInstall);
  btnEnroll.addEventListener("click", handleEnroll);
  btnLaunch.addEventListener("click", handleLaunch);
  btnDisconnect.addEventListener("click", () => disconnectTablet(false));
  btnPrintQr.addEventListener("click", () => window.print());

  updateButtons();
  loadReleaseMetadata();
}

init();
