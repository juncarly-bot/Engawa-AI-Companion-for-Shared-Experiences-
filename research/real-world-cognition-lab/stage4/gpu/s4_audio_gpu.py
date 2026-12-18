"""Stage-4 real-audio GPU experiments (L4):
 A) Whisper base/small CER on 40 FLEURS ja_jp dev real clips
 B) Qwen2-Audio-7B-Instruct on 10 disjoint FLEURS ja_jp dev clips
 C) ESC-50 real environmental sounds: AST linear probe, CLAP linear probe & zero-shot, log-mel baseline
All heavy data downloaded ephemerally to /content; only derived metrics/embeddings are output.
"""
import csv, gc, io, json, os, re, tarfile, time, unicodedata, zipfile
from pathlib import Path
import numpy as np
import torch, requests

OUT = Path("/content/s4_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s4_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def save_json(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")

def cleanup():
    gc.collect(); torch.cuda.empty_cache()

def norm_ja(s):
    s = unicodedata.normalize("NFKC", s or "")
    s = re.sub(r"[\s、。，．,.!?！？「」『』（）()・ー\-—…:;\"']", "", s)
    return s.lower()

def edit_distance(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]

# ---------------- data download: FLEURS dev audio ----------------
FLEURS_TAR = WORK / "fleurs_dev_audio.tar.gz"
URL = "https://huggingface.co/datasets/google/fleurs/resolve/main/data/ja_jp/audio/dev.tar.gz"
if not FLEURS_TAR.exists():
    t0 = time.time(); log("downloading FLEURS dev audio tar")
    with requests.get(URL, stream=True, timeout=120) as r:
        r.raise_for_status()
        with open(FLEURS_TAR, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
    log(f"downloaded {FLEURS_TAR.stat().st_size} bytes in {time.time()-t0:.1f}s")
whisper_clips = json.loads(Path("/content/fleurs_whisper_40.json").read_text(encoding="utf-8"))
qwen_clips = json.loads(Path("/content/fleurs_qwen_10.json").read_text(encoding="utf-8"))
want = {c["filename"] for c in whisper_clips + qwen_clips}
wavdir = WORK / "wavs"; wavdir.mkdir(exist_ok=True)
for m in want:
    p = wavdir / m
    if p.exists(): continue
with tarfile.open(FLEURS_TAR, "r:gz") as tf:
    for member in tf:
        base = os.path.basename(member.name)
        if base in want and member.isfile():
            p = wavdir / base; p.write_bytes(tf.extractfile(member).read())
log(f"FLEURS wavs ready: {len(list(wavdir.glob('*.wav')))}/{len(want)}")

# ---------------- A) Whisper CER ----------------
for mid in ["openai/whisper-base", "openai/whisper-small"]:
    tag = mid.split("/")[-1]
    outp = OUT / f"whisper_{tag}.jsonl"
    mfile = OUT / f"whisper_{tag}_metrics.json"
    if mfile.exists():
        log(f"skip {mid} (cached)"); continue
    try:
        import librosa
        from transformers import WhisperProcessor, WhisperForConditionalGeneration
        t0 = time.time()
        proc = WhisperProcessor.from_pretrained(mid)
        model = WhisperForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.float16).to("cuda").eval()
        load_s = time.time() - t0
        torch.cuda.reset_peak_memory_stats()
        rows = []; t_all = time.time()
        with open(outp, "w", encoding="utf-8") as f:
            for i, c in enumerate(whisper_clips):
                wav_path = wavdir / c["filename"]
                audio, sr = librosa.load(str(wav_path), sr=16000, mono=True)
                dur = len(audio) / sr
                inputs = proc(audio, sampling_rate=16000, return_tensors="pt")
                feats = inputs["input_features"].to("cuda", dtype=torch.float16)
                torch.cuda.synchronize(); tt = time.time()
                with torch.no_grad():
                    ids = model.generate(feats, language="ja", task="transcribe", max_new_tokens=128)
                torch.cuda.synchronize(); dt = time.time() - tt
                hyp = proc.batch_decode(ids, skip_special_tokens=True)[0].strip()
                ref = c["text"]; nr, nh = norm_ja(ref), norm_ja(hyp)
                ed = edit_distance(nr, nh)
                cer = ed / max(1, len(nr))
                rec = {"filename": c["filename"], "reference": ref, "hypothesis": hyp, "audio_duration_s": round(dur, 2),
                       "latency_s": round(dt, 3), "rtf": round(dt / max(1e-6, dur), 4), "edit_distance": ed,
                       "ref_chars": len(nr), "cer": round(cer, 4), "exact": int(nr == nh), "gender": c["gender"]}
                f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush(); rows.append(rec)
                if i % 10 == 0: log(f"{tag} {i+1}/40 dt={dt:.2f}s cer={cer:.2f} hyp={hyp[:35]}")
        n = len(rows); chars = sum(r["ref_chars"] for r in rows); errs = sum(r["edit_distance"] for r in rows)
        metrics = {"model": mid, "load_s": round(load_s, 1), "n_clips": n, "audio_dur_mean_s": round(float(np.mean([r["audio_duration_s"] for r in rows])), 2),
                   "corpus_cer": round(errs / max(1, chars), 4), "mean_utterance_cer": round(float(np.mean([r["cer"] for r in rows])), 4),
                   "median_utterance_cer": round(float(np.median([r["cer"] for r in rows])), 4),
                   "exact_match_rate": round(float(np.mean([r["exact"] for r in rows])), 4),
                   "latency_mean_s": round(float(np.mean([r["latency_s"] for r in rows])), 3),
                   "latency_p95_s": round(float(np.percentile([r["latency_s"] for r in rows], 95)), 3),
                   "rtf_mean": round(float(np.mean([r["rtf"] for r in rows])), 4),
                   "cer_by_gender": {g: round(errs_g / max(1, chars_g), 4) for g in ("MALE", "FEMALE") for errs_g, chars_g in [(sum(r["edit_distance"] for r in rows if r["gender"] == g), sum(r["ref_chars"] for r in rows if r["gender"] == g))]},
                   "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1),
                   "total_wall_s": round(time.time() - t_all, 1)}
        save_json(f"whisper_{tag}_metrics.json", metrics); log("DONE " + json.dumps(metrics, ensure_ascii=False))
        del model, proc; cleanup()
    except Exception as e:
        import traceback; log(f"whisper {mid} ERROR {e!r}\n{traceback.format_exc()[-1500:]}")
        cleanup()

