"""Fallback game video restore: Wikimedia original URLs returned HTTP 429 from this VM IP (transcoded URLs worked for stk/supertux/0ad_test).
For missing games, try transcoded renditions (480p/360p vp9) of the same Commons file; record actual source/bytes/sha256."""
import hashlib, json, time
from pathlib import Path
import requests
OUT = Path("/content/s8_outputs"); WORK = Path("/content/s8_work"); DATA = OUT / "data_prep"; GAMES = WORK / "games"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
gm = json.loads((DATA / "games_meta.json").read_text(encoding="utf-8"))["videos"]
UA = "EngawaStage8Research/1.0 (academic research; contact: github.com/kizoku777)"
report = {}
def try_get(url, dst, timeout=300):
    try:
        with requests.get(url, stream=True, timeout=timeout, headers={"User-Agent": UA, "Referer": "https://commons.wikimedia.org/"}) as r:
            if r.status_code != 200: return r.status_code
            tmp = Path(str(dst) + ".part")
            with open(tmp, "wb") as f:
                for ch in r.iter_content(1 << 20):
                    if ch: f.write(ch)
            if tmp.stat().st_size < 50000: tmp.unlink(missing_ok=True); return "small"
            tmp.replace(dst); return 200
    except Exception as e:
        log(f"err {url[-60:]}: {repr(e)[:100]}"); return "err"
for k, v in gm.items():
    dst = GAMES / f"{k}.webm"; sha = v.get("sha256"); url = v.get("url")
    if dst.exists() and dst.stat().st_size > 50000 and (not sha or sha256_file(dst) == sha):
        report[k] = {"status": "exists_or_orig", "bytes": dst.stat().st_size, "sha_ok": (sha256_file(dst) == sha) if sha else None, "source": url}; continue
    if dst.exists(): dst.unlink()  # remove partial/wrong
    # construct transcoded candidates from original commons URL
    cands = []
    marker = "/wikipedia/commons/"
    if marker in url:
        a, b = url.split(marker, 1)
        if not b.startswith("transcoded/"):
            dirs, fname = b.rsplit("/", 1)
            fname = fname.split("?")[0]
            for rend in [".480p.vp9.webm", ".360p.vp9.webm", ".480p.webm", ".360p.webm", ".720p.vp9.webm", ".360p.mpeg4.mov", ".240p.vp9.webm"]:
                cands.append(f"{a}{marker}transcoded/{dirs}/{fname}/{fname}{rend}")
            cands.append(url)  # original last
        else:
            cands.append(url)
    else:
        cands.append(url)
    got = None
    for cu in cands:
        code = try_get(cu, dst)
        log(f"{k} try {cu[-70:]} -> {code}")
        if code == 200:
            got = cu; break
        time.sleep(1.0)
    if got:
        report[k] = {"status": "transcoded_or_orig", "bytes": dst.stat().st_size, "sha256": sha256_file(dst), "sha_ok_vs_original": (sha256_file(dst) == sha) if sha else None, "source": got}
    else:
        report[k] = {"status": "failed"}
    time.sleep(1.5)
Path("/content/s8_work/games_restore_report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
n_ok = sum(1 for r in report.values() if r.get("status") != "failed")
print("GAMES2=" + json.dumps({"ok": n_ok, "n": len(gm), "files": {k: r.get("status") for k, r in report.items()}, "bytes": {p.name: p.stat().st_size for p in sorted(GAMES.glob("*.webm"))}}, ensure_ascii=False))
