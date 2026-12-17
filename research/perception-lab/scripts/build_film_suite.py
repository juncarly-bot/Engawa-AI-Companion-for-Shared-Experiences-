"""Build Suite A: Real Cinema & Animation Multimodal Dataset from 4 CC-BY Blender Open Movies.

Strict film-disjoint split:
  - train:    Elephants Dream (30s - 210s)
  - val:      Elephants Dream (260s - 380s, 50s buffer gap)
  - test_id:  Tears of Steel (40s - 220s) + Big Buck Bunny trailer (0s - 32s)
  - test_ood: Sintel trailer (0s - 50s, completely unseen fantasy/anime-style film)
"""
from __future__ import annotations

import json
import subprocess
from pathlib import Path
import cv2
import numpy as np
import soundfile as sf

RAW = Path("/content/perception_lab_cache/raw_media")
OUT = Path("/content/perception_lab_cache/datasets/real_film")
OUT.mkdir(parents=True, exist_ok=True)


def extract_media(video_path: Path, stem: str, start_s: int, duration_s: int) -> tuple[Path, Path]:
    frames_dir = OUT / "frames" / stem
    wav_path = OUT / "audio" / f"{stem}.wav"
    frames_dir.mkdir(parents=True, exist_ok=True)
    wav_path.parent.mkdir(parents=True, exist_ok=True)

    if not list(frames_dir.glob("frame_*.jpg")):
        subprocess.run(
            [
                "ffmpeg", "-y", "-ss", str(start_s), "-t", str(duration_s),
                "-i", str(video_path),
                "-vf", "fps=1,scale=640:360:force_original_aspect_ratio=decrease,pad=640:360:(ow-iw)/2:(oh-ih)/2",
                "-q:v", "3",
                str(frames_dir / "frame_%04d.jpg"),
            ],
            check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
    if not wav_path.exists():
        subprocess.run(
            [
                "ffmpeg", "-y", "-ss", str(start_s), "-t", str(duration_s),
                "-i", str(video_path),
                "-ac", "1", "-ar", "16000", "-f", "wav", str(wav_path),
            ],
            check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
    return frames_dir, wav_path


def hsv_hist_distance(img_a: np.ndarray, img_b: np.ndarray) -> float:
    hsv_a = cv2.cvtColor(img_a, cv2.COLOR_BGR2HSV)
    hsv_b = cv2.cvtColor(img_b, cv2.COLOR_BGR2HSV)
    hist_a = cv2.calcHist([hsv_a], [0, 1], None, [24, 16], [0, 180, 0, 256])
    hist_b = cv2.calcHist([hsv_b], [0, 1], None, [24, 16], [0, 180, 0, 256])
    cv2.normalize(hist_a, hist_a)
    cv2.normalize(hist_b, hist_b)
    return float(cv2.compareHist(hist_a, hist_b, cv2.HISTCMP_BHATTACHARYYA))


def analyze_film_timeline(stem: str, film_name: str, split: str, license_str: str, frames_dir: Path, wav_path: Path) -> list[dict]:
    frames = sorted(frames_dir.glob("frame_*.jpg"))
    audio, sr = sf.read(str(wav_path), dtype="float32")
    records = []
    prev_img = None
    raw_metrics = []
    for t, fp in enumerate(frames):
        img = cv2.imread(str(fp))
        if prev_img is None:
            bhat, l1 = 0.0, 0.0
        else:
            bhat = hsv_hist_distance(prev_img, img)
            l1 = float(np.mean(np.abs(img.astype(np.float32) - prev_img.astype(np.float32))) / 255.0)
        prev_img = img
        s0, s1 = t * sr, min(len(audio), (t + 1) * sr)
        seg = audio[s0:s1]
        rms = float(np.sqrt(np.mean(seg * seg) + 1e-12))
        db = float(20.0 * np.log10(max(rms, 1e-6)))
        raw_metrics.append((fp, bhat, l1, db))

    prev_db = -60.0
    for t, (fp, bhat, l1, db) in enumerate(raw_metrics):
        is_cut = bool(t > 0 and bhat >= 0.38 and l1 >= 0.14)
        is_silence = bool(db < -42.0)
        is_audio_surge = bool(t > 0 and not is_silence and (db - prev_db) >= 10.0 and db > -24.0)
        chunk_path = OUT / "audio_chunks" / stem / f"sec_{t:04d}.wav"
        chunk_path.parent.mkdir(parents=True, exist_ok=True)
        if not chunk_path.exists():
            s0, s1 = t * sr, min(len(audio), (t + 1) * sr)
            seg = audio[s0:s1]
            if len(seg) < sr:
                seg = np.pad(seg, (0, sr - len(seg)))
            sf.write(str(chunk_path), seg, sr)

        records.append({
            "id": f"film_{stem}_{t:04d}",
            "film": film_name,
            "stem": stem,
            "split": split,
            "t_sec": t,
            "frame_path": str(fp),
            "audio_1s_path": str(chunk_path),
            "full_audio_path": str(wav_path),
            "gt_scene_cut": is_cut,
            "gt_audio_silence": is_silence,
            "gt_audio_surge": is_audio_surge,
            "hsv_bhattacharyya": round(bhat, 4),
            "pixel_l1": round(l1, 4),
            "audio_dbfs": round(db, 2),
            "data_origin": "real_film",
            "license": license_str,
        })
        prev_db = db
    return records


def main() -> None:
    specs = [
        ("ed_train", "Elephants Dream", "train", "CC-BY-2.5", RAW / "elephants_dream_480p.mov", 30, 180),
        ("ed_val", "Elephants Dream", "val", "CC-BY-2.5", RAW / "elephants_dream_480p.mov", 260, 120),
        ("tos_test", "Tears of Steel", "test_id", "CC-BY-3.0", RAW / "tears_of_steel_720p.mov", 40, 180),
        ("bbb_test", "Big Buck Bunny", "test_id", "CC-BY-3.0", RAW / "big_buck_bunny_480p.mov", 0, 32),
        ("sintel_ood", "Sintel", "test_ood", "CC-BY-3.0", RAW / "sintel_trailer_480p.mp4", 0, 50),
    ]
    all_records = []
    for stem, film, split, lic, vpath, start_s, dur_s in specs:
        print(f"Processing {stem} ({film}, split={split}, {start_s}s..{start_s+dur_s}s)...")
        fdir, wpath = extract_media(vpath, stem, start_s, dur_s)
        recs = analyze_film_timeline(stem, film, split, lic, fdir, wpath)
        n_cuts = sum(r["gt_scene_cut"] for r in recs)
        n_sil = sum(r["gt_audio_silence"] for r in recs)
        n_surge = sum(r["gt_audio_surge"] for r in recs)
        print(f"  -> {len(recs)} frames | cuts={n_cuts} | silence={n_sil} | audio_surge={n_surge}")
        all_records.extend(recs)

    bgm_dir = OUT / "bgm_beds"
    bgm_dir.mkdir(parents=True, exist_ok=True)
    for tag, vpath, ss, dur in [
        ("bgm_ed_train", RAW / "elephants_dream_480p.mov", 5, 25),
        ("bgm_tos_test", RAW / "tears_of_steel_720p.mov", 650, 25),
        ("bgm_sintel_ood", RAW / "sintel_trailer_480p.mp4", 2, 25),
    ]:
        out_w = bgm_dir / f"{tag}.wav"
        if not out_w.exists():
            subprocess.run(
                ["ffmpeg", "-y", "-ss", str(ss), "-t", str(dur), "-i", str(vpath), "-ac", "1", "-ar", "16000", str(out_w)],
                check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )

    (OUT / "metadata.json").write_text(json.dumps(all_records, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"[OK] Saved {len(all_records)} real film multimodal timeline frames -> {OUT / 'metadata.json'}")


if __name__ == "__main__":
    main()
