"""Stage-9 setup on L4: packages, films (BBB/ED/TOS/Sintel/Spring/Cosmos/SpriteFright/Agent327/Night/HGF), ESC-50, FSD50K selected subset.
All downloads are real public research sources; SHA256 verified where the manifest records it."""
import concurrent.futures as cf, csv, hashlib, json, os, subprocess, sys, time, zipfile
from pathlib import Path
import requests

LOGSTART = time.time()
INPUTS = Path("/content/s9_inputs"); WORK = Path("/content/s9_work"); OUT = Path("/content/s9_outputs")
MEDIA = WORK / "media"; AUDIO = WORK / "audio"
for d in (MEDIA, AUDIO, OUT / "setup"): d.mkdir(parents=True, exist_ok=True)

def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()

def sh(cmd, timeout=1200):
    try:
        return subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=timeout)
    except Exception as e:
        return None

def download(url, dst, sha=None, timeout=900, headers=None):
    dst = Path(dst); dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists() and dst.stat().st_size > 1000 and (not sha or sha256_file(dst) == sha):
        return {"key": dst.name, "status": "exists", "bytes": dst.stat().st_size}
    for attempt in range(3):
        try:
            tmp = Path(str(dst) + ".part")
            hdr = {"User-Agent": "EngawaStage9Research/1.0 (academic research; github.com/kizoku777)"}
            if headers: hdr.update(headers)
            with requests.get(url, stream=True, timeout=timeout, headers=hdr) as r:
                r.raise_for_status()
                with open(tmp, "wb") as f:
                    for ch in r.iter_content(1 << 20):
                        if ch: f.write(ch)
            if sha and sha256_file(tmp) != sha:
                log(f"sha mismatch {dst.name}; retry"); tmp.unlink(missing_ok=True); continue
            os.replace(tmp, dst)
            return {"key": dst.name, "status": "downloaded", "bytes": dst.stat().st_size, "sha_ok": (sha256_file(dst) == sha) if sha else None}
        except Exception as e:
            log(f"dl err {dst.name} try {attempt}: {repr(e)[:140]}"); time.sleep(2 + attempt * 3)
    return {"key": dst.name, "status": "failed"}

status = {"start": time.strftime("%Y-%m-%d %H:%M:%S"), "files": {}, "packages": {}, "notes": {}}
# 1) packages
log("installing python packages ...")
r = sh(f"{sys.executable} -m pip install -q transformers accelerate timm safetensors einops soundfile librosa opencv-python-headless pytesseract ultralytics onnx onnxruntime onnxconverter_common scikit-learn scipy sentencepiece protobuf", 1200)
status["packages"]["pip_rc"] = getattr(r, "returncode", None)
if r is not None and r.returncode != 0: status["packages"]["pip_tail"] = (r.stderr or "")[-1200:]
if not sh("which tesseract").stdout.strip():
    sh("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr", 600)
status["packages"]["tesseract"] = bool(sh("which tesseract").stdout.strip())
ver = {}
for m in ["torch", "torchvision", "torchaudio", "transformers", "timm", "cv2", "onnx", "onnxruntime", "sklearn", "librosa"]:
    pass
r2 = sh(f"{sys.executable} -c \"import torch,torchvision,transformers,timm,cv2,onnx,onnxruntime,sklearn,librosa,json; print(json.dumps({{'torch':torch.__version__,'torchvision':torchvision.__version__,'transformers':transformers.__version__,'timm':timm.__version__,'cv2':cv2.__version__,'onnx':onnx.__version__,'onnxruntime':onnxruntime.__version__,'sklearn':sklearn.__version__,'librosa':librosa.__version__}}))\"")
try: status["packages"]["versions"] = json.loads(r2.stdout.strip().splitlines()[-1])
except Exception: status["packages"]["versions_raw"] = (r2.stdout or "")[:400]
g = sh("nvidia-smi --query-gpu=name,memory.total --format=csv,noheader").stdout.strip()
status["notes"]["gpu"] = g
log(f"packages done tesseract={status['packages']['tesseract']} gpu={g}")

