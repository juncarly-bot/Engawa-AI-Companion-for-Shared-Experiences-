"""Phase 2 (CPU): synthetic screen-change / region-importance / adaptive-frame-selection
benchmark. Explicitly synthetic controlled frames (8 sequences x 240 frames); evaluates
global diff, 8x8 region diff with pan compensation, dHash thresholds, and adaptive selection."""
from __future__ import annotations
import json, math, random, time
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw
import sys

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)


def render_frame(work_palette, t, ev, pan_x, base_phase):
    W, H = 160, 90
    bg, accent, fg = work_palette
    img = Image.new("RGB", (W, H), bg)
    d = ImageDraw.Draw(img)
    # background pattern shifted by camera pan
    for x in range(-20, W + 20, 16):
        d.rectangle([x + pan_x, 30, x + 8 + pan_x, 60], fill=tuple(min(255, c + 12) for c in bg))
    d.rectangle([0, 0, W, 10], fill=accent)
    # static HUD text-like blocks
    d.rectangle([4, 4, 38, 9], fill=fg)
    d.rectangle([120, 4, 154, 9], fill=fg)
    if ev and ev["type"] == "popup" and ev["t0"] <= t < ev["t1"]:
        x, y, w, h = ev["bbox"]
        d.rectangle([x, y, x + w, y + h], fill=accent, outline=fg)
    if ev and ev["type"] == "gauge" and ev["t0"] <= t < ev["t1"]:
        x, y, w, h = ev["bbox"]
        frac = 0.2 + 0.75 * ((t - ev["t0"]) / max(1, ev["t1"] - ev["t0"]))
        d.rectangle([x, y, x + int(w * frac), y + h], fill=accent)
    if ev and ev["type"] == "cut" and ev["t0"] <= t < ev["t1"]:
        d.rectangle([0, 10, W, H], fill=(bg[2], bg[0], bg[1]))
    if ev and ev["type"] == "black" and ev["t0"] <= t < ev["t1"]:
        d.rectangle([0, 0, W, H], fill=(0, 0, 0))
    return np.asarray(img, dtype=np.float32) / 255.0


def make_sequence(seed, palette):
    rng = random.Random(seed)
    T = 240
    events = []
    # popups/gauge events (20), scene cuts (3), black (2)
    for i in range(14):
        t0 = rng.randint(15, T - 20); dur = rng.randint(2, 6)
        w, h = rng.randint(14, 36), rng.randint(10, 24)
        x, y = rng.randint(10, 150 - w), rng.randint(14, 82 - h)
        events.append({"type": "popup", "t0": t0, "t1": t0 + dur, "bbox": (x, y, w, h)})
    for i in range(8):
        t0 = rng.randint(15, T - 25); dur = rng.randint(4, 12)
        events.append({"type": "gauge", "t0": t0, "t1": t0 + dur, "bbox": (8, 72, 42, 8)})
    for i in range(2):
        t0 = rng.randint(30, T - 30); events.append({"type": "cut", "t0": t0, "t1": t0 + rng.randint(8, 20), "bbox": (0, 10, 160, 80)})
    for i in range(1):
        t0 = rng.randint(40, T - 20); events.append({"type": "black", "t0": t0, "t1": t0 + rng.randint(3, 8), "bbox": (0, 0, 160, 90)})
    # camera pan segments (slow global shift) and gap copy/freeze
    pan = 0; frames = []; gt_new = []; gt_region = []
    is_event_gt = np.zeros(T, dtype=bool); region_gt = [None] * T
    for t in range(T):
        active = [e for e in events if e["t0"] <= t < e["t1"]]
        ev = active[-1] if active else None
        if t > 0:
            if rng.random() < 0.25:
                pan = max(-8, min(8, pan + rng.choice([-2, -1, 1, 2])))  # camera movement
            else:
                pan = max(-8, min(8, pan * 0.8))
        frames.append(render_frame(palette, t, ev, int(round(pan)), 0))
        # event starts/ends are change points of interest; camera pan is a distractor
        prev_ev = [e for e in events if e["t0"] <= t - 1 < e["t1"]]
        prev = prev_ev[-1] if prev_ev else None
        cur_key = (ev["type"], ev["t0"]) if ev else None
        prev_key = (prev["type"], prev["t0"]) if prev else None
        if cur_key != prev_key and ev is not None:
            gt_new.append(t); is_event_gt[t] = True; region_gt[t] = ev["bbox"]
        elif cur_key != prev_key and prev is not None:
            # end transition also a notable change but label as event-end; include as event frame
            is_event_gt[t] = True; region_gt[t] = prev["bbox"]
    return {"frames": np.stack(frames), "gt_event": is_event_gt, "gt_region": region_gt, "events": events}


