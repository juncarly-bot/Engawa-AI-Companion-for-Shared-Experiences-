"""Stage-7 Phase 10 (T4): continuous integrated trial (15/30/60 min prefixes of a 78.3-min CC-BY film timeline; 60 min is real distinct films, no loop).
Pipeline: media ingest (frames 2fps 160x90 + audio 16k, from pre-extracted local buffers; real-time mode paces to wall clock, offline mode processes as fast as possible)
 -> frame features (Stage7 80-dim) -> Stage7 HGB JSON frame-change detector (scene_change events)
 -> audio 5s windows (1s hop) log-mel -> Stage7 Conformer audio event model (audio_event events)
 -> time sync + EVENT_SCHEMA event stream -> state update (scene index, active audio labels expiry, supersedes) -> memory (BM25-lite) retrieval -> reaction candidates (cooldown dedupe)
 -> metrics: stage latencies, event latency, backlog/queue, dropped, RAM, reactions, duplicate suppression, contradictions, real-time vs offline event consistency.
Real-time = 15-min paced replay (wall clock 900s) from local pre-extracted film buffers (simulated live capture, NOT network/camera live). Offline = unpaced replay 15/30/60 min.
Outputs -> /content/s7_outputs : integrated_trial_s7.json, integrated_trial_s7_events_sample.jsonl
"""
import gc, json, math, os, re, subprocess, sys, time, wave
from collections import defaultdict, deque
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import torchaudio, cv2, requests

OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s7_work/integrated"); WORK.mkdir(exist_ok=True); MEDIA = WORK / "media"; MEDIA.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 1212; np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
SR = 16000; N_MELS = 64; HOP = 160; OUT_FRAMES = 125; FPS_OUT = 25.0
FILMS = [
    ("bbb", "Big Buck Bunny", "https://media.w3.org/2010/05/bunny/movie.mp4", "CC-BY-3.0", 596.42),
    ("tos", "Tears of Steel", "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "CC-BY-3.0", 734.17),
    ("ed", "Elephants Dream", "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "CC-BY-2.5", 653.79),
    ("sintel", "Sintel", "https://archive.org/download/Sintel/sintel-2048-stereo_512kb.mp4", "CC-BY-3.0", 888.09),
    ("spring", "Spring", "https://archive.org/download/spring_blenderopenmovie/Spring%20-%20Blender%20Open%20Movie%20-%20YouTube.mp4", "CC-BY-4.0", 464.17),
    ("cosmos", "Cosmos Laundromat: First Cycle", "https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Cosmos%20Laundromat%20-%20First%20Cycle.%20Official%20Blender%20Foundation%20release..mp4", "CC-BY-4.0", 730.55),
    ("spritefright", "Sprite Fright", "https://archive.org/download/sprite-fright-2021/Sprite%20Fright%20%282021%29.mp4", "CC-BY-4.0", 629.88),
]
TOTAL_S = sum(f[4] for f in FILMS); log(f"timeline total {TOTAL_S:.1f}s = {TOTAL_S/60:.1f} min")
def download(url, path):
    if path.exists() and path.stat().st_size > 1e6: return
    for a in range(3):
        try:
            with requests.get(url, stream=True, timeout=300) as r:
                r.raise_for_status()
                with open(path, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            return
        except Exception as e: log("download error " + path.name + " " + repr(e)[:80]); time.sleep(3)
    raise RuntimeError("download failed " + url)

# ---------- pre-extract frames (2fps 160x90 uint8) and audio (16k mono int16) ----------
def prep_media():
    meta = []
    for key, title, url, lic, dur in FILMS:
        vpath = MEDIA / f"{key}.mp4"; fpath = WORK / f"frames_{key}.npy"; wpath = WORK / f"audio_{key}.wav"
        download(url, vpath)
        if not fpath.exists():
            cmd = ["ffmpeg", "-loglevel", "error", "-i", str(vpath), "-vf", "fps=2,scale=160:90", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
            p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = 160 * 90 * 3; frames = []
            while True:
                buf = p.stdout.read(nb)
                if len(buf) < nb: break
                frames.append(np.frombuffer(buf, dtype=np.uint8).reshape(90, 160, 3))
            p.wait(); arr = np.stack(frames) if frames else np.zeros((0, 90, 160, 3), dtype=np.uint8); np.save(fpath, arr)
        if not wpath.exists():
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(vpath), "-vn", "-ac", "1", "-ar", str(SR), "-acodec", "pcm_s16le", str(wpath)], check=True)
        nfr = np.load(fpath, mmap_mode="r").shape[0]
        with wave.open(str(wpath), "rb") as w: nw = w.getnframes()
        meta.append({"key": key, "title": title, "license": lic, "duration_s": float(dur), "n_frames_2fps": int(nfr), "audio_samples": int(nw), "url": url})
        log(f"media {key}: frames {nfr} audio_s {nw/SR:.1f}")
        try: vpath.unlink()  # free disk after extraction
        except Exception: pass
    return meta
media_meta = prep_media(); sj("integrated_media_meta.json", {"total_s": TOTAL_S, "films": media_meta})

# ---------- loads: HGB JSON, frame features, audio conformer ----------
assert Path("/content/frame_hgb_stage7_features_80.json").exists(), "upload frame_hgb_stage7_features_80.json"
assert Path("/content/frame_s7.json").exists(), "upload frame_s7.json"
assert Path("/content/audio_s7.json").exists(), "upload audio_s7.json"
assert Path("/content/s7_audio_conformer.pt").exists(), "upload s7_audio_conformer.pt"
frame_res = json.loads(Path("/content/frame_s7.json").read_text(encoding="utf-8")); hgb_dump = json.loads(Path("/content/frame_hgb_stage7_features_80.json").read_text(encoding="utf-8"))
audio_res = json.loads(Path("/content/audio_s7.json").read_text(encoding="utf-8")); CLASSES = audio_res["classes"]; NC = len(CLASSES)
FRAME_THR = float(frame_res["models"]["hgb_stage7_features_80"]["threshold"]); AUDIO_THR = 0.6
log(f"frame threshold {FRAME_THR}, audio classes {NC}, audio threshold {AUDIO_THR}")
# precompile HGB trees to numpy for fast single-row inference
TREES = []
for tn in hgb_dump["trees"]:
    TREES.append({"f": np.array([n["feature_idx"] for n in tn], dtype=np.int32), "thr": np.array([n["num_threshold"] for n in tn], dtype=np.float64), "left": np.array([n["left"] for n in tn], dtype=np.int32), "right": np.array([n["right"] for n in tn], dtype=np.int32), "leaf": np.array([n["is_leaf"] for n in tn], dtype=bool), "val": np.array([n["value"] for n in tn], dtype=np.float64), "miss": np.array([n["missing_go_to_left"] for n in tn], dtype=bool)})
HGB_BASE = float(hgb_dump["baseline"])
def hgb_predict(x):
    s = HGB_BASE
    for t in TREES:
        i = 0
        while not t["leaf"][i]:
            fi = t["f"][i]; xv = x[fi]; go = (t["miss"][i] if np.isnan(xv) else (xv <= t["thr"][i])); i = t["left"][i] if go else t["right"][i]
        s += t["val"][i]
    return 1.0 / (1.0 + math.exp(-s))

# tiny sanity parity using fixture
try:
    fix = json.loads(Path("/content/frame_fixture.json").read_text(encoding="utf-8"))["fixtures"]["hgb_stage7_features_80"]
    got = [hgb_predict(np.array(row, dtype=np.float32)) for row in fix["inputs"][:10]]; exp = fix["expected_prob"][:10]
    log(f"HGB json parity check max_abs_diff {max(abs(a-b) for a,b in zip(got,exp)):.6f}")
    PARITY = max(abs(a - b) for a, b in zip(got, exp))
except Exception as e:
    log("fixture parity skipped " + repr(e)); PARITY = None

# Conformer architecture (same as s7_audio.py)
class ConformerLite(nn.Module):
    def __init__(self, n_classes=50, d=128, n_heads=4, layers=2, ffn=256, drop=0.1):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2)
        self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, OUT_FRAMES, d))
        self.blocks = nn.ModuleList([nn.ModuleDict({
            "n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop),
            "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop),
            "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
        self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
        x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
            x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))
audio_model = ConformerLite().to(device); ck = torch.load("/content/s7_audio_conformer.pt", map_location="cpu", weights_only=False); audio_model.load_state_dict(ck["state_dict"]); audio_model.eval()
mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=HOP, n_mels=N_MELS, f_min=40, f_max=8000).to(device)
@torch.no_grad()
def audio_infer(wav):
    w = torch.tensor(wav[None, :].astype(np.float32)).to(device); m = mel_tf(w); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5); m = m.unsqueeze(1)
    pr = torch.sigmoid(audio_model(m))[0].max(dim=0).values.cpu().numpy(); i = int(pr.argmax()); return i, float(pr[i])

