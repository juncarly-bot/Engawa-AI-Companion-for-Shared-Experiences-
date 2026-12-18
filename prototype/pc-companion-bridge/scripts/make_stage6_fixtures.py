#!/usr/bin/env python3
"""Generate a few deterministic synthetic 128x128 frames using the Stage-6 synthetic
mini-game renderer grammar (self-authored in this repository; NOT commercial game footage).

Purpose: sanity-check the existing Stage-6 ONNX HUD CNN and audio CRNN weights with
on-host ONNX Runtime. Because the renderer grammar is the same one used for training,
the HUD accuracy here is a pipeline/parity sanity check, not a generalization metric.
Requires: Pillow. Usage: python make_stage6_fixtures.py --out ../../tests/fixtures/stage6_synthetic
"""
from __future__ import annotations
import argparse, json
from pathlib import Path
from PIL import Image, ImageDraw

W = H = 128
EVENTS = ["none", "damage", "heal", "item_get", "victory", "defeat", "combat_start", "combat_end"]
STYLES = {
    "rpg": {"bg": (18, 42, 28), "ground": (34, 70, 40), "accent": (190, 160, 80), "hud": "top_left", "font_col": (240, 230, 190), "scene": "field"},
    "strategy": {"bg": (35, 48, 70), "ground": (70, 90, 60), "accent": (220, 190, 100), "hud": "top_bar", "font_col": (235, 235, 220), "scene": "map"},
    "action": {"bg": (70, 30, 40), "ground": (40, 40, 50), "accent": (240, 110, 60), "hud": "top_center", "font_col": (250, 240, 230), "scene": "sidescroll"},
    "puzzle": {"bg": (235, 225, 245), "ground": (180, 200, 235), "accent": (120, 80, 180), "hud": "top_only", "font_col": (40, 30, 60), "scene": "grid"},
    "simulation": {"bg": (170, 205, 225), "ground": (120, 160, 90), "accent": (240, 160, 70), "hud": "left_stack", "font_col": (30, 40, 50), "scene": "city"},
    "platformer": {"bg": (120, 195, 245), "ground": (110, 80, 50), "accent": (250, 220, 70), "hud": "corners", "font_col": (30, 30, 40), "scene": "platform"},
}


def bar(d, x, y, w, h, frac, col, outline=(20, 20, 20)):
    frac = max(0.0, min(1.0, float(frac)))
    d.rectangle([x, y, x + w, y + h], fill=(45, 45, 50), outline=outline)
    d.rectangle([x + 1, y + 1, x + max(1, int((w - 2) * frac)), y + h - 1], fill=col)