# 2) films
vm = json.loads((INPUTS / "videos_meta.json").read_text(encoding="utf-8"))["videos"]
FILM_KEYS = ["bbb", "ed", "tos", "sintel", "spring", "cosmos", "spritefright", "agent327", "night", "hgf"]
jobs = []
for k in FILM_KEYS:
    v = vm.get(k, {})
    if v.get("url"): jobs.append((v["url"], MEDIA / f"{k}.mp4", v.get("sha256")))
log(f"downloading {len(jobs)} films ...")
with cf.ThreadPoolExecutor(max_workers=5) as ex:
    futs = {ex.submit(download, u, d, s): Path(d).stem for (u, d, s) in jobs}
    for fu in cf.as_completed(futs):
        res = fu.result(); status["files"]["film_" + res["key"]] = res
        log(f"FILM {res['key']} {res['status']} {res.get('bytes')} sha_ok={res.get('sha_ok')}")

# 3) ESC-50
esc_dir = AUDIO / "ESC-50-master"; esc_zip = AUDIO / "esc50.zip"
if not (esc_dir / "meta" / "esc50.csv").exists():
    res = download("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", esc_zip, None, 900)
    status["files"]["esc50.zip"] = res; log(f"ESC zip {res}")
    if esc_zip.exists():
        with zipfile.ZipFile(esc_zip) as z: z.extractall(AUDIO)
status["notes"]["esc_wav"] = len(list((esc_dir / "audio").glob("*.wav"))) if (esc_dir / "audio").exists() else 0
log(f"ESC wav {status['notes']['esc_wav']}")

# 4) FSD50K selected subset (CC0 / CC-BY 3.0 only)
fsd_dir = AUDIO / "fsd50k"; rows = list(csv.DictReader((INPUTS / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
log(f"FSD manifest rows {len(rows)}")

def get_fsd(r):
    dst = fsd_dir / r["split"] / f"{r['fname']}.wav"
    if dst.exists() and dst.stat().st_size > 1000 and sha256_file(dst) == r["sha256"]:
        return "exists"
    res = download(r["url"], dst, r["sha256"], 300)
    return res["status"]

t0 = time.time(); fails = 0
with cf.ThreadPoolExecutor(max_workers=24) as ex:
    for i, st in enumerate(ex.map(get_fsd, rows)):
        if st == "failed": fails += 1
        if (i + 1) % 1000 == 0: log(f"FSD {i+1}/{len(rows)} fails={fails} elapsed={time.time()-t0:.0f}s")
status["notes"]["fsd_downloaded"] = len(list(fsd_dir.glob("*/*.wav"))) if fsd_dir.exists() else 0
status["notes"]["fsd_failed"] = fails
log(f"FSD done downloaded={status['notes']['fsd_downloaded']} failed={fails} elapsed={time.time()-t0:.0f}s")

# 5) simple low-level info: duration probe for films
def dur(p):
    r = sh(f"ffprobe -v error -show_entries format=duration -of default=nw=1:nk=1 '{p}'", 60)
    try: return round(float((r.stdout or '').strip()), 2)
    except Exception: return None
status["notes"]["film_durations"] = {k: dur(MEDIA / f"{k}.mp4") for k in FILM_KEYS}
status["elapsed_s"] = round(time.time() - LOGSTART, 1)
(OUT / "setup" / "setup_status.json").write_text(json.dumps(status, ensure_ascii=False, indent=2), encoding="utf-8")
print("SETUP_DONE=" + json.dumps({"elapsed": status["elapsed_s"], "esc": status["notes"]["esc_wav"], "fsd": status["notes"]["fsd_downloaded"], "fsd_failed": fails, "durs": status["notes"]["film_durations"]}))
