#!/usr/bin/env python3
"""Encode captured real-engine frames into MP4/GIF, contact sheets and legacy comparisons (CPU only)."""
from __future__ import annotations

import json
import math
import pathlib
import shutil
import subprocess
import sys

from PIL import Image, ImageDraw, ImageFont

try:
    import imageio_ffmpeg
except Exception:
    imageio_ffmpeg = None

BG = (21, 20, 28)
PANEL = (31, 30, 43)
TEXT = (243, 239, 248)
MUTED = (166, 158, 184)
ACCENT = (125, 211, 252)
FONT_CANDIDATES = [
    "C:/Windows/Fonts/NotoSansJP-VF.ttf",
    "C:/Windows/Fonts/meiryo.ttc",
    "C:/Windows/Fonts/YuGothM.ttc",
    "C:/Windows/Fonts/msgothic.ttc",
]


def font(size: int):
    for path in FONT_CANDIDATES:
        if pathlib.Path(path).is_file():
            try:
                return ImageFont.truetype(path, size)
            except Exception:
                pass
    return ImageFont.load_default()


def ffmpeg_exe() -> str:
    if imageio_ffmpeg is not None:
        exe = imageio_ffmpeg.get_ffmpeg_exe()
        if pathlib.Path(exe).is_file():
            return exe
    found = shutil.which("ffmpeg")
    if found:
        return found
    raise RuntimeError("ffmpeg not found (install imageio-ffmpeg or ffmpeg)")


def run(cmd):
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"command failed: {' '.join(cmd[:3])}...\n{r.stderr[-1500:]}")
    return r


def encode_mp4(frame_dir: pathlib.Path, fps: int, out: pathlib.Path):
    exe = ffmpeg_exe()
    base = [exe, "-y", "-loglevel", "error", "-framerate", str(fps), "-i", str(frame_dir / "f_%05d.jpg")]
    common = ["-pix_fmt", "yuv420p", "-movflags", "+faststart", str(out)]
    try:
        run(base + ["-c:v", "libx264", "-preset", "veryfast", "-crf", "23"] + common)
    except Exception:
        run(base + ["-c:v", "mpeg4", "-q:v", "4"] + common)


def sample_indices(count: int, fps: float, target_fps: float):
    n = max(1, int(math.floor((count / fps) * target_fps)))
    return [min(count - 1, int(round(i * fps / target_fps))) for i in range(n)]


def encode_gif(frame_dir: pathlib.Path, fps: float, out: pathlib.Path, target_fps: float = 8.0, width: int = 320,
               colors: int = 72):
    """Encode frames to a palette-optimized GIF using ffmpeg (much smaller than Pillow full-frame GIFs)."""
    exe = ffmpeg_exe()
    vf = (f"fps={target_fps},scale={width}:-1:flags=lanczos,split[s0][s1];"
          f"[s0]palettegen=max_colors={colors}:stats_mode=diff[p];"
          f"[s1][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle")
    run([exe, "-y", "-loglevel", "error", "-framerate", str(fps), "-i", str(frame_dir / "f_%05d.jpg"),
         "-vf", vf, "-loop", "0", str(out)])


def contact_sheet(frame_dir: pathlib.Path, count: int, fps: float, out: pathlib.Path, events: dict, version="v2"):
    picks = [int(round((i + 0.5) * (count - 1) / 8)) for i in range(8)]
    cell_w, cell_h, label_h, gap = 320, 360, 42, 12
    cols, rows = 4, 2
    header_h = 64
    sheet = Image.new("RGB", (gap + cols * (cell_w + gap), header_h + rows * (cell_h + label_h + gap) + gap), BG)
    d = ImageDraw.Draw(sheet)
    title = f"{events.get('title', '')} — {version} contact sheet ({fps} fps source)"
    d.text((18, 14), title, fill=ACCENT, font=font(24))
    d.text((18, 42), f"actual {'Phase 2 v2' if version=='v2' else 'Phase 1 legacy'} engine canvas (captured in headless Edge) · frames sampled evenly",
           fill=MUTED, font=font(13))
    scenes = events.get("scenes", [])
    f_label = font(16)
    f_small = font(12)
    for k, idx in enumerate(picks):
        t = (idx + 1) / fps
        img = Image.open(frame_dir / f"f_{idx:05d}.jpg").convert("RGB").resize((cell_w, cell_h), Image.Resampling.LANCZOS)
        r, c = divmod(k, cols)
        x = gap + c * (cell_w + gap)
        y = header_h + r * (cell_h + label_h + gap)
        sheet.paste(img, (x, y))
        d.rectangle([x, y + cell_h, x + cell_w, y + cell_h + label_h], fill=PANEL)
        scene = next((s["label"] for s in scenes if s["start"] <= t < s["end"]), "")
        d.text((x + 8, y + cell_h + 4), f"t={t:5.1f}s  frame {idx}", fill=TEXT, font=f_label)
        d.text((x + 8, y + cell_h + 24), scene, fill=ACCENT, font=f_small)
    sheet.save(out)


