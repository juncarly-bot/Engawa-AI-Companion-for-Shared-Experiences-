"""Prepare Stage-3 L4 inputs: 500-item improved teacher-label pool (314 Stage-2 unique
texts + 186 diverse synthetic dev-world observations across 16 genres) and 10 FLEURS dev
real audio clip descriptors (audio tar downloaded on Colab, not stored in git)."""
from __future__ import annotations
import gzip, json, random, re, unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
COG = HERE.parents[1]
STAGE2 = COG / "stage2"
OUT = STAGE3 / "data"; OUT.mkdir(exist_ok=True)


def norm(s): return re.sub(r"\s+", "", unicodedata.normalize("NFKC", s))


def main():
    items = []; seen = set()
    # 1) Stage2 unique labels (314 after dedupe)
    lab_files = [STAGE2 / "gpu" / "outputs" / "teacher_labels.jsonl", STAGE2 / "gpu" / "outputs" / "distill_labels.jsonl"]
    for p in lab_files:
        if p.exists():
            for l in p.read_text(encoding="utf-8").splitlines():
                if not l.strip(): continue
                d = json.loads(l); t = d.get("text", ""); k = norm(t)
                if not k or k in seen: continue
                seen.add(k)
                items.append({"id": f"old/{len(items):04d}", "text": t, "kind": d.get("kind", "text"), "source": "stage2_existing_unique", "v1_label": {"importance": d.get("importance"), "emotion": d.get("emotion"), "speak_or_silent": d.get("speak_or_silent"), "remember": d.get("remember")}})
                if len(items) >= 314: break
        if len(items) >= 314: break
    # 2) 186 diverse synthetic dev-world observations across 16 genres
    rng = random.Random(301)
    recs_path = STAGE3 / "data" / "dev_worlds" / "records.jsonl.gz"
    pool = []
    if recs_path.exists():
        with gzip.open(recs_path, "rt", encoding="utf-8") as f:
            for l in f:
                d = json.loads(l)
                if d.get("source") == "synthetic_oracle" or d.get("modality") in ("visual_observation", "audio_observation"):
                    if len(pool) < 20000 and rng.random() < 0.02:
                        pool.append(d)
    # balance across genres
    by_g = {}
    for d in pool: by_g.setdefault(d.get("genre", "?"), []).append(d)
    chosen = []
    for g in sorted(by_g):
        rng.shuffle(by_g[g]); chosen.extend(by_g[g][:12])
    rng.shuffle(chosen)
    added = 0
    for d in chosen:
        t = d.get("text", ""); k = norm(t)
        if not k or k in seen: continue
        seen.add(k)
        items.append({"id": f"new/{d.get('work_id')}/{d.get('id','x')}", "text": t, "kind": d.get("modality", "visual_observation"), "source": f"stage3_dev_synthetic_{d.get('genre','?')}"})
        added += 1
        if len(items) >= 500: break
    # if still short, sample more
    if len(items) < 500:
        rng.shuffle(pool)
        for d in pool:
            t = d.get("text", ""); k = norm(t)
            if not k or k in seen: continue
            seen.add(k); items.append({"id": f"new2/{len(items):04d}", "text": t, "kind": d.get("modality", "visual_observation"), "source": f"stage3_dev_synthetic_{d.get('genre','?')}"})
            if len(items) >= 500: break
    (OUT / "teacher_quality_items.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in items) + "\n", encoding="utf-8")
    # 3) FLEURS dev audio clip descriptors
    tsv = COG / "data_raw" / "fleurs_ja_dev.tsv"
    clips = []
    if tsv.exists():
        rows = []
        for line in tsv.read_text(encoding="utf-8").splitlines():
            p = line.split("\t")
            if len(p) >= 7 and 12 <= len(p[2].strip()) <= 90:
                rows.append({"id": p[0], "filename": p[1], "text": p[2].strip(), "gender": p[6]})
        rng2 = random.Random(303); rng2.shuffle(rows)
        clips = rows[:10]
    (OUT / "audio_clips.json").write_text(json.dumps(clips, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"teacher_items": len(items), "sources": {"old": sum(1 for x in items if x["source"].startswith("stage2")), "new": sum(1 for x in items if x["source"].startswith("stage3"))},
                      "genres_new": len(set(x["source"] for x in items if x["source"].startswith("stage3"))), "audio_clips": len(clips)}, ensure_ascii=False))
    print("sample new", next((x for x in items if x["source"].startswith("stage3")), None))


if __name__ == "__main__":
    main()
