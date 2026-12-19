import concurrent.futures as cf, csv, hashlib, os, time
from pathlib import Path
import requests
INPUTS = Path("/content/s9_inputs"); AUDIO = Path("/content/s9_work/audio"); FSD = AUDIO / "fsd50k"; FSD.mkdir(parents=True, exist_ok=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
rows = list(csv.DictReader((INPUTS / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
missing = []
for r in rows:
    dst = FSD / r["split"] / f"{r['fname']}.wav"
    if not (dst.exists() and dst.stat().st_size == int(r["bytes"]) and sha256_file(dst) == r["sha256"]): missing.append(r)
print(f"missing/wrong {len(missing)} of {len(rows)}", flush=True)
def get(r):
    dst = FSD / r["split"] / f"{r['fname']}.wav"; dst.parent.mkdir(parents=True, exist_ok=True)
    for att in range(5):
        try:
            with requests.get(r["url"], stream=True, timeout=(20, 45), headers={"User-Agent": "EngawaStage9Research/1.0"}) as resp:
                resp.raise_for_status(); tmp = Path(str(dst) + ".part")
                with open(tmp, "wb") as f:
                    for ch in resp.iter_content(1 << 16):
                        if ch: f.write(ch)
            if sha256_file(tmp) != r["sha256"]: tmp.unlink(missing_ok=True); time.sleep(1 + att); continue
            os.replace(tmp, dst); return True
        except Exception:
            time.sleep(1 + att * 2)
    return False
ok = 0; t0 = time.time()
with cf.ThreadPoolExecutor(max_workers=8) as ex:
    for i, res in enumerate(ex.map(get, missing)):
        ok += int(res)
        if (i + 1) % 100 == 0: print(f"retry {i+1}/{len(missing)} ok={ok} elapsed={time.time()-t0:.0f}s", flush=True)
n_now = len(list(FSD.glob("*/*.wav")))
print("FSD_RETRY_DONE=" + str({"missing_before": len(missing), "recovered": ok, "now_total": n_now}), flush=True)
