"""Resume Stage-9 setup: finish stalled Night/HGF downloads via HTTP Range, then ESC-50 and FSD50K subset."""
import concurrent.futures as cf, csv, hashlib, json, os, subprocess, sys, time, zipfile
from pathlib import Path
import requests
INPUTS = Path("/content/s9_inputs"); WORK = Path("/content/s9_work"); OUT = Path("/content/s9_outputs"); MEDIA = WORK / "media"; AUDIO = WORK / "audio"
for d in (MEDIA, AUDIO, OUT / "setup"): d.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
def resume_download(url, dst, sha=None, expected=None):
    dst = Path(dst); part = Path(str(dst) + ".part")
    if dst.exists() and dst.stat().st_size > 1000 and (not sha or sha256_file(dst) == sha): return {"key": dst.name, "status": "exists", "bytes": dst.stat().st_size}
    for attempt in range(6):
        start = part.stat().st_size if part.exists() else 0
        if expected and start >= expected:
            # already complete size: verify, else restart
            if not sha or sha256_file(part) == sha: os.replace(part, dst); return {"key": dst.name, "status": "exists_verified", "bytes": dst.stat().st_size}
            part.unlink(missing_ok=True); start = 0
        hdr = {"User-Agent": "EngawaStage9Research/1.0 (academic research)"}
        if start > 0: hdr["Range"] = f"bytes={start}-"
        try:
            with requests.get(url, stream=True, timeout=(20, 60), headers=hdr) as r:
                if start > 0 and r.status_code == 200: start = 0; mode = "wb"
                elif start > 0 and r.status_code == 206: mode = "ab"
                elif r.status_code in (200, 206): mode = "wb"
                else: log(f"{dst.name} HTTP {r.status_code}, retry"); time.sleep(3); continue
                with open(part, mode) as f:
                    got = start; lastlog = time.time()
                    for ch in r.iter_content(1 << 20):
                        if ch: f.write(ch); got += len(ch)
                        if time.time() - lastlog > 15: log(f"{dst.name} progress {got/1e6:.1f}MB"); lastlog = time.time()
            if expected and part.stat().st_size < expected: log(f"{dst.name} short {part.stat().st_size}/{expected}, resume"); continue
            if sha and sha256_file(part) != sha: log(f"{dst.name} sha mismatch"); part.unlink(missing_ok=True); continue
            os.replace(part, dst); return {"key": dst.name, "status": "downloaded", "bytes": dst.stat().st_size, "sha_ok": (sha256_file(dst) == sha) if sha else None}
        except Exception as e:
            log(f"{dst.name} attempt {attempt} err {repr(e)[:120]}"); time.sleep(2)
    return {"key": dst.name, "status": "failed"}
status = {"files": {}, "notes": {}, "start": time.strftime("%Y-%m-%d %H:%M:%S")}
vm = json.loads((INPUTS / "videos_meta.json").read_text(encoding="utf-8"))["videos"]
log("resuming night/hgf if incomplete ...")
for k in ["night", "hgf"]:
    v = vm[k]
    if (MEDIA / f"{k}.mp4").exists():
        status["files"][k] = {"status": "exists", "bytes": (MEDIA / f"{k}.mp4").stat().st_size}
        continue
    res = resume_download(v["url"], MEDIA / f"{k}.mp4", v.get("sha256"), expected=v.get("bytes"))
    status["files"][k] = res; log(f"FILM {k}: {res}")
# ESC
esc_dir = AUDIO / "ESC-50-master"; esc_zip = AUDIO / "esc50.zip"
if not (esc_dir / "meta" / "esc50.csv").exists():
    res = resume_download("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", esc_zip)
    status["files"]["esc50.zip"] = res; log(f"ESC zip {res}")
    if esc_zip.exists():
        with zipfile.ZipFile(esc_zip) as z: z.extractall(AUDIO)
    log(f"ESC extracted: {len(list((esc_dir / 'audio').glob('*.wav')))} wav")
# FSD
fsd_dir = AUDIO / "fsd50k"; rows = list(csv.DictReader((INPUTS / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
log(f"FSD rows {len(rows)}")
def get_fsd(r):
    dst = fsd_dir / r["split"] / f"{r['fname']}.wav"
    if dst.exists() and dst.stat().st_size == int(r["bytes"]) and sha256_file(dst) == r["sha256"]: return "exists"
    dst.parent.mkdir(parents=True, exist_ok=True)
    for att in range(3):
        try:
            with requests.get(r["url"], stream=True, timeout=(15, 30), headers={"User-Agent": "EngawaStage9Research/1.0"}) as resp:
                resp.raise_for_status(); tmp = Path(str(dst) + ".part")
                with open(tmp, "wb") as f:
                    for ch in resp.iter_content(1 << 16):
                        if ch: f.write(ch)
            if sha256_file(tmp) != r["sha256"]: tmp.unlink(missing_ok=True); continue
            os.replace(tmp, dst); return "downloaded"
        except Exception:
            time.sleep(1 + att)
    return "failed"
t0 = time.time(); fails = 0
with cf.ThreadPoolExecutor(max_workers=24) as ex:
    for i, st in enumerate(ex.map(get_fsd, rows)):
        if st == "failed": fails += 1
        if (i + 1) % 500 == 0: log(f"FSD {i+1}/{len(rows)} fails={fails} elapsed={time.time()-t0:.0f}s")
status["notes"]["esc_wav"] = len(list((esc_dir / "audio").glob("*.wav"))) if (esc_dir / "audio").exists() else 0
status["notes"]["fsd_downloaded"] = len(list(fsd_dir.glob("*/*.wav"))) if fsd_dir.exists() else 0
status["notes"]["fsd_failed"] = fails
(OUT / "setup" / "setup_resume_status.json").write_text(json.dumps(status, ensure_ascii=False, indent=2), encoding="utf-8")
print("SETUP_RESUME_DONE=" + json.dumps({"films": {k: v.get("status") for k, v in status["files"].items()}, "esc": status["notes"]["esc_wav"], "fsd": status["notes"]["fsd_downloaded"], "fsd_failed": fails}))
