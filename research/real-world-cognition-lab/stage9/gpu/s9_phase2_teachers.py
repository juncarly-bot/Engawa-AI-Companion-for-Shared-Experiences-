"""Stage-9 Phase 2 (visual/video teacher comparison) on the Stage-9 controlled teacher subset.
Compares open-source teachers on real-film clips with injected controlled events (Stage-9 randomized style; NOT human GT):
  - embedding-change detectors: CLIP ViT-B/32, SigLIP-base, DINOv2-small
  - video model: VideoMAE-base (two-segment embedding change, frozen; CC-BY-NC-4.0 research only)
  - VLMs: Qwen3-VL-4B-Instruct, Qwen3-VL-2B-Instruct, Qwen2.5-VL-3B-Instruct (qwen-research license, research-only)
Outputs -> /content/s9_outputs/phase2/teachers_visual_s9.json"""
import gc, json, re, sys, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image
sys.path.insert(0, "/content/s9_code")
import s9_common as C
OUT2 = C.OUT / "phase2"; OUT2.mkdir(parents=True, exist_ok=True)
C.seed_all(929)
device = "cuda" if torch.cuda.is_available() else "cpu"
IMPORTANT, BENIGN, ALL = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"], ["pan", "zoom", "scroll", "flash", "fade", "blur", "wipe", "cut", "natural"], None
T0 = time.time()

def load_subset(name):
    z = np.load(C.WORK / name, allow_pickle=True); return z["frames"], json.loads(str(z["meta"]))
val_frames, val_meta = load_subset("s9_teacher_visual_val.npz")
test_frames, test_meta = load_subset("s9_teacher_visual_subset.npz")
C.log(f"teacher subsets val {val_frames.shape} test {test_frames.shape}")

def clip_scores_metrics(score_val, score_test, thr_grid=None):
    # score arrays [N,24] (higher = change); tune threshold on val with clip_metrics (window max at onset 10..12)
    if thr_grid is None: thr_grid = np.concatenate([np.linspace(0.003, 0.1, 25), np.linspace(0.11, 0.9, 33)])
    def by_ev(sc, meta):
        d = {ev: [] for ev in IMPORTANT + BENIGN}
        for a, m in zip(sc, meta): d[m["event"]].append(a)
        return d
    vb = by_ev(score_val, val_meta); best = None
    for th in thr_grid:
        cm = C.clip_metrics(vb, float(th), IMPORTANT, BENIGN); s = cm["summary"]; R = s["important_macro_recall"]; P = s["event_precision"]; F1 = 2 * P * R / max(1e-9, P + R)
        if best is None or F1 > best["val_f1"]: best = {"threshold": round(float(th), 5), "val_f1": round(float(F1), 4), "val_recall": R, "val_precision": P, "val_benign_trigger": s["benign_macro_trigger_rate"]}
    tb = by_ev(score_test, test_meta); cm = C.clip_metrics(tb, best["threshold"], IMPORTANT, BENIGN)
    # threshold-free detection AUROC: important clips score max(score[10:13]), benign clips score max(score[10:17])
    yv = [1] * 0; sv = []
    y = []; sc = []
    for a, m in zip(score_val, val_meta):
        y.append(1 if m["event"] in IMPORTANT else 0); sc.append(float(a[10:13].max() if m["event"] in IMPORTANT else a[10:17].max()))
    auroc_val = C.auroc(y, sc); y = []; sc = []
    for a, m in zip(score_test, test_meta):
        y.append(1 if m["event"] in IMPORTANT else 0); sc.append(float(a[10:13].max() if m["event"] in IMPORTANT else a[10:17].max()))
    auroc_test = C.auroc(y, sc)
    return {"val_tuned": best, "test": {"summary": cm["summary"], "important": cm["important"], "benign": cm["benign"], "clip_auroc_detection": round(auroc_test, 4) if auroc_test else None, "val_auroc_detection": round(auroc_val, 4) if auroc_val else None}}

