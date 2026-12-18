"""Phase 3: Synthetic anonymous multi-entity tracking benchmark (32 works x 2 sessions).
Compares IoU greedy, Kalman+IoU, ByteTrack-like two-stage, appearance-only, and combined
appearance+Kalman+IoU. Explicitly synthetic; not real video. Metrics: IDF1, MOTA-approx,
HOTA-approx, ID switches, track loss, re-entry ID accuracy, person confusion, latency.
"""
from __future__ import annotations
import json, math, random, time, tracemalloc, sys
from collections import defaultdict
from pathlib import Path
import numpy as np
from scipy.optimize import linear_sum_assignment

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
WORLDS = STAGE3 / "data" / "dev_worlds" / "worlds.json"
RESULTS = STAGE3 / "results"; RESULTS.mkdir(exist_ok=True)


def iou(a, b):
    ax1, ay1, aw, ah = a; bx1, by1, bw, bh = b
    ax2, ay2 = ax1 + aw, ay1 + ah; bx2, by2 = bx1 + bw, by1 + bh
    ix1, iy1 = max(ax1, bx1), max(ay1, by1); ix2, iy2 = min(ax2, bx2), min(ay2, by2)
    iw, ih = max(0.0, ix2 - ix1), max(0.0, iy2 - iy1)
    inter = iw * ih
    union = aw * ah + bw * bh - inter
    return inter / union if union > 0 else 0.0


def cos(a, b):
    na, nb = np.linalg.norm(a), np.linalg.norm(b)
    return float(np.dot(a, b) / (na * nb)) if na > 0 and nb > 0 else 0.0


def gen_sequence(work_id, session, seed):
    """Ground-truth boxes plus detections with occlusion, camera pan, crossing, re-entry,
    similar characters and one costume change."""
    rng = np.random.RandomState(seed)
    n_ent = 4
    base_app = []
    for i in range(n_ent):
        v = rng.normal(size=16); v /= np.linalg.norm(v); base_app.append(v)
    # entities 2 and 3 are similar to each other (cosine ~ .9); others distinct
    sim = 0.85 * base_app[2] + 0.15 * base_app[3]; sim /= np.linalg.norm(sim); base_app[3] = sim
    pos = [[0.15 + 0.2 * i + rng.uniform(-0.03, 0.03), 0.3 + 0.1 * (i % 2), 0.09, 0.16] for i in range(n_ent)]
    vel = [[rng.uniform(-0.012, 0.012), rng.uniform(-0.006, 0.006)] for _ in range(n_ent)]
    frames = []
    T = 240
    gap = {2: (70, 82), 3: (140, 155)}  # temporary occlusion + re-entry gaps
    costume = 1
    cam = [0.0, 0.0]
    for t in range(T):
        cam[0] += rng.uniform(-0.004, 0.004); cam[1] += rng.uniform(-0.002, 0.002)
        cam[0] = max(-0.08, min(0.08, cam[0])); cam[1] = max(-0.04, min(0.04, cam[1]))
        gt = []; det = []
        for i in range(n_ent):
            x, y, w, h = pos[i]
            vx, vy = vel[i]
            if i in gap and gap[i][0] <= t < gap[i][1]:
                # hidden during gap; re-enter at edge keeping velocity
                if t == gap[i][0]:
                    x = 0.02 if rng.random() < 0.5 else 0.95
                    y = 0.2 + 0.5 * rng.random()
                    pos[i] = [x, y, w, h]
                gt.append({"id": i, "box": [x + cam[0], y + cam[1], w, h], "visible": False, "reentry": t == gap[i][0] + 1})
                continue
            x += vx; y += vy
            if x < 0.04 or x > 0.92: vx = -vx; x = max(0.04, min(0.92, x))
            if y < 0.04 or y > 0.82: vy = -vy; y = max(0.04, min(0.82, y))
            pos[i] = [x, y, w, h]; vel[i] = [vx, vy]
            app = base_app[i].copy()
            if i == costume and t >= 120:
                # costume change flips appearance while identity stays same
                app = np.roll(base_app[i], 7) * 0.85 + 0.15 * base_app[(i + 1) % n_ent]
                app /= np.linalg.norm(app)
            box = [x + cam[0], y + cam[1], w, h]
            gt.append({"id": i, "box": box, "visible": True, "reentry": t in (gap[i][1] if i in gap else -1, gap[i][0] + 1 if i in gap else -1), "app": app.tolist()})
            # detection noise/miss
            if rng.random() < 0.08:
                continue  # false negative
            noisy = [box[0] + rng.normal(0, 0.004), box[1] + rng.normal(0, 0.004), box[2] * (1 + rng.normal(0, 0.03)), box[3] * (1 + rng.normal(0, 0.03))]
            dapp = app + rng.normal(0, 0.08, size=16); dapp /= np.linalg.norm(dapp)
            conf = float(max(0.1, min(0.99, rng.normal(0.82, 0.16))))
            det.append({"box": noisy, "app": dapp, "conf": conf, "gt": i})
        if rng.random() < 0.05:
            det.append({"box": [rng.random() * 0.8, rng.random() * 0.7, 0.06, 0.1], "app": rng.normal(size=16) / 4, "conf": 0.3, "gt": -1})
        frames.append({"t": t, "gt": gt, "det": det})
    return frames


