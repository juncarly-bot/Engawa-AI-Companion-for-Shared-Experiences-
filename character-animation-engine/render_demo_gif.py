#!/usr/bin/env python3
"""
Render 36-second Co-Viewing Verification GIF (CPU-only, Pillow + NumPy).
Uses Stage 2 embedded WebP assets (`idle` base + `curious` original iris texture)
with the 8-channel continuous rig (emotion, blink, mouth, gaze, brow, ear, hair, body).
"""
import base64
import io
import math
import pathlib
import re
from PIL import Image, ImageDraw, ImageFont

ROOT = pathlib.Path(__file__).resolve().parent
STAGE2_HTML = ROOT.parent / "research" / "character-visual-consistency-lab" / "stage2" / "Engawa-Stage2.html"
OUT_GIF = ROOT / "demo_coviewing_36s.gif"

STYLES = {
    "idle":     [1.00,  0,   0,  0, 1.00,  0,  0,  3,  9,  0, 0.00, 0.00, 0],
    "happy":    [0.00,  0,  -2,  4, 1.00,  0,  0,  5, 11,  0, 0.36, 0.00, 0],
    "curious":  [1.38, -1,  -3,  7, 1.14,  3, -1,  0,  5,  8, 0.14, 0.00, 3],
    "surprise": [1.45,  0,   0,  7, 1.00,  0,  0,  0,  5, 10, 0.08, 0.00, 0],
    "laugh":    [0.00,  0,  -1,  5, 1.00,  0,  0,  5, 12, 13, 0.50, 0.00, 0],
    "pout":     [0.78,  1,   5, -3, 1.07, -3,  1, -8, 10,  0, 0.58, 0.00, 1],
    "tear":     [1.05, -2,  -5,  1, 1.07,  0,  1, -3, 12,  0, 0.70, 0.86, 0],
    "relaxed":  [0.00,  0,   0,  1, 1.00,  0,  0,  3,  9,  0, 0.27, 0.00, 0],
}

DEMO_SCENES = [
    (0.0,  5.0,  "1. Greeting (happy)",    "happy",    0.75, 0.65, (0, 0),   0,  2,  2,  0.4),
    (5.0,  11.0, "2. Watching (curious)",  "curious",  0.95, 0.20, (5, -2),  6, -1,  4,  0.7),
    (11.0, 15.5, "3. Twist (surprise)",    "surprise", 1.00, 0.75, (2, -3), -3, -5, -2,  1.0),
    (15.5, 21.5, "4. Laughing (laugh)",    "laugh",    0.95, 0.85, (-2, 0), -4,  3,  5,  0.6),
    (21.5, 26.5, "5. Teasing (pout)",      "pout",     0.95, 0.70, (-6, 1), -8, -1, -5, -0.7),
    (26.5, 31.5, "6. Moved (tear)",        "tear",     0.90, 0.30, (1, 3),   2,  4,  2, -0.4),
    (31.5, 36.0, "7. Afterglow (relaxed)", "relaxed",  0.85, 0.50, (0, 0),   0,  3,  3,  0.3),
]

SAFE_POLY = [(252,218),(263,211),(273,212),(291,215),(309,225),(326,215),(335,207),(357,205),(371,210),(365,224),(357,233),(354,245),(340,251),(336,263),(317,270),(299,268),(288,260),(285,252),(267,249),(259,238)]
HAIR_POLY_1 = [(249,172),(286,169),(307,185),(314,218),(303,209),(306,222),(286,213),(274,213),(272,194),(272,213),(261,213),(254,218),(250,220)]
HAIR_POLY_2 = [(345,171),(371,173),(365,204),(356,206),(345,208)]


def load_assets():
    html = STAGE2_HTML.read_text(encoding="utf-8")
    pairs = dict(re.findall(r'"?([a-z_]+)"?\s*:\s*"data:image/webp;base64,([A-Za-z0-9+/=]+)"', html))
    idle = Image.open(io.BytesIO(base64.b64decode(pairs["idle"]))).convert("RGBA")
    curious = Image.open(io.BytesIO(base64.b64decode(pairs["curious"]))).convert("RGBA")
    iris_crop = curious.crop((330, 210, 357, 237))
    return idle, iris_crop


