#!/usr/bin/env python3
"""Unit tests for scripts/generate-provisioning-qr.py."""

from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "generate-provisioning-qr.py"
SPEC = importlib.util.spec_from_file_location("generate_provisioning_qr", SCRIPT_PATH)
assert SPEC and SPEC.loader
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


class ProvisioningQrGeneratorTest(unittest.TestCase):
    def test_rejects_wifi_and_network_extras(self) -> None:
        _, checksum = MOD.hex_digest_to_checksum("ab" * 32)
        payload = MOD.build_provisioning_payload(
            component="com.kurlander.dirtsimplemedia/.LauncherAdminReceiver",
            download_url="https://example.invalid/app.apk",
            signature_checksum=checksum,
        )
        for forbidden_key in (
            "android.app.extra.PROVISIONING_WIFI_SSID",
            "android.app.extra.PROVISIONING_WIFI_PASSWORD",
            "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE",
            "android.app.extra.PROVISIONING_USE_MOBILE_DATA",
        ):
            bad = dict(payload)
            bad[forbidden_key] = "secret"
            with self.assertRaises(ValueError):
                MOD.validate_provisioning_payload(bad)

    def test_requires_https_unless_dev_flag_explicit(self) -> None:
        _, checksum = MOD.hex_digest_to_checksum("12" * 32)
        with self.assertRaises(ValueError):
            MOD.build_provisioning_payload(
                component="com.kurlander.dirtsimplemedia/.LauncherAdminReceiver",
                download_url="http://10.0.2.2:8000/app-debug.apk",
                signature_checksum=checksum,
            )
        payload = MOD.build_provisioning_payload(
            component="com.kurlander.dirtsimplemedia/.LauncherAdminReceiver",
            download_url="http://10.0.2.2:8000/app-debug.apk",
            signature_checksum=checksum,
            allow_http_dev=True,
        )
        self.assertEqual(
            payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION"],
            "http://10.0.2.2:8000/app-debug.apk",
        )

    def test_hex_digest_conversion_is_unpadded_urlsafe_base64(self) -> None:
        # 32 bytes -> 43 URL-safe Base64 chars without '=' padding.
        digest_hex = "ff" * 32
        _, b64 = MOD.hex_digest_to_checksum(digest_hex)
        self.assertEqual(len(b64), 43)
        self.assertNotIn("=", b64)
        self.assertNotIn("+", b64)
        self.assertNotIn("/", b64)

    def test_qr_encoder_codeword_capacities_and_rs_syndrome(self) -> None:
        # Verify ISO/IEC 18004 total codeword count matches known values for v1, v7, v14, v20
        self.assertEqual(MOD._total_codewords(1), 26)
        self.assertEqual(MOD._total_codewords(7), 196)
        self.assertEqual(MOD._total_codewords(14), 581)
        self.assertEqual(MOD._total_codewords(20), 1085)

        # Verify Reed-Solomon remainder satisfies polynomial divisibility
        data = b"SimpleMediaLauncher"
        rem = MOD._rs_remainder(data, 10)
        self.assertEqual(len(rem), 10)
        # Re-evaluating remainder over data + rem must yield all zeros
        self.assertEqual(MOD._rs_remainder(data + rem, 10), bytes(10))

    def test_end_to_end_generation_from_debug_apk_if_present(self) -> None:
        apk = Path(__file__).resolve().parent.parent / ".local" / "app-debug.apk"
        if not apk.exists():
            self.skipTest(".local/app-debug.apk not built yet")
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp)
            rc = MOD.main(
                [
                    "--apk",
                    str(apk),
                    "--download-url",
                    "https://example.invalid/android/dirt-simple-media.apk",
                    "--output-dir",
                    str(out_dir),
                ]
            )
            self.assertEqual(rc, 0)
            payload = json.loads((out_dir / "provisioning.json").read_text(encoding="utf-8"))
            MOD.validate_provisioning_payload(payload)
            self.assertTrue((out_dir / "provisioning-qr.svg").exists())
            self.assertTrue((out_dir / "provisioning-qr.png").exists())
            self.assertTrue((out_dir / "provisioning-sheet.html").exists())
            self.assertGreater((out_dir / "provisioning-qr.png").stat().st_size, 500)

    def test_example_files_contain_no_secrets_or_wifi_extras(self) -> None:
        repo_root = Path(__file__).resolve().parent.parent
        prov = json.loads((repo_root / "examples" / "provisioning.example.json").read_text(encoding="utf-8"))
        for key in prov:
            self.assertFalse(key.startswith("android.app.extra.PROVISIONING_WIFI_"))

        cfg = json.loads((repo_root / "examples" / "config.example.json").read_text(encoding="utf-8"))
        self.assertIn(cfg.get("schemaVersion"), (1, 2))
        allowed = {
            "schemaVersion",
            "orientation",
            "maxVolumePercent",
            "basicImmersiveBars",
            "resumeVideos",
            "resumeTimeoutHours",
            "pictureCaptionMode",
            "folders",
        }
        self.assertTrue(set(cfg.keys()).issubset(allowed))
        allowed_folder_keys = {"folder", "label", "mode", "sort", "captions", "speak", "color", "hidden"}
        for entry in cfg.get("folders", []):
            self.assertTrue(set(entry.keys()).issubset(allowed_folder_keys))


if __name__ == "__main__":
    unittest.main()
