"""Download extra raw assets needed by late-stage jobs on the fresh VM: films (sintel/night/hgf/tos), 13 game videos, ESC-50 zip, SenseVoice HF snapshot.
Raw media stay in /content/s8_work (ephemeral)."""
import concurrent.futures as cf, json, os, subprocess, sys, tarfile, time, zipfile
from pathlib import Path
import requests
H = {"User-Agent": "EngawaStage8Research/1.0 (academic research; contact: engawa-research@example.invalid)"}
WORK = Path("/content/s8_work"); MEDIA = WORK / "media"; GAMES = WORK / "games"; MEDIA.mkdir(parents=True, exist_ok=True); GAMES.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def dl(url, path, timeout=900, retries=3, min_bytes=1000):
    path = Path(path)
    if path.exists() and path.stat().st_size >= min_bytes: return True
    for att in range(retries):
        try:
            with requests.get(url, stream=True, headers=H, timeout=timeout) as r:
                if r.status_code == 200:
                    tmp = path.with_suffix(path.suffix + ".part")
                    with open(tmp, "wb") as f:
                        for ch in r.iter_content(1 << 20): f.write(ch)
                    if tmp.stat().st_size >= min_bytes: tmp.replace(path); return True
                else: log(f"HTTP {r.status_code} {url[:100]}")
        except Exception as e: log(f"dl err {path.name}: {repr(e)[:100]}")
        time.sleep(2 + 2 * att)
    return False
vm = json.loads(Path("/content/s8_outputs/data_prep/videos_meta.json").read_text(encoding="utf-8"))["videos"]
gm = json.loads(Path("/content/s8_outputs/data_prep/games_meta.json").read_text(encoding="utf-8"))["videos"]
def job_film(k):
    v = vm[k]; url = v["url"]; ext = ".ogv" if url.endswith(".ogv") else ".mp4"; p = MEDIA / f"{k}{ext}"
    ok = dl(url, p); log(f"FILM {k} ok={ok} {p.stat().st_size/1e6 if ok else 0:.0f}MB"); return ok
def job_game(k):
    v = gm[k]; url = v["url"]; p = GAMES / f"{k}.webm"
    ok = dl(url, p); log(f"GAME {k} ok={ok} {p.stat().st_size/1e6 if ok else 0:.0f}MB"); return ok
with cf.ThreadPoolExecutor(max_workers=6) as ex:
    futs = [ex.submit(job_film, k) for k in ["sintel", "night", "hgf", "tos"] if k in vm] + [ex.submit(job_game, k) for k in gm]
    list(futs)
# ESC-50
esc_dir = WORK / "audio" / "ESC-50-master"
if not (esc_dir / "meta" / "esc50.csv").exists():
    z = WORK / "audio" / "esc50.zip"; Path(z).parent.mkdir(parents=True, exist_ok=True)
    ok = dl("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", z, timeout=600)
    if ok:
        with zipfile.ZipFile(z) as zf: zf.extractall(Path(z).parent)
    log(f"ESC-50 ok={ok} meta={(esc_dir/'meta'/'esc50.csv').exists()}")
else: log("ESC-50 already present")
# SenseVoice HF snapshot
try:
    from huggingface_hub import snapshot_download
    sv_dir = WORK / "sensevoice_hf"
    if not (sv_dir / "model.pt").exists(): snapshot_download("FunAudioLLM/SenseVoiceSmall", local_dir=str(sv_dir))
    log("SenseVoice snapshot ok")
except Exception as e: log("SenseVoice snapshot err " + repr(e)[:120])
log("EXTRAS FETCH DONE")
