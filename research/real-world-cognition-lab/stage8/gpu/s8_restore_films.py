"""Download selected films (tos/night/sintel[/hgf]) to /content/s8_work/media with SHA256 verification (for teacher_events/integrated)."""
import concurrent.futures as cf, hashlib, json, os, sys, time
from pathlib import Path
import requests
OUT = Path("/content/s8_outputs"); WORK = Path("/content/s8_work"); MEDIA = WORK / "media"; MEDIA.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
keys = ["tos", "night", "sintel", "hgf"]  # note: colab exec may not pass sys.argv as expected; keep fixed
vm = json.loads((OUT / "data_prep" / "videos_meta.json").read_text(encoding="utf-8"))["videos"]
def job(k):
    v = vm[k]; dst = MEDIA / f"{k}.mp4"; sha = v.get("sha256"); url = v["url"]
    if dst.exists() and dst.stat().st_size > 1000000 and (not sha or sha256_file(dst) == sha): return {"key": k, "status": "exists", "bytes": dst.stat().st_size}
    for att in range(3):
        try:
            tmp = Path(str(dst) + ".part")
            with requests.get(url, stream=True, timeout=600, headers={"User-Agent": "EngawaStage8Research/1.0 (academic research)"}) as r:
                r.raise_for_status()
                with open(tmp, "wb") as f:
                    for ch in r.iter_content(1 << 20):
                        if ch: f.write(ch)
            if sha and sha256_file(tmp) != sha: log(f"sha mismatch {k}"); tmp.unlink(missing_ok=True); continue
            os.replace(tmp, dst); return {"key": k, "status": "downloaded", "bytes": dst.stat().st_size, "sha_ok": True}
        except Exception as e: log(f"err {k} {att} {repr(e)[:100]}"); time.sleep(2)
    return {"key": k, "status": "failed"}
with cf.ThreadPoolExecutor(max_workers=3) as ex:
    res = list(ex.map(job, keys))
print("FILMS=" + json.dumps(res))