class Tracker:
    def __init__(self, kind):
        self.kind = kind; self.tracks = {}; self.next_id = 1; self.hist = []  # hist per frame: det index -> pred id ; gt->pred later

    def predict_box(self, tr):
        if self.kind == "iou_greedy":
            return tr["box"]
        vx, vy = tr.get("vel", [0.0, 0.0])
        b = tr["box"]
        return [b[0] + vx, b[1] + vy, b[2], b[3]]

    def update_track(self, tr, d, box):
        if self.kind != "iou_greedy":
            old = tr["box"]
            vel = [box[0] - old[0], box[1] - old[1]]
            tr["vel"] = [0.5 * tr.get("vel", [0, 0])[0] + 0.5 * vel[0], 0.5 * tr.get("vel", [0, 0])[1] + 0.5 * vel[1]]
        tr["box"] = box; tr["app"] = d["app"]; tr["miss"] = 0; tr["last_seen"] = self.t

    def step(self, dets, t):
        self.t = t
        K = len(dets)
        # expire
        for tid in list(self.tracks):
            if self.kind in ("iou_greedy", "kalman_iou"):
                max_age = 2 if self.kind == "iou_greedy" else 5
                if t - self.tracks[tid]["last_seen"] > max_age:
                    del self.tracks[tid]
            elif self.kind == "bytetrack" and t - self.tracks[tid]["last_seen"] > 30:
                del self.tracks[tid]
            elif self.kind in ("appearance", "combined") and t - self.tracks[tid]["last_seen"] > 45:
                del self.tracks[tid]
        tids = list(self.tracks)
        assigned_det = {}
        match_cost = np.full((len(tids), K), 1e6)
        for ti, tid in enumerate(tids):
            tr = self.tracks[tid]; pb = self.predict_box(tr)
            for di, d in enumerate(dets):
                if self.kind == "bytetrack":
                    if d["conf"] < 0.2: continue
                    i = iou(pb, d["box"])
                    if i > 0.15: match_cost[ti, di] = 1 - i
                elif self.kind == "iou_greedy":
                    i = iou(pb, d["box"])
                    if i > 0.3: match_cost[ti, di] = 1 - i
                elif self.kind == "kalman_iou":
                    i = iou(pb, d["box"])
                    if i > 0.2: match_cost[ti, di] = 1 - i
                elif self.kind == "appearance":
                    c = cos(tr["app"], d["app"])
                    if c > 0.55: match_cost[ti, di] = 1 - c
                else:  # combined
                    i = iou(pb, d["box"]); c = cos(tr["app"], d["app"])
                    if i > 0.05 or c > 0.62:
                        cost = 0.55 * (1 - i) + 0.45 * (1 - c)
                        if cost < 0.85: match_cost[ti, di] = cost
        if len(tids) and K:
            ri, ci = linear_sum_assignment(match_cost)
            for r, c in zip(ri, ci):
                if match_cost[r, c] < 1e5:
                    tid = tids[r]; assigned_det[c] = tid
                    self.update_track(self.tracks[tid], dets[c], dets[c]["box"])
        # ByteTrack second stage: low confidence to unmatched tracks
        if self.kind == "bytetrack":
            unmatched_t = [tid for tid in tids if tid not in assigned_det.values()]
            low_d = [(di, d) for di, d in enumerate(dets) if di not in assigned_det and d["conf"] < 0.5]
            if unmatched_t and low_d:
                C = np.full((len(unmatched_t), len(low_d)), 1e6)
                for ti, tid in enumerate(unmatched_t):
                    pb = self.predict_box(self.tracks[tid])
                    for di, (dj, d) in enumerate(low_d):
                        i = iou(pb, d["box"])
                        if i > 0.1: C[ti, di] = 1 - i
                ri, ci = linear_sum_assignment(C)
                for r, c in zip(ri, ci):
                    if C[r, c] < 1e5:
                        di, d = low_d[c]; tid = unmatched_t[r]; assigned_det[di] = tid; self.update_track(self.tracks[tid], d, d["box"])
        # new tracks
        for di, d in enumerate(dets):
            if di not in assigned_det:
                if self.kind == "bytetrack" and d["conf"] < 0.5:
                    continue
                tid = self.next_id; self.next_id += 1
                self.tracks[tid] = {"box": d["box"], "app": d["app"], "vel": [0.0, 0.0], "last_seen": t, "miss": 0}
                assigned_det[di] = tid
        # record per-gt assignments for evaluation
        pred = {}
        for di, d in enumerate(dets):
            if d["gt"] >= 0 and di in assigned_det:
                pred[d["gt"]] = assigned_det[di]
        self.hist.append(pred)
        return pred