# ---------------- B) Qwen2-Audio on disjoint 10 FLEURS clips ----------------
if not (OUT / "qwen2_audio_metrics_s4.json").exists():
    try:
        from transformers import AutoProcessor, Qwen2AudioForConditionalGeneration
        import librosa, soundfile as sf
        mid = "Qwen/Qwen2-Audio-7B-Instruct"
        t0 = time.time()
        proc = AutoProcessor.from_pretrained(mid)
        model = Qwen2AudioForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map={"": 0}).eval()
        load_s = time.time() - t0
        torch.cuda.reset_peak_memory_stats()
        PROMPT = ("この音声クリップについて、聞こえる事実だけを日本語で3文以内で説明してください。"
                  "1) 話されている言語と内容の要約、2) 聞こえる効果音・音楽・環境音、3) 話者の性別や感情の手がかり（確信がなければ不明と書く）。")
        rows = []; lat = []; toks = []
        def bigrams(s):
            s = re.sub(r"\s+", "", s); return {s[i:i+2] for i in range(max(0, len(s)-1))}
        outp = OUT / "qwen2_audio_s4.jsonl"
        with open(outp, "w", encoding="utf-8") as f:
            for i, c in enumerate(qwen_clips):
                audio, sr = librosa.load(str(wavdir / c["filename"]), sr=16000, mono=True)
                conv = [{"role": "user", "content": [{"type": "audio", "audio_url": "placeholder"}, {"type": "text", "text": PROMPT}]}]
                chat = proc.apply_chat_template(conv, add_generation_prompt=True, tokenize=False)
                inputs = proc(text=chat, audio=[audio], sampling_rate=16000, return_tensors="pt", padding=True)
                inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
                if "input_features" in inputs: inputs["input_features"] = inputs["input_features"].to(dtype=torch.bfloat16)
                torch.cuda.synchronize(); tt = time.time()
                with torch.no_grad(): gen = model.generate(**inputs, max_new_tokens=130, do_sample=False)
                torch.cuda.synchronize(); dt = time.time() - tt
                ntok = int(gen.shape[1] - inputs["input_ids"].shape[1])
                text = proc.batch_decode(gen[:, inputs["input_ids"].shape[1]:], skip_special_tokens=True)[0].strip()
                ref = c["text"]; bg = bigrams(ref); bgc = bigrams(text)
                jac = len(bg & bgc) / max(1, len(bg | bgc))
                rec = {"id": c["id"], "filename": c["filename"], "reference_text": ref, "gender": c["gender"],
                       "teacher_caption": text, "latency_s": round(dt, 2), "new_tokens": ntok,
                       "tokens_per_s": round(ntok / max(1e-6, dt), 2), "char_bigram_jaccard_with_ref": round(jac, 4),
                       "audio_duration_s": round(len(audio) / sr, 2)}
                f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush(); rows.append(rec); lat.append(dt); toks.append(ntok)
                log(f"qwen2audio {i+1}/10 dt={dt:.2f}s jac={jac:.3f}")
        metrics = {"model": mid, "load_s": round(load_s, 1), "n_clips": len(rows),
                   "latency_mean_s": round(float(np.mean(lat)), 2) if lat else 0, "latency_p95_s": round(float(np.percentile(lat, 95)), 2) if lat else 0,
                   "tokens_per_s": round(float(sum(toks) / max(1e-6, sum(lat))), 2) if lat else 0,
                   "mean_char_bigram_jaccard_with_ref": round(float(np.mean([r["char_bigram_jaccard_with_ref"] for r in rows])), 4) if rows else None,
                   "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1)}
        save_json("qwen2_audio_metrics_s4.json", metrics); log("DONE " + json.dumps(metrics, ensure_ascii=False))
        del model, proc; cleanup()
    except Exception as e:
        import traceback; log(f"qwen2audio ERROR {e!r}\n{traceback.format_exc()[-1500:]}")
        cleanup()

# ---------------- C) ESC-50 embeddings ----------------
try:
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import f1_score, accuracy_score
    from sklearn.preprocessing import StandardScaler
    import soundfile as sf
    esc_dir = WORK / "ESC-50-master"
    if not (esc_dir / "meta" / "esc50.csv").exists():
        z = WORK / "esc50.zip"
        if not z.exists():
            t0 = time.time(); log("downloading ESC-50 zip")
            with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(z, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"ESC-50 downloaded {z.stat().st_size} bytes in {time.time()-t0:.1f}s")
        with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
    meta_rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
    classes = sorted({r["category"] for r in meta_rows}); c2i = {c: i for i, c in enumerate(classes)}
    labels = np.array([c2i[r["category"]] for r in meta_rows]); folds = np.array([int(r["fold"]) for r in meta_rows])
    clip_paths = [esc_dir / "audio" / r["filename"] for r in meta_rows]
    # --- log-mel baseline (128-d) ---
    emb_lm = None
    lm_path = OUT / "esc50_logmel.npy"
    if lm_path.exists():
        emb_lm = np.load(lm_path)
    else:
        import torchaudio
        mel = torchaudio.transforms.MelSpectrogram(sample_rate=16000, n_fft=400, hop_length=160, n_mels=64).to("cuda")
        feats = []
        t0 = time.time()
        for i in range(0, len(clip_paths), 8):
            batch = []
            for p in clip_paths[i:i+8]:
                wav, sr = sf.read(str(p), dtype="float32")
                if wav.ndim > 1: wav = wav.mean(axis=1)
                if sr != 16000:
                    # linear resample
                    n = int(len(wav) * 16000 / sr); wav = np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav)
                batch.append(wav)
            mx = max(len(w) for w in batch); x = torch.zeros(len(batch), mx)
            for j, w in enumerate(batch): x[j, :len(w)] = torch.tensor(w)
            with torch.no_grad():
                m = torch.log(mel(x.to("cuda")) + 1e-6)  # B x 64 x T
                v = torch.cat([m.mean(dim=2), m.std(dim=2)], dim=1).cpu().numpy()
            feats.append(v)
        emb_lm = np.concatenate(feats, 0); np.save(lm_path, emb_lm)
        log(f"logmel {emb_lm.shape} in {time.time()-t0:.1f}s"); del mel; cleanup()
    # --- AST embeddings ---
    ast_path = OUT / "esc50_ast.npy"
    if ast_path.exists():
        emb_ast = np.load(ast_path)
    else:
        from transformers import ASTFeatureExtractor, ASTModel
        mid = "MIT/ast-finetuned-audioset-10-10-0.4593"
        t0 = time.time(); fe = ASTFeatureExtractor.from_pretrained(mid); amodel = ASTModel.from_pretrained(mid, torch_dtype=torch.float16).to("cuda").eval(); load_ast = time.time() - t0
        torch.cuda.reset_peak_memory_stats(); feats = []; times = []
        for i in range(0, len(clip_paths), 8):
            batch = []
            for p in clip_paths[i:i+8]:
                wav, sr = sf.read(str(p), dtype="float32")
                if wav.ndim > 1: wav = wav.mean(axis=1)
                if sr != 16000:
                    n = int(len(wav) * 16000 / sr); wav = np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav)
                batch.append(wav)
            inp = fe(batch, sampling_rate=16000, return_tensors="pt")
            inp = {k: v.to("cuda", dtype=torch.float16 if v.dtype.is_floating_point else v.dtype) for k, v in inp.items()}
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad(): o = amodel(**inp, output_hidden_states=True)
            torch.cuda.synchronize(); dt = time.time() - tt
            h = o.last_hidden_state.mean(dim=1).float().cpu().numpy(); feats.append(h)
            times.append(dt / len(batch))
            if i % 320 == 0: log(f"AST {i}/{len(clip_paths)} batch_dt={dt:.2f}s")
        emb_ast = np.concatenate(feats, 0); np.save(ast_path, emb_ast)
        ast_lat = float(np.mean(times)); ast_lat_p95 = float(np.percentile(times, 95)); ast_peak = round(torch.cuda.max_memory_allocated() / 1024**2, 1)
        log(f"AST done {emb_ast.shape} extract_mean_s/clip={ast_lat:.3f}"); del amodel, fe; cleanup()
    # --- CLAP embeddings + zero-shot ---
    clap_path = OUT / "esc50_clap.npy"
    if clap_path.exists():
        emb_clap = np.load(clap_path)
        zs_path = OUT / "esc50_clap_zeroshot.json"
        zs = json.loads(zs_path.read_text(encoding="utf-8")) if zs_path.exists() else None
    else:
        from transformers import AutoProcessor, ClapModel
        mid = "laion/clap-htsat-unfused"
        t0 = time.time(); cproc = AutoProcessor.from_pretrained(mid); cmodel = ClapModel.from_pretrained(mid).to("cuda").eval(); load_clap = time.time() - t0
        torch.cuda.reset_peak_memory_stats(); feats = []; times = []
        import librosa as _librosa
        for i in range(0, len(clip_paths), 8):
            batch = []
            for p in clip_paths[i:i+8]:
                wav, sr = _librosa.load(str(p), sr=48000, mono=True)
                batch.append(wav.astype(np.float32))
            inp = cproc(audio=batch, sampling_rate=48000, return_tensors="pt")
            inp = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inp.items()}
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad(): a = cmodel.get_audio_features(**inp)
            torch.cuda.synchronize(); dt = time.time() - tt
            feats.append(a.float().cpu().numpy()); times.append(dt / len(batch))
            if i % 320 == 0: log(f"CLAP {i}/{len(clip_paths)} batch_dt={dt:.2f}s")
        emb_clap = np.concatenate(feats, 0); np.save(clap_path, emb_clap)
        clap_lat = float(np.mean(times)); clap_lat_p95 = float(np.percentile(times, 95)); clap_peak = round(torch.cuda.max_memory_allocated() / 1024**2, 1)
        log(f"CLAP done {emb_clap.shape} extract_mean_s/clip={clap_lat:.3f}")
        # zero-shot text embeddings
        prompts = [f"This is a sound of {c}." for c in classes]
        tin = cproc(text=prompts, return_tensors="pt", padding=True)
        tin = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in tin.items()}
        with torch.no_grad(): t = cmodel.get_text_features(**tin).float()
        t = t / t.norm(dim=-1, keepdim=True)
        a_norm = torch.tensor(emb_clap / np.linalg.norm(emb_clap, axis=1, keepdims=True), device="cuda")
        logits = (a_norm @ t.T).cpu().numpy() * cmodel.logit_scale_a.exp().item() if hasattr(cmodel, "logit_scale_a") else (a_norm @ t.T).cpu().numpy()
        pred = logits.argmax(1)
        test_mask = folds >= 4
        zs = {"n_test": int(test_mask.sum()), "zero_shot_top1": round(float(accuracy_score(labels[test_mask], pred[test_mask])), 4),
              "zero_shot_macro_f1": round(float(f1_score(labels[test_mask], pred[test_mask], average="macro", zero_division=0)), 4),
              "prompt_template": "This is a sound of {category}."}
        zs_path.write_text(json.dumps(zs, ensure_ascii=False, indent=2), encoding="utf-8")
        del cmodel, cproc, t, a_norm; cleanup()
    if 'clap_lat' not in locals():
        # cached path: latencies not recovered; mark null
        clap_lat = None; clap_lat_p95 = None; clap_peak = None
    if 'ast_lat' not in locals():
        ast_lat = None; ast_lat_p95 = None; ast_peak = None
        load_ast = None; load_clap = None
    # --- linear probes (train folds 1-3, test folds 4-5) ---
    train_m = folds <= 3; test_m = folds >= 4
    probes = {}
    for name, emb in [("log_mel_mean_std_128d", emb_lm), ("ast_embedding_768d", emb_ast), ("clap_embedding_512d", emb_clap)]:
        sc = StandardScaler().fit(emb[train_m])
        Xtr = sc.transform(emb[train_m]); Xte = sc.transform(emb[test_m])
        clf = LogisticRegression(C=1.0, max_iter=3000, n_jobs=-1)
        clf.fit(Xtr, labels[train_m]); pred = clf.predict(Xte)
        probes[name] = {"train_n": int(train_m.sum()), "test_n": int(test_m.sum()), "dim": int(emb.shape[1]),
                        "accuracy": round(float(accuracy_score(labels[test_m], pred)), 4),
                        "macro_f1": round(float(f1_score(labels[test_m], pred, average="macro", zero_division=0)), 4)}
    # fold-wise mean/std for stability
    f1s = []
    for fold in (4, 5):
        tr = folds != fold; te = folds == fold
        sc = StandardScaler().fit(emb_clap[tr]); clf = LogisticRegression(C=1.0, max_iter=3000, n_jobs=-1).fit(sc.transform(emb_clap[tr]), labels[tr])
        f1s.append(float(f1_score(labels[te], clf.predict(sc.transform(emb_clap[te])), average="macro", zero_division=0)))
    extra = {"clap_test_fold_f1": [round(x, 4) for x in f1s], "clap_fold_std": round(float(np.std(f1s)), 4)}
    metrics = {"dataset": "ESC-50 (2000 real environmental sound clips, 50 classes, 5s, official folds 1-3 train / 4-5 test)", "license": "CC BY-NC 4.0 (research/non-commercial; audio not committed)",
               "n_clips": len(meta_rows), "n_classes": len(classes), "probes": probes, "clap_zero_shot": zs,
               "latency_s_per_clip": {"ast_mean": ast_lat, "ast_p95": ast_lat_p95, "clap_mean": clap_lat, "clap_p95": clap_lat_p95},
               "peak_vram_mb": {"ast": ast_peak, "clap": clap_peak},
               "model_load_s": {"ast": load_ast, "clap": load_clap}, **extra,
               "note": "Linear probes on frozen embeddings; no ESC-50 fine-tuning; test set held out by official fold."}
    save_json("esc50_metrics.json", metrics)
    np.savez_compressed(OUT / "esc50_embeddings.npz", ast=emb_ast, clap=emb_clap, logmel=emb_lm, labels=labels, folds=folds,
                        filenames=np.array([r["filename"] for r in meta_rows]), categories=np.array(classes))
    log("DONE ESC50 " + json.dumps(metrics, ensure_ascii=False))
except Exception as e:
    import traceback; log(f"esc50 ERROR {e!r}\n{traceback.format_exc()[-2000:]}"); cleanup()

log("ALL AUDIO TASKS FINISHED")
print("FINAL_S4_AUDIO=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('*'))}, ensure_ascii=False))