# ---------------- embedding-change teachers ----------------
def embed_teacher(name, hf_id, kind, mean, std, batch=128):
    t0 = time.time()
    if kind == "clip":
        from transformers import CLIPModel
        m = CLIPModel.from_pretrained(hf_id).vision_model.to(device).eval()
        def fwd(x): return m(pixel_values=x).pooler_output
    elif kind == "siglip":
        from transformers import SiglipModel
        m = SiglipModel.from_pretrained(hf_id).vision_model.to(device).eval()
        def fwd(x): return m(pixel_values=x).pooler_output
    elif kind == "dinov2":
        from transformers import Dinov2Model
        m = Dinov2Model.from_pretrained(hf_id).to(device).eval()
        def fwd(x): return m(pixel_values=x).last_hidden_state[:, 0]
    else:
        raise ValueError(kind)
    mean_t = torch.tensor(mean, device=device)[None, :, None, None]; std_t = torch.tensor(std, device=device)[None, :, None, None]
    @torch.no_grad()
    def score_frames(frames_u8):
        N = len(frames_u8); out = np.zeros((N, 24), np.float32)
        flat = frames_u8.reshape(-1, C.H, C.W, 3)  # N*24,H,W,3
        embs = []
        for i in range(0, len(flat), batch):
            x = torch.from_numpy(np.ascontiguousarray(flat[i:i + batch])).to(device).float().permute(0, 3, 1, 2) / 255.0
            x = F.interpolate(x, size=(224, 224), mode="bilinear", align_corners=False); x = (x - mean_t) / std_t
            f = F.normalize(fwd(x).float(), dim=-1); embs.append(f.cpu().numpy())
        E = np.concatenate(embs, 0).reshape(N, 24, -1)
        for t in range(1, 24): out[:, t] = 1.0 - (E[:, t] * E[:, t - 1]).sum(1)
        return out
    sv = score_frames(val_frames); st = score_frames(test_frames)
    res = clip_scores_metrics(sv, st); res["hf_id"] = hf_id; res["kind"] = kind
    res["embed_dim"] = int(getattr(getattr(m, "config", None), "hidden_size", 0) or 0); res["elapsed_s"] = round(time.time() - t0, 1)
    C.log(f"teacher {name}: test R {res['test']['summary']['important_macro_recall']} P {res['test']['summary']['event_precision']} AUROC {res['test']['clip_auroc_detection']} thr {res['val_tuned']['threshold']} elapsed {res['elapsed_s']}s")
    del m; gc.collect(); torch.cuda.empty_cache(); return res

results = {"schema": "engawa-stage9-teachers-visual-v1", "dataset": {"val_clips": len(val_meta), "test_clips": len(test_meta), "note": "controlled overlay injections on Sintel frames (2fps 160x90, Stage-9 randomized style); automatic labels, not human GT"}, "embedding_teachers": {}, "vlm_teachers": {}}
specs = [("clip_vit_b32", "openai/clip-vit-base-patch32", "clip", [0.48145466, 0.4578275, 0.40821073], [0.26862954, 0.26130258, 0.27577711]),
         ("siglip_base", "google/siglip-base-patch16-224", "siglip", [0.5, 0.5, 0.5], [0.5, 0.5, 0.5]),
         ("dinov2_small", "facebook/dinov2-small", "dinov2", [0.485, 0.456, 0.406], [0.229, 0.224, 0.225])]
for name, hf, kind, mean, std in specs:
    try: results["embedding_teachers"][name] = embed_teacher(name, hf, kind, mean, std)
    except Exception as e:
        import traceback; C.log(f"ERR {name} {e!r}"); results["embedding_teachers"][name] = {"error": repr(e), "tb": traceback.format_exc()[-500:]}

# ---------------- VideoMAE-base (two-segment frozen feature change) ----------------
try:
    from transformers import VideoMAEModel
    t0 = time.time(); vm = VideoMAEModel.from_pretrained("MCG-NJU/videomae-base").to(device).eval()
    for p in vm.parameters(): p.requires_grad_(False)
    mean_t = torch.tensor([0.485, 0.456, 0.406], device=device)[None, None, :, None, None]; std_t = torch.tensor([0.229, 0.224, 0.225], device=device)[None, None, :, None, None]
    @torch.no_grad()
    def video_score(frames_u8, bs=4):
        N = len(frames_u8); out = np.zeros((N, 24), np.float32); idx16 = np.linspace(0, 15, 16).round().astype(int)
        for i in range(0, N, bs):
            batch = frames_u8[i:i + bs]; segs = []
            for fr in batch:
                pre = fr[:10][idx16 % 10]; post = fr[10:24][idx16 % 14]
                segs.append(np.stack([pre, post], 0))  # B,2,T,H,W,3
            arr = np.stack(segs, 0).reshape(-1, 16, C.H, C.W, 3)
            x = torch.from_numpy(np.ascontiguousarray(arr)).to(device).float().permute(0, 1, 4, 2, 3) / 255.0
            x = F.interpolate(x.reshape(-1, 3, C.H, C.W), size=(224, 224), mode="bilinear", align_corners=False).reshape(len(arr), 16, 3, 224, 224)
            x = (x - mean_t) / std_t
            o = vm(pixel_values=x).last_hidden_state.mean(1); f = F.normalize(o.float(), dim=-1).cpu().numpy().reshape(len(batch), 2, -1)
            sc = 1.0 - (f[:, 0] * f[:, 1]).sum(1); out[i:i + len(batch), 10:] = sc[:, None]
        return out
    sv = video_score(val_frames); st = video_score(test_frames)
    res = clip_scores_metrics(sv, st); res["hf_id"] = "MCG-NJU/videomae-base"; res["license_note"] = "CC-BY-NC-4.0 (research only)"; res["elapsed_s"] = round(time.time() - t0, 1)
    results["embedding_teachers"]["videomae_base"] = res
    C.log(f"teacher videomae_base: test AUROC {res['test']['clip_auroc_detection']} R {res['test']['summary']['important_macro_recall']} elapsed {res['elapsed_s']}s")
    del vm; gc.collect(); torch.cuda.empty_cache()
