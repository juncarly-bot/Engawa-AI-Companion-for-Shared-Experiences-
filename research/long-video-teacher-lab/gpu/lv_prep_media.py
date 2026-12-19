"""Colab media preparation for the Long-Video Teacher Lab (CPU runtime is enough).

Downloads public evaluation videos (LongVideoBench mirror + Video-MME mirror),
official subtitles, and dev films EPHEMERALLY into /content/lv_work (never
committed). Samples 64 uniformly spaced frames (max side 448) per media entry,
extracts audio-event tags with the published Stage-6 CRNN v2 ONNX model
(inference only; no retraining), and writes metadata JSON per entry.

Expected uploaded inputs in /content (or /content/lv_work):
  lvb_public_manifest.json (public_eval_manifest.json)
  vmme_public_manifest.json
  dev_narrative_suite.json
  s6_audio_crnn_v2.onnx
Outputs:
  /content/lv_work/... (frames/, meta/, public/, dev/)
  /content/lv_out/prep_summary.json
"""
import concurrent.futures
import csv
import io
import json
import math
import os
import shutil
import subprocess
import sys
import tarfile
import time
import traceback
from pathlib import Path

import numpy as np
import requests
from PIL import Image

WORK = Path("/content/lv_work")
OUT = Path("/content/lv_out")
FRAMES_DIR = WORK / "frames"
META_DIR = WORK / "meta"
N_FRAMES = 64
MAX_SIDE = 448
AUDIO_SR = 16000
AUDIO_WIN = 5.0
AUDIO_WINDOW_S = 30.0
FFMPEG = shutil.which("ffmpeg") or "ffmpeg"


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def ensure_module(mod, pkg=None):
    try:
        __import__(mod)
        return
    except Exception as e:
        log(f"module {mod} missing ({e!r}); pip installing {pkg or mod}")
    r = subprocess.run([sys.executable, "-m", "pip", "install", "-q", pkg or mod], capture_output=True, text=True, timeout=600)
    log(f"pip install {pkg or mod} rc={r.returncode}")
    if r.returncode != 0:
        log("pip stderr tail: " + (r.stderr or "")[-600:])


def download(url, dst, timeout=600):
    dst = Path(dst)
    if dst.exists() and dst.stat().st_size > 100:
        return dst.stat().st_size
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_suffix(dst.suffix + ".part")
    t0 = time.time()
    with requests.get(url, stream=True, timeout=timeout) as r:
        r.raise_for_status()
        total = int(r.headers.get("content-length", 0))
        done = 0
        with open(tmp, "wb") as f:
            for chunk in r.iter_content(1 << 20):
                if chunk:
                    f.write(chunk)
                    done += len(chunk)
    os.replace(tmp, dst)
    sz = dst.stat().st_size
    log(f"downloaded {dst.name} {sz/1e6:.1f} MB in {time.time()-t0:.1f}s (header={total/1e6:.1f}MB)")
    return sz


def parse_hms(s):
    s = str(s).strip().replace(",", ".")
    parts = s.split(":")
    if len(parts) == 3:
        return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
    if len(parts) == 2:
        return int(parts[0]) * 60 + float(parts[1])
    return float(parts[0])


def parse_srt_text(text):
    lines = text.replace("\r\n", "\n").replace("\r", "\n").replace("\ufeff", "").split("\n")
    out = []
    i = 0
    while i < len(lines):
        ln = lines[i].strip()
        if "-->" in ln:
            a, b = ln.split("-->")
            st = parse_hms(a.strip().split(" ")[0])
            en = parse_hms(b.strip().split(" ")[0])
            txt = []
            j = i + 1
            while j < len(lines) and lines[j].strip() != "":
                if "-->" not in lines[j] and not lines[j].strip().isdigit():
                    txt.append(lines[j].strip())
                j += 1
            s = " ".join(txt).strip()
            if s:
                out.append({"start_s": round(st, 3), "end_s": round(en, 3), "text": s})
            i = j
        else:
            i += 1
    return out


def parse_lvb_sub(path):
    raw = json.loads(Path(path).read_text(encoding="utf-8"))
    out = []
    for e in raw:
        if isinstance(e, dict) and "start" in e and "line" in e:
            out.append({
                "start_s": round(parse_hms(e["start"]), 3),
                "end_s": round(parse_hms(e.get("end", e["start"])), 3),
                "text": str(e["line"]).strip(),
            })
    return out


