#!/usr/bin/env python3
"""Generate a credential-free Android Device Owner provisioning QR code and sheet.

Extracts the signing certificate SHA-256 checksum from a signed APK (APK Signature
Scheme v2/v3) or accepts a verified hex digest, builds a household-independent
provisioning JSON payload (strictly refusing any Wi-Fi/network extras), and writes
provisioning.json, provisioning-qr.png, provisioning-qr.svg, and provisioning-sheet.html.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import html
import json
import os
import re
import struct
import sys
import urllib.parse
import zlib
from pathlib import Path
from typing import Iterable

APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
APK_SIG_SCHEME_V2_ID = 0x7109871A
APK_SIG_SCHEME_V3_ID = 0xF05368C0
DEFAULT_COMPONENT = "com.kurlander.simplemedialauncher/.LauncherAdminReceiver"

FORBIDDEN_EXTRA_PREFIXES = (
    "android.app.extra.PROVISIONING_WIFI_",
    "android.app.extra.PROVISIONING_USE_MOBILE_DATA",
)

# ISO/IEC 18004 Table 9 for Error Correction Level M:
# version -> (ec_codewords_per_block, num_blocks)
ECC_M_PARAMS: dict[int, tuple[int, int]] = {
    1: (10, 1),
    2: (16, 1),
    3: (26, 1),
    4: (18, 2),
    5: (24, 2),
    6: (16, 4),
    7: (18, 4),
    8: (22, 4),
    9: (22, 5),
    10: (26, 5),
    11: (30, 5),
    12: (22, 8),
    13: (22, 9),
    14: (24, 9),
    15: (24, 10),
    16: (28, 10),
    17: (28, 11),
    18: (26, 13),
    19: (26, 14),
    20: (26, 16),
    21: (26, 17),
    22: (28, 17),
    23: (28, 18),
    24: (28, 20),
    25: (28, 21),
}

_COMPONENT_RE = re.compile(
    r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+/(\.[A-Za-z0-9_.$]+|[A-Za-z][A-Za-z0-9_.$]*)$"
)


def _read_len_prefixed(buf: bytes, offset: int) -> tuple[bytes, int]:
    if offset + 4 > len(buf):
        raise ValueError("Truncated length-prefixed block in APK signature")
    length = struct.unpack_from("<I", buf, offset)[0]
    start = offset + 4
    end = start + length
    if end > len(buf):
        raise ValueError("Length-prefixed block extends beyond APK signature buffer")
    return buf[start:end], end


def extract_apk_signing_cert_der(apk_path: Path) -> bytes:
    """Extract the first signer's DER-encoded X.509 certificate from an APK v2/v3 signing block."""
    data = apk_path.read_bytes()
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0 or eocd + 22 > len(data):
        raise ValueError(f"Not a valid ZIP/APK file: {apk_path}")
    cd_offset = struct.unpack_from("<I", data, eocd + 16)[0]
    if cd_offset < 32 or data[cd_offset - 16 : cd_offset] != APK_SIG_BLOCK_MAGIC:
        raise ValueError(
            "APK Signing Block (v2/v3) not found. Sign the APK with apksigner before generating a QR code."
        )
    block_size_footer = struct.unpack_from("<Q", data, cd_offset - 24)[0]
    block_start = cd_offset - block_size_footer - 8
    if block_start < 0:
        raise ValueError("Corrupt APK Signing Block size")
    block_size_header = struct.unpack_from("<Q", data, block_start)[0]
    if block_size_header != block_size_footer:
        raise ValueError("Mismatched APK Signing Block header/footer sizes")

    pairs_pos = block_start + 8
    pairs_end = cd_offset - 24
    schemes: dict[int, bytes] = {}
    while pairs_pos + 12 <= pairs_end:
        pair_len = struct.unpack_from("<Q", data, pairs_pos)[0]
        if pair_len < 4 or pairs_pos + 8 + pair_len > pairs_end:
            raise ValueError("Invalid APK Signing Block pair length")
        pair_id = struct.unpack_from("<I", data, pairs_pos + 8)[0]
        schemes[pair_id] = data[pairs_pos + 12 : pairs_pos + 8 + pair_len]
        pairs_pos += 8 + pair_len

    # Prefer v3 if present, otherwise v2.
    scheme_block = schemes.get(APK_SIG_SCHEME_V3_ID) or schemes.get(APK_SIG_SCHEME_V2_ID)
    if scheme_block is None:
        raise ValueError("APK Signing Block has neither v2 nor v3 signature scheme")

    signers_seq, _ = _read_len_prefixed(scheme_block, 0)
    first_signer, _ = _read_len_prefixed(signers_seq, 0)
    signed_data, _ = _read_len_prefixed(first_signer, 0)
    # signed_data layout: digests (len-prefixed), certificates (len-prefixed), ...
    _, pos = _read_len_prefixed(signed_data, 0)
    certs_seq, _ = _read_len_prefixed(signed_data, pos)
    first_cert_der, _ = _read_len_prefixed(certs_seq, 0)
    if not first_cert_der or first_cert_der[0] != 0x30:
        raise ValueError("Extracted certificate does not start with ASN.1 SEQUENCE (0x30)")
    return first_cert_der


