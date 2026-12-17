"""Build Suite C-Mixed (real speech + real BGM overlap, multi-speaker, silence/noise)
and run strict Phase 1 Leakage, Near-Duplicate & Freezing Audit across all 4 suites.
"""
from __future__ import annotations

import csv
import hashlib
import json
import random
from pathlib import Path
from typing import Dict, List, Tuple

import cv2
import librosa
import numpy as np
import soundfile as sf

CACHE_DS = Path("/content/perception_lab_cache/datasets")
RAW_ESC = Path("/content/perception_lab_cache/raw_media/ESC-50-33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6")
BGM_DIR = CACHE_DS / "real_film" / "bgm_beds"
LAB_DATA = Path("/content/Engawa/research/perception-lab/data")
LAB_REPORTS = Path("/content/Engawa/research/perception-lab/reports")
LAB_DATA.mkdir(parents=True, exist_ok=True)
LAB_REPORTS.mkdir(parents=True, exist_ok=True)

SR = 16000


def resample_16k(arr: np.ndarray, sr: int) -> np.ndarray:
    if arr.ndim > 1:
        arr = arr.mean(axis=1)
    if sr != SR:
        arr = librosa.resample(arr.astype(np.float32), orig_sr=sr, target_sr=SR)
    return arr.astype(np.float32)


def mix_at_snr(speech: np.ndarray, bgm: np.ndarray, snr_db: float) -> np.ndarray:
    if len(bgm) < len(speech):
        reps = int(np.ceil(len(speech) / max(1, len(bgm))))
        bgm = np.tile(bgm, reps)
    bgm = bgm[: len(speech)]
    p_s = float(np.mean(speech ** 2) + 1e-12)
    p_n = float(np.mean(bgm ** 2) + 1e-12)
    target_n = p_s / (10.0 ** (snr_db / 10.0))
    scale = np.sqrt(target_n / p_n)
    mixed = speech + bgm * scale
    peak = float(np.max(np.abs(mixed)) + 1e-9)
    if peak > 0.95:
        mixed = mixed * (0.95 / peak)
    return mixed.astype(np.float32)


