"""Stage-4 ESC-50 real sound event evaluation (GPU): AST linear probe, CLAP linear probe &
zero-shot, log-mel baseline. Designed for T4/L4 16GB+. Audio downloaded ephemerally; only
metrics and embeddings saved to /content/s4_outputs."""
import csv, gc, json, math, os, time, zipfile
from pathlib import Path
import numpy as np
import torch, requests
OUT = Path("/content/s4_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s4_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache()
try:
    import soundfile as sf, librosa
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import f1_score, accuracy_score
    from sklearn.preprocessing import StandardScaler
    esc_dir = WORK / "ESC-50-master"
    if not (esc_dir / "meta" / "esc50.csv").exists():
        z = WORK / "esc50.zip"
        if not z.exists():
            t0 = time.time(); log("downloading ESC-50 zip")
            with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(z, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"downloaded {z.stat().st_size} B in {time.time()-t0:.1f}s")
        with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
    meta_rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
    classes = sorted({r["category"] for r in meta_rows}); c2i = {c: i for i, c in enumerate(classes)}
    labels = np.array([c2i[r["category"]] for r in meta_rows]); folds = np.array([int(r["fold"]) for r in meta_rows])
    clip_paths = [esc_dir / "audio" / r["filename"] for r in meta_rows]
    log(f"ESC-50 {len(clip_paths)} clips, {len(classes)} classes")
    # log-mel
    lm_path = OUT / "esc50_logmel.npy"
    if lm_path.exists(): emb_lm = np.load(lm_path)
    else:
        import torchaudio
        mel = torchaudio.transforms.MelSpectrogram(sample_rate=16000, n_fft=400, hop_length=160, n_mels=64).to("cuda")
        feats = []; t0 = time.time()
        for i in range(0, len(clip_paths), 16):
            batch = [librosa.load(str(p), sr=16000, mono=True)[0].astype(np.float32) for p in clip_paths[i:i+16]]
            mx = max(len(w) for w in batch); x = torch.zeros(len(batch), mx)
            for j, w in enumerate(batch): x[j, :len(w)] = torch.tensor(w)
            with torch.no_grad():
                m = torch.log(mel(x.to("cuda")) + 1e-6)
                feats.append(torch.cat([m.mean(2), m.std(2)], 1).cpu().numpy())
        emb_lm = np.concatenate(feats, 0); np.save(lm_path, emb_lm); del mel; cleanup(); log(f"logmel {emb_lm.shape} {time.time()-t0:.1f}s")
    # AST
    ast_path = OUT / "esc50_ast.npy"
    if ast_path.exists(): emb_ast = np.load(ast_path); ast_lat = ast_lat_p95 = ast_peak = load_ast = None
    else:
        from transformers import ASTFeatureExtractor, ASTModel
        mid = "MIT/ast-finetuned-audioset-10-10-0.4593"; t0 = time.time()
        fe = ASTFeatureExtractor.from_pretrained(mid); am = ASTModel.from_pretrained(mid, torch_dtype=torch.float16).to("cuda").eval(); load_ast = time.time() - t0
        torch.cuda.reset_peak_memory_stats(); feats = []; times = []
        for i in range(0, len(clip_paths), 16):
            batch = [librosa.load(str(p), sr=16000, mono=True)[0].astype(np.float32) for p in clip_paths[i:i+16]]
            inp = fe(batch, sampling_rate=16000, return_tensors="pt")
            inp = {k: (v.to("cuda", dtype=torch.float16 if v.dtype.is_floating_point else v.dtype)) for k, v in inp.items()}
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad(): o = am(**inp, output_hidden_states=True)
            torch.cuda.synchronize(); dt = time.time() - tt
            feats.append(o.last_hidden_state.mean(1).float().cpu().numpy()); times.append(dt / len(batch))
            if i % 320 == 0: log(f"AST {i}/{len(clip_paths)} {dt:.2f}s")
        emb_ast = np.concatenate(feats, 0); np.save(ast_path, emb_ast)
        ast_lat = float(np.mean(times)); ast_lat_p95 = float(np.percentile(times, 95)); ast_peak = round(torch.cuda.max_memory_allocated() / 1024**2, 1)
        del am, fe; cleanup(); log(f"AST done {emb_ast.shape} mean {ast_lat:.4f}s/clip peak {ast_peak}MB")
    # CLAP
    clap_path = OUT / "esc50_clap.npy"; zs_path = OUT / "esc50_clap_zeroshot.json"
    if clap_path.exists(): emb_clap = np.load(clap_path); zs = json.loads(zs_path.read_text(encoding="utf-8")) if zs_path.exists() else None; clap_lat = clap_lat_p95 = clap_peak = load_clap = None
    else:
        from transformers import AutoProcessor, ClapModel
        mid = "laion/clap-htsat-unfused"; t0 = time.time()
        cp = AutoProcessor.from_pretrained(mid); cm = ClapModel.from_pretrained(mid).to("cuda").eval(); load_clap = time.time() - t0
        torch.cuda.reset_peak_memory_stats(); feats = []; times = []
        for i in range(0, len(clip_paths), 16):
            batch = [librosa.load(str(p), sr=48000, mono=True)[0].astype(np.float32) for p in clip_paths[i:i+16]]
            inp = cp(audio=batch, sampling_rate=48000, return_tensors="pt")
            inp = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inp.items()}
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad(): a = cm.get_audio_features(**inp)
            if hasattr(a, "pooler_output") and a.pooler_output is not None: a = a.pooler_output
            elif hasattr(a, "last_hidden_state"): a = a.last_hidden_state.mean(1)
            torch.cuda.synchronize(); dt = time.time() - tt
            feats.append(a.float().cpu().numpy()); times.append(dt / len(batch))
            if i % 320 == 0: log(f"CLAP {i}/{len(clip_paths)} {dt:.2f}s")
        emb_clap = np.concatenate(feats, 0); np.save(clap_path, emb_clap)
        clap_lat = float(np.mean(times)); clap_lat_p95 = float(np.percentile(times, 95)); clap_peak = round(torch.cuda.max_memory_allocated() / 1024**2, 1)
        prompts = [f"This is a sound of {c}." for c in classes]
        tin = cp(text=prompts, return_tensors="pt", padding=True)
        tin = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in tin.items()}
        with torch.no_grad(): t = cm.get_text_features(**tin)
        if hasattr(t, "pooler_output") and t.pooler_output is not None: t = t.pooler_output
        elif hasattr(t, "last_hidden_state"): t = t.last_hidden_state.mean(1)
        t = t.float(); t = t / t.norm(dim=-1, keepdim=True)
        an = torch.tensor(emb_clap / np.linalg.norm(emb_clap, axis=1, keepdims=True), device="cuda")
        logits = (an @ t.T).cpu().numpy()
        pred = logits.argmax(1); test_m = folds >= 4
        zs = {"n_test": int(test_m.sum()), "zero_shot_top1": round(float(accuracy_score(labels[test_m], pred[test_m])), 4),
              "zero_shot_macro_f1": round(float(f1_score(labels[test_m], pred[test_m], average="macro", zero_division=0)), 4),
              "prompt_template": "This is a sound of {category}."}
        zs_path.write_text(json.dumps(zs, ensure_ascii=False, indent=2), encoding="utf-8")
        del cm, cp, t, an; cleanup(); log(f"CLAP done {emb_clap.shape} mean {clap_lat:.4f}s/clip peak {clap_peak}MB zs {zs}")
    train_m = folds <= 3; test_m = folds >= 4
    probes = {}
    for name, emb in [("log_mel_mean_std_128d", emb_lm), ("ast_embedding_768d", emb_ast), ("clap_embedding_512d", emb_clap)]:
        sc = StandardScaler().fit(emb[train_m]); clf = LogisticRegression(C=1.0, max_iter=3000).fit(sc.transform(emb[train_m]), labels[train_m])
        pred = clf.predict(sc.transform(emb[test_m]))
        probes[name] = {"train_n": int(train_m.sum()), "test_n": int(test_m.sum()), "dim": int(emb.shape[1]),
                        "accuracy": round(float(accuracy_score(labels[test_m], pred)), 4),
                        "macro_f1": round(float(f1_score(labels[test_m], pred, average="macro", zero_division=0)), 4)}
    # 5-fold CV (official folds) for CLAP and AST to get mean/std
    cv = {}
    for name, emb in [("ast_embedding_768d", emb_ast), ("clap_embedding_512d", emb_clap)]:
        f1s = []
        for fold in (1, 2, 3, 4, 5):
            tr = folds != fold; te = folds == fold
            sc = StandardScaler().fit(emb[tr]); clf = LogisticRegression(C=1.0, max_iter=3000).fit(sc.transform(emb[tr]), labels[tr])
            f1s.append(float(f1_score(labels[te], clf.predict(sc.transform(emb[te])), average="macro", zero_division=0)))
        cv[name] = {"fold_macro_f1": [round(x, 4) for x in f1s], "mean": round(float(np.mean(f1s)), 4), "std": round(float(np.std(f1s)), 4)}
    metrics = {"dataset": "ESC-50 (2000 real environmental/action sound clips, 50 classes, 5s, official folds 1-3 train / 4-5 test)", "license": "CC BY-NC 4.0 (research/non-commercial; audio not committed)",
               "n_clips": len(meta_rows), "n_classes": len(classes), "probes": probes, "five_fold_cv": cv, "clap_zero_shot": zs,
               "latency_s_per_clip": {"ast_mean": ast_lat, "ast_p95": ast_lat_p95, "clap_mean": clap_lat, "clap_p95": clap_lat_p95},
               "peak_vram_mb": {"ast": ast_peak, "clap": clap_peak}, "model_load_s": {"ast": load_ast, "clap": load_clap},
               "note": "Linear probes on frozen embeddings; no ESC-50 fine-tuning; official-fold test set held out. GPU T4/L4."}
    sj("esc50_metrics.json", metrics)
    np.savez_compressed(OUT / "esc50_embeddings.npz", ast=emb_ast, clap=emb_clap, logmel=emb_lm, labels=labels, folds=folds,
                        filenames=np.array([r["filename"] for r in meta_rows]), categories=np.array(classes))
    log("DONE " + json.dumps(metrics, ensure_ascii=False))
except Exception as e:
    import traceback; log(f"ESC ERROR {e!r}\n{traceback.format_exc()[-2000:]}")
log("ESC SCRIPT FINISHED")
print("FINAL_ESC=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('*'))}, ensure_ascii=False))
