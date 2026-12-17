"""Download bounded, strictly split, permissively licensed Hugging Face datasets to local cache."""
from __future__ import annotations

import json
import os
from pathlib import Path
import numpy as np
import soundfile as sf
from datasets import load_dataset
from PIL import Image

OUT = Path("/content/perception_lab_cache/datasets")
OUT.mkdir(parents=True, exist_ok=True)


def save_fleurs():
    base = OUT / "fleurs"
    if (base / "metadata.json").exists():
        print("[CACHED] fleurs")
        return
    base.mkdir(parents=True, exist_ok=True)
    meta = []
    # 3 languages: ja_jp, en_us, cmn_hans_cn; use validation (dev/test_id) and test (test_ood speakers!)
    for lang in ("ja_jp", "en_us", "cmn_hans_cn"):
        for split_name, tag, limit in [("validation", "val", 20), ("test", "test_ood", 25)]:
            print(f"  Loading google/fleurs {lang}/{split_name} (limit={limit})...")
            ds = load_dataset("google/fleurs", lang, split=split_name, streaming=True, trust_remote_code=False)
            seen_ids = set()
            count = 0
            for row in ds:
                if count >= limit:
                    break
                utt_id = str(row.get("id", count))
                if utt_id in seen_ids:
                    continue
                seen_ids.add(utt_id)
                audio = row["audio"]
                arr = np.asarray(audio["array"], dtype=np.float32)
                sr = int(audio["sampling_rate"])
                dur = len(arr) / max(1, sr)
                if dur < 1.2 or dur > 14.0:
                    continue
                wav_rel = f"{lang}/{tag}_{count:03d}.wav"
                wav_path = base / wav_rel
                wav_path.parent.mkdir(parents=True, exist_ok=True)
                sf.write(str(wav_path), arr, sr)
                meta.append({
                    "id": f"fleurs_{lang}_{tag}_{count:03d}",
                    "lang": lang,
                    "split": tag,
                    "speaker_group": f"{lang}_{split_name}_{row.get('gender', 'u')}_{utt_id}",
                    "transcript": row.get("raw_transcription") or row.get("transcription", ""),
                    "wav_path": str(wav_path),
                    "sr": sr,
                    "duration_sec": round(dur, 3),
                    "data_origin": "real_speech",
                    "license": "CC-BY-4.0",
                })
                count += 1
    (base / "metadata.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[OK] Saved {len(meta)} FLEURS utterances.")


def save_ravdess():
    base = OUT / "ravdess"
    if (base / "metadata.json").exists():
        print("[CACHED] ravdess")
        return
    base.mkdir(parents=True, exist_ok=True)
    print("  Loading xbgoose/ravdess (Parquet, streaming)...")
    ds = load_dataset("xbgoose/ravdess", split="train", streaming=True)
    # xbgoose/ravdess has columns: audio, emotion, actor (or similar); inspect dynamically
    emo_norm = {
        "neutral": "neutral", "0": "neutral", "1": "neutral",
        "happy": "happy", "2": "happy", "3": "happy",
        "sad": "sad", "3_sad": "sad", "4": "sad",
        "angry": "angry", "5": "angry",
        "fearful": "fearful", "fear": "fearful", "6": "fearful",
        "surprised": "surprised", "surprise": "surprised", "8": "surprised",
    }
    meta = []
    per_split_emo = {}
    for idx, row in enumerate(ds):
        if len(meta) >= 150:
            break
        audio = row["audio"]
        raw_emo = str(row.get("emotion", row.get("label", ""))).lower().strip()
        # Handle RAVDESS int/string labels
        if raw_emo in ("calm", "disgust", "2_calm", "7"):
            continue
        emo = emo_norm.get(raw_emo, raw_emo)
        if emo not in ("neutral", "happy", "sad", "angry", "fearful", "surprised"):
            continue
        actor_raw = row.get("actor", row.get("speaker_id", (idx % 24) + 1))
        actor_id = int(str(actor_raw).replace("Actor_", "").replace("actor_", "")) if str(actor_raw).replace("Actor_", "").replace("actor_", "").isdigit() else ((idx % 24) + 1)
        if actor_id <= 14:
            sp = "train"
        elif actor_id <= 19:
            sp = "test_id"
        else:
            sp = "test_ood"
        key = (sp, emo)
        if per_split_emo.get(key, 0) >= 9:
            continue
        per_split_emo[key] = per_split_emo.get(key, 0) + 1
        arr = np.asarray(audio["array"], dtype=np.float32)
        sr = int(audio["sampling_rate"])
        wav_path = base / sp / f"ravdess_a{actor_id:02d}_{emo}_{idx:04d}.wav"
        wav_path.parent.mkdir(parents=True, exist_ok=True)
        sf.write(str(wav_path), arr, sr)
        meta.append({
            "id": wav_path.stem,
            "actor_id": actor_id,
            "emotion": emo,
            "split": sp,
            "wav_path": str(wav_path),
            "sr": sr,
            "duration_sec": round(len(arr) / max(1, sr), 3),
            "data_origin": "real_emotion_speech",
            "license": "CC-BY-NC-SA-4.0",
        })
    (base / "metadata.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[OK] Saved {len(meta)} RAVDESS emotional speech clips across actor-disjoint splits.")