except Exception as e:
    import traceback; C.log(f"ERR videomae {e!r}"); results["embedding_teachers"]["videomae_base"] = {"error": repr(e), "tb": traceback.format_exc()[-600:]}

# ---------------- VLM teachers (51 clips: 3 starts x 17) ----------------
frame_idx = [8, 10, 13, 16]
ALLOWED = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number", "benign", "none"]
PROMPT = ("You are inspecting 4 frames sampled from a 12-second screen recording at 2 fps. "
          "Frame 1 is BEFORE an event, frames 2-4 are AFTER. Something may or may not have been added: a notification box, a small badge, a popup/score box, a subtitle bar, a subtitle change, a HUD/HP bar change, or a HUD number change. "
          "It could also be a benign change (pan, zoom, scroll, flash, fade, blur, wipe, cut, natural motion) or nothing important.\n"
          f"Return ONLY a JSON object with keys: important (boolean), event_type (one of {ALLOWED}), confidence (0.0-1.0), explanation (short string, <=25 words). "
          "Do not explain outside JSON.")
SEL = []
starts = sorted({m["start"] for m in test_meta})[:3]
for i, m in enumerate(test_meta):
    if m["start"] in starts: SEL.append(i)
SEL_F = test_frames[SEL]; SEL_M = [test_meta[i] for i in SEL]
C.log(f"VLM subset clips {len(SEL_F)}")

def parse_json(raw):
    s = raw.strip(); m = re.search(r"\{.*\}", s, re.S)
    if not m: return None
    try: return json.loads(m.group(0))
    except Exception:
        try:
            t = m.group(0).replace("'", '"'); t = re.sub(r",\s*}", "}", t); return json.loads(t)
        except Exception: return None