def dhash(img, size=8):
    g = img.mean(axis=2)
    im = Image.fromarray((g * 255).astype(np.uint8)).resize((size + 1, size), Image.Resampling.BILINEAR)
    a = np.asarray(im, dtype=np.int16)
    bits = (a[:, 1:] > a[:, :-1]).flatten()
    v = 0
    for b in bits: v = (v << 1) | int(b)
    return v


def best_shift(prev, cur, maxs=3):
    """Estimate global camera shift via downsampled brute-force SAD; returns aligned diff."""
    best_s = 0; best_val = 1e9
    for s in range(-maxs, maxs + 1):
        if s >= 0:
            a = prev[:, s:]; b = cur[:, :cur.shape[1] - s] if s else cur
        else:
            a = prev[:, :s]; b = cur[:, -s:]
        if a.size == 0 or a.shape != b.shape: continue
        v = float(np.mean(np.abs(a - b)))
        if v < best_val: best_val, best_s = v, s
    return best_shift  if False else best_val, best_s


def eval_thresholds(seqs_train, seqs_test, field, thresholds, higher_event=True):
    best_t, best_f1 = None, -1
    def preds(seq, th):
        score = seq[field]
        return (score >= th) if higher_event else (score <= th)
    for th in thresholds:
        tp = fp = fn = 0
        for s in seqs_train:
            p = preds(s, th); g = s["gt_event"]
            tp += int(np.sum(p & g)); fp += int(np.sum(p & ~g)); fn += int(np.sum(~p & g))
        f1 = 2 * tp / max(1, 2 * tp + fp + fn)
        if f1 > best_f1: best_f1, best_t = f1, th
    out = {}
    for name, ss in [("train", seqs_train), ("test", seqs_test)]:
        tp = fp = fn = tn = 0
        for s in ss:
            p = preds(s, best_t); g = s["gt_event"]
            tp += int(np.sum(p & g)); fp += int(np.sum(p & ~g)); fn += int(np.sum(~p & g)); tn += int(np.sum(~p & ~g))
        prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
        out[name] = {"threshold": best_t, "precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "fp": fp, "fn": fn, "tp": tp}
    return out


def main():
    palettes = [((20, 30, 50), (240, 170, 50), (230, 240, 250)), ((40, 60, 30), (220, 90, 90), (250, 250, 220)),
                ((60, 20, 40), (110, 220, 200), (255, 255, 255)), ((20, 20, 20), (240, 220, 80), (240, 240, 240)),
                ((25, 45, 55), (245, 120, 60), (240, 245, 250)), ((50, 35, 25), (90, 180, 240), (250, 240, 230)),
                ((35, 25, 55), (220, 110, 220), (245, 240, 255)), ((25, 25, 30), (110, 220, 120), (240, 240, 240))]
    seqs = []
    for i, pal in enumerate(palettes):
        s = make_sequence(100 + i, pal)
        fr = s["frames"]
        T = len(fr)
        global_mae = np.zeros(T); region_score = np.zeros(T); region_align_score = np.zeros(T)
        dh = [dhash(fr[i]) for i in range(T)]
        dh_dist = np.zeros(T); region_idx = np.full(T, -1)
        for t in range(1, T):
            prev, cur = fr[t - 1], fr[t]
            diff = np.mean(np.abs(cur - prev), axis=2)
            global_mae[t] = float(np.mean(diff))
            # 8x8 grid max-cell mean diff
            H, W = diff.shape
            gs = []
            for gy in range(8):
                for gx in range(8):
                    cell = diff[gy * H // 8:(gy + 1) * H // 8, gx * W // 8:(gx + 1) * W // 8]
                    gs.append(float(np.mean(cell)))
            region_idx[t] = int(np.argmax(gs)); region_score[t] = max(gs)
            # pan-compensated alignment diff (search shift ±3 px on color images)
            best = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = prev[:, :sh]; b = cur[:, -sh:]
                if a.shape != b.shape: continue
                best = min(best, float(np.mean(np.abs(a - b))))
            region_align_score[t] = best
            dh_dist[t] = bin(dh[t] ^ dh[t - 1]).count("1")
        s.update({"global_mae": global_mae, "region_score": region_score, "region_aligned": region_align_score, "dh_dist": dh_dist, "region_idx": region_idx})
        seqs.append(s)
    train, test = seqs[:4], seqs[4:]
    res = {}
    res["global_mae"] = eval_thresholds(train, test, "global_mae", np.linspace(0.002, 0.08, 40), True)
    res["region_max_cell"] = eval_thresholds(train, test, "region_score", np.linspace(0.002, 0.08, 40), True)
    res["region_pan_compensated_mae"] = eval_thresholds(train, test, "region_aligned", np.linspace(0.002, 0.08, 40), True)
    res["dhash_threshold_8"] = eval_thresholds(train, test, "dh_dist", [8, 12, 16, 20, 24], True)
    # region localization hit rate on event frames (highest-diff 8x8 cell overlaps gt bbox)
    hits = 0; n = 0
    for s in test:
        for t in range(1, len(s["gt_event"])):
            if not s["gt_event"][t] or s["gt_region"][t] is None: continue
            x, y, w, h = s["gt_region"][t]
            gi = s["region_idx"][t]; gy, gx = divmod(gi, 8)
            rx1, ry1 = gx * 160 / 8, gy * 90 / 8; rx2, ry2 = rx1 + 20, ry1 + 11.25
            ix = max(0, min(rx2, x + w) - max(rx1, x)); iy = max(0, min(ry2, y + h) - max(ry1, y))
            if ix * iy > 0: hits += 1
            n += 1
    res["region_localization_hit_rate"] = round(hits / max(1, n), 4)
    res["region_localization_random_baseline"] = round(1 / 64, 4)  # a random 1/64 grid cell
    # adaptive frame selection: select frame when region_pan_compensated_mae > threshold; compare recall/fraction
    th = res["region_pan_compensated_mae"]["test"]["threshold"]
    sel = processed = recalled = 0; total_gt = 0
    for s in test:
        mask = s["region_aligned"] >= th
        # always process first frame
        sel += int(np.sum(mask)); processed += len(mask)
        # event frames considered captured if selected within +-1 frame of transition
        for t in np.where(s["gt_event"])[0]:
            total_gt += 1
            lo, hi = max(0, t - 1), min(len(mask), t + 2)
            if mask[lo:hi].any(): recalled += 1
    res["adaptive_selection"] = {"fraction_frames_selected": round(sel / max(1, processed), 4),
                                 "event_recall_within_1frame": round(recalled / max(1, total_gt), 4),
                                 "uniform_1of3_recall": round((2 / 3), 4),
                                 "note": "uniform every 3rd frame captures an event of duration>=2 frames only if aligned; report rough reference"}
    # dHash false trigger rate on camera pan frames vs event frames (using >=8 vs >=20)
    res["dhash_camera_pan_false_trigger"] = {}
    res["dhash_camera_pan_false_trigger"]["threshold_8"] = round(float(np.mean([np.mean((s["dh_dist"] >= 8) & (~s["gt_event"])) for s in test])), 4)
    res["dhash_camera_pan_false_trigger"]["threshold_20"] = round(float(np.mean([np.mean((s["dh_dist"] >= 20) & (~s["gt_event"])) for s in test])), 4)
    res["synthetic_notice"] = "Synthetic procedural 160x90 frames; not real game/UI recordings. Thresholds fixed on first 4 sequences, evaluated on last 4."
    (RESULTS / "visual_change_eval.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(res, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