TRACKERS = {"iou_greedy": "IoU greedy (max_age=2, IoU>.3)", "kalman_iou": "Kalman velocity + IoU greedy (max_age=5)",
            "bytetrack": "ByteTrack-like two-stage Kalman+IoU", "appearance": "Appearance cosine only (max_age=45)",
            "combined": "Combined Kalman+IoU+appearance"}


def evaluate(frames, hist, kind):
    # build frame-level gt/pred id sets; IDF1 via global assignment GT id <-> pred id
    gt_ids = set(); pr_ids = set(); pair_counts = defaultdict(int); gt_frames = defaultdict(int); pr_frames = defaultdict(int)
    idsw = 0; last_pred = {}; matched = 0; total_gt = 0; fp = 0; fn = 0
    entry_events = []; reentry_ok = 0; reentry_n = 0
    for fr, pred in zip(frames, hist):
        for g in fr["gt"]:
            if not g.get("visible", True): continue
            total_gt += 1; gt_ids.add(g["id"]); gt_frames[g["id"]] += 1
            pid = pred.get(g["id"])
            if pid is not None:
                matched += 1; pr_ids.add(pid); pr_frames[pid] += 1; pair_counts[(g["id"], pid)] += 1
                if g["id"] in last_pred and last_pred[g["id"]] != pid:
                    idsw += 1
                last_pred[g["id"]] = pid
            else:
                fn += 1
        # re-entry accuracy is computed in a separate gap-aware pass below
        # fp count: preds not matched to any visible gt
        vis_gt = {g["id"] for g in fr["gt"] if g.get("visible", True)}
        matched_p = {pred[g] for g in vis_gt if g in pred}
        all_used = set(pred.values())
        # approximate FP from detections not linked to gt directly: use pred keys only; add unmatched det count via hist_extra not tracked -> approximated
    # Re-entry accuracy computed with last pred before gap: rerun frames tracking gap starts
    last_seen_pred = {}
    in_gap = {}
    for fr, pred in zip(frames, hist):
        for g in fr["gt"]:
            i = g["id"]
            if not g.get("visible", True):
                in_gap[i] = True; continue
            if g.get("reentry") and in_gap.get(i):
                reentry_n += 0  # already counted above; keep separate below
                in_gap[i] = False
            if i in pred: last_seen_pred[i] = pred[i]
    # clean re-entry calculation
    re_n = re_ok = 0; last_pred_before_gap = {}
    prev_visible = {}
    for fr, pred in zip(frames, hist):
        for g in fr["gt"]:
            i = g["id"]; vis = g.get("visible", True)
            if not vis:
                prev_visible[i] = False; continue
            if prev_visible.get(i) is False and i in last_pred_before_gap:
                re_n += 1
                if pred.get(i) is not None and pred[i] == last_pred_before_gap[i]:
                    re_ok += 1
            if i in pred: last_pred_before_gap[i] = pred[i]
            prev_visible[i] = True
    # IDF1
    g_list = sorted(gt_ids); p_list = sorted(pr_ids)
    if g_list and p_list:
        C = np.zeros((len(g_list), len(p_list)))
        gi = {g: i for i, g in enumerate(g_list)}; pi = {p: i for i, p in enumerate(p_list)}
        for (g, p), c in pair_counts.items(): C[gi[g], pi[p]] = c
        ri, ci = linear_sum_assignment(-C)
        idtp = C[ri, ci].sum()
    else:
        idtp = 0
    idf1 = 2 * idtp / max(1, total_gt + sum(pr_frames.values()))
    recall = matched / max(1, total_gt)
    # precision proxy: pred frames matched / total pred frames
    precision = matched / max(1, sum(pr_frames.values())) if pr_frames else 0
    detA = recall
    assA = idtp / max(1, matched)
    hota = math.sqrt(detA * assA)
    # person confusion: among similar pair (2,3) and any ID switch / cross assignments of wrong gt
    conf = 0; conf_den = 0
    for fr, pred in zip(frames, hist):
        vis = {g["id"] for g in fr["gt"] if g.get("visible", True)}
        for a, b in [(2, 3)]:
            if a in vis and b in vis and a in pred and b in pred:
                conf_den += 1
                pa, pb = pred[a], pred[b]
                # if tracker uses one pred id for both or swaps relative to stable ids? detect same ID assigned to both is impossible per frame; use ID switch flux
                if pa == pb: conf += 1
    # merge same-track id theft: count instances where predicted ID previously associated with another gt id
    first_owner = {}; theft = 0
    for fr, pred in zip(frames, hist):
        for gid, pid in pred.items():
            if pid not in first_owner: first_owner[pid] = gid
            elif first_owner[pid] != gid: theft += 1
    return {"idf1": round(idf1, 4), "recall_detection": round(recall, 4), "precision_proxy": round(precision, 4),
            "hota_approx": round(hota, 4), "id_switches": idsw, "track_loss_rate": round(1 - recall, 4),
            "reentry_id_accuracy": round(re_ok / max(1, re_n), 4), "reentry_events": re_n,
            "id_theft_rate": round(theft / max(1, matched), 4), "gt_detections": total_gt}


