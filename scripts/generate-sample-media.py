#!/usr/bin/env python3
"""Generate tiny, synthetic offline test media fixtures for emulator validation.

Writes into gitignored .local/sample-media/ by default. Never uses personal or copyrighted media.
Generates smooth, non-flashing animated H.264/AAC MP4 clips, valid PNG/JPEG images, nested
subfolders, deliberately corrupt files, and an unrelated DCIM file to test collection isolation.
"""

from __future__ import annotations

import argparse
import math
import shutil
import subprocess
import sys
from pathlib import Path
from PIL import Image, ImageDraw


def make_image(path: Path, bg: tuple[int, int, int], label: str, fmt: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    img = Image.new("RGB", (800, 500), bg)
    draw = ImageDraw.Draw(img)
    draw.rectangle([40, 40, 760, 460], outline=(255, 255, 255), width=6)
    draw.ellipse([300, 150, 500, 350], fill=(255, 220, 120), outline=(255, 255, 255), width=4)
    draw.text((70, 70), label, fill=(255, 255, 255))
    img.save(path, format=fmt)


def make_smooth_mp4(
    path: Path,
    *,
    title: str,
    sky_color: tuple[int, int, int],
    hill_color: tuple[int, int, int],
    accent_color: tuple[int, int, int],
    duration_sec: int,
    freq_hz: int,
) -> None:
    """Render a smooth 24fps animated synthetic MP4 (no blinking testsrc calibration boxes)."""
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is required to generate synthetic H.264/AAC MP4 fixtures")
    path.parent.mkdir(parents=True, exist_ok=True)

    width, height, fps = 640, 360, 24
    total_frames = duration_sec * fps

    cmd = [
        ffmpeg,
        "-y",
        "-loglevel",
        "error",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgb24",
        "-s",
        f"{width}x{height}",
        "-r",
        str(fps),
        "-i",
        "-",
        "-f",
        "lavfi",
        "-i",
        f"sine=frequency={freq_hz}:duration={duration_sec}:sample_rate=44100",
        "-c:v",
        "libx264",
        "-profile:v",
        "baseline",
        "-pix_fmt",
        "yuv420p",
        "-c:a",
        "aac",
        "-b:a",
        "64k",
        "-movflags",
        "+faststart",
        str(path),
    ]

    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    assert proc.stdin is not None
    try:
        for frame_idx in range(total_frames):
            t = frame_idx / fps
            frac = frame_idx / max(total_frames - 1, 1)
            img = Image.new("RGB", (width, height), sky_color)
            draw = ImageDraw.Draw(img)

            # Smooth drifting sun/orb across the sky
            orb_x = int(90 + frac * (width - 180))
            orb_y = int(115 - 35 * math.sin(frac * math.pi))
            draw.ellipse([orb_x - 36, orb_y - 36, orb_x + 36, orb_y + 36], fill=accent_color)

            # Calm drifting cloud
            cloud_x = int(((frame_idx * 2) % (width + 180)) - 90)
            draw.rounded_rectangle([cloud_x, 60, cloud_x + 120, 96], radius=18, fill=(235, 242, 250))

            # Rolling hills
            draw.ellipse([-80, 220, 420, 440], fill=hill_color)
            darker_hill = tuple(max(0, c - 20) for c in hill_color)
            draw.ellipse([240, 200, 740, 450], fill=darker_hill)

            # Subtle progress bar + smooth title/clock (no flashing)
            bar_w = int((width - 80) * frac)
            draw.rectangle([40, height - 34, width - 40, height - 22], outline=(220, 230, 240), width=2)
            if bar_w > 0:
                draw.rectangle([42, height - 32, 42 + bar_w, height - 24], fill=accent_color)
            draw.text((40, 22), f"{title}   {int(t):02d}s / {duration_sec:02d}s", fill=(255, 255, 255))

            proc.stdin.write(img.tobytes())
    finally:
        proc.stdin.close()
    rc = proc.wait()
    if rc != 0:
        raise RuntimeError(f"ffmpeg failed with exit code {rc} for {path}")


def make_audio_m4a(path: Path, *, duration_sec: int, freq_hz: int) -> None:
    """Render a synthetic AAC .m4a audio clip for Pictures audio playback testing."""
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg is required to generate synthetic AAC .m4a fixtures")
    path.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        ffmpeg,
        "-y",
        "-loglevel",
        "error",
        "-f",
        "lavfi",
        "-i",
        f"sine=frequency={freq_hz}:duration={duration_sec}:sample_rate=44100",
        "-c:a",
        "aac",
        "-b:a",
        "64k",
        str(path),
    ]
    rc = subprocess.run(cmd).returncode
    if rc != 0:
        raise RuntimeError(f"ffmpeg failed with exit code {rc} for {path}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate synthetic M1 media test fixtures.")
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=Path(".local/sample-media"),
        help="Output folder (defaults to gitignored .local/sample-media).",
    )
    args = parser.parse_args()
    root = args.output_dir
    if root.exists():
        shutil.rmtree(root)

    # Smooth, non-flashing animated H.264/AAC MP4 videos in separate Movies and YouTube folders
    make_smooth_mp4(
        root / "Movies" / "Sample_Adventure.mp4",
        title="Sample Adventure (Movies)",
        sky_color=(23, 94, 168),
        hill_color=(40, 118, 76),
        accent_color=(255, 214, 102),
        duration_sec=15,
        freq_hz=440,
    )
    make_smooth_mp4(
        root / "Movies" / "Family" / "Park_Day.mp4",
        title="Park Day (Movies / Family)",
        sky_color=(42, 123, 145),
        hill_color=(52, 134, 82),
        accent_color=(255, 230, 140),
        duration_sec=12,
        freq_hz=523,
    )
    make_smooth_mp4(
        root / "YouTube" / "Curated_Nature.mp4",
        title="Curated Nature (YouTube)",
        sky_color=(128, 48, 66),
        hill_color=(46, 98, 72),
        accent_color=(255, 198, 112),
        duration_sec=15,
        freq_hz=659,
    )

    # Deliberately corrupt MP4 to verify graceful playback error handling
    corrupt_vid = root / "Movies" / "Broken_Video.mp4"
    corrupt_vid.write_bytes(b"NOT_A_VALID_MP4_HEADER_1234567890" * 16)

    # Valid PNG and JPEG photos (including subfolder)
    make_image(root / "Pictures" / "Alpha_Landscape.png", (28, 92, 138), "Alpha Landscape (Synthetic)", "PNG")
    make_image(root / "Pictures" / "Beta_Sunset.jpg", (166, 72, 48), "Beta Sunset (Synthetic)", "JPEG")
    make_image(root / "Pictures" / "Trips" / "Mountain_View.jpg", (40, 100, 65), "Mountain View (Synthetic)", "JPEG")

    # Camera video (.mov), Live Photo pair (still + 2s .mov companion), and audio clip (.m4a) in Pictures
    make_smooth_mp4(
        root / "Pictures" / "Camera_Clip.mov",
        title="Camera Clip (Pictures)",
        sky_color=(48, 88, 148),
        hill_color=(58, 128, 86),
        accent_color=(255, 224, 128),
        duration_sec=6,
        freq_hz=494,
    )
    make_image(root / "Pictures" / "Live_Shot.jpg", (92, 64, 136), "Live Shot (Synthetic)", "JPEG")
    make_smooth_mp4(
        root / "Pictures" / "Live_Shot.mov",
        title="Live Shot Companion",
        sky_color=(92, 64, 136),
        hill_color=(64, 96, 76),
        accent_color=(255, 220, 120),
        duration_sec=2,
        freq_hz=587,
    )
    make_audio_m4a(root / "Pictures" / "Voice_Memo.m4a", duration_sec=4, freq_hz=392)

    # Deliberately corrupt JPEG to verify graceful photo error handling
    corrupt_img = root / "Pictures" / "Corrupt_Photo.jpg"
    corrupt_img.write_bytes(b"\xff\xd8\xff\xe0CORRUPT_JPEG_DATA" * 8)

    # Unrelated folder that must NEVER be exposed by Movies, Pictures, or YouTube
    make_image(root / "DCIM" / "Private_Internal.jpg", (90, 90, 90), "Unrelated DCIM (Must Be Excluded)", "JPEG")

    files = sorted(p.relative_to(root).as_posix() for p in root.rglob("*") if p.is_file())
    print(f"Generated {len(files)} synthetic fixtures under {root}:")
    for rel in files:
        print(f"  - {rel}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
