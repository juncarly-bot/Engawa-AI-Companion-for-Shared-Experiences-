"""Prepare Stage-4 real-data evaluation inputs (FLEURS ja dev selections, ESC-50 metadata)."""
from __future__ import annotations
import csv, json, random, re
from pathlib import Path
import requests

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
DATA = STAGE4 / "data"; DATA.mkdir(exist_ok=True)
RAW = STAGE4 / "data_raw"


def main():
    rows = []
    for line in (RAW / "fleurs_ja_dev.tsv").read_text(encoding="utf-8").splitlines():
        p = line.split("\t")
        if len(p) >= 7 and p[1].endswith(".wav"):
            rows.append({"id": p[0], "filename": p[1], "text": p[2].strip(), "gender": p[6]})
    # dedupe transcript to avoid repetition, deterministic shuffle seed 404
    seen = set(); uniq = []
    for r in rows:
        k = re.sub(r"\s+", "", r["text"])
        if k in seen: continue
        seen.add(k); uniq.append(r)
    rng = random.Random(404)
    male = [r for r in uniq if r["gender"] == "MALE"]; female = [r for r in uniq if r["gender"] == "FEMALE"]
    rng.shuffle(male); rng.shuffle(female)
    whisper = female[:16] + male[:24]
    qwen = male[24:34]
    rng.shuffle(whisper); rng.shuffle(qwen)
    # length buckets for CER report (<=60, 61-120, >120 chars)
    for c in whisper:
        c["n_chars"] = len(c["text"])
    (DATA / "fleurs_whisper_40.json").write_text(json.dumps(whisper, ensure_ascii=False, indent=2), encoding="utf-8")
    (DATA / "fleurs_qwen_10.json").write_text(json.dumps(qwen, ensure_ascii=False, indent=2), encoding="utf-8")
    # ESC-50 metadata (CC BY-NC 4.0; audio downloaded ephemerally on Colab, not committed)
    meta = DATA / "esc50_meta.csv"
    if not meta.exists():
        r = requests.get("https://raw.githubusercontent.com/karoldvl/ESC-50/master/meta/esc50.csv", timeout=60)
        r.raise_for_status(); meta.write_bytes(r.content)
    mrows = list(csv.DictReader(meta.open(encoding="utf-8")))
    classes = sorted({r["category"] for r in mrows})
    print(json.dumps({"fleurs_whisper": len(whisper), "fleurs_qwen": len(qwen), "whisper_gender": {g: sum(1 for c in whisper if c["gender"] == g) for g in ("MALE", "FEMALE")},
                      "whisper_chars_mean": round(sum(c["n_chars"] for c in whisper) / len(whisper), 1),
                      "esc50_clips": len(mrows), "esc50_classes": len(classes), "folds": sorted({r["fold"] for r in mrows})}, ensure_ascii=False))
    print("sample whisper:", whisper[0]["filename"], whisper[0]["text"][:50])


if __name__ == "__main__":
    main()