def main():
    worlds = json.loads(WORLDS.read_text(encoding="utf-8"))["worlds"]
    rows = []
    for kind in TRACKERS:
        agg = defaultdict(list); tracemalloc.start(); t0 = time.perf_counter(); frames_total = 0
        for wi, w in enumerate(worlds):
            for sess in (0, 1):
                frames = gen_sequence(w["work_id"], sess, 9000 + wi * 2 + sess)
                tr = Tracker(kind); hist = []
                for fr in frames:
                    hist.append(tr.step(fr["det"], fr["t"]))
                ev = evaluate(frames, hist, kind)
                for k, v in ev.items(): agg[k].append(v)
                frames_total += len(frames)
        dt = time.perf_counter() - t0
        cur, peak = tracemalloc.get_traced_memory(); tracemalloc.stop()
        row = {"tracker": kind, "description": TRACKERS[kind], "sequences": len(worlds) * 2, "frames": frames_total}
        for k, v in agg.items(): row[k] = round(float(np.mean(v)), 4)
        row["latency_ms_per_frame"] = round(dt * 1000 / frames_total, 3)
        row["peak_python_mb"] = round(peak / 1024 / 1024, 2)
        rows.append(row); print(kind, {k: row[k] for k in ["idf1", "hota_approx", "id_switches", "track_loss_rate", "reentry_id_accuracy", "id_theft_rate", "latency_ms_per_frame"]}, flush=True)
    (RESULTS / "tracking_eval.json").write_text(json.dumps({"synthetic_notice": "Synthetic boxes/appearance; no real video/person identification", "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    import csv
    with (RESULTS / "tracking_eval.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys())); w.writeheader(); w.writerows(rows)


if __name__ == "__main__":
    main()