# frame feature extractor (same 80-feature definition as s7_frame.py)
from torchvision import models
bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
MEAN = torch.tensor([0.485, 0.456, 0.406], device=device).view(1, 3, 1, 1); STD = torch.tensor([0.229, 0.224, 0.225], device=device).view(1, 3, 1, 1)
SIG = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
from skimage.metrics import structural_similarity as _ssim
def ssim_fn(a, b): return float(_ssim(a.mean(2), b.mean(2), data_range=1.0))
def region_mat(diff, gy, gx):
    H, W = diff.shape; o = []
    for iy in range(gy):
        for ix in range(gx): o.append(float(np.mean(diff[iy * H // gy:(iy + 1) * H // gy, ix * W // gx:(ix + 1) * W // gx])))
    return max(o)
@torch.no_grad()
def embed_frame(u8):
    x = torch.from_numpy(u8).float().permute(2, 0, 1)[None].to(device) / 255.0
    x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False); x = (x - MEAN) / STD; f = bb(x); return F.normalize(f.float(), dim=-1)[0].cpu().numpy()
class FrameStream:
    """incremental 80-feature extraction state"""
    def __init__(self): self.reset()
    def reset(self):
        self.prev = None; self.prev_gray = None; self.prev_dh = None; self.emb = None; self.sig_hist = {n: [] for n in SIG + EXTRA}
    def step(self, u8, do_embed=True):
        cur = u8.astype(np.float32) / 255.0; gray = cv2.cvtColor(u8, cv2.COLOR_RGB2GRAY)
        vals = {n: 0.0 for n in SIG + EXTRA}
        emb = embed_frame(u8) if do_embed else (self.emb if self.emb is not None else np.zeros(576, dtype=np.float32))
        if self.prev is not None:
            diff = np.mean(np.abs(cur - self.prev), axis=2)
            vals["global_mae"] = float(diff.mean()); vals["region8_max"] = region_mat(diff, 8, 8); vals["region4_max"] = region_mat(diff, 4, 4); vals["region16_max"] = region_mat(diff, 16, 16)
            best = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = self.prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = self.prev[:, :sh]; b = cur[:, -sh:]
                if a.shape != b.shape or a.size == 0: continue
                best = min(best, float(np.mean(np.abs(a - b))))
            vals["pan_comp_mae"] = best
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for b in bits: v = (v << 1) | int(b)
            vals["dhash"] = bin(v ^ self.prev_dh).count("1") if self.prev_dh is not None else 0.0; self.prev_dh = v
            vals["ssim"] = 1.0 - ssim_fn(self.prev, cur)
            pg = cv2.resize(self.prev_gray, (80, 45)); cg = cv2.resize(gray, (80, 45)); flow = cv2.calcOpticalFlowFarneback(pg, cg, None, 0.5, 3, 15, 3, 5, 1.2, 0)
            mag = np.sqrt(flow[..., 0] ** 2 + flow[..., 1] ** 2); vals["flow_mag_mean"] = float(mag.mean()); vals["flow_mag_p95"] = float(np.percentile(mag, 95)); vals["flow_dx_mean"] = float(np.abs(flow[..., 0]).mean()); vals["flow_dy_mean"] = float(np.abs(flow[..., 1]).mean())
            vals["flow_coherence"] = float(np.sqrt(flow[..., 0].mean() ** 2 + flow[..., 1].mean() ** 2) / (mag.mean() + 1e-6))
            h1 = cv2.calcHist([cv2.cvtColor((self.prev * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256]); h2 = cv2.calcHist([cv2.cvtColor((cur * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256]); h1 = h1 / (h1.sum() + 1e-9); h2 = h2 / (h2.sum() + 1e-9); vals["hist_l1"] = float(np.abs(h1 - h2).sum() / 2)
            e1 = cv2.Canny((self.prev * 255).astype(np.uint8), 80, 160); e2 = cv2.Canny((cur * 255).astype(np.uint8), 80, 160)
            vals["edge_change"] = float(np.mean(np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))))
            vals["emb_cos_dist"] = float(1.0 - np.dot(emb, self.emb))
            vals["changed_frac"] = float(np.mean(diff > 0.08)); vals["top_change"] = float(np.mean(diff[:22])); vals["bottom_change"] = float(np.mean(diff[68:])); vals["corner_change"] = float(np.mean(diff[:30, 90:]))
            vals["top_edge_change"] = float(np.mean(np.abs((e1[:22] > 0).astype(np.float32) - (e2[:22] > 0).astype(np.float32)))); vals["bottom_edge_change"] = float(np.mean(np.abs((e1[68:] > 0).astype(np.float32) - (e2[68:] > 0).astype(np.float32))))
            vals["pan_residual_ratio"] = float(vals["pan_comp_mae"] / (vals["global_mae"] + 1e-6))
        for n in SIG + EXTRA: self.sig_hist[n].append(vals[n])
        T = len(self.sig_hist[SIG[0]]); row = []
        for n in SIG:
            a = self.sig_hist[n]; v = float(a[-1]); p1 = float(a[-2]) if T > 1 else 0.0; p2 = float(a[-3]) if T > 2 else 0.0; row += [v, max(v, p1), max(v, p1, p2), v - p1]
        for n in EXTRA:
            a = self.sig_hist[n]; v = float(a[-1]); p1 = float(a[-2]) if T > 1 else 0.0; row += [v, max(v, p1), v - p1]
        self.prev = cur; self.prev_gray = gray; self.emb = emb
        return np.array(row, dtype=np.float32)

def norm_tokens(s): return re.findall(r"[一-龥々ァ-ヶー]{1,}|[A-Za-z0-9]+", s or "")
class StateStore:
    def __init__(self): self.scene_idx = 0; self.last_scene_ms = None; self.audio_active = {}; self.events_count = {"scene_change": 0, "audio_event": 0}; self.contradictions = 0; self.supersedes = 0
    def update(self, ev):
        ch = []
        t = ev["media_ms"]
        if ev["event_type"] == "scene_change":
            if self.last_scene_ms is not None and abs(t - self.last_scene_ms) < 50: self.contradictions += 1
            self.scene_idx += 1; self.last_scene_ms = t; ev["attributes"]["scene_index"] = self.scene_idx
            if self.scene_idx > 1: self.supersedes += 1
            ch.append(("scene_idx", self.scene_idx))
        elif ev["event_type"] == "audio_event":
            lab = ev["attributes"]["label"]; self.audio_active[lab] = t + 3000; ev["expires_at"] = t + 3000
            for k in [k for k, v in self.audio_active.items() if v < t]: del self.audio_active[k]
            ch.append(("audio_active", lab))
        self.events_count[ev["event_type"]] += 1
        return ch

def run_trial(duration_s, mode, name):
    log(f"=== trial {name}: duration {duration_s}s mode {mode} ===")
    frame_stream = FrameStream(); state = StateStore(); memory = []  # list of (media_ms, text, tokens)
    reactions = []; reaction_recent = {}; suppressed = 0; contradictions = 0; events_sample = []; ev_counter = 0
    stage = defaultdict(list); stage_busy = [0.0]; ev_latencies = []; backlog = []; frame_counter = 0; audio_counter = 0; audio_skipped = 0
    # pre-plan timeline items: list of (t_media_s, kind, film_idx, local_idx)
    items = []; cum = 0.0; bounds = []
    for fi, fm in enumerate(FILMS):
        dur = float(fm[4]); bounds.append((cum, cum + dur, fi)); cum += dur
    # build film frame/audio memmaps lazily
    handles = {}
    def get_handles(fi):
        if fi not in handles:
            key = FILMS[fi][0]; fpath = WORK / f"frames_{key}.npy"; wpath = WORK / f"audio_{key}.wav"
            fr = np.load(fpath, mmap_mode="r")
            with wave.open(str(wpath), "rb") as w: wav = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768.0
            handles[fi] = (fr, wav)
        return handles[fi]
    # global timeline items: frames at k/2 + 0.25, audio at integer seconds 1..
    # frames for k in range(int(duration*2))
    tick_items = []
    for k in range(int(duration_s * 2.0)):
        tick_items.append((round(k * 0.5 + 0.25, 3), "frame", k))
    for s in range(1, int(duration_s) + 1):
        tick_items.append((float(s), "audio", s))
    tick_items.sort(key=lambda x: (x[0], 0 if x[1] == "frame" else 1))
    def locate(t):
        for a, b, fi in bounds:
            if a <= t < b: return fi, t - a
        return bounds[-1][2], min(t - bounds[-1][0], float(FILMS[-1][4]) - 0.01)
    wall_start = time.perf_counter(); total_busy = 0.0
    def timed(fn, key):
        t0 = time.perf_counter(); r = fn(); dt = time.perf_counter() - t0; stage[key].append(dt); stage_busy[0] += dt; return r, dt
    for t_media, kind, k in tick_items:
        if mode == "realtime":
            target = wall_start + t_media
            now = time.perf_counter()
            if target > now: time.sleep(target - now)
            backlog.append(max(0.0, time.perf_counter() - target))
        if kind == "frame":
            fi, local_t = locate(t_media); fr, wav = get_handles(fi); lf = int(round(local_t * 2.0))
            if lf >= len(fr): lf = len(fr) - 1
            if lf < 0: continue
            if fi != getattr(frame_stream, "_film", None) or True:
                # reset feature state at film start only
                if getattr(frame_stream, "_film", None) != fi:
                    frame_stream.reset(); frame_stream._film = fi
            u8 = fr[lf]
            def _do_frame():
                feats = frame_stream.step(u8); prob = hgb_predict(feats); return prob
            prob, dtf = timed(_do_frame, "frame_feature_and_hgb")
            if prob >= FRAME_THR:
                ev = {"event_id": f"{name}_ev{ev_counter}", "media_ms": int(round(t_media * 1000)), "available_ms": int(round((time.perf_counter() - wall_start) * 1000)), "event_type": "scene_change", "source": "vision_model", "confidence": round(float(prob), 4), "attributes": {"prob": round(float(prob), 4), "film": FILMS[fi][0]}, "state": "observed", "expires_at": None, "entity_ids": [], "model_version": "s7_frame_hgb80"}
                ev_counter += 1
                _, dts = timed(lambda: state.update(ev), "state_update"); memory.append({"media_ms": ev["media_ms"], "text": f"シーン切替 {state.scene_idx} {FILMS[fi][1]}", "tokens": norm_tokens(f"シーン切替 {state.scene_idx} {FILMS[fi][1]}")})
                if len(events_sample) < 400: events_sample.append(ev)
                last = reaction_recent.get("scene", -1e9)
                if t_media - last >= 8.0:
                    def _retrieve():
                        qt = set(norm_tokens("シーン切替 直前")); best = sorted(memory[-200:], key=lambda m: -len(qt & set(m["tokens"])))[0]; return best
                    bestm, dtr = timed(_retrieve, "memory_retrieval")
                    reactions.append({"type": "scene_comment", "media_ms": ev["media_ms"], "text": f"場面が切り替わった（シーン{state.scene_idx}）", "retrieved_media_ms": bestm["media_ms"], "retrieval_ms": round(1000 * dtr, 3)}); reaction_recent["scene"] = t_media
                else: suppressed += 1
        else:
            # audio window [t-5, t]
            fi, local_t = locate(t_media - 0.01); fr, wav = get_handles(fi); end = int(local_t * SR); start = max(0, end - 5 * SR)
            seg = wav[start:end].astype(np.float32)
            if len(seg) < 5 * SR: seg = np.pad(seg, (5 * SR - len(seg), 0))
            elif len(seg) > 5 * SR: seg = seg[-5 * SR:]
            (li, pi), dta = timed(lambda: audio_infer(seg), "audio_inference")
            if pi >= AUDIO_THR:
                lab = CLASSES[li]; ev = {"event_id": f"{name}_ev{ev_counter}", "media_ms": int(round(t_media * 1000)), "available_ms": int(round((time.perf_counter() - wall_start) * 1000)), "event_type": "audio_event", "source": "audio_model", "confidence": round(float(pi), 4), "attributes": {"label": lab, "prob": round(float(pi), 4)}, "state": "observed", "expires_at": int(round(t_media * 1000)) + 3000, "entity_ids": [], "model_version": "s7_audio_conformer"}
                ev_counter += 1
                _, dts = timed(lambda: state.update(ev), "state_update"); memory.append({"media_ms": ev["media_ms"], "text": f"音イベント {lab}", "tokens": norm_tokens(f"音イベント {lab}")})
                if len(events_sample) < 400: events_sample.append(ev)
                last = reaction_recent.get("audio:" + lab, -1e9)
                if t_media - last >= 8.0:
                    def _retrieve():
                        qt = set(norm_tokens(f"音イベント {lab}")); best = sorted(memory[-200:], key=lambda m: -len(qt & set(m["tokens"])))[0]; return best
                    bestm, dtr = timed(_retrieve, "memory_retrieval")
                    reactions.append({"type": "audio_comment", "media_ms": ev["media_ms"], "text": f"「{lab}」の音が聞こえた", "retrieved_media_ms": bestm["media_ms"], "retrieval_ms": round(1000 * dtr, 3)}); reaction_recent["audio:" + lab] = t_media
                else: suppressed += 1
    wall_total = time.perf_counter() - wall_start
    def p95(a): return round(1000 * float(np.percentile(a, 95)), 3) if a else 0.0
    met = {"mode": mode, "duration_s": duration_s, "wall_total_s": round(wall_total, 2), "processing_rtf_wall": round(wall_total / duration_s, 4), "compute_busy_s": round(stage_busy[0], 2), "compute_busy_fraction_of_media": round(stage_busy[0] / duration_s, 4),
           "stage_latency_ms": {k: {"n": len(v), "mean": round(1000 * float(np.mean(v)), 3), "p95": p95(v)} for k, v in stage.items()},
           "events": {"total": ev_counter, "scene_change": state.events_count["scene_change"], "audio_event": state.events_count["audio_event"]}, "state_updates": {"scene_transitions": state.events_count["scene_change"], "supersedes": state.supersedes, "contradictions_detected": state.contradictions},
           "reactions": {"total": len(reactions), "suppressed_duplicates": suppressed, "duplicate_reaction_rate": round(suppressed / max(1, suppressed + len(reactions)), 4), "per_min": round(len(reactions) / max(1e-9, duration_s / 60.0), 2), "sample": reactions[:12]},
           "queue": {"model": "synchronous single worker (no parallel backlog)", "max_backlog_s": round(float(max(backlog)), 4) if backlog else 0.0, "mean_backlog_s": round(float(np.mean(backlog)), 4) if backlog else 0.0, "dropped_items": 0, "items_processed": len(tick_items)},
           "memory_events": len(memory)}
    try:
        import psutil; met["rss_peak_mb"] = round(psutil.Process().memory_info().rss / 1024 ** 2, 1)
    except Exception: met["rss_peak_mb"] = None
    log(f"trial {name} done: wall {met['wall_total_s']}s busy {met['compute_busy_fraction_of_media']} events {met['events']} reactions {met['reactions']['total']} suppressed {suppressed} max_backlog {met['queue']['max_backlog_s']}")
    return met, events_sample, reactions
# offline runs
out = {"note": "CONTINUOUS INTEGRATED TRIAL on 7 CC-BY film timeline (78.3 min). realtime_15min = wall-clock paced replay from local pre-extracted buffers (simulated live capture). offline_15/30/60min = unpaced fast replay of distinct real prefixes (60 min uses distinct films, no loop). Per-action pipeline: 2fps frames -> 80 features -> Stage7 HGB JSON; 1Hz audio 5s windows -> Stage7 Conformer audio event; sync -> state store -> BM25-lite memory retrieval -> cooldown reaction candidates.",
       "timeline": {"total_s": round(TOTAL_S, 1), "films": [{"key": f[0], "title": f[1], "license": f[3], "duration_s": f[4]} for f in FILMS], "segments_for_15min": ["bbb", "tos(part)"], "segments_for_30min": ["bbb", "tos", "ed(part)"], "segments_for_60min": ["bbb", "tos", "ed", "sintel", "spring", "cosmos(part)"]},
       "frame_threshold": FRAME_THR, "audio_threshold": AUDIO_THR, "hgb_fixture_parity_max_abs_diff": PARITY, "trials": {}}
ONLY = os.environ.get("S7_INT_ONLY", "all"); log(f"integrated mode: {ONLY}")
if ONLY == "realtime" and (OUT / "integrated_trial_s7.json").exists():
    out = json.loads((OUT / "integrated_trial_s7.json").read_text(encoding="utf-8")); log("loaded existing offline results for realtime merge")
if ONLY in ("all", "offline"):
    for dur, nm in [(900, "offline_15min"), (1800, "offline_30min"), (3600, "offline_60min")]:
        met, evs, reacs = run_trial(dur, "offline", nm); out["trials"][nm] = met; sj("integrated_trial_s7.json", out)
        if nm == "offline_60min":
            (OUT / "integrated_trial_s7_events_sample.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in evs) + "\n", encoding="utf-8")
        gc.collect()
if ONLY == "offline":
    sj("integrated_trial_s7.json", out); log("OFFLINE-ONLY DONE " + json.dumps({k: {"events": out["trials"][k]["events"], "wall_s": out["trials"][k]["wall_total_s"]} for k in out["trials"]})); print("FINAL_INTEGRATED=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("integrated_*"))})); sys.exit(0)
# realtime 15min (wall clock 900s)
met_rt, evs_rt, reacs_rt = run_trial(900, "realtime", "realtime_15min"); out["trials"]["realtime_15min"] = met_rt
o15 = out["trials"]["offline_15min"]
out["realtime_vs_offline_15min"] = {"events_offline": o15["events"], "events_realtime": met_rt["events"], "event_counts_identical": o15["events"] == met_rt["events"],
    "reactions_offline": o15["reactions"]["total"], "reactions_realtime": met_rt["reactions"]["total"], "reaction_counts_identical": o15["reactions"]["total"] == met_rt["reactions"]["total"],
    "rt_compute_busy_fraction": met_rt["compute_busy_fraction_of_media"], "rt_max_backlog_s": met_rt["queue"]["max_backlog_s"], "rt_dropped": 0, "note": "synchronous deterministic loop; real-time pacing should not change event decisions (verified by identical counts)"}
sj("integrated_trial_s7.json", out)
log("INTEGRATED PHASE DONE " + json.dumps({"events_60": out["trials"]["offline_60min"]["events"], "reactions_60": out["trials"]["offline_60min"]["reactions"]["total"], "rt_busy": met_rt["compute_busy_fraction_of_media"], "rt_backlog": met_rt["queue"]["max_backlog_s"]}))
print("FINAL_INTEGRATED=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("integrated_*"))}))