def make_mask(polys):
    m = Image.new("L", (512, 512), 0)
    d = ImageDraw.Draw(m)
    for p in polys:
        d.polygon(p, fill=255)
    return m


def clamp(v, lo, hi):
    return lo if v < lo else hi if v > hi else v


def lerp(a, b, t):
    return a + (b - a) * t


def main():
    idle, iris_crop = load_assets()
    hair_mask = make_mask([HAIR_POLY_1, HAIR_POLY_2])
    bg_color = (24, 22, 34, 255)

    fps = 10
    duration = 36.0
    total_frames = int(fps * duration)
    dt = 1.0 / fps

    # Smooth state
    cur_style = list(STYLES["idle"])
    cur_gaze = [0.0, 0.0]
    cur_turn = 0.0
    cur_nod = 0.0
    cur_tilt = 0.0
    cur_ear = 0.0
    cur_mouth = 0.0
    blink_timer = 2.2
    blink_prog = 0.0

    frames = []
    for f in range(total_frames):
        t = f * dt
        seg = next((s for s in DEMO_SCENES if s[0] <= t < s[1]), DEMO_SCENES[-1])
        _, _, label, emo, power, talk_tgt, gaze_tgt, turn_tgt, nod_tgt, tilt_tgt, ear_tgt = seg

        # Smooth interpolation
        tgt_style = [lerp(STYLES["idle"][i], STYLES[emo][i], power) for i in range(13)]
        alpha = 0.28
        for i in range(13):
            cur_style[i] = lerp(cur_style[i], tgt_style[i], alpha)
        cur_gaze[0] = lerp(cur_gaze[0], gaze_tgt[0], 0.25)
        cur_gaze[1] = lerp(cur_gaze[1], gaze_tgt[1], 0.25)
        cur_turn = lerp(cur_turn, turn_tgt, 0.22)
        cur_nod = lerp(cur_nod, nod_tgt, 0.22)
        cur_tilt = lerp(cur_tilt, tilt_tgt, 0.22)
        cur_ear = lerp(cur_ear, ear_tgt, 0.25)

        env = max(0.0, math.sin(t * 13.5) * 0.55 + math.sin(t * 7.3) * 0.45)
        cur_mouth = lerp(cur_mouth, talk_tgt * (0.25 + 0.75 * env), 0.45)

        blink_timer -= dt
        if blink_timer <= 0:
            blink_timer = 2.8 + math.sin(t * 1.7) * 0.7
            blink_prog = 1.0
        if blink_prog > 0:
            blink_prog = max(0.0, blink_prog - dt * 6.0)
        blink_amt = math.sin(blink_prog * math.pi)

        # Compose 512x512 face
        face = idle.copy()
        draw = ImageDraw.Draw(face, "RGBA")
        draw.polygon(SAFE_POLY, fill=(254, 232, 221, 255))
        draw.polygon([(317,202),(319,177),(343,181),(342,199)], fill=(254, 232, 221, 255))

        open_v = cur_style[0] * (1.0 - blink_amt)
        slant, brow_a, brow_l, p_scale = cur_style[1], cur_style[2], cur_style[3], cur_style[4]
        gx = clamp(cur_style[5] + cur_gaze[0] + cur_turn * 0.22, -7.5, 7.5)
        gy = clamp(cur_style[6] + cur_gaze[1] + cur_nod * 0.18, -5.5, 5.5)
        curve, m_w, m_gap, flush, tear, asym = cur_style[7], cur_style[8], cur_style[9], cur_style[10], cur_style[11], cur_style[12]

        fsx = cur_turn * 0.35
        fsy = cur_nod * 0.30
        smile_eye = emo in ("happy", "laugh")

        for d in (1, -1):
            ex = (277 if d == 1 else 343) + fsx
            ey = (227 if d == 1 else 223) + fsy
            # Cheek blush
            if flush > 0.05:
                a_blush = int(flush * 110)
                draw.ellipse((ex - 16, ey + 9, ex + 16, ey + 23), fill=(245, 75, 112, a_blush))
            a = max(0.0, open_v * (1.0 + d * asym * 0.018))
            if a > 0.05:
                ry = max(2.0, 11.0 * a)
                draw.ellipse((ex - 17, ey - ry, ex + 17, ey + ry), fill=(255, 247, 239, 255))
                iw = max(4, int(24 * p_scale))
                ih = max(4, int(26 * p_scale * min(1.0, a * 1.15)))
                ir = iris_crop.resize((iw, ih), Image.Resampling.BILINEAR)
                ix = int(ex + gx - iw / 2)
                iy = int(ey + gy - ih / 2)
                face.alpha_composite(ir, (ix, iy))
                draw.arc((ex - 18, ey - ry - 2, ex + 18, ey + ry), 190, 350, fill=(48, 14, 32, 255), width=4)
            else:
                if smile_eye:
                    draw.arc((ex - 17, ey - 8, ex + 17, ey + 10), 195, 345, fill=(48, 14, 32, 255), width=4)
                else:
                    draw.line((ex - 17, ey + 2, ex + 17, ey + 2), fill=(48, 14, 32, 255), width=4)
            if tear > 0.1:
                draw.ellipse((ex - 14, ey + 7, ex - 2, ey + 13), fill=(255, 255, 255, int(tear * 220)))

            # Brow
            bx = (274 if d == 1 else 340) + fsx * 0.8
            by = 194 - brow_l + d * asym + fsy * 0.7
            draw.line((bx - 16, by - brow_a * 0.5, bx + 16, by + brow_a * 0.5), fill=(72, 32, 50, 255), width=2)

        # Hair bangs overlay with secondary sway
        hair_dx = int(math.sin(t * 1.6) * 2.0 - cur_tilt * 0.25)
        hair_layer = Image.new("RGBA", (512, 512), (0, 0, 0, 0))
        hair_layer.paste(idle, (hair_dx, 0), hair_mask)
        face.alpha_composite(hair_layer)

        # Mouth (independent lip-sync preserving emotion)
        mx = 313 + fsx * 0.9
        my = 253 + fsy * 0.95
        mw = lerp(m_w, 14.0, cur_mouth * 0.72)
        mh = lerp(m_gap, 14.0, cur_mouth)
        if mh > 0.6:
            draw.ellipse((mx - mw, my - mh * 0.55, mx + mw, my + mh * 0.55), fill=(132, 41, 64, 255), outline=(48, 14, 32, 255), width=2)
            draw.ellipse((mx - mw * 0.7, my, mx + mw * 0.7, my + mh * 0.5), fill=(236, 128, 133, 255))
        else:
            draw.arc((mx - mw, my - 6, mx + mw, my + 6), 15 if curve >= 0 else 195, 165 if curve >= 0 else 345, fill=(48, 14, 32, 255), width=2)

        # Body motion (breathing + sway + tilt)
        breath_y = math.sin(t * 2.1) * 2.2
        sway_x = math.sin(t * 0.9) * 2.0
        tilt_deg = cur_tilt + math.sin(t * 0.7) * 0.6
        rotated = face.rotate(-tilt_deg, resample=Image.Resampling.BILINEAR, center=(256, 460))

        frame = Image.new("RGBA", (360, 360), bg_color)
        scaled = rotated.resize((340, 340), Image.Resampling.BILINEAR)
        frame.alpha_composite(scaled, (int(10 + sway_x), int(4 + breath_y)))

        # Compact HUD bar at bottom
        hud = ImageDraw.Draw(frame, "RGBA")
        hud.rectangle((8, 314, 352, 354), fill=(15, 13, 22, 215), outline=(90, 82, 120, 200))
        hud.text((16, 320), f"{label}   [{t:4.1f}s / 36.0s]", fill=(125, 211, 252, 255))
        hud.text((16, 336), f"mouth:{cur_mouth:.2f} blink:{blink_amt:.2f} turn:{cur_turn:+.1f} ear:{cur_ear:+.1f}", fill=(235, 228, 245, 255))

        frames.append(frame.convert("P", palette=Image.Palette.ADAPTIVE, colors=128))

    frames[0].save(
        OUT_GIF,
        save_all=True,
        append_images=frames[1:],
        duration=int(1000 / fps),
        loop=0,
        optimize=True,
    )
    print(f"Saved {OUT_GIF.name}: {len(frames)} frames ({duration:.1f}s @ {fps}fps), {OUT_GIF.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