def run_vlm(name, hf_id):
    t0 = time.time()
    from transformers import AutoProcessor
    try:
        proc = AutoProcessor.from_pretrained(hf_id)
    except Exception:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "num2words"], check=False, timeout=240)
        proc = AutoProcessor.from_pretrained(hf_id)
    cls = None; errs = []
    for cname in ["Qwen3VLForConditionalGeneration", "Qwen2_5_VLForConditionalGeneration", "AutoModelForImageTextToText"]:
        try:
            import transformers; cls = getattr(transformers, cname); break
        except Exception as e: errs.append(cname)
    if cls is None: raise RuntimeError(f"no class {errs}")
    kw = {"device_map": {"": "cuda"}, "low_cpu_mem_usage": True, "attn_implementation": "sdpa"}
    try: model = cls.from_pretrained(hf_id, dtype=torch.float16, **kw)
    except TypeError: model = cls.from_pretrained(hf_id, torch_dtype=torch.float16, **kw)
    model.eval(); load_s = time.time() - t0
    vram_load = round(torch.cuda.max_memory_allocated() / 1e9, 2); C.log(f"VLM {name} loaded {load_s:.0f}s vram {vram_load}GB")
    preds = []; lat = []
    for i in range(len(SEL_F)):
        fr = SEL_F[i]; imgs = [Image.fromarray(fr[t]).convert("RGB") for t in frame_idx]
        content = [{"type": "image", "image": im} for im in imgs] + [{"type": "text", "text": PROMPT}]
        messages = [{"role": "user", "content": content}]
        tt = time.time()
        try:
            inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
            inputs = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inputs.items()}
        except Exception:
            try:
                text = proc.apply_chat_template([{"role": "user", "content": [({"type": "image"} if c["type"] == "image" else {"type": "text", "text": c["text"]}) for c in content]}], tokenize=False, add_generation_prompt=True)
                inputs = proc(text=[text], images=imgs, padding=True, return_tensors="pt"); inputs = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inputs.items()}
            except Exception as e2:
                preds.append({"raw": None, "error": repr(e2)[:120], "parsed": None}); continue
        try:
            with torch.inference_mode(): out = model.generate(**inputs, max_new_tokens=160, do_sample=False)
            nin = inputs["input_ids"].shape[1]; raw = proc.decode(out[0, nin:], skip_special_tokens=True)
        except Exception as e:
            raw = None; preds.append({"raw": None, "error": repr(e)[:120], "parsed": None}); continue
        lt = time.time() - tt; lat.append(lt); preds.append({"raw": raw, "parsed": parse_json(raw), "latency_s": round(lt, 2)})
        if (i + 1) % 10 == 0: C.log(f"{name} {i+1}/{len(SEL_F)} mean_lat {np.mean(lat):.2f}s vram_peak {torch.cuda.max_memory_allocated()/1e9:.2f}GB")
    # score
    valid = 0; det_ok = 0; imp_tp = imp_n = ben_n = ben_ok = 0; type_ok = type_n = 0; conf_list = []; brier = []; expl_ok = expl_n = 0
    for pr, m in zip(preds, SEL_M):
        p = pr.get("parsed"); truth_imp = m["event"] in IMPORTANT; truth_type = m["event"] if truth_imp else "benign"
        pr["truth"] = {"event": m["event"], "important": truth_imp}
        if not isinstance(p, dict): pr["valid"] = False; continue
        imp = p.get("important"); et = str(p.get("event_type", "")).strip().lower(); conf = p.get("confidence")
        try: conf = float(conf)
        except Exception: conf = None
        valid_flag = isinstance(imp, bool) and et in ALLOWED and conf is not None
        if valid_flag: valid += 1
        det = (imp is True) if isinstance(imp, bool) else None
        if truth_imp:
            imp_n += 1
            if det is True: imp_tp += 1; det_ok += 1
            type_n += 1
            if et == truth_type: type_ok += 1
        else:
            ben_n += 1
            if det is False: ben_ok += 1; det_ok += 1
        exp = str(p.get("explanation", "")); expl_n += 1
        kws = ["notification", "popup", "subtitle", "hud", "badge", "score", "text", "box", "message", "bar", "overlay", "alert", "no ", "benign", "motion", "scene", "blur", "fade", "flash", "cut", "pan", "zoom"]
        if any(k in exp.lower() for k in (["subtitle", "hud", "badge", "popup", "notification", "text", "bar", "score"] if truth_imp else ["no", "benign", "motion", "scene", "blur", "fade", "flash", "cut", "pan", "zoom", "normal", "static"])): expl_ok += 1
        if conf is not None:
            conf_list.append(conf); brier.append((conf - (1.0 if (det == truth_imp) else 0.0)) ** 2)
        pr["valid"] = valid_flag; pr["det_correct"] = (det == truth_imp) if det is not None else None; pr["type_correct"] = (et == truth_type)
    res = {"hf_id": hf_id, "license": "Apache-2.0" if "Qwen3" in hf_id else "qwen-research (research-only)", "n_clips": len(SEL_F), "n_important": imp_n, "n_benign": ben_n,
           "json_valid_rate": round(valid / max(1, len(SEL_F)), 4), "detection_accuracy": round(det_ok / max(1, len(SEL_F)), 4),
           "important_recall": round(imp_tp / max(1, imp_n), 4), "benign_specificity": round(ben_ok / max(1, ben_n), 4), "type_accuracy_on_important": round(type_ok / max(1, type_n), 4),
           "explanation_keyword_proxy": round(expl_ok / max(1, expl_n), 4), "confidence_mean": round(float(np.mean(conf_list)), 4) if conf_list else None,
           "brier_detection": round(float(np.mean(brier)), 4) if brier else None,
           "latency_mean_s": round(float(np.mean(lat)), 3) if lat else None, "latency_p95_s": round(float(np.percentile(lat, 95)), 3) if lat else None,
           "load_s": round(load_s, 1), "vram_peak_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2), "elapsed_s": round(time.time() - t0, 1),
           "predictions_sample": preds[:6]}
    C.log(f"VLM {name}: valid {res['json_valid_rate']} det_acc {res['detection_accuracy']} impR {res['important_recall']} benSpec {res['benign_specificity']} typeAcc {res['type_accuracy_on_important']} lat {res['latency_mean_s']}s")
    del model, proc; gc.collect(); torch.cuda.empty_cache(); return res

for name, hf in [("qwen3vl_4b", "Qwen/Qwen3-VL-4B-Instruct"), ("qwen3vl_2b", "Qwen/Qwen3-VL-2B-Instruct"), ("qwen25vl_3b", "Qwen/Qwen2.5-VL-3B-Instruct")]:
    try: results["vlm_teachers"][name] = run_vlm(name, hf)
    except Exception as e:
        import traceback; C.log(f"ERR VLM {name} {e!r}"); results["vlm_teachers"][name] = {"error": repr(e), "tb": traceback.format_exc()[-800:]}; gc.collect(); torch.cuda.empty_cache()
    C.sj(OUT2 / "teachers_visual_s9.json", results)

results["elapsed_s"] = round(time.time() - T0, 1)
C.sj(OUT2 / "teachers_visual_s9.json", results)
print("PHASE2_TEACHERS_DONE=" + json.dumps({"elapsed": results["elapsed_s"], "models": list(results["embedding_teachers"].keys()) + list(results["vlm_teachers"].keys())}))
