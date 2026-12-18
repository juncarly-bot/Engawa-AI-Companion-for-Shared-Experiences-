"""Stage-5 mini-GT builder (CPU): turns real-film derived signals (scene cuts, VAD segments,
CLAP tag summaries, media metadata) into a vertical answerable+reject evaluation set and
runs modality ablations, noise/drop degradations, v2-submission conversion test, and an
event-timing prediction proxy. All annotations are MACHINE-ASSISTED from real media signals
(ffmpeg scene reference, Silero VAD, CLAP) unless human_verified=yes; no human gold claimed."""
from __future__ import annotations
import csv, json, math, sys
from collections import defaultdict
from pathlib import Path
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import brier_score_loss, accuracy_score

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
STAGE4 = STAGE5.parents[0] / "stage4"
sys.path.insert(0, str(STAGE4 / "scripts")); sys.path.insert(0, str(STAGE5 / "independent_submission_v2"))
from stage4_memory import FastRanker, terms, Record  # noqa: E402
import predict as V2  # noqa: E402

R = STAGE5 / "results"
FILM_KEYS = ["bbb", "tos", "ed"]


def load(name, default=None):
    p = R / name
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else default


def main():
    media = load("media_info.json"); scene = load("video_scene_metrics.json"); vad = load("audio_vad.json"); clap = load("clap_stream.json")
    if not (media and scene): print("missing media/scene"); return
    out = {"note": "Real open-license films (BBB, TOS, ED) with MACHINE-ASSISTED annotations derived from real signals (ffmpeg scene reference, Silero VAD, CLAP); human verification template provided but NO independent human gold.", "films": {}, "queries": []}
    records = []  # dicts id, work, modality, text, available_ms, media_ms, kind
    for key in FILM_KEYS:
        mi = media["films"][key]; cuts = scene.get("scene_additional", {}).get(key, {}).get("ref_cut_times", [])
        work = key
        records.append({"id": f"{key}/meta", "work": work, "modality": "text", "kind": "meta", "available_ms": 0, "media_ms": 0,
                        "text": f"作品情報 {mi.get('title')} 尺 {mi.get('duration_s')}秒 種別 {mi.get('type')} ライセンス {mi.get('license')}"})
        cut_recs = []
        for k, t in enumerate(cuts):
            rec = {"id": f"{key}/cut{k+1:03d}", "work": work, "modality": "visual", "kind": "cut", "cut_index": k + 1, "cut_time": t,
                   "available_ms": int(t * 1000), "media_ms": int(t * 1000), "text": f"シーン切替 第{k+1}回 時刻 {t:.2f}秒"}
            records.append(rec); cut_recs.append(rec)
        vinfo = (vad or {}).get("films", {}).get(key, {})
        nseg = vinfo.get("n_speech_segments", 0); frac = vinfo.get("speech_fraction", 0.0)
        records.append({"id": f"{key}/vad_summary", "work": work, "modality": "audio", "kind": "vad_summary", "available_ms": int(mi.get("duration_s", 0) * 1000), "media_ms": int(mi.get("duration_s", 0) * 1000),
                        "text": f"発話区間数 {nseg} 発話率 {frac} 音声 {mi.get('title')}"})
        for k, seg in enumerate(vinfo.get("speech_segments_first10", [])):
            st, en = seg
            records.append({"id": f"{key}/speech{k+1:02d}", "work": work, "modality": "audio", "kind": "speech_segment", "available_ms": int(st * 1000), "media_ms": int(st * 1000),
                            "text": f"発話区間 第{k+1}番 開始 {st:.2f}秒 終了 {en:.2f}秒"})
        cinfo = (clap or {}).get("film_excerpt_tags", {}).get(key, {})
        top_tags = cinfo.get("top_tags", [])
        if top_tags:
            tstr = " ".join(f"{name}:{cnt}" for name, cnt in top_tags[:6])
            records.append({"id": f"{key}/clap_summary", "work": work, "modality": "audio", "kind": "clap_summary", "available_ms": int((cinfo.get("excerpt_start_s", 180) + cinfo.get("duration_s", 60)) * 1000), "media_ms": int((cinfo.get("excerpt_start_s", 180) + cinfo.get("duration_s", 60)) * 1000),
                            "text": f"音響タグ 上位 {tstr} 最多 {top_tags[0][0]} 音声抜粋 {mi.get('title')}"})
        out["films"][key] = {"title": mi.get("title"), "duration_s": mi.get("duration_s"), "license": mi.get("license"), "type": mi.get("type"),
                             "n_cut_ref": len(cuts), "n_speech_segments": nseg, "speech_fraction": frac, "clap_top_tags": top_tags[:6]}
        dur_ms = int(mi.get("duration_s", 0) * 1000)
        # queries
        # order queries among cuts (10 per film)
        if len(cut_recs) >= 10:
            pairs = [(0, 4), (2, 8), (5, 10), (7, 15), (12, 20)] if len(cut_recs) > 21 else [(0, 3), (2, 5), (4, 6)]
            for ai, bi in pairs:
                if bi >= len(cut_recs): continue
                a, b = cut_recs[ai], cut_recs[bi]; early, late = (a, b) if a["cut_time"] <= b["cut_time"] else (b, a)
                q = {"id": f"{key}/order/{a['cut_index']}_{b['cut_index']}", "work": key, "qtype": "order", "text": f"「シーン切替 第{a['cut_index']}回」と「シーン切替 第{b['cut_index']}回」はどちらが先に起きた？",
                     "correct": [early["id"]], "now_ms": int(max(a["cut_time"], b["cut_time"]) * 1000) + 20000, "cap_ms": dur_ms, "expected": "answer"}
                out["queries"].append(q)
        # cut fact queries (up to 20 per film)
        for rec in cut_recs[:20]:
            out["queries"].append({"id": f"{key}/fact_cut{rec['cut_index']}", "work": key, "qtype": "cut_fact", "text": f"シーン切替 第{rec['cut_index']}回は何秒？",
                                   "correct": [rec["id"]], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "answer"})
        out["queries"].append({"id": f"{key}/duration", "work": key, "qtype": "meta_fact", "text": "作品尺は何秒？", "correct": [f"{key}/meta"], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "answer"})
        out["queries"].append({"id": f"{key}/duration2", "work": key, "qtype": "meta_fact", "text": "作品情報 尺 何秒？", "correct": [f"{key}/meta"], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "answer"})
        out["queries"].append({"id": f"{key}/vadcount", "work": key, "qtype": "audio_fact", "text": "発話区間数は？", "correct": [f"{key}/vad_summary"], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "answer"})
        if top_tags:
            out["queries"].append({"id": f"{key}/claptop", "work": key, "qtype": "audio_fact", "text": "最も多い音響タグは？", "correct": [f"{key}/clap_summary"], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "answer"})
        # future reject: ask cut k at time before cut becomes visible
        for rec in cut_recs[25:30]:
            tq = max(0, rec["cut_time"] - 10)
            out["queries"].append({"id": f"{key}/reject_future{rec['cut_index']}", "work": key, "qtype": "reject_future", "text": f"シーン切替 第{rec['cut_index']}回は何秒？",
                                   "correct": [], "now_ms": int(tq * 1000), "cap_ms": int(tq * 1000), "expected": "reject", "hidden_target": rec["id"]})
        for i in range(3):
            out["queries"].append({"id": f"{key}/reject_nonexist_cut{i}", "work": key, "qtype": "reject_nonexist", "text": f"シーン切替 第{900+i}回は何秒？", "correct": [], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "reject"})
        for i in range(2):
            out["queries"].append({"id": f"{key}/reject_nonexist_speech{i}", "work": key, "qtype": "reject_nonexist", "text": f"発話区間 第{900+i}番は？", "correct": [], "now_ms": dur_ms + 1000, "cap_ms": dur_ms, "expected": "reject"})
    # ---------------- retrieval & modality ablation ----------------
    out["query_counts"] = {"total": len(out["queries"]), "answer": sum(1 for q in out["queries"] if q["expected"] == "answer"),
                           "reject": sum(1 for q in out["queries"] if q["expected"] == "reject"),
                           "reject_fraction": round(sum(1 for q in out["queries"] if q["expected"] == "reject") / max(1, len(out["queries"])), 3),
                           "by_type": dict(__import__("collections").Counter(q["qtype"] for q in out["queries"]))}
    fr_all = FastRanker([Record(id=r["id"], text=r["text"], work=r["work"], recorded_at=r["available_ms"], pos=r["media_ms"], kind=r["kind"], confidence=90, modality=r["modality"]) for r in records])
    pools = {"all": [r["id"] for r in records],
             "text_only": [r["id"] for r in records if r["modality"] == "text"],
             "text_plus_visual": [r["id"] for r in records if r["modality"] in ("text", "visual")],
             "text_plus_audio": [r["id"] for r in records if r["modality"] in ("text", "audio")]}
    def eval_pool(pool_name, pool_ids, queries):
        hit = 0; n = 0; det = []; order_ok = 0; order_n = 0
        for q in queries:
            if q["expected"] != "answer": continue
            # visible events filter by query now/cap
            vis = [i for i in pool_ids]
            top = fr_all.rank(q["text"], vis, work=q["work"], cap_pos=q["cap_ms"], now_ms=q["now_ms"], include_summary=True, top_k=10)
            n += 1; h = int(bool(top[:1]) and top[0] in q["correct"])
            if q["qtype"] == "order": order_n += 1; order_ok += h
            hit += h

        return {"n_answerable": n, "top1_hit_rate": round(hit / max(1, n), 4), "order_top1_accuracy": round(order_ok / order_n, 4) if order_n else None, "order_n": order_n}
    ablation = {name: eval_pool(name, ids, out["queries"]) for name, ids in pools.items()}
    # noise/degradation: drop audio evidence 30%, drop visual 30%, skew audio timestamps +1000ms, contradiction (swap clap summary with wrong tag)
    rng = np.random.RandomState(111)
    audio_ids = [r["id"] for r in records if r["modality"] == "audio"]; visual_ids = [r["id"] for r in records if r["modality"] == "visual"]
    def degraded_eval(pool_ids, queries):
        return eval_pool("deg", pool_ids, queries)
    drop_audio = [r["id"] for r in records if r["id"] not in set(rng.choice(audio_ids, size=max(1, int(0.3 * len(audio_ids))), replace=False))]
    drop_visual = [r["id"] for r in records if r["id"] not in set(rng.choice(visual_ids, size=max(1, int(0.3 * len(visual_ids))), replace=False))]
    degradations = {"all": ablation["all"], "drop_audio_30pct": degraded_eval(drop_audio, out["queries"]), "drop_visual_30pct": degraded_eval(drop_visual, out["queries"])}
    out["modality_ablation"] = ablation; out["degradations"] = degradations
    # ---------------- v2 submission local protocol test on mini-GT (all evidence as text events) ----------------
    proto_res = []
    for q in out["queries"]:
        events = [{"id": r["id"], "available_ms": r["available_ms"], "media_ms": r["media_ms"], "modality": "text", "text": r["text"]} for r in records if r["work"] == q["work"]]
        # filter not needed; predict filters; keep all
        req = {"qid": q["id"], "text": q["text"], "now_ms": q["now_ms"], "cap_ms": q["cap_ms"], "events": events}
        a, ids, diag = V2.predict_core(req, V2.DEFAULT_PARAMS)
        proto_res.append((q, a, ids, diag))
    ans_r = [x for x in proto_res if x[0]["expected"] == "answer"]; rej_r = [x for x in proto_res if x[0]["expected"] == "reject"]
    out["v2_protocol_mini_gt"] = {"n_answerable": len(ans_r), "answerable_answered_rate": round(sum(1 for _, a, ids, d in ans_r if a is not None) / max(1, len(ans_r)), 4),
                                  "answerable_top1_in_ids_rate": round(sum(1 for q, a, ids, d in ans_r if any(c in ids[:1] for c in q["correct"])) / max(1, len(ans_r)), 4),
                                  "answerable_id_hit@6_rate": round(sum(1 for q, a, ids, d in ans_r if any(c in ids for c in q["correct"])) / max(1, len(ans_r)), 4),
                                  "reject_abstain_recall": round(sum(1 for q, a, ids, d in rej_r if a is None and len(ids) == 0) / max(1, len(rej_r)), 4),
                                  "reject_over_answer_rate": round(1 - sum(1 for q, a, ids, d in rej_r if a is None and len(ids) == 0) / max(1, len(rej_r)), 4),
                                  "note": "converted text-only protocol on machine-assisted mini-GT; not AStra sealed eval"}
    # ---------------- event-timing prediction proxy from real video signals (leave-one-film-out) ----------------
    npz_path = R / "video_scene_signals.npz"
    pred_out = {"note": "machine-assisted ffmpeg cut reference; real-film frame-change signal prediction within next 1s (2 samples @2fps); leave-one-film-out; proxy not semantic world model"}
    if npz_path.exists():
        data = np.load(npz_path)
        Xs = []; ys = []; fs = []
        for key in FILM_KEYS:
            if f"{key}_ref" not in data: continue
            sig = {m: data[f"{key}_{m}"] for m in ["global_mae", "region_max_cell", "pan_comp_mae", "dhash_hamming"]}
            ref = set(int(x) for x in data[f"{key}_ref"])
            T = len(sig["global_mae"]); feats = []
            for t in range(4, T - 2):
                f = []
                for m in ["global_mae", "region_max_cell", "pan_comp_mae", "dhash_hamming"]:
                    a = sig[m]; f += [float(a[t]), float(a[t] - a[t - 1]), float(a[t - 1]), float(a[t - 2]), float(a[t - 3])]
                Xs.append(f); ys.append(1 if ((t + 1) in ref or (t + 2) in ref) else 0); fs.append(key)
        X = np.array(Xs, dtype=np.float64); y = np.array(ys, dtype=int); fs = np.array(fs)
        res = {}
        for key in FILM_KEYS:
            tr = fs != key; te = fs == key
            if len(set(y[tr])) < 2: continue
            clf = LogisticRegression(C=0.5, max_iter=2000, class_weight="balanced").fit(X[tr], y[tr])
            p = clf.predict_proba(X[te])[:, 1]; pred = (p >= 0.5).astype(int)
            res[key] = {"n_test": int(te.sum()), "positive_rate": round(float(y[te].mean()), 4), "accuracy": round(float(accuracy_score(y[te], pred)), 4),
                        "brier": round(float(brier_score_loss(y[te], p)), 4), "baseline_brier_majority": round(float(np.mean((y[te] - y[tr].mean()) ** 2)), 4),
                        "ece_10bin": round(float(sum(abs(np.mean(p[(p >= lo) & (p < hi)]) - np.mean(y[te][(p >= lo) & (p < hi)])) * np.mean((p >= lo) & (p < hi)) for lo, hi in zip(np.linspace(0, 1, 10)[:-1], np.linspace(0, 1, 10)[1:]) if np.any((p >= lo) & (p < hi)))), 4)}
        pred_out["leave_one_film_out"] = res
    out["event_timing_prediction_proxy"] = pred_out
    (R / "mini_gt_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    # save records + queries + human review template & validation helper
    (R / "mini_gt_records.jsonl").write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in records) + "\n", encoding="utf-8")
    (R / "mini_gt_queries.jsonl").write_text("\n".join(json.dumps(q, ensure_ascii=False) for q in out["queries"]) + "\n", encoding="utf-8")
    with (R / "annotations_review_template.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["film", "media_ms", "type", "machine_label", "human_label", "human_verified", "reviewer", "notes"])
        w.writeheader()
        for r in records:
            if r["kind"] in ("cut", "speech_segment", "clap_summary", "vad_summary"):
                w.writerow({"film": r["work"], "media_ms": r["media_ms"], "type": r["kind"], "machine_label": r["text"][:100], "human_label": "", "human_verified": "no", "reviewer": "", "notes": "machine-assisted; edit human_label and set human_verified=yes after review"})
    print(json.dumps({k: out[k] for k in ("query_counts", "modality_ablation", "degradations", "v2_protocol_mini_gt", "event_timing_prediction_proxy")}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