def compare_sheet(v2_dir, v1_dir, c2, c1, fps2, fps1, out, events):
    # 6 evenly spaced timestamps; top = legacy, bottom = v2
    duration = events["durationSec"]
    picks_t = [duration * (i + 0.5) / 6 for i in range(6)]
    cell_w, cell_h, gap, label_h, header = 300, 338, 10, 30, 56
    sheet = Image.new("RGB", (gap + 6 * (cell_w + gap), header + 2 * (cell_h + label_h + gap) + gap), BG)
    d = ImageDraw.Draw(sheet)
    d.text((16, 12), f"{events['title']} — legacy Phase 1 (top) vs Phase 2 v2 (bottom)", fill=ACCENT, font=font(22))
    f = font(13)
    for col, t in enumerate(picks_t):
        i2 = min(c2 - 1, max(0, int(round(t * fps2 - 1))))
        i1 = min(c1 - 1, max(0, int(round(t * fps1 - 1))))
        x = gap + col * (cell_w + gap)
        for row, (dd, idx, name) in enumerate([(v1_dir, i1, "Phase 1 legacy"), (v2_dir, i2, "Phase 2 v2")]):
            y = header + row * (cell_h + label_h + gap)
            img = Image.open(dd / f"f_{idx:05d}.jpg").convert("RGB").resize((cell_w, cell_h), Image.Resampling.LANCZOS)
            sheet.paste(img, (x, y))
            d.rectangle([x, y + cell_h, x + cell_w, y + cell_h + label_h], fill=PANEL)
            d.text((x + 6, y + cell_h + 7), f"t≈{t:4.1f}s · {name}", fill=TEXT, font=f)
    sheet.save(out)


def encode_compare_video(v2_mp4: pathlib.Path, legacy_mp4: pathlib.Path, out_mp4: pathlib.Path,
                         target_fps: float = 8.0, width: int = 300):
    """Side-by-side comparison MP4: left = legacy Phase 1, right = Phase 2 v2 (real engine renders)."""
    exe = ffmpeg_exe()
    graph = (f"[0:v]fps={target_fps},scale={width}:-1:flags=lanczos[a];"
             f"[1:v]fps={target_fps},scale={width}:-1:flags=lanczos[b];"
             f"[a][b]hstack=inputs=2[v]")
    run([exe, "-y", "-loglevel", "error", "-i", str(legacy_mp4), "-i", str(v2_mp4),
         "-filter_complex", graph, "-map", "[v]", "-c:v", "libx264", "-preset", "veryfast", "-crf", "24",
         "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(out_mp4)])


def main():
    if len(sys.argv) < 3:
        print("usage: encode_demos.py <frames_root> <out_dir> [fps] [legacy_fps]")
        return 2
    frames_root = pathlib.Path(sys.argv[1])
    out_dir = pathlib.Path(sys.argv[2])
    fps = int(sys.argv[3]) if len(sys.argv) > 3 else 24
    legacy_fps = int(sys.argv[4]) if len(sys.argv) > 4 else 12
    out_dir.mkdir(parents=True, exist_ok=True)
    results = {}
    for demo_dir in sorted(p for p in frames_root.iterdir() if p.is_dir()):
        demo_id = demo_dir.name
        v2_dir = demo_dir / "v2"
        v1_dir = demo_dir / "v1"
        c2 = len(list(v2_dir.glob("f_*.jpg"))) if v2_dir.is_dir() else 0
        c1 = len(list(v1_dir.glob("f_*.jpg"))) if v1_dir.is_dir() else 0
        if c2 == 0:
            continue
        events_path = out_dir / f"{demo_id}_events.json"
        events = json.loads(events_path.read_text(encoding="utf-8")) if events_path.exists() else {"title": demo_id, "durationSec": c2 / fps, "scenes": []}
        r = {"v2Frames": c2, "legacyFrames": c1, "files": {}}
        v2_mp4 = out_dir / f"{demo_id}_v2.mp4"
        encode_mp4(v2_dir, fps, v2_mp4)
        r["files"]["v2_mp4"] = {"bytes": v2_mp4.stat().st_size, "path": v2_mp4.name}
        v2_gif = out_dir / f"{demo_id}_v2.gif"
        encode_gif(v2_dir, fps, v2_gif, target_fps=8.0, width=320, colors=72)
        r["files"]["v2_gif"] = {"bytes": v2_gif.stat().st_size, "path": v2_gif.name}
        contact = out_dir / f"{demo_id}_v2_contact.png"
        contact_sheet(v2_dir, c2, fps, contact, events, "v2")
        r["files"]["v2_contact"] = {"bytes": contact.stat().st_size, "path": contact.name}
        if c1 > 0:
            v1_mp4 = out_dir / f"{demo_id}_legacy.mp4"
            encode_mp4(v1_dir, legacy_fps, v1_mp4)
            r["files"]["legacy_mp4"] = {"bytes": v1_mp4.stat().st_size, "path": v1_mp4.name}
            compare_png = out_dir / f"{demo_id}_compare.png"
            compare_sheet(v2_dir, v1_dir, c2, c1, fps, legacy_fps, compare_png, events)
            r["files"]["compare_png"] = {"bytes": compare_png.stat().st_size, "path": compare_png.name}
            compare_mp4 = out_dir / f"{demo_id}_compare.mp4"
            encode_compare_video(v2_mp4, v1_mp4, compare_mp4)
            r["files"]["compare_mp4"] = {"bytes": compare_mp4.stat().st_size, "path": compare_mp4.name}
            # legacy/compare GIFs are intentionally not produced (size); MP4 + compare PNG + v2 GIF cover publicity needs.
        results[demo_id] = r
        print(f"encoded {demo_id}: " + ", ".join(f"{k}={v['bytes']:,}B" for k, v in r["files"].items()))
    (out_dir / "demo_assets_manifest.json").write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
