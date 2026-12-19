"""Restore ephemeral media/packages on the migrated engawa-s8-lead VM (fresh Colab VM; only outputs+frames+vmme were migrated).
Downloads films (tos/night/hgf/sintel), 13 game videos, ESC-50 (audio injection), SenseVoiceSmall snapshot, yolo11s.pt;
installs missing packages (pytesseract, tesseract-ocr, decord, ultralytics, funasr, modelscope, onnx*, etc.).
All downloads are verified by SHA256 against results/data metadata where available. CPU/network only (no GPU inference)."""
import concurrent.futures as cf, hashlib, json, os, subprocess, sys, time, zipfile
from pathlib import Path
import requests
OUT = Path("/content/s8_outputs"); WORK = Path("/content/s8_work"); DATA = OUT / "data_prep"; MEDIA = WORK / "media"; GAMES = WORK / "games"; AUDIO = WORK / "audio"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
def download(url, dst, sha=None, timeout=900):
    dst = Path(dst); dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.exists() and dst.stat().st_size > 1000 and (not sha or sha256_file(dst) == sha): return {"key": dst.name, "status": "exists", "bytes": dst.stat().st_size}
    for attempt in range(3):
        try:
            tmp = Path(str(dst) + ".part")
            with requests.get(url, stream=True, timeout=timeout, headers={"User-Agent": "EngawaStage8Research/1.0 (academic research)"}) as r:
                r.raise_for_status()
                with open(tmp, "wb") as f:
                    for ch in r.iter_content(1 << 20):
                        if ch: f.write(ch)
            if sha and sha256_file(tmp) != sha:
                log(f"sha mismatch {dst.name}; retry"); tmp.unlink(missing_ok=True); continue
            os.replace(tmp, dst); return {"key": dst.name, "status": "downloaded", "bytes": dst.stat().st_size, "sha_ok": (sha256_file(dst) == sha) if sha else None}
        except Exception as e:
            log(f"dl err {dst.name} try {attempt}: {repr(e)[:140]}"); time.sleep(3)
    return {"key": dst.name, "status": "failed"}
t0 = time.time(); status = {"start": time.strftime("%Y-%m-%d %H:%M:%S"), "files": {}, "packages": {}, "notes": {}}
# 1) packages (pip/apt; needed by games/android/integrated/teacher_events)
def sh(cmd, timeout=600):
    try: return subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=timeout)
    except Exception as e: return None
log("installing python packages ...")
r = sh(f"{sys.executable} -m pip install -q pytesseract decord ultralytics funasr modelscope huggingface_hub onnx onnxruntime onnxconverter_common", 900)
status["packages"]["pip"] = {"rc": getattr(r, "returncode", None), "tail": ((r.stderr or "") if r else "")[-400:]}
if not sh("which tesseract").stdout.strip():
    sh("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr", 600)
status["packages"]["tesseract"] = bool(sh("which tesseract").stdout.strip())
log(f"packages done tesseract={status['packages']['tesseract']}")
# 2) films (tos/night/hgf/sintel)
vm = json.loads((DATA / "videos_meta.json").read_text(encoding="utf-8"))["videos"]
jobs = []
for k in ["tos", "night", "hgf", "sintel"]:
    v = vm.get(k, {})
    if v.get("url"): jobs.append((v["url"], MEDIA / f"{k}.mp4", v.get("sha256")))
# 3) games
gm = json.loads((DATA / "games_meta.json").read_text(encoding="utf-8"))["videos"]
for k, v in gm.items():
    if v.get("url"): jobs.append((v["url"], GAMES / f"{k}.webm", v.get("sha256")))
log(f"downloading {len(jobs)} media files (films+games) ...")
with cf.ThreadPoolExecutor(max_workers=4) as ex:
    futs = {ex.submit(download, u, d, s): d.name for (u, d, s) in jobs}
    for fu in cf.as_completed(futs):
        res = fu.result(); status["files"][res["key"]] = res
        log(f"MEDIA {res['key']} {res['status']} {res.get('bytes')} sha_ok={res.get('sha_ok')}")
# 4) ESC-50
esc_dir = AUDIO / "ESC-50-master"; esc_zip = AUDIO / "esc50.zip"
if not (esc_dir / "meta" / "esc50.csv").exists():
    res = download("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", esc_zip, None, 900)
    status["files"]["esc50.zip"] = res; log(f"ESC {res}")
    if esc_zip.exists():
        try:
            with zipfile.ZipFile(esc_zip) as z: z.extractall(AUDIO)
            log("ESC extracted")
        except Exception as e: log("esc extract err " + repr(e)[:120])
n_wav = len(list((esc_dir / "audio").glob("*.wav"))) if (esc_dir / "audio").exists() else 0
status["notes"]["esc50_wav"] = n_wav; log(f"ESC wav {n_wav}")
# 5) SenseVoiceSmall snapshot
sv_dir = WORK / "sensevoice_hf"
if not (sv_dir / "model.pt").exists():
    try:
        from huggingface_hub import snapshot_download
        snapshot_download("FunAudioLLM/SenseVoiceSmall", local_dir=str(sv_dir))
        status["notes"]["sensevoice"] = "downloaded"
    except Exception as e:
        status["notes"]["sensevoice"] = "err " + repr(e)[:150]; log("SV err " + repr(e)[:150])
else: status["notes"]["sensevoice"] = "exists"
log("sensevoice " + str(status["notes"].get("sensevoice")))
# 6) yolo11s.pt stock weights (integrated.py)
try:
    os.chdir("/content")
    from ultralytics import YOLO
    y = YOLO("yolo11s.pt"); status["notes"]["yolo11s"] = "ok"
except Exception as e:
    status["notes"]["yolo11s"] = "err " + repr(e)[:150]; log("yolo err " + repr(e)[:150])
status["notes"]["hf_cache"] = subprocess.run("du -sh /root/.cache/huggingface 2>&1 | cut -f1", shell=True, capture_output=True, text=True).stdout.strip()
status["elapsed_s"] = round(time.time() - t0, 1)
Path("/content/s8_work/restore_status.json").write_text(json.dumps(status, ensure_ascii=False, indent=2), encoding="utf-8")
# counts summary
summ = {"films": {p.name: p.stat().st_size for p in sorted(MEDIA.glob("*")) if p.is_file()}, "games_n": len(list(GAMES.glob("*.webm"))), "esc_wav": n_wav,
        "sensevoice": (sv_dir / "model.pt").exists(), "yolo": Path("/content/yolo11s.pt").exists(), "tesseract": status["packages"]["tesseract"],
        "qwen_cache": status["notes"]["hf_cache"], "elapsed_s": status["elapsed_s"]}
print("RESTORE_SUMMARY=" + json.dumps(summ, ensure_ascii=False))
log("RESTORE DONE " + str(status["elapsed_s"]) + "s")