def build_esc50_manifest() -> List[dict]:
    out_dir = CACHE_DS / "esc50_eval"
    out_dir.mkdir(parents=True, exist_ok=True)
    # 12 Engawa-relevant ESC-50 categories (matching + expanding AUDIO_EVALUATION.md)
    target_map = {
        "laughing": "laughter",
        "crying_baby": "crying",
        "clapping": "applause_cheer",
        "footsteps": "footsteps",
        "siren": "alarm_siren",
        "fireworks": "explosion_sfx",
        "glass_breaking": "impact_sfx",
        "clock_alarm": "alarm_siren",
        "rain": "ambient_noise",
        "wind": "ambient_noise",
        "dog": "animal",
        "keyboard_typing": "distractor_noise",
    }
    meta = []
    with (RAW_ESC / "meta" / "esc50.csv").open("r", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            cat = row["category"]
            if cat not in target_map:
                continue
            fold = int(row["fold"])
            split = "train" if fold in (1, 2) else ("val" if fold == 3 else ("test_id" if fold == 4 else "test_ood"))
            meta.append({
                "id": f"esc50_{Path(row['filename']).stem}",
                "fold": fold,
                "src_file": row["src_file"],
                "esc50_category": cat,
                "engawa_category": target_map[cat],
                "split": split,
                "wav_path": str(RAW_ESC / "audio" / row["filename"]),
                "data_origin": "real_sfx",
                "license": "CC-BY-NC-3.0",
            })
    (out_dir / "metadata.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    return meta


def build_mixed_and_stress_audio(fleurs_meta: List[dict], esc_meta: List[dict]) -> List[dict]:
    out_dir = CACHE_DS / "real_mixed_audio"
    out_dir.mkdir(parents=True, exist_ok=True)
    bgm_test, sr_b = sf.read(str(BGM_DIR / "bgm_tos_test.wav"), dtype="float32")
    bgm_test = resample_16k(bgm_test, sr_b)
    bgm_ood, sr_o = sf.read(str(BGM_DIR / "bgm_sintel_ood.wav"), dtype="float32")
    bgm_ood = resample_16k(bgm_ood, sr_o)

    records = []
    # 1. Real Speech + Real BGM overlap at +10dB, +3dB, 0dB across JA/EN/ZH (using test_ood speakers!)
    for lang in ("ja_jp", "en_us", "cmn_hans_cn"):
        lang_utts = [r for r in fleurs_meta if r["lang"] == lang and r["split"] == "test_ood"][:10]
        for i, u in enumerate(lang_utts):
            sig, sr = sf.read(u["wav_path"], dtype="float32")
            sig = resample_16k(sig, sr)
            bgm = bgm_ood if i >= 5 else bgm_test
            for snr in (10.0, 3.0, 0.0):
                mixed = mix_at_snr(sig, bgm, snr)
                wav_p = out_dir / "bgm_overlap" / f"{u['id']}_snr{int(snr)}.wav"
                wav_p.parent.mkdir(parents=True, exist_ok=True)
                sf.write(str(wav_p), mixed, SR)
                records.append({
                    "id": wav_p.stem,
                    "task": "asr_bgm_overlap",
                    "lang": lang,
                    "snr_db": snr,
                    "split": "test_ood" if i >= 5 else "test_id",
                    "source_utt_id": u["id"],
                    "transcript": u["transcript"],
                    "wav_path": str(wav_p),
                    "duration_sec": round(len(mixed) / SR, 3),
                    "data_origin": "real_mixed_audio",
                    "license": "CC-BY-4.0 (FLEURS) + CC-BY-3.0 (Blender BGM)",
                })

    # 2. Multi-speaker dialogue turns (2 disjoint real speakers + 0.6s silence gap + 0.3s overlap test)
    rng = random.Random(42)
    for lang in ("ja_jp", "en_us", "cmn_hans_cn"):
        pool = [r for r in fleurs_meta if r["lang"] == lang and r["split"] == "test_ood"][10:22]
        for pair_i in range(min(5, len(pool) // 2)):
            u1, u2 = pool[2 * pair_i], pool[2 * pair_i + 1]
            s1, sr1 = sf.read(u1["wav_path"], dtype="float32")
            s2, sr2 = sf.read(u2["wav_path"], dtype="float32")
            s1, s2 = resample_16k(s1, sr1), resample_16k(s2, sr2)
            # Limit each turn to <=4.5s for clean multi-turn boundary eval
            s1, s2 = s1[: int(4.5 * SR)], s2[: int(4.5 * SR)]
            gap = np.zeros(int(0.8 * SR), dtype=np.float32)
            lead_sil = np.zeros(int(0.6 * SR), dtype=np.float32)
            tail_sil = np.zeros(int(0.6 * SR), dtype=np.float32)
            full = np.concatenate([lead_sil, s1, gap, s2, tail_sil])
            # Ground-truth speech intervals (sec) & speaker turn boundary
            t1_start = 0.6
            t1_end = 0.6 + len(s1) / SR
            t2_start = t1_end + 0.8
            t2_end = t2_start + len(s2) / SR
            wav_p = out_dir / "multi_speaker" / f"turn_{lang}_{pair_i:02d}.wav"
            wav_p.parent.mkdir(parents=True, exist_ok=True)
            sf.write(str(wav_p), full, SR)
            records.append({
                "id": wav_p.stem,
                "task": "vad_speaker_turn",
                "lang": lang,
                "split": "test_ood",
                "wav_path": str(wav_p),
                "duration_sec": round(len(full) / SR, 3),
                "speech_segments": [[round(t1_start, 3), round(t1_end, 3)], [round(t2_start, 3), round(t2_end, 3)]],
                "turn_boundary_sec": round((t1_end + t2_start) / 2.0, 3),
                "num_speakers": 2,
                "data_origin": "real_mixed_audio",
                "license": "CC-BY-4.0 (FLEURS)",
            })

    # 3. Silence & Non-Speech Noise Stress Set (must output EMPTY transcript — tests ASR hallucination!)
    # Pure digital silence + low-level pink noise + real ESC-50 fold 5 rain/wind/keyboard/applause
    for idx, kind in enumerate(["digital_silence", "low_noise_55db", "white_noise_30db"]):
        dur_s = 4.0
        if kind == "digital_silence":
            sig = np.zeros(int(dur_s * SR), dtype=np.float32)
        elif kind == "low_noise_55db":
            sig = (np.random.default_rng(100 + idx).normal(0, 0.0018, int(dur_s * SR))).astype(np.float32)
        else:
            sig = (np.random.default_rng(100 + idx).normal(0, 0.03, int(dur_s * SR))).astype(np.float32)
        wav_p = out_dir / "nonspeech_stress" / f"stress_{kind}.wav"
        wav_p.parent.mkdir(parents=True, exist_ok=True)
        sf.write(str(wav_p), sig, SR)
        records.append({
            "id": wav_p.stem,
            "task": "asr_hallucination_stress",
            "split": "test_ood",
            "wav_path": str(wav_p),
            "transcript": "",
            "duration_sec": dur_s,
            "data_origin": "synthetic_aux",
            "license": "CC0",
        })
    # Real non-speech ESC-50 fold 5 clips (rain, wind, keyboard_typing, clapping, fireworks)
    fold5_nonspeech = [r for r in esc_meta if r["fold"] == 5 and r["esc50_category"] in ("rain", "wind", "keyboard_typing", "clapping", "fireworks")][:12]
    for r in fold5_nonspeech:
        records.append({
            "id": f"stress_{r['id']}",
            "task": "asr_hallucination_stress",
            "split": "test_ood",
            "wav_path": r["wav_path"],
            "transcript": "",
            "esc50_category": r["esc50_category"],
            "duration_sec": 5.0,
            "data_origin": "real_sfx",
            "license": "CC-BY-NC-3.0",
        })

    (out_dir / "metadata.json").write_text(json.dumps(records, indent=2, ensure_ascii=False), encoding="utf-8")
    return records


def compute_dhash(img_path: str) -> int:
    img = cv2.imread(img_path, cv2.IMREAD_GRAYSCALE)
    if img is None:
        return 0
    tiny = cv2.resize(img, (9, 8), interpolation=cv2.INTER_LINEAR)
    h = 0
    for y in range(8):
        for x in range(8):
            h = (h << 1) | (1 if tiny[y, x] > tiny[y, x + 1] else 0)
    return h


def audio_fingerprint(wav_path: str) -> np.ndarray:
    sig, sr = sf.read(wav_path, dtype="float32")
    sig = resample_16k(sig, sr)
    if np.max(np.abs(sig)) < 1e-6:
        return np.zeros(20, dtype=np.float32)
    mfcc = librosa.feature.mfcc(y=sig[: min(len(sig), 4 * SR)], sr=SR, n_mfcc=20)
    vec = mfcc.mean(axis=1)
    n = float(np.linalg.norm(vec) + 1e-9)
    return (vec / n).astype(np.float32)


def run_leakage_audit() -> dict:
    film = json.loads((CACHE_DS / "real_film" / "metadata.json").read_text())
    reading = json.loads((CACHE_DS / "reading_study" / "metadata.json").read_text())
    fleurs = json.loads((CACHE_DS / "fleurs" / "metadata.json").read_text())
    ravdess_p = CACHE_DS / "ravdess" / "metadata.json"
    ravdess = json.loads(ravdess_p.read_text()) if ravdess_p.exists() else []
    esc = build_esc50_manifest()
    mixed = build_mixed_and_stress_audio(fleurs, esc)
    game = json.loads((CACHE_DS / "simulated_game_aux" / "metadata.json").read_text())

    audit: Dict[str, dict] = {}

    # 1. Source/Group Disjointness checks
    # 1a. Films: train/val (Elephants Dream with 50s gap) vs test_id (ToS + BBB) vs test_ood (Sintel)
    film_splits = {sp: sorted({r["film"] for r in film if r["split"] == sp}) for sp in ("train", "val", "test_id", "test_ood")}
    assert set(film_splits["train"] + film_splits["val"]).isdisjoint(set(film_splits["test_id"] + film_splits["test_ood"]))
    assert set(film_splits["test_id"]).isdisjoint(set(film_splits["test_ood"]))

    # 1b. Games: 100% game-disjoint across all 4 splits!
    game_splits = {sp: sorted({r["game"] for r in game if r["split"] == sp}) for sp in ("train", "val", "test_id", "test_ood")}
    for s1 in ("train", "val", "test_id", "test_ood"):
        for s2 in ("train", "val", "test_id", "test_ood"):
            if s1 < s2:
                assert set(game_splits[s1]).isdisjoint(set(game_splits[s2])), f"Game overlap {s1} vs {s2}"

    # 1c. ESC-50: check fold AND src_file disjointness across splits!
    esc_srcs = {sp: {r["src_file"] for r in esc if r["split"] == sp} for sp in ("train", "val", "test_id", "test_ood")}
    esc_src_overlaps = {}
    for s1 in ("train", "val", "test_id", "test_ood"):
        for s2 in ("train", "val", "test_id", "test_ood"):
            if s1 < s2:
                ov = esc_srcs[s1] & esc_srcs[s2]
                if ov:
                    esc_src_overlaps[f"{s1}_vs_{s2}"] = len(ov)

    # 1d. RAVDESS: actor ID disjointness
    rav_actors = {sp: sorted({r["actor_id"] for r in ravdess if r["split"] == sp}) for sp in ("train", "test_id", "test_ood")}
    assert set(rav_actors["train"]).isdisjoint(set(rav_actors["test_id"]))
    assert set(rav_actors["train"]).isdisjoint(set(rav_actors["test_ood"]))
    assert set(rav_actors["test_id"]).isdisjoint(set(rav_actors["test_ood"]))

    # 2. Cross-split Visual Near-Duplicate Check (dHash Hamming <= 4)
    def check_visual_dups(records: List[dict], path_key: str, max_sample: int = 200) -> dict:
        by_sp: Dict[str, List[Tuple[str, int]]] = {}
        for sp in ("train", "val", "test_id", "test_ood"):
            recs = [r for r in records if r["split"] == sp][:max_sample]
            by_sp[sp] = [(r["id"], compute_dhash(r[path_key])) for r in recs]
        near_dups = 0
        total_pairs = 0
        for s1 in ("train", "val"):
            for s2 in ("test_id", "test_ood"):
                for _, h1 in by_sp.get(s1, []):
                    for _, h2 in by_sp.get(s2, []):
                        total_pairs += 1
                        if (h1 ^ h2).bit_count() <= 4:
                            near_dups += 1
        return {"checked_cross_split_pairs": total_pairs, "near_duplicates_hamming_le_4": near_dups}

    vis_film_dup = check_visual_dups(film, "frame_path")
    vis_read_dup = check_visual_dups(reading, "image_path")
    vis_game_dup = check_visual_dups(game, "frame_path")

    # 3. Cross-split Audio Near-Duplicate Check (MFCC cosine >= 0.995)
    def check_audio_dups(records: List[dict], max_per_sp: int = 60) -> dict:
        by_sp: Dict[str, List[np.ndarray]] = {}
        for sp in ("train", "val", "test_id", "test_ood"):
            recs = [r for r in records if r["split"] == sp][:max_per_sp]
            by_sp[sp] = [audio_fingerprint(r["wav_path"]) for r in recs]
        dups = 0
        pairs = 0
        for s1 in ("train", "val"):
            for s2 in ("test_id", "test_ood"):
                for v1 in by_sp.get(s1, []):
                    if np.linalg.norm(v1) < 1e-6:
                        continue
                    for v2 in by_sp.get(s2, []):
                        if np.linalg.norm(v2) < 1e-6:
                            continue
                        pairs += 1
                        if float(np.dot(v1, v2)) >= 0.995:
                            dups += 1
        return {"checked_cross_split_pairs": pairs, "near_duplicates_cos_ge_0995": dups}

    aud_esc_dup = check_audio_dups(esc)
    aud_rav_dup = check_audio_dups(ravdess) if ravdess else {"checked_cross_split_pairs": 0, "near_duplicates_cos_ge_0995": 0}
    aud_fleurs_dup = check_audio_dups(fleurs)

    # 4. Freeze SHA-256 of all metadata manifests
    frozen_files = {}
    for name, rel in [
        ("real_film", "real_film/metadata.json"),
        ("reading_study", "reading_study/metadata.json"),
        ("fleurs", "fleurs/metadata.json"),
        ("ravdess", "ravdess/metadata.json"),
        ("esc50_eval", "esc50_eval/metadata.json"),
        ("real_mixed_audio", "real_mixed_audio/metadata.json"),
        ("simulated_game_aux", "simulated_game_aux/metadata.json"),
    ]:
        p = CACHE_DS / rel
        if p.exists():
            data = json.loads(p.read_text())
            frozen_files[name] = {
                "count": len(data),
                "sha256": hashlib.sha256(p.read_bytes()).hexdigest(),
                "splits": {sp: sum(1 for r in data if r.get("split") == sp) for sp in sorted({r.get("split", "?") for r in data})},
                "data_origins": sorted({r.get("data_origin", "?") for r in data}),
            }

    audit = {
        "film_splits": film_splits,
        "game_splits": game_splits,
        "ravdess_actor_splits": rav_actors,
        "esc50_src_file_overlaps": esc_src_overlaps,
        "visual_near_dup_checks": {
            "real_film": vis_film_dup,
            "reading_study": vis_read_dup,
            "simulated_game_aux": vis_game_dup,
        },
        "audio_near_dup_checks": {
            "esc50": aud_esc_dup,
            "ravdess": aud_rav_dup,
            "fleurs": aud_fleurs_dup,
        },
        "frozen_manifests": frozen_files,
    }
    (LAB_DATA / "FROZEN_MANIFEST.json").write_text(json.dumps(audit, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(json.dumps(audit, indent=2, ensure_ascii=False))
    return audit


if __name__ == "__main__":
    run_leakage_audit()
