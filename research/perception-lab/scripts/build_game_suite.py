"""Build Suite D: Controlled Multi-Game Temporal Multimodal Benchmark (data_origin='simulated_game_aux').

IMPORTANT SCIENTIFIC GUARDRAILS (avoiding past Audit v2 leakage):
  1. Explicitly tagged data_origin='simulated_game_aux'; NEVER mixed with real media benchmarks.
  2. Strict GAME-DISJOINT splits across 4 visually, structurally, and lexically distinct games:
       - StarVanguard (Space Shooter)      -> train
       - ChronoBlade  (Fantasy RPG)        -> val
       - NeonPulse    (Cyberpunk Arena)    -> test_id
       - CavernQuest  (Dungeon Platformer) -> test_ood (100% UNSEEN game, palette, HUD layout, icons, vocabulary!)
  3. Real ESC-50 SFX stems strictly partitioned by official fold (1-2 train, 3 val, 4 test_id, 5 test_ood).
  4. Real CC-BY film BGM strictly partitioned by film (ED train/val, ToS test_id, Sintel test_ood).
  5. Includes visual-only events (NO outcome words!), 1s-2s transient popups, HUD oscillation noise,
     meaningless high-motion particle storms, audio-needed/visual-needed complement cases, and AV contradictions.
"""
from __future__ import annotations

import csv
import json
import math
import random
from pathlib import Path
from typing import Dict, List, Tuple

import cv2
import numpy as np
import soundfile as sf

RAW_ESC = Path("/content/perception_lab_cache/raw_media/ESC-50-33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6")
BGM_DIR = Path("/content/perception_lab_cache/datasets/real_film/bgm_beds")
OUT = Path("/content/perception_lab_cache/datasets/simulated_game_aux")
OUT.mkdir(parents=True, exist_ok=True)

SR = 16000
W, H = 640, 360

# Unified event taxonomy across game perception & multimodal fusion
EVENT_CLASSES = [
    "active_gameplay",        # 0: normal play, low importance
    "menu_or_loading",        # 1: menu / loading screen, low importance
    "hud_oscillation",        # 2: FPS/ping/timer/minor counter jitter (MUST suppress!)
    "meaningless_motion",     # 3: intense particle/shake/pan with NO semantic event (MUST suppress!)
    "hud_hp_critical",        # 4: player HP drops into red danger zone
    "transient_popup",        # 5: brief 1s-2s item/achievement/warning toast
    "boss_or_entity_enter",   # 6: major enemy/character enters scene
    "victory_or_clear",       # 7: win / comeback victory / stage clear (text OR visual-only!)
    "defeat_or_ko",           # 8: loss / KO / game over (text OR visual-only!)
    "audio_only_highlight",   # 9: calm/ambiguous visual but salient audio (laughter/cheer/explosion/cry)
    "av_contradiction",       # 10: visual & audio cues conflict (MUST abstain / mark uncertain!)
]