def format_subs(subs, clip_end, max_chars=15000):
    lines = []
    for e in subs:
        if e["end_s"] < 0 or e["start_s"] > clip_end:
            continue
        t = max(0.0, min(e["start_s"], clip_end))
        mm = int(t // 60)
        ss = int(t % 60)
        lines.append(f"[{mm:02d}:{ss:02d}] {e['text']}")
    text = "\n".join(lines)
    if len(text) > max_chars:
        text = text[:max_chars].rsplit("\n", 1)[0] + "\n...[transcript truncated]"
    return text


def get_esc50_classes():
    p = WORK / "esc50_classes.json"
    fallback = sorted([
        "dog", "rooster", "pig", "cow", "frog", "cat", "hen", "insects", "sheep", "crow",
        "rain", "sea_waves", "crackling_fire", "crickets", "chirping_birds", "water_drops",
        "wind", "pouring_water", "toilet_flush", "thunderstorm", "crying_baby", "sneezing",
        "clapping", "breathing", "coughing", "footsteps", "laughing", "brushing_teeth",
        "snoring", "drinking_sipping", "door_wood_knock", "mouse_click", "keyboard_typing",
        "door_wood_creaks", "can_opening", "washing_machine", "vacuum_cleaner", "clock_alarm",
        "clock_tick", "glass_breaking", "helicopter", "chainsaw", "siren", "car_horn",
        "engine", "train", "church_bells", "airplane", "fireworks", "hand_saw",
    ])
    try:
        url = "https://raw.githubusercontent.com/karoldvl/ESC-50/master/meta/esc50.csv"
        r = requests.get(url, timeout=60)
        r.raise_for_status()
        rows = list(csv.DictReader(io.StringIO(r.text)))
        classes = sorted({row["category"] for row in rows})
        if len(classes) != 50:
            raise ValueError(f"expected 50 classes, got {len(classes)}")
        p.write_text(json.dumps(classes, ensure_ascii=False), encoding="utf-8")
        log(f"ESC-50 classes from CSV: {len(classes)}")
        return classes
    except Exception as e:
        log(f"ESC-50 CSV failed ({e!r}); using fallback list")
        p.write_text(json.dumps(fallback, ensure_ascii=False), encoding="utf-8")
        return fallback


class AudioTagger:
    def __init__(self, onnx_path, classes):
        import onnxruntime as ort
        self.classes = classes
        self.sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
        self.in_name = self.sess.get_inputs()[0].name
        self.in_shape = self.sess.get_inputs()[0].shape
        self.out_shape = self.sess.get_outputs()[0].shape
        log(f"CRNN ONNX input={self.in_name}:{self.in_shape} output={self.out_shape}")
        self.backend = None
        self.mel_tf = None
        try:
            import torch
            import torchaudio
            self.torch = torch
            self.mel_tf = torchaudio.transforms.MelSpectrogram(
                sample_rate=AUDIO_SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000
            )
            self.backend = "torchaudio_mel_spectrogram"
        except Exception as e:
            log(f"torchaudio unavailable ({e!r}); will try librosa fallback")

    def features(self, wav_batch):
        if self.backend == "torchaudio_mel_spectrogram":
            with self.torch.no_grad():
                x = self.torch.from_numpy(wav_batch.astype(np.float32))
                m = self.mel_tf(x)
                m = self.torch.log(m + 1e-5)
                m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
                return m.unsqueeze(1).numpy().astype(np.float32)
        import librosa
        feats = []
        for w in wav_batch:
            m = librosa.feature.melspectrogram(y=w, sr=AUDIO_SR, n_fft=512, hop_length=160, n_mels=64, fmin=40, fmax=8000)
            m = np.log(m + 1e-5)
            m = (m - m.mean()) / (m.std() + 1e-5)
            if m.shape[1] < 501:
                m = np.pad(m, ((0, 0), (0, 501 - m.shape[1])))
            feats.append(m[:, :501][None, :, :])
        return np.stack(feats, axis=0).astype(np.float32)

    def predict(self, wav, batch=32):
        n = max(1, int(math.ceil(len(wav) / int(AUDIO_SR * AUDIO_WIN))))
        padded = np.zeros(n * int(AUDIO_SR * AUDIO_WIN), dtype=np.float32)
        padded[:len(wav)] = wav[:n * int(AUDIO_SR * AUDIO_WIN)]
        wins = padded.reshape(n, int(AUDIO_SR * AUDIO_WIN))
        traces = []
        for i in range(0, n, batch):
            x = self.features(wins[i:i + batch])
            logits = self.sess.run(None, {self.in_name: x})[0]
            p = 1.0 / (1.0 + np.exp(-np.clip(logits, -30, 30)))
            if p.ndim == 3:
                if p.shape[1] == len(self.classes):
                    p = np.transpose(p, (0, 2, 1))
                traces.append(p)
            else:
                traces.append(p[:, None, :])
        return np.concatenate(traces, 0)

    def summarize(self, trace, total_s):
        n = trace.shape[0]
        windows = []
        for i in range(n):
            tr = trace[i]
            scores = tr.max(axis=0)
            order = np.argsort(-scores)
            top = []
            for k in order[:3]:
                sc = float(scores[k])
                if sc >= 0.30:
                    top.append({"label": self.classes[int(k)], "score": round(sc, 3)})
            if top:
                windows.append({"start_s": round(i * AUDIO_WIN, 2), "end_s": round(min((i + 1) * AUDIO_WIN, total_s), 2), "top": top})
        lines = []
        nblocks = int(math.ceil(total_s / AUDIO_WINDOW_S))
        for b in range(nblocks):
            a = b * AUDIO_WINDOW_S
            z = min((b + 1) * AUDIO_WINDOW_S, total_s)
            agg = {}
            for w in windows:
                if a <= w["start_s"] < z:
                    label = w["top"][0]["label"]
                    if label not in agg:
                        agg[label] = {"count": 0, "score_sum": 0.0}
                    agg[label]["count"] += 1
                    agg[label]["score_sum"] += w["top"][0]["score"]
            mm, ss = int(a // 60), int(a % 60)
            if agg:
                items = sorted(agg.items(), key=lambda kv: (-kv[1]["count"], -kv[1]["score_sum"]))[:4]
                parts = [f"{k}({v['count']}x,avg{v['score_sum']/v['count']:.2f})" for k, v in items]
                lines.append(f"[{mm:02d}:{ss:02d}] " + ", ".join(parts))
        return windows, lines


def extract_audio_raw(video_path, end_s, raw_path):
    cmd = [FFMPEG, "-v", "error", "-y", "-i", str(video_path), "-t", str(float(end_s)),
           "-ar", str(AUDIO_SR), "-ac", "1", "-f", "f32le", str(raw_path)]
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        return None, (r.stderr or "")[-300:]
    arr = np.fromfile(raw_path, dtype=np.float32)
    try:
        raw_path.unlink()
    except OSError:
        pass
    return arr, None


def sample_frames(reader, fps, n_total, end_s, out_dir):
    out_dir.mkdir(parents=True, exist_ok=True)
    end_idx = max(0, min(n_total - 1, int(round(end_s * fps)) - 1))
    idxs = np.linspace(0, end_idx, N_FRAMES)
    idxs = np.clip(np.round(idxs).astype(int), 0, n_total - 1)
    batch = reader.get_batch(idxs.tolist()).asnumpy()
    times = [round(float(i) / fps, 3) for i in idxs]
    for i, arr in enumerate(batch):
        img = Image.fromarray(arr)
        w, h = img.size
        if max(w, h) > MAX_SIDE:
            if w >= h:
                img = img.resize((MAX_SIDE, max(1, int(round(h * MAX_SIDE / w)))), Image.BILINEAR)
            else:
                img = img.resize((max(1, int(round(w * MAX_SIDE / h))), MAX_SIDE), Image.BILINEAR)
        img.save(out_dir / f"{i:02d}.jpg", quality=88)
    return times


def process_public_entry(it, dataset, video_path, subs, tagger, decord, raw_tmp):
    key = it["video_id"]
    meta_path = META_DIR / f"{key}.json"
    frame_dir = FRAMES_DIR / key
    if meta_path.exists() and (frame_dir / "63.jpg").exists():
        try:
            old = json.loads(meta_path.read_text(encoding="utf-8"))
            if "error" not in old and old.get("dataset") == dataset:
                return old
        except Exception:
            pass
    t0 = time.time()
    reader = decord.VideoReader(str(video_path), ctx=decord.cpu(0))
    fps = float(reader.get_avg_fps())
    n_total = len(reader)
    dur = n_total / fps if fps > 0 else float(it["duration_s"])
    clip_end = min(float(it["duration_s"]), dur) if dur > 0 else float(it["duration_s"])
    if not (frame_dir / "63.jpg").exists():
        times = sample_frames(reader, fps, n_total, clip_end, frame_dir)
    else:
        idxs = np.linspace(0, max(0, min(n_total - 1, int(round(clip_end * fps)) - 1)), N_FRAMES)
        times = [round(float(i) / fps, 3) for i in np.clip(np.round(idxs).astype(int), 0, n_total - 1)]
    wav, aerr = extract_audio_raw(video_path, clip_end, raw_tmp)
    has_audio = wav is not None and len(wav) > 100
    if has_audio:
        trace = tagger.predict(wav)
        win, lines = tagger.summarize(trace, clip_end)
        del wav
    else:
        win, lines = [], []
    stext = format_subs(subs, clip_end)
    meta = {
        "key": key, "kind": "public", "dataset": dataset, "bucket": it["bucket"],
        "duration_s": round(dur, 2), "clip_end_s": round(clip_end, 2), "fps": round(fps, 3),
        "n_total_frames": n_total, "frame_times": times, "subtitle_count": len(subs),
        "subtitle_chars": len(stext), "subtitle_text": stext,
        "has_audio": bool(has_audio), "audio_extract_error": aerr,
        "audio_event_windows": win, "audio_event_lines": lines, "audio_event_text": "\n".join(lines),
        "topic_category": it.get("topic_category") or it.get("sub_category"),
        "question_categories": it.get("question_categories"),
        "source": "LongVideoBench validation (public, CC-BY-NC-SA 4.0)" if dataset == "lvb" else "Video-MME (public evaluation, research use)",
    }
    meta_path.parent.mkdir(exist_ok=True)
    meta_path.write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
    log(f"{dataset} {key}: dur={clip_end:.1f}s fps={fps:.2f} has_audio={has_audio} subs={len(subs)} audio_lines={len(lines)} prep={time.time()-t0:.1f}s")
    return meta


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    OUT.mkdir(parents=True, exist_ok=True)
    FRAMES_DIR.mkdir(parents=True, exist_ok=True)
    META_DIR.mkdir(parents=True, exist_ok=True)
    ensure_module("decord", "decord")
    ensure_module("onnxruntime", "onnxruntime")
    ensure_module("torchaudio", "torchaudio")
    ensure_module("librosa", "librosa")
    # stage inputs from /content if needed
    for fn in ("public_eval_manifest.json", "vmme_public_manifest.json", "dev_narrative_suite.json", "s6_audio_crnn_v2.onnx"):
        src = Path("/content") / fn
        dst = WORK / fn
        if not dst.exists() and src.exists():
            shutil.copyfile(src, dst)
        elif src.exists() and src.stat().st_size != dst.stat().st_size:
            shutil.copyfile(src, dst)
    t_start = time.time()
    lvb = json.loads((WORK / "public_eval_manifest.json").read_text(encoding="utf-8"))
    vmme = json.loads((WORK / "vmme_public_manifest.json").read_text(encoding="utf-8"))
    dev = json.loads((WORK / "dev_narrative_suite.json").read_text(encoding="utf-8"))
    pub_dir = WORK / "public"
    subs_lvb = pub_dir / "subs"
    subs_vmme = pub_dir / "subs_vmme"
    dev_dir = WORK / "dev"

    lvb_items = []
    for bucket, items in lvb["buckets"].items():
        for it in items:
            x = dict(it); x["bucket"] = bucket; lvb_items.append(x)
    vmme_items = []
    for bucket, items in vmme["buckets"].items():
        for it in items:
            x = dict(it); x["bucket"] = bucket; vmme_items.append(x)

    def dl_task(url, dst):
        try:
            return str(dst), download(url, dst)
        except Exception as e:
            return str(dst), f"ERROR {e!r}"

    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
        futs = []
        for it in lvb_items:
            futs.append(ex.submit(dl_task, it["video_url"], pub_dir / f"{it['video_id']}.mp4"))
        for it in vmme_items:
            futs.append(ex.submit(dl_task, it["video_url"], pub_dir / f"{it['video_id']}.mp4"))
            futs.append(ex.submit(dl_task, it["subtitle_url"], subs_vmme / f"{it['video_id']}.srt"))
        # LvB subtitles tar only if not already extracted
        need_lvb_subs = [it for it in lvb_items if not (subs_lvb / f"{it['video_id']}.json").exists()]
        sub_tar = WORK / "subtitles.tar"
        if need_lvb_subs:
            futs.append(ex.submit(dl_task, lvb["subtitle_tar_url"], sub_tar))
        for film in dev["films"]:
            futs.append(ex.submit(dl_task, film["video_url"], dev_dir / f"{film['film_id']}.mp4"))
        futs.append(ex.submit(dl_task, "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt", dev_dir / "dev_5min_tears_of_steel.srt"))
        futs.append(ex.submit(dl_task, "https://archive.org/download/night_of_the_living_dead_dvd/Night.asr.srt", dev_dir / "dev_30min_night_of_the_living_dead.srt"))
        for f in concurrent.futures.as_completed(futs):
            name, res = f.result()
            if isinstance(res, str) and res.startswith("ERROR"):
                log(f"DOWNLOAD FAILED {name}: {res}")

    # extract LvB subtitle JSONs
    subs_lvb.mkdir(exist_ok=True)
    if need_lvb_subs and sub_tar.exists() and sub_tar.stat().st_size > 1_000_000:
        needed = {it["subtitle_in_tar"]: it["video_id"] for it in need_lvb_subs}
        with tarfile.open(sub_tar) as tf:
            members = {m.name: m for m in tf.getmembers()}
            for name, vid in needed.items():
                dst = subs_lvb / f"{vid}.json"
                if dst.exists():
                    continue
                m = members.get(name)
                if m is None:
                    log(f"subtitle member missing: {name}")
                    continue
                f = tf.extractfile(m)
                if f is not None:
                    dst.write_bytes(f.read())
        try:
            sub_tar.unlink()
        except OSError:
            pass
    log(f"LvB subtitles present: {len(list(subs_lvb.glob('*.json')))}/{len(lvb_items)}; VMME srt: {len(list(subs_vmme.glob('*.srt')))}/{len(vmme_items)}")

    classes = get_esc50_classes()
    tagger = AudioTagger(WORK / "s6_audio_crnn_v2.onnx", classes)
    import decord
    raw_tmp = WORK / "tmp_audio.raw"
    entries_meta = {}

    # ---- LvB public ----
    for it in lvb_items:
        vid = it["video_id"]
        vp = pub_dir / f"{vid}.mp4"
        try:
            sp = subs_lvb / f"{vid}.json"
            subs = parse_lvb_sub(sp) if sp.exists() else []
            meta = process_public_entry(it, "lvb", vp, subs, tagger, decord, raw_tmp)
            entries_meta[vid] = {"dataset": "lvb", "bucket": meta["bucket"], "duration_s": meta["duration_s"], "clip_end_s": meta["clip_end_s"],
                                 "has_audio": meta["has_audio"], "subtitle_chars": meta["subtitle_chars"], "audio_event_lines": len(meta["audio_event_lines"]), "n_subtitles": meta["subtitle_count"]}
        except Exception as e:
            log(f"LVB ERROR {vid}: {e!r}\n{traceback.format_exc()[-1200:]}")
            entries_meta[vid] = {"error": repr(e), "dataset": "lvb"}

    # ---- VMME public ----
    for it in vmme_items:
        vid = it["video_id"]
        vp = pub_dir / f"{vid}.mp4"
        try:
            sp = subs_vmme / f"{vid}.srt"
            subs = parse_srt_text(sp.read_text(encoding="utf-8", errors="ignore")) if sp.exists() else []
            meta = process_public_entry(it, "vmme", vp, subs, tagger, decord, raw_tmp)
            entries_meta[vid] = {"dataset": "vmme", "bucket": meta["bucket"], "duration_s": meta["duration_s"], "clip_end_s": meta["clip_end_s"],
                                 "has_audio": meta["has_audio"], "subtitle_chars": meta["subtitle_chars"], "audio_event_lines": len(meta["audio_event_lines"]), "n_subtitles": meta["subtitle_count"]}
        except Exception as e:
            log(f"VMME ERROR {vid}: {e!r}\n{traceback.format_exc()[-1200:]}")
            entries_meta[vid] = {"error": repr(e), "dataset": "vmme"}

    # ---- dev films ----
    for film in dev["films"]:
        fid = film["film_id"]
        vp = dev_dir / f"{fid}.mp4"
        if not vp.exists():
            for suffix in ("__full", "__prefix"):
                entries_meta[f"{fid}{suffix}"] = {"error": "video missing", "dataset": "dev"}
            continue
        try:
            reader = decord.VideoReader(str(vp), ctx=decord.cpu(0))
            fps = float(reader.get_avg_fps())
            n_total = len(reader)
            dur = n_total / fps
            clip_end_full = min(float(film["clip_end_s"]), dur)
            wav, aerr = extract_audio_raw(vp, clip_end_full, raw_tmp)
            if wav is not None and len(wav) > 100:
                trace = tagger.predict(wav)
                win_all, lines_all = tagger.summarize(trace, clip_end_full)
                has_audio = True
                del wav
            else:
                win_all, lines_all, has_audio = [], [], False
            sp = dev_dir / f"{fid}.srt"
            subs_all = parse_srt_text(sp.read_text(encoding="utf-8", errors="ignore")) if sp.exists() else []
            for suffix, clip_end in (("__full", clip_end_full), ("__prefix", min(float(film["prefix_cutoff_s"]), clip_end_full))):
                key = f"{fid}{suffix}"
                frame_dir = FRAMES_DIR / key
                idxs = np.linspace(0, max(0, min(n_total - 1, int(round(clip_end * fps)) - 1)), N_FRAMES)
                times = [round(float(i) / fps, 3) for i in np.clip(np.round(idxs).astype(int), 0, n_total - 1)]
                if not (frame_dir / "63.jpg").exists():
                    sample_frames(reader, fps, n_total, clip_end, frame_dir)
                subs = [s for s in subs_all if s["start_s"] <= clip_end]
                win = [w for w in win_all if w["start_s"] < clip_end]
                lines = []
                for ln in lines_all:
                    try:
                        mmss = ln.split("]")[0].lstrip("[")
                        mm, ss = [int(x) for x in mmss.split(":")]
                        if mm * 60 + ss < clip_end:
                            lines.append(ln)
                    except Exception:
                        pass
                stext = format_subs(subs, clip_end)
                meta = {
                    "key": key, "kind": "dev", "dataset": "dev", "film_id": fid, "bucket": film["bucket"],
                    "duration_s": round(dur, 2), "clip_end_s": round(clip_end, 2), "fps": round(fps, 3),
                    "n_total_frames": n_total, "frame_times": times, "subtitle_count": len(subs),
                    "subtitle_chars": len(stext), "subtitle_text": stext, "has_audio": has_audio,
                    "audio_event_windows": win, "audio_event_lines": lines, "audio_event_text": "\n".join(lines),
                    "source": film["source"],
                }
                (META_DIR / f"{key}.json").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
                entries_meta[key] = {"dataset": "dev", "bucket": film["bucket"], "duration_s": meta["duration_s"], "clip_end_s": meta["clip_end_s"],
                                     "has_audio": has_audio, "subtitle_chars": meta["subtitle_chars"], "audio_event_lines": len(lines), "n_subtitles": len(subs)}
                log(f"dev {key}: clip_end={clip_end:.1f}s has_audio={has_audio} subs={len(subs)} audio_lines={len(lines)}")
        except Exception as e:
            log(f"DEV ERROR {fid}: {e!r}\n{traceback.format_exc()[-1200:]}")
            for suffix in ("__full", "__prefix"):
                entries_meta[f"{fid}{suffix}"] = {"error": repr(e), "dataset": "dev"}

    summary = {
        "schema": "engawa-long-video-prep-summary-v2",
        "n_frames_per_entry": N_FRAMES, "max_side": MAX_SIDE,
        "audio_tagger": {"model": "stage6 s6_audio_crnn_v2.onnx (inference only)", "feature_backend": tagger.backend,
                         "onnx_input_shape": str(tagger.in_shape), "onnx_output_shape": str(tagger.out_shape),
                         "audio_window_s": AUDIO_WIN, "aggregation": "top-3 tags >=0.30 per 5s window; 30s summary lines"},
        "elapsed_s": round(time.time() - t_start, 1),
        "entries": entries_meta,
        "n_entries_ok": sum(1 for v in entries_meta.values() if "error" not in v),
        "n_entries_error": sum(1 for v in entries_meta.values() if "error" in v),
    }
    (OUT / "prep_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    # cache frames+meta so a new Colab session can restore without redoing downloads/prep
    try:
        cache_tar = OUT / "lv_work_cache.tar.gz"
        with tarfile.open(cache_tar, "w:gz") as tf:
            tf.add(FRAMES_DIR, arcname="frames")
            tf.add(META_DIR, arcname="meta")
        log(f"cache tar written {cache_tar.stat().st_size/1e6:.1f} MB")
    except Exception as e:
        log(f"cache tar failed: {e!r}")
    log("PREP_DONE " + json.dumps({k: summary[k] for k in ("n_entries_ok", "n_entries_error", "elapsed_s")}))
    for k, v in entries_meta.items():
        if "error" in v:
            log(f"ENTRY_ERROR {k}: {v['error']}")


if __name__ == "__main__":
    main()