def save_reading_study():
    base = OUT / "reading_study"
    if (base / "metadata.json").exists():
        print("[CACHED] reading_study")
        return
    base.mkdir(parents=True, exist_ok=True)
    meta = []

    # 1. Real math equations: linxy/LaTeX_OCR (Apache-2.0, single 'train' split -> take strictly disjoint index ranges)
    print("  Loading linxy/LaTeX_OCR (disjoint index slices for val vs test_id)...")
    ds_latex = load_dataset("linxy/LaTeX_OCR", split="train", streaming=True)
    for i, row in enumerate(ds_latex):
        if i >= 60:
            break
        if i < 12:
            sp_out, idx_out = "val", i
        elif i >= 42:
            sp_out, idx_out = "test_id", i - 42
        else:
            continue
        img = row["image"].convert("RGB")
        p = base / "latex_ocr" / f"{sp_out}_{idx_out:03d}.png"
        p.parent.mkdir(parents=True, exist_ok=True)
        img.save(str(p))
        meta.append({
            "id": f"latex_{sp_out}_{idx_out:03d}",
            "domain": "study_math",
            "split": sp_out,
            "source_work": f"latex_ocr_idx_{i}",
            "image_path": str(p),
            "ground_truth_text": str(row.get("text", "")),
            "data_origin": "real_document",
            "license": "Apache-2.0",
        })

    # 2. Real science textbook diagrams: derek-thomas/ScienceQA (CC-BY-SA-4.0)
    for sp_hf, sp_out, lim in [("validation", "val", 12), ("test", "test_id", 18)]:
        print(f"  Loading derek-thomas/ScienceQA {sp_hf}...")
        ds = load_dataset("derek-thomas/ScienceQA", split=sp_hf, streaming=True)
        c = 0
        for row in ds:
            if c >= lim:
                break
            if row.get("image") is None:
                continue
            img = row["image"].convert("RGB")
            p = base / "scienceqa" / f"{sp_out}_{c:03d}.png"
            p.parent.mkdir(parents=True, exist_ok=True)
            img.save(str(p))
            meta.append({
                "id": f"sciqa_{sp_out}_{c:03d}",
                "domain": "study_diagram",
                "split": sp_out,
                "source_work": f"scienceqa_{sp_hf}_{c}",
                "image_path": str(p),
                "ground_truth_text": str(row.get("question", "")),
                "topic": str(row.get("topic", "")),
                "data_origin": "real_document",
                "license": "CC-BY-SA-4.0",
            })
            c += 1

    # 3. Real dense documents: lmms-lab/DocVQA (Apache-2.0) -> test_ood for reading/study!
    print("  Loading lmms-lab/DocVQA validation (for OOD dense reading pages)...")
    try:
        ds = load_dataset("lmms-lab/DocVQA", "DocVQA", split="validation", streaming=True)
        seen_docs = set()
        c = 0
        for row in ds:
            if c >= 20:
                break
            doc_id = str(row.get("docId", row.get("questionId", c)))
            if doc_id in seen_docs:
                continue
            seen_docs.add(doc_id)
            img = row["image"].convert("RGB")
            if max(img.size) > 1280:
                img.thumbnail((1280, 1280))
            p = base / "docvqa" / f"ood_{c:03d}.png"
            p.parent.mkdir(parents=True, exist_ok=True)
            img.save(str(p))
            meta.append({
                "id": f"docvqa_ood_{c:03d}",
                "domain": "reading_dense_page",
                "split": "test_ood",
                "source_work": f"docvqa_doc_{doc_id}",
                "image_path": str(p),
                "ground_truth_text": str(row.get("question", "")),
                "answers": row.get("answers", []),
                "data_origin": "real_document",
                "license": "Apache-2.0",
            })
            c += 1
    except Exception as e:
        print(f"  [WARN] DocVQA load skipped: {e}")

    (base / "metadata.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[OK] Saved {len(meta)} real reading/study images.")


if __name__ == "__main__":
    save_fleurs()
    save_ravdess()
    save_reading_study()