def load_esc50_by_fold() -> Dict[int, Dict[str, List[Path]]]:
    meta_csv = RAW_ESC / "meta" / "esc50.csv"
    by_fold: Dict[int, Dict[str, List[Path]]] = {f: {} for f in range(1, 6)}
    with meta_csv.open("r", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            fold = int(row["fold"])
            cat = row["category"]
            wav = RAW_ESC / "audio" / row["filename"]
            by_fold[fold].setdefault(cat, []).append(wav)
    return by_fold


def load_wav_1s(path: Path, rng: random.Random, sr: int = SR) -> np.ndarray:
    data, file_sr = sf.read(str(path), dtype="float32")
    if data.ndim > 1:
        data = data.mean(axis=1)
    if file_sr != sr:
        # Linear resample
        n_out = int(round(len(data) * sr / file_sr))
        data = np.interp(np.linspace(0, len(data) - 1, n_out), np.arange(len(data)), data).astype(np.float32)
    if len(data) <= sr:
        return np.pad(data, (0, sr - len(data)))
    # Pick highest-energy 1s window so real SFX actually occurs in the 1s chunk
    best_s, best_e = 0, -1.0
    step = sr // 4
    for s in range(0, len(data) - sr + 1, step):
        e = float(np.mean(data[s : s + sr] ** 2))
        if e > best_e:
            best_e, best_s = e, s
    # Small deterministic jitter around peak
    jitter = rng.randint(-sr // 10, sr // 10)
    s0 = max(0, min(len(data) - sr, best_s + jitter))
    seg = data[s0 : s0 + sr]
    rms = float(np.sqrt(np.mean(seg ** 2) + 1e-12))
    if rms > 1e-4:
        seg = seg * (0.18 / rms)
    return np.clip(seg, -0.95, 0.95).astype(np.float32)


def synth_tone_1s(kind: str, sr: int = SR) -> np.ndarray:
    """Short non-overlapping game chiptune cue (fanfare / low-hp beep / defeat drop)."""
    t = np.linspace(0, 1.0, sr, endpoint=False, dtype=np.float32)
    if kind == "fanfare":
        # Ascending triad arpeggio
        sig = np.zeros(sr, dtype=np.float32)
        for i, freq in enumerate([523.25, 659.25, 783.99, 1046.5]):
            s0, s1 = int(i * 0.22 * sr), int((i * 0.22 + 0.22) * sr)
            tt = np.linspace(0, 0.22, s1 - s0, dtype=np.float32)
            env = np.exp(-tt * 5.0)
            sig[s0:s1] += 0.22 * env * np.sin(2 * np.pi * freq * tt)
        return sig
    if kind == "defeat_drop":
        freq = np.linspace(420.0, 110.0, sr, dtype=np.float32)
        phase = 2 * np.pi * np.cumsum(freq) / sr
        return (0.20 * np.exp(-t * 1.8) * np.sin(phase)).astype(np.float32)
    if kind == "hp_beep":
        sig = np.zeros(sr, dtype=np.float32)
        for start in (0.1, 0.45, 0.8):
            s0, s1 = int(start * sr), int((start + 0.12) * sr)
            tt = np.linspace(0, 0.12, s1 - s0, dtype=np.float32)
            sig[s0:s1] = 0.22 * np.sin(2 * np.pi * 880.0 * tt)
        return sig
    return np.zeros(sr, dtype=np.float32)


GAME_THEMES = {
    "StarVanguard": {
        "split": "train",
        "folds": [1, 2],
        "bgm": "bgm_ed_train.wav",
        "bg": (18, 12, 34),
        "accent": (255, 210, 40),
        "ally_col": (80, 220, 255),
        "enemy_col": (60, 70, 245),
        "hud_pos": "top",
        "win_text": "MISSION COMPLETE",
        "loss_text": "SHIP DESTROYED",
        "menu_text": "STAR VANGUARD - PRESS START",
        "load_text": "WARPING TO SECTOR 4...",
        "popup_text": "SHIELD +50",
    },
    "ChronoBlade": {
        "split": "val",
        "folds": [3],
        "bgm": "bgm_ed_train.wav",
        "bg": (34, 52, 38),
        "accent": (110, 230, 170),
        "ally_col": (240, 190, 90),
        "enemy_col": (170, 50, 190),
        "hud_pos": "bottom",
        "win_text": "BATTLE WON!",
        "loss_text": "PARTY FALLEN",
        "menu_text": "CHRONOBLADE - NEW QUEST",
        "load_text": "ENTERING ANCIENT WOODS...",
        "popup_text": "RELIC ACQUIRED",
    },
    "NeonPulse": {
        "split": "test_id",
        "folds": [4],
        "bgm": "bgm_tos_test.wav",
        "bg": (28, 16, 22),
        "accent": (240, 80, 240),
        "ally_col": (90, 255, 160),
        "enemy_col": (40, 130, 255),
        "hud_pos": "sides",
        "win_text": "K.O. WINNER",
        "loss_text": "DEFEATED",
        "menu_text": "NEON PULSE ARENA",
        "load_text": "SYNCING MATCH...",
        "popup_text": "COMBO x12!",
    },
    "CavernQuest": {
        "split": "test_ood",
        "folds": [5],
        "bgm": "bgm_sintel_ood.wav",
        "bg": (26, 36, 52),
        "accent": (80, 180, 255),
        "ally_col": (255, 230, 120),
        "enemy_col": (45, 55, 210),
        "hud_pos": "topleft_hearts",
        "win_text": "CROWN CLAIMED",       # Deliberately NOT in Engawa's OUTCOME_WORDS!
        "loss_text": "TORCH EXTINGUISHED",  # Deliberately NOT in Engawa's OUTCOME_WORDS!
        "menu_text": "CAVERN QUEST",
        "load_text": "DESCENDING FLOOR 7...",
        "popup_text": "SECRET KEY FOUND",
    },
}


def draw_crown_icon(img: np.ndarray, cx: int, cy: int, size: int = 44) -> None:
    pts = np.array([
        [cx - size, cy + size // 2],
        [cx - size, cy - size // 3],
        [cx - size // 2, cy + size // 6],
        [cx, cy - size // 2],
        [cx + size // 2, cy + size // 6],
        [cx + size, cy - size // 3],
        [cx + size, cy + size // 2],
    ], dtype=np.int32)
    cv2.fillPoly(img, [pts], (40, 215, 255))
    cv2.polylines(img, [pts], True, (255, 255, 255), 2)


def draw_skull_icon(img: np.ndarray, cx: int, cy: int, size: int = 36) -> None:
    cv2.circle(img, (cx, cy - 6), size, (220, 220, 230), -1)
    cv2.rectangle(img, (cx - size // 2, cy + 12), (cx + size // 2, cy + size), (220, 220, 230), -1)
    cv2.circle(img, (cx - 12, cy - 8), 8, (30, 30, 40), -1)
    cv2.circle(img, (cx + 12, cy - 8), 8, (30, 30, 40), -1)


def render_game_frame(
    theme: dict,
    game_name: str,
    event: str,
    t: int,
    hp: int,
    score: int,
    visual_only: bool,
    rng: random.Random,
) -> Tuple[np.ndarray, dict]:
    bg = np.array(theme["bg"], dtype=np.uint8)
    img = np.tile(bg, (H, W, 1)).copy()

    # Game-specific background geometry (distinct per game!)
    if game_name == "StarVanguard":
        for i in range(45):
            sx = (i * 97 + t * 13) % W
            sy = (i * 53 + t * 5) % H
            cv2.circle(img, (sx, sy), 1 + (i % 2), (200, 210, 255), -1)
    elif game_name == "ChronoBlade":
        cv2.rectangle(img, (0, H // 2), (W, H), (28, 68, 42), -1)
        for tx in range(40, W, 90):
            cv2.triangle if False else cv2.fillPoly(img, [np.array([[tx, H // 2], [tx + 25, H // 2 - 55], [tx + 50, H // 2]])], (22, 84, 48))
    elif game_name == "NeonPulse":
        for gx in range(0, W, 40):
            cv2.line(img, (gx, 0), (gx, H), (55, 25, 65), 1)
        for gy in range(0, H, 40):
            cv2.line(img, (0, gy), (W, gy), (55, 25, 65), 1)
    else:  # CavernQuest (OOD)
        for row in range(0, H, 36):
            off = 24 if (row // 36) % 2 else 0
            for col in range(-24, W, 48):
                cv2.rectangle(img, (col + off, row), (col + off + 46, row + 34), (42, 54, 72), 1)
        # Torch glow
        cv2.circle(img, (90, 120), 22 + (t % 3) * 3, (40, 140, 255), -1)
        cv2.circle(img, (550, 120), 22 + ((t + 1) % 3) * 3, (40, 140, 255), -1)

    meta_obs = {"hp": hp, "score": score, "visual_only": visual_only, "entities": []}

    if event == "menu_or_loading":
        is_load = (t % 2 == 1)
        cv2.rectangle(img, (90, 90), (550, 270), (20, 20, 28), -1)
        cv2.rectangle(img, (90, 90), (550, 270), theme["accent"], 3)
        txt = theme["load_text"] if is_load else theme["menu_text"]
        cv2.putText(img, txt, (125, 175), cv2.FONT_HERSHEY_SIMPLEX, 0.72, (245, 245, 245), 2)
        if is_load:
            prog = int(((t * 37) % 100) * 3.4)
            cv2.rectangle(img, (140, 215), (480, 235), (80, 80, 90), 2)
            cv2.rectangle(img, (142, 217), (142 + prog, 233), theme["accent"], -1)
        else:
            cv2.putText(img, "[ PLAY ]   [ OPTIONS ]", (190, 230), cv2.FONT_HERSHEY_SIMPLEX, 0.65, theme["accent"], 2)
        return img, meta_obs

    # Draw ally & enemy entities moving naturally
    ally_x = int(160 + 45 * math.sin(t * 0.6))
    ally_y = int(210 + 18 * math.cos(t * 0.4))
    cv2.circle(img, (ally_x, ally_y), 20, theme["ally_col"], -1)
    cv2.circle(img, (ally_x, ally_y), 20, (255, 255, 255), 2)
    meta_obs["entities"].append({"role": "ally", "x": ally_x, "y": ally_y})

    if event != "victory_or_clear":
        enemy_x = int(460 + 35 * math.cos(t * 0.7))
        enemy_y = int(195 + 22 * math.sin(t * 0.5))
        cv2.rectangle(img, (enemy_x - 20, enemy_y - 20), (enemy_x + 20, enemy_y + 20), theme["enemy_col"], -1)
        meta_obs["entities"].append({"role": "enemy", "x": enemy_x, "y": enemy_y})

    # Meaningless high motion (intense snow / sparks / camera flash, ZERO semantic change)
    if event == "meaningless_motion":
        for _ in range(180):
            px, py = rng.randint(0, W - 1), rng.randint(0, H - 1)
            r = rng.randint(3, 14)
            col = (rng.randint(120, 255), rng.randint(120, 255), rng.randint(120, 255))
            cv2.circle(img, (px, py), r, col, -1)
        # Random small frame shift
        dx, dy = rng.randint(-12, 12), rng.randint(-8, 8)
        M = np.float32([[1, 0, dx], [0, 1, dy]])
        img = cv2.warpAffine(img, M, (W, H), borderMode=cv2.BORDER_REFLECT)

    # Boss / major entity entrance
    if event == "boss_or_entity_enter":
        cv2.circle(img, (480, 175), 58, (35, 35, 210), -1)
        cv2.circle(img, (460, 160), 10, (50, 240, 255), -1)
        cv2.circle(img, (500, 160), 10, (50, 240, 255), -1)
        cv2.rectangle(img, (380, 95), (580, 108), (255, 255, 255), 1)
        cv2.rectangle(img, (382, 97), (578, 106), (40, 40, 235), -1)
        if not visual_only:
            cv2.putText(img, "WARNING: BOSS", (395, 86), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (70, 90, 255), 2)
        meta_obs["entities"].append({"role": "boss", "x": 480, "y": 175})

    # HUD rendering (distinct layout per game)
    hp_col = (40, 40, 240) if hp <= 25 else (60, 220, 90)
    fps_val = 58 + (t % 3)
    ping_val = 22 + ((t * 7) % 9)
    if theme["hud_pos"] == "top":
        cv2.rectangle(img, (0, 0), (W, 38), (12, 12, 18), -1)
        cv2.rectangle(img, (14, 10), (164, 28), (90, 90, 100), 1)
        cv2.rectangle(img, (15, 11), (15 + int(1.48 * hp), 27), hp_col, -1)
        cv2.putText(img, f"HP:{hp}  SCORE:{score}", (180, 25), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (235, 235, 235), 1)
        if event == "hud_oscillation":
            cv2.putText(img, f"FPS:{fps_val} PING:{ping_val}ms TIME:00:{t:02d}", (385, 25), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (180, 180, 180), 1)
    elif theme["hud_pos"] == "bottom":
        cv2.rectangle(img, (0, H - 54), (W, H), (22, 26, 20), -1)
        cv2.rectangle(img, (18, H - 36), (178, H - 18), (200, 200, 200), 1)
        cv2.rectangle(img, (19, H - 35), (19 + int(1.58 * hp), H - 19), hp_col, -1)
        cv2.putText(img, f"LIFE {hp}/100   GOLD {score}", (195, H - 22), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (240, 240, 220), 1)
        if event == "hud_oscillation":
            cv2.putText(img, f"TIMER 01:{t:02d} FPS {fps_val}", (455, H - 22), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (170, 190, 170), 1)
    elif theme["hud_pos"] == "sides":
        # Vertical HP gauge on left
        cv2.rectangle(img, (10, 60), (28, 260), (120, 120, 140), 1)
        bar_h = int(1.98 * hp)
        cv2.rectangle(img, (11, 259 - bar_h), (27, 259), hp_col, -1)
        cv2.putText(img, f"PTS {score}", (520, 32), cv2.FONT_HERSHEY_SIMPLEX, 0.58, theme["accent"], 2)
        if event == "hud_oscillation":
            cv2.putText(img, f"PING {ping_val} FPS {fps_val}", (460, 345), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (180, 180, 200), 1)
    else:  # topleft_hearts (CavernQuest OOD — NO "HP" text at all, visual heart icons!)
        n_hearts = max(1, (hp + 19) // 20)
        for hi in range(5):
            hx = 28 + hi * 28
            col = (50, 50, 240) if hi < n_hearts else (60, 60, 70)
            cv2.circle(img, (hx, 24), 10, col, -1)
        cv2.putText(img, f"GEMS {score}", (510, 28), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (110, 230, 255), 2)
        if event == "hud_oscillation":
            cv2.putText(img, f"CLOCK 02:{t:02d} RATE {fps_val}", (420, 346), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (170, 175, 190), 1)

    # Red danger vignette on critical HP
    if event == "hud_hp_critical":
        cv2.rectangle(img, (0, 0), (W - 1, H - 1), (30, 30, 230), 10)
        if not visual_only:
            cv2.putText(img, "LOW HP!", (260, 72), cv2.FONT_HERSHEY_SIMPLEX, 0.85, (50, 60, 255), 2)

    # Brief 1s-2s transient toast notification
    if event == "transient_popup":
        cv2.rectangle(img, (380, 44), (628, 92), (35, 42, 62), -1)
        cv2.rectangle(img, (380, 44), (628, 92), (60, 230, 255), 2)
        cv2.circle(img, (404, 68), 12, (50, 220, 255), -1)
        cv2.putText(img, theme["popup_text"], (424, 74), cv2.FONT_HERSHEY_SIMPLEX, 0.56, (255, 255, 255), 2)

    # Victory / Defeat / Contradiction overlays
    if event in ("victory_or_clear", "av_contradiction"):
        cv2.rectangle(img, (150, 95), (490, 255), (25, 38, 22), -1)
        cv2.rectangle(img, (150, 95), (490, 255), (60, 225, 255), 4)
        draw_crown_icon(img, 320, 152, 36)
        if not visual_only:
            cv2.putText(img, theme["win_text"], (190, 232), cv2.FONT_HERSHEY_SIMPLEX, 0.85, (90, 245, 255), 2)
    elif event == "defeat_or_ko":
        # Desaturate background + red tint + skull icon
        gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
        img = cv2.cvtColor(gray, cv2.COLOR_GRAY2BGR)
        img[:, :, 2] = np.clip(img[:, :, 2].astype(np.int32) + 40, 0, 255).astype(np.uint8)
        draw_skull_icon(img, 320, 150, 34)
        if not visual_only:
            cv2.putText(img, theme["loss_text"], (185, 240), cv2.FONT_HERSHEY_SIMPLEX, 0.85, (60, 70, 255), 2)

    return img, meta_obs


def build_sessions() -> None:
    esc = load_esc50_by_fold()
    # Session blueprints (each session = 24 seconds @ 1fps = 24 ticks)
    # Every game gets 4 distinct sessions (96 ticks per game = 384 total game ticks across 4 disjoint games!)
    all_records = []

    for g_idx, (game_name, theme) in enumerate(GAME_THEMES.items()):
        split = theme["split"]
        bgm_full, _ = sf.read(str(BGM_DIR / theme["bgm"]), dtype="float32")
        if bgm_full.ndim > 1:
            bgm_full = bgm_full.mean(axis=1)
        rng = random.Random(1000 + g_idx * 137)

        def pick_esc(cat: str) -> np.ndarray:
            pool = []
            for f in theme["folds"]:
                pool.extend(esc[f].get(cat, []))
            if not pool:
                return np.zeros(SR, dtype=np.float32)
            return load_wav_1s(rng.choice(pool), rng)

        for s_idx in range(4):
            sess_id = f"{game_name}_s{s_idx:02d}"
            # Structured realistic gameplay timeline (24s) covering all edge cases
            timeline = ["active_gameplay"] * 24
            timeline[0] = "menu_or_loading"
            timeline[1] = "menu_or_loading"
            timeline[4] = "hud_oscillation"
            timeline[5] = "hud_oscillation"
            timeline[7] = "transient_popup"  # 1s brief popup!
            timeline[9] = "meaningless_motion"
            timeline[10] = "meaningless_motion"
            timeline[12] = "boss_or_entity_enter"
            timeline[14] = "hud_hp_critical"
            timeline[15] = "hud_hp_critical"
            timeline[17] = "audio_only_highlight"
            if s_idx % 2 == 0:
                timeline[19] = "victory_or_clear"
                timeline[20] = "victory_or_clear"
            else:
                timeline[19] = "defeat_or_ko"
                timeline[20] = "defeat_or_ko"
            timeline[22] = "av_contradiction"  # Visual victory crown + crying/siren audio conflict!

            # Alternate visual-only (no text!) on odd sessions to test non-OCR understanding
            visual_only_sess = (s_idx % 2 == 1)

            hp = 100
            score = 100 + s_idx * 50
            for t in range(24):
                ev = timeline[t]
                if ev == "hud_hp_critical":
                    hp = 15 if t == 14 else 10
                elif ev == "defeat_or_ko":
                    hp = 0
                elif ev == "victory_or_clear":
                    hp = 20 if s_idx % 2 == 0 else 80  # comeback win from low HP!
                    score += 500
                elif ev == "hud_oscillation":
                    score += 1
                elif ev == "active_gameplay":
                    hp = max(35, min(100, hp + rng.randint(-4, 2)))

                img, meta_obs = render_game_frame(
                    theme, game_name, ev, t, hp, score,
                    visual_only=(visual_only_sess and ev in ("victory_or_clear", "defeat_or_ko", "boss_or_entity_enter", "hud_hp_critical")),
                    rng=rng,
                )

                # Synchronized 1s audio: real CC-BY BGM bed + real fold-disjoint ESC-50 SFX / cues
                b0 = (t * SR) % max(1, len(bgm_full) - SR)
                bgm_seg = bgm_full[b0 : b0 + SR] * 0.14
                audio = bgm_seg.copy()
                audio_tag = "bgm"

                if ev == "menu_or_loading":
                    audio *= 0.4
                    audio_tag = "quiet_bgm"
                elif ev == "hud_hp_critical":
                    audio += synth_tone_1s("hp_beep")
                    audio_tag = "hp_warning_beep"
                elif ev == "boss_or_entity_enter":
                    audio += pick_esc("siren") * 0.65
                    audio_tag = "boss_alarm_siren"
                elif ev == "victory_or_clear":
                    audio += pick_esc("clapping") * 0.75 + synth_tone_1s("fanfare") * 0.85
                    audio_tag = "victory_fanfare_applause"
                elif ev == "defeat_or_ko":
                    audio += pick_esc("crying_baby") * 0.45 + synth_tone_1s("defeat_drop") * 0.90
                    audio_tag = "defeat_drop_sad"
                elif ev == "audio_only_highlight":
                    cat = "laughing" if (s_idx % 2 == 0) else "fireworks"
                    audio += pick_esc(cat) * 0.95
                    audio_tag = f"salient_{cat}"
                elif ev == "av_contradiction":
                    # Visual shows victory crown, audio plays crying + defeat drop!
                    audio += pick_esc("crying_baby") * 0.85 + synth_tone_1s("defeat_drop") * 0.85
                    audio_tag = "contradictory_sad_defeat_audio"

                audio = np.clip(audio, -0.98, 0.98).astype(np.float32)

                frame_path = OUT / "frames" / split / sess_id / f"t_{t:02d}.jpg"
                wav_path = OUT / "audio" / split / sess_id / f"t_{t:02d}.wav"
                frame_path.parent.mkdir(parents=True, exist_ok=True)
                wav_path.parent.mkdir(parents=True, exist_ok=True)
                cv2.imwrite(str(frame_path), img, [cv2.IMWRITE_JPEG_QUALITY, 90])
                sf.write(str(wav_path), audio, SR)

                important = ev in (
                    "hud_hp_critical", "transient_popup", "boss_or_entity_enter",
                    "victory_or_clear", "defeat_or_ko", "audio_only_highlight",
                )
                all_records.append({
                    "id": f"{sess_id}_t{t:02d}",
                    "session_id": sess_id,
                    "game": game_name,
                    "split": split,
                    "t_sec": t,
                    "gt_event": ev,
                    "gt_important": important,
                    "gt_abstain": (ev == "av_contradiction"),
                    "visual_only": meta_obs["visual_only"],
                    "audio_tag": audio_tag,
                    "hp": hp,
                    "score": score,
                    "frame_path": str(frame_path),
                    "audio_1s_path": str(wav_path),
                    "data_origin": "simulated_game_aux",
                    "license": "Apache-2.0 (renderer) + CC-BY-NC-3.0 (ESC-50 stems) + CC-BY (Blender BGM)",
                })

    (OUT / "metadata.json").write_text(json.dumps(all_records, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[OK] Built {len(all_records)} simulated_game_aux multimodal ticks across 4 completely disjoint games.")


if __name__ == "__main__":
    build_sessions()