def cert_der_to_checksum(cert_der: bytes) -> tuple[str, str]:
    """Return (sha256_hex, url_safe_base64_no_pad) for Android PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM."""
    digest = hashlib.sha256(cert_der).digest()
    return digest.hex(), base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")


def hex_digest_to_checksum(sha256_hex: str) -> tuple[str, str]:
    cleaned = sha256_hex.replace(":", "").replace(" ", "").strip().lower()
    if len(cleaned) != 64 or not all(c in "0123456789abcdef" for c in cleaned):
        raise ValueError("Certificate SHA-256 digest must be 64 hexadecimal characters")
    raw = bytes.fromhex(cleaned)
    return cleaned, base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def validate_provisioning_payload(payload: dict, *, allow_http_dev: bool = False) -> None:
    """Validate required fields and strictly forbid any Wi-Fi or network credential extras."""
    for key in payload:
        for prefix in FORBIDDEN_EXTRA_PREFIXES:
            if key.startswith(prefix):
                raise ValueError(
                    f"Forbidden network extra '{key}': provisioning QR codes must remain household-independent."
                )

    component = payload.get("android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME", "")
    if not isinstance(component, str) or not _COMPONENT_RE.match(component):
        raise ValueError(f"Invalid device admin component name: {component!r}")

    url = payload.get("android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION", "")
    parsed = urllib.parse.urlparse(url)
    allowed_schemes = ("https", "http") if allow_http_dev else ("https",)
    if parsed.scheme not in allowed_schemes or not parsed.netloc:
        raise ValueError(
            f"Download URL must use {'https (or http with --allow-http-dev)' if allow_http_dev else 'https'}: {url!r}"
        )

    checksum = payload.get("android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM", "")
    if not isinstance(checksum, str) or not re.match(r"^[A-Za-z0-9_-]{43}$", checksum):
        raise ValueError(
            "Signature checksum must be a 43-character unpadded URL-safe Base64 SHA-256 digest."
        )


def build_provisioning_payload(
    *,
    component: str,
    download_url: str,
    signature_checksum: str,
    config_version: int = 1,
    allow_http_dev: bool = False,
) -> dict:
    payload = {
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": component,
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": download_url,
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": signature_checksum,
        "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {
            "configVersion": config_version,
        },
    }
    validate_provisioning_payload(payload, allow_http_dev=allow_http_dev)
    return payload


# --- Minimal ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..25) ---


def _gf_mul(a: int, b: int) -> int:
    res = 0
    for _ in range(8):
        if b & 1:
            res ^= a
        hi = a & 0x80
        a = (a << 1) & 0xFF
        if hi:
            a ^= 0x1D  # x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
        b >>= 1
    return res


def _rs_generator(degree: int) -> list[int]:
    poly = [1]
    root = 1
    for _ in range(degree):
        next_poly = [0] * (len(poly) + 1)
        for i, coeff in enumerate(poly):
            next_poly[i] ^= coeff
            next_poly[i + 1] ^= _gf_mul(coeff, root)
        poly = next_poly
        root = _gf_mul(root, 2)
    return poly