def render(style_name, st):
    style = STYLES[style_name]
    bg = style["bg"]
    img = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(img)
    sc = style["scene"]
    if sc == "field":
        d.rectangle([0, 78, W, H], fill=style["ground"])
        for i in range(4):
            d.ellipse([18 + i * 30, 66, 32 + i * 30, 82], fill=(25, 80, 55))
    elif sc == "map":
        for gx in range(0, W, 16):
            for gy in range(18, 102, 16):
                c = tuple(min(255, bg[k] + ((gx + gy) // 16 % 3) * 8) for k in range(3))
                d.rectangle([gx, gy, gx + 15, gy + 15], fill=c, outline=(45, 60, 60))
        for i in range(3):
            d.rectangle([20 + i * 24, 40 + i * 10, 30 + i * 24, 52 + i * 10], fill=style["accent"])
        d.rectangle([100, 88, 124, 108], fill=(20, 30, 45), outline=(200, 200, 200))
        d.ellipse([108, 96, 114, 102], fill=(240, 80, 80))
    elif sc == "sidescroll":
        for i in range(5):
            d.rectangle([10 + i * 34, 30 + (i % 2) * 6, 32 + i * 34, 84], fill=(50, 35, 50))
        d.rectangle([0, 88, W, H], fill=style["ground"])
        d.polygon([(10, 102), (28, 88), (46, 102)], fill=style["accent"])
    elif sc == "grid":
        cols = [(250, 180, 190), (190, 220, 250), (220, 250, 190), (250, 240, 170)]
        for gy in range(4):
            for gx in range(4):
                d.rectangle([14 + gx * 25, 42 + gy * 18, 34 + gx * 25, 56 + gy * 18], fill=cols[(gx + gy) % 4], outline=(120, 100, 150))
    elif sc == "city":
        d.rectangle([0, 84, W, H], fill=style["ground"])
        for i in range(6):
            x = 8 + i * 19
            hh = 20 + (i * 13) % 36
            d.rectangle([x, 84 - hh, x + 14, 84], fill=(150 + i * 8, 140 + i * 5, 150), outline=(90, 90, 100))
            for wy in range(84 - hh + 4, 80, 8):
                if (wy + i) % 3:
                    d.rectangle([x + 3, wy, x + 6, wy + 3], fill=(250, 230, 140))
        d.line([0, 100, W, 92], fill=(80, 80, 80), width=3)
    else:
        d.rectangle([0, 100, W, H], fill=style["ground"])
        for i in range(4):
            d.rectangle([i * 36, 72 + (i % 2) * 12, i * 36 + 26, 78 + (i % 2) * 12], fill=(140, 90, 50))
        for i in range(3):
            d.ellipse([24 + i * 38, 54 + (i % 2) * 10, 32 + i * 38, 62 + (i % 2) * 10], fill=style["accent"])
    ax, ay = 34 + int(st["progress"] * 0.55), 88
    d.ellipse([ax, ay - 12, ax + 10, ay], fill=(240, 200, 160))
    if st["has_enemy"]:
        ex = 88 if style_name != "platformer" else 96
        d.rectangle([ex, ay - 13, ex + 12, ay], fill=(200, 60, 70))
        d.rectangle([ex + 2, ay - 17, ex + 10, ay - 13], fill=(240, 240, 240))
    if st["item_count"] > 0:
        d.rectangle([64, 26, 70, 32], fill=(250, 220, 60), outline=(60, 60, 60))
    layout = style["hud"]
    col = style["font_col"]
    if layout == "top_left":
        hx, hy, bw = 6, 6, 44
        bar(d, hx, hy, bw, 6, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, hx, hy + 9, bw, 5, st["mp"] / 100, (70, 130, 235))
        bar(d, hx, hy + 17, bw, 5, st["resource"] / 100, (235, 200, 50))
        d.text((hx, hy + 25), f"{st['score']:04d}", fill=col)
    elif layout == "top_bar":
        bar(d, 6, 4, 50, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, 60, 4, 30, 5, st["mp"] / 100, (70, 130, 235))
        bar(d, 94, 4, 28, 5, st["resource"] / 100, (235, 200, 50))
        d.text((8, 12), f"{st['score']:04d}", fill=col)
    elif layout == "top_center":
        bar(d, 34, 4, 60, 6, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, 34, 12, 36, 4, st["mp"] / 100, (70, 130, 235))
        bar(d, 72, 12, 22, 4, st["resource"] / 100, (235, 200, 50))
        d.text((92, 18), f"{st['score']:04d}", fill=col)
    elif layout == "top_only":
        bar(d, 8, 5, 48, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, 60, 5, 28, 5, st["mp"] / 100, (70, 130, 235))
        bar(d, 92, 5, 28, 5, st["resource"] / 100, (235, 200, 50))
        d.text((8, 13), f"{st['score']:04d}", fill=col)
    elif layout == "left_stack":
        bar(d, 5, 6, 46, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, 5, 13, 46, 4, st["mp"] / 100, (70, 130, 235))
        bar(d, 5, 19, 46, 4, st["resource"] / 100, (235, 200, 50))
        d.text((5, 26), f"{st['score']:04d}", fill=col)
    else:
        bar(d, 5, 5, 40, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60))
        bar(d, 5, 12, 26, 4, st["mp"] / 100, (70, 130, 235))
        bar(d, 5, 18, 26, 4, st["resource"] / 100, (235, 200, 50))
        d.text((86, 5), f"{st['score']:04d}", fill=col)
    bar(d, 24, 120, 80, 5, st["progress"] / 100, (200, 120, 240), outline=(240, 240, 240))
    if st["danger"]:
        d.polygon([(116, 30), (124, 42), (108, 42)], fill=(240, 40, 40), outline=(255, 255, 255))
    ev = st["event"]
    if ev == "damage":
        d.rectangle([0, 0, W - 1, H - 1], outline=(255, 50, 50), width=4)
    elif ev == "heal":
        d.rectangle([0, 0, W - 1, H - 1], outline=(60, 230, 100), width=3)
        d.text((68, 104), "+", fill=(60, 230, 100))
    elif ev == "item_get":
        d.rectangle([0, 0, W - 1, H - 1], outline=(250, 230, 60), width=3)
        d.text((100, 108), "ITEM", fill=(250, 230, 60))
    elif ev == "victory":
        d.rectangle([24, 46, 104, 82], fill=(250, 220, 60), outline=(50, 50, 50))
        d.text((46, 58), "WIN", fill=(20, 20, 20))
    elif ev == "defeat":
        d.rectangle([20, 46, 108, 82], fill=(20, 20, 25), outline=(120, 120, 120))
        d.text((42, 58), "LOSE", fill=(220, 60, 60))
    elif ev == "combat_start":
        d.rectangle([0, 0, W - 1, H - 1], outline=(255, 120, 40), width=3)
        d.text((92, 100), "!", fill=(255, 120, 40))
    elif ev == "combat_end":
        d.text((92, 100), "OK", fill=(160, 230, 160))
    return img


# Hand-written fixture states spanning the six renderer styles and several event overlays.
CASES = [
    ("rpg",        {"hp": 78, "mp": 64, "resource": 52, "score": 120,  "progress": 25.0, "item_count": 0, "has_enemy": 0, "danger": 0, "event": "none"}),
    ("rpg",        {"hp": 18, "mp": 41, "resource": 12, "score": 845,  "progress": 55.0, "item_count": 2, "has_enemy": 1, "danger": 1, "event": "damage"}),
    ("strategy",   {"hp": 92, "mp": 55, "resource": 70, "score": 310,  "progress": 10.0, "item_count": 1, "has_enemy": 1, "danger": 0, "event": "combat_start"}),
    ("strategy",   {"hp": 26, "mp": 80, "resource": 22, "score": 990,  "progress": 65.0, "item_count": 3, "has_enemy": 0, "danger": 1, "event": "victory"}),
    ("action",     {"hp": 66, "mp": 34, "resource": 88, "score": 455,  "progress": 35.0, "item_count": 1, "has_enemy": 1, "danger": 1, "event": "combat_end"}),
    ("action",     {"hp": 40, "mp": 28, "resource": 64, "score": 1500, "progress": 80.0, "item_count": 4, "has_enemy": 1, "danger": 0, "event": "item_get"}),
    ("puzzle",     {"hp": 88, "mp": 90, "resource": 50, "score": 60,   "progress": 45.0, "item_count": 0, "has_enemy": 0, "danger": 0, "event": "none"}),
    ("puzzle",     {"hp": 54, "mp": 48, "resource": 76, "score": 720,  "progress": 90.0, "item_count": 2, "has_enemy": 0, "danger": 0, "event": "heal"}),
    ("simulation", {"hp": 84, "mp": 62, "resource": 36, "score": 220,  "progress": 20.0, "item_count": 1, "has_enemy": 0, "danger": 0, "event": "none"}),
    ("simulation", {"hp": 22, "mp": 74, "resource": 18, "score": 1240, "progress": 72.0, "item_count": 5, "has_enemy": 1, "danger": 1, "event": "defeat"}),
    ("platformer", {"hp": 72, "mp": 58, "resource": 80, "score": 480,  "progress": 30.0, "item_count": 2, "has_enemy": 0, "danger": 0, "event": "item_get"}),
    ("platformer", {"hp": 30, "mp": 44, "resource": 40, "score": 1680, "progress": 60.0, "item_count": 3, "has_enemy": 1, "danger": 1, "event": "combat_start"}),
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    args = ap.parse_args()
    out: Path = args.out
    out.mkdir(parents=True, exist_ok=True)
    manifest = {"note": "Self-authored Stage-6 synthetic renderer samples (same grammar as training). Sanity/parity fixtures only; not commercial game footage and not a generalization benchmark.",
                "source": "research/real-world-cognition-lab/stage6/gpu/s6_game.py renderer grammar", "image_size": [W, H], "events": EVENTS, "samples": []}
    for i, (style, st) in enumerate(CASES):
        img = render(style, st)
        name = f"hud_{i:02d}_{style}_{st['event']}.png"
        img.save(out / name)
        manifest["samples"].append({"file": name, "style": style, "frame_index": i,
                                    "label": {k: st[k] for k in ("hp", "mp", "resource", "score", "progress", "item_count", "danger", "event")}})
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {len(CASES)} fixtures to {out}")


if __name__ == "__main__":
    main()