def _rs_remainder(data: bytes, degree: int) -> bytes:
    gen = _rs_generator(degree)
    rem = [0] * degree
    for byte in data:
        factor = byte ^ rem[0]
        rem = rem[1:] + [0]
        for i in range(degree):
            rem[i] ^= _gf_mul(gen[i + 1], factor)
    return bytes(rem)


def _alignment_centers(version: int) -> list[int]:
    if version == 1:
        return []
    num_align = (version // 7) + 2
    step = 26 if version == 32 else ((version * 4 + num_align * 2 + 1) // (num_align * 2 - 2)) * 2
    centers = [6]
    pos = version * 4 + 10
    for _ in range(num_align - 1):
        centers.insert(1, pos)
        pos -= step
    return centers


def _make_function_grid(version: int) -> tuple[list[list[bool]], list[list[bool]]]:
    size = 4 * version + 17
    modules = [[False] * size for _ in range(size)]
    is_func = [[False] * size for _ in range(size)]

    def set_func(x: int, y: int, dark: bool) -> None:
        modules[y][x] = dark
        is_func[y][x] = True

    # Timing patterns
    for i in range(size):
        set_func(6, i, i % 2 == 0)
        set_func(i, 6, i % 2 == 0)

    # Finder patterns + separators
    for fx, fy in ((3, 3), (size - 4, 3), (3, size - 4)):
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                x, y = fx + dx, fy + dy
                if 0 <= x < size and 0 <= y < size:
                    dist = max(abs(dx), abs(dy))
                    set_func(x, y, dist != 2 and dist != 4)

    # Alignment patterns
    centers = _alignment_centers(version)
    for cy in centers:
        for cx in centers:
            if (cx == 6 and cy == 6) or (cx == 6 and cy == size - 7) or (cx == size - 7 and cy == 6):
                continue
            for dy in range(-2, 3):
                for dx in range(-2, 3):
                    set_func(cx + dx, cy + dy, max(abs(dx), abs(dy)) != 1)

    # Reserve format info areas and dark module
    for i in range(9):
        if i != 6:
            set_func(8, i, False)
            set_func(i, 8, False)
    for i in range(8):
        set_func(size - 1 - i, 8, False)
        set_func(8, size - 1 - i, False)
    set_func(8, size - 8, True)

    # Version information blocks (v >= 7)
    if version >= 7:
        rem = version
        for _ in range(12):
            rem = (rem << 1) ^ ((rem >> 11) * 0x1F25)
        bits = (version << 12) | rem
        for i in range(18):
            dark = ((bits >> i) & 1) != 0
            a = size - 11 + (i % 3)
            b = i // 3
            set_func(a, b, dark)
            set_func(b, a, dark)

    return modules, is_func


def _total_codewords(version: int) -> int:
    _, is_func = _make_function_grid(version)
    free_bits = sum(1 for row in is_func for cell in row if not cell)
    return free_bits // 8


def _format_bits_ecc_m(mask: int) -> int:
    # ECC Level M format indicator is 0b00.
    data = (0b00 << 3) | mask
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ ((rem >> 9) * 0x537)
    return ((data << 10) | rem) ^ 0x5412


def _apply_format_bits(modules: list[list[bool]], mask: int) -> None:
    size = len(modules)
    bits = _format_bits_ecc_m(mask)
    for i in range(6):
        modules[i][8] = ((bits >> i) & 1) != 0
    modules[7][8] = ((bits >> 6) & 1) != 0
    modules[8][8] = ((bits >> 7) & 1) != 0
    modules[8][7] = ((bits >> 8) & 1) != 0
    for i in range(9, 15):
        modules[8][14 - i] = ((bits >> i) & 1) != 0

    for i in range(8):
        modules[8][size - 1 - i] = ((bits >> i) & 1) != 0
    for i in range(8, 15):
        modules[size - 15 + i][8] = ((bits >> i) & 1) != 0
    modules[size - 8][8] = True


def _mask_condition(mask: int, x: int, y: int) -> bool:
    if mask == 0:
        return (x + y) % 2 == 0
    if mask == 1:
        return y % 2 == 0
    if mask == 2:
        return x % 3 == 0
    if mask == 3:
        return (x + y) % 3 == 0
    if mask == 4:
        return ((y // 2) + (x // 3)) % 2 == 0
    if mask == 5:
        return ((x * y) % 2) + ((x * y) % 3) == 0
    if mask == 6:
        return (((x * y) % 2) + ((x * y) % 3)) % 2 == 0
    return (((x + y) % 2) + ((x * y) % 3)) % 2 == 0


def _penalty_score(modules: list[list[bool]]) -> int:
    size = len(modules)
    score = 0

    # N1: 5+ consecutive same-color modules in rows and columns
    for is_col in (False, True):
        for a in range(size):
            run_color = None
            run_len = 0
            for b in range(size):
                color = modules[b][a] if is_col else modules[a][b]
                if color == run_color:
                    run_len += 1
                else:
                    if run_len >= 5:
                        score += 3 + (run_len - 5)
                    run_color = color
                    run_len = 1
            if run_len >= 5:
                score += 3 + (run_len - 5)

    # N2: 2x2 blocks of same color
    for y in range(size - 1):
        for x in range(size - 1):
            c = modules[y][x]
            if c == modules[y][x + 1] == modules[y + 1][x] == modules[y + 1][x + 1]:
                score += 3

    # N3: Finder-like 1:1:3:1:1 patterns preceded/followed by 4 light modules
    pat1 = (True, False, True, True, True, False, True, False, False, False, False)
    pat2 = (False, False, False, False, True, False, True, True, True, False, True)
    for y in range(size):
        row = tuple(modules[y])
        for x in range(size - 10):
            seg = row[x : x + 11]
            if seg == pat1 or seg == pat2:
                score += 40
    for x in range(size):
        col = tuple(modules[y][x] for y in range(size))
        for y in range(size - 10):
            seg = col[y : y + 11]
            if seg == pat1 or seg == pat2:
                score += 40

    # N4: Dark module balance
    dark = sum(1 for row in modules for cell in row if cell)
    total = size * size
    k = abs(dark * 20 - total * 10) // total
    score += k * 10
    return score


def encode_qr_matrix(text: str) -> tuple[int, list[list[bool]]]:
    """Encode UTF-8 text into a QR code boolean matrix (True = dark) using ECC Level M."""
    payload = text.encode("utf-8")
    chosen_version = None
    for version, (ec_per_block, num_blocks) in ECC_M_PARAMS.items():
        total_cw = _total_codewords(version)
        data_cw = total_cw - ec_per_block * num_blocks
        count_bits = 8 if version <= 9 else 16
        required_bits = 4 + count_bits + len(payload) * 8
        if required_bits <= data_cw * 8:
            chosen_version = version
            break
    if chosen_version is None:
        raise ValueError(f"Payload too large for QR versions 1..{max(ECC_M_PARAMS)} ({len(payload)} bytes)")

    ec_per_block, num_blocks = ECC_M_PARAMS[chosen_version]
    total_cw = _total_codewords(chosen_version)
    data_cw = total_cw - ec_per_block * num_blocks
    count_bits = 8 if chosen_version <= 9 else 16

    # Bit stream: Byte mode (0100), length, bytes, terminator, pad to byte, pad codewords
    bits: list[int] = [0, 1, 0, 0]
    for shift in range(count_bits - 1, -1, -1):
        bits.append((len(payload) >> shift) & 1)
    for byte in payload:
        for shift in range(7, -1, -1):
            bits.append((byte >> shift) & 1)
    bits.extend([0] * min(4, data_cw * 8 - len(bits)))
    while len(bits) % 8 != 0:
        bits.append(0)
    data_bytes = bytearray()
    for i in range(0, len(bits), 8):
        val = 0
        for bit in bits[i : i + 8]:
            val = (val << 1) | bit
        data_bytes.append(val)
    pad_cycle = (0xEC, 0x11)
    pad_idx = 0
    while len(data_bytes) < data_cw:
        data_bytes.append(pad_cycle[pad_idx])
        pad_idx ^= 1

    # Split into RS blocks and interleave
    group2_blocks = data_cw % num_blocks
    group1_blocks = num_blocks - group2_blocks
    short_len = data_cw // num_blocks
    data_blocks: list[bytes] = []
    ec_blocks: list[bytes] = []
    offset = 0
    for b in range(num_blocks):
        blen = short_len + (1 if b >= group1_blocks else 0)
        block = bytes(data_bytes[offset : offset + blen])
        offset += blen
        data_blocks.append(block)
        ec_blocks.append(_rs_remainder(block, ec_per_block))

    interleaved = bytearray()
    max_data_len = short_len + (1 if group2_blocks else 0)
    for i in range(max_data_len):
        for block in data_blocks:
            if i < len(block):
                interleaved.append(block[i])
    for i in range(ec_per_block):
        for block in ec_blocks:
            interleaved.append(block[i])

    base_modules, is_func = _make_function_grid(chosen_version)
    size = len(base_modules)

    # Place codeword bits in standard upward/downward zigzag pairs
    bit_index = 0
    total_bits = len(interleaved) * 8
    right = size - 1
    upward = True
    while right >= 1:
        if right == 6:
            right -= 1
        rows = range(size - 1, -1, -1) if upward else range(size)
        for y in rows:
            for dx in (0, 1):
                x = right - dx
                if not is_func[y][x]:
                    dark = False
                    if bit_index < total_bits:
                        dark = ((interleaved[bit_index >> 3] >> (7 - (bit_index & 7))) & 1) != 0
                        bit_index += 1
                    base_modules[y][x] = dark
        right -= 2
        upward = not upward

    # Evaluate all 8 masks and pick the lowest penalty
    best_matrix = None
    best_penalty = None
    for mask in range(8):
        cand = [row[:] for row in base_modules]
        for y in range(size):
            for x in range(size):
                if not is_func[y][x] and _mask_condition(mask, x, y):
                    cand[y][x] = not cand[y][x]
        _apply_format_bits(cand, mask)
        penalty = _penalty_score(cand)
        if best_penalty is None or penalty < best_penalty:
            best_penalty = penalty
            best_matrix = cand

    assert best_matrix is not None
    return chosen_version, best_matrix


def render_svg(matrix: list[list[bool]], *, border: int = 4, scale: int = 8) -> str:
    size = len(matrix)
    dim = (size + border * 2) * scale
    rects: list[str] = [f'<rect width="{dim}" height="{dim}" fill="#ffffff"/>']
    for y, row in enumerate(matrix):
        for x, dark in enumerate(row):
            if dark:
                rects.append(
                    f'<rect x="{(x + border) * scale}" y="{(y + border) * scale}" '
                    f'width="{scale}" height="{scale}" fill="#000000"/>'
                )
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {dim} {dim}" '
        f'width="{dim}" height="{dim}" shape-rendering="crispEdges">'
        + "".join(rects)
        + "</svg>\n"
    )


def _png_chunk(tag: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(tag + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)


def write_png(matrix: list[list[bool]], out_path: Path, *, border: int = 4, scale: int = 10) -> None:
    """Write a crisp 8-bit grayscale PNG using only Python stdlib (no Pillow required)."""
    size = len(matrix)
    dim = (size + border * 2) * scale
    white_row = b"\x00" + bytes([255] * dim)
    raw = bytearray()
    for _ in range(border * scale):
        raw.extend(white_row)
    for row in matrix:
        line = bytearray([0])  # PNG filter type 0 (None)
        line.extend([255] * (border * scale))
        for dark in row:
            line.extend([0 if dark else 255] * scale)
        line.extend([255] * (border * scale))
        for _ in range(scale):
            raw.extend(line)
    for _ in range(border * scale):
        raw.extend(white_row)

    ihdr = struct.pack(">IIBBBBB", dim, dim, 8, 0, 0, 0, 0)
    png_bytes = (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", zlib.compress(bytes(raw), level=9))
        + _png_chunk(b"IEND", b"")
    )
    out_path.write_bytes(png_bytes)


def render_printable_sheet(payload: dict, svg_markup: str, sha256_hex: str, qr_version: int) -> str:
    pretty_json = html.escape(json.dumps(payload, indent=2))
    url = html.escape(payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION"])
    component = html.escape(payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME"])
    checksum = html.escape(payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM"])
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <title>Simple Media Launcher — Provisioning QR Sheet</title>
  <style>
    body {{ font-family: system-ui, sans-serif; max-width: 760px; margin: 24px auto; color: #111; line-height: 1.45; }}
    .qr-box {{ text-align: center; margin: 20px 0; }}
    .qr-box svg {{ max-width: 380px; height: auto; border: 1px solid #ccc; }}
    pre {{ background: #f4f6f8; padding: 12px; overflow-x: auto; font-size: 12px; }}
    .note {{ background: #fff7e0; border-left: 4px solid #c58b00; padding: 10px 14px; }}
  </style>
</head>
<body>
  <h1>Simple Media Launcher — Device Owner Provisioning QR</h1>
  <div class="note">
    <strong>No Wi-Fi credentials are embedded in this QR code.</strong>
    During Android's first-boot setup wizard, tap the welcome screen 6 times in one spot,
    scan this QR code, and select your local Wi-Fi network when Android prompts you.
  </div>
  <div class="qr-box">{svg_markup}</div>
  <h2>Metadata (non-secret)</h2>
  <ul>
    <li><strong>Admin component:</strong> <code>{component}</code></li>
    <li><strong>APK download URL:</strong> <code>{url}</code></li>
    <li><strong>Signature checksum (URL-safe Base64):</strong> <code>{checksum}</code></li>
    <li><strong>Certificate SHA-256 (hex):</strong> <code>{html.escape(sha256_hex)}</code></li>
    <li><strong>QR format:</strong> ISO/IEC 18004 Version {qr_version}, ECC Level M</li>
  </ul>
  <h2>Provisioning JSON</h2>
  <pre>{pretty_json}</pre>
</body>
</html>
"""


def parse_args(argv: Iterable[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Generate a household-independent Android QR provisioning payload and printable sheet."
    )
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--apk", type=Path, help="Path to signed APK (extracts signing certificate SHA-256).")
    src.add_argument("--cert-sha256-hex", help="64-char hex SHA-256 digest of the signing certificate.")
    parser.add_argument("--download-url", required=True, help="HTTPS URL where the signed APK is hosted.")
    parser.add_argument("--component", default=DEFAULT_COMPONENT, help="DeviceAdminReceiver component name.")
    parser.add_argument("--config-version", type=int, default=1, help="Admin extras configVersion integer.")
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=Path("enrollment"),
        help="Output directory (defaults to gitignored enrollment/).",
    )
    parser.add_argument(
        "--allow-http-dev",
        action="store_true",
        help="Allow http:// download URL strictly for local emulator testing.",
    )
    return parser.parse_args(list(argv) if argv is not None else None)


def main(argv: Iterable[str] | None = None) -> int:
    args = parse_args(argv)
    if args.apk is not None:
        cert_der = extract_apk_signing_cert_der(args.apk)
        sha256_hex, checksum_b64 = cert_der_to_checksum(cert_der)
    else:
        sha256_hex, checksum_b64 = hex_digest_to_checksum(args.cert_sha256_hex)

    payload = build_provisioning_payload(
        component=args.component,
        download_url=args.download_url,
        signature_checksum=checksum_b64,
        config_version=args.config_version,
        allow_http_dev=args.allow_http_dev,
    )
    compact_json = json.dumps(payload, separators=(",", ":"), sort_keys=False)
    qr_version, matrix = encode_qr_matrix(compact_json)

    args.output_dir.mkdir(parents=True, exist_ok=True)
    json_path = args.output_dir / "provisioning.json"
    svg_path = args.output_dir / "provisioning-qr.svg"
    png_path = args.output_dir / "provisioning-qr.png"
    sheet_path = args.output_dir / "provisioning-sheet.html"

    json_path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    svg_markup = render_svg(matrix)
    svg_path.write_text(svg_markup, encoding="utf-8")
    write_png(matrix, png_path)
    sheet_path.write_text(
        render_printable_sheet(payload, svg_markup, sha256_hex, qr_version),
        encoding="utf-8",
    )

    print(f"Certificate SHA-256 (hex): {sha256_hex}")
    print(f"Signature checksum (URL-safe Base64): {checksum_b64}")
    print(f"QR version: {qr_version} (ECC M, {len(compact_json)} bytes)")
    print(f"Wrote: {json_path}, {svg_path}, {png_path}, {sheet_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
