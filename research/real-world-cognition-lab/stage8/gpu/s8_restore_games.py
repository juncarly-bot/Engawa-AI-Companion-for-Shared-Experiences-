"""Retry Wikimedia game video downloads sequentially (4-worker burst hit HTTP 429). Also confirms media_meta subtitles."""
import hashlib, json, time
from pathlib import Path
import requests
OUT = Path("/content/s8_outputs"); WORK = Path("/content/s8_work"); DATA = OUT / "data_prep"; GAMES = WORK / "games"; GAMES.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
gm = json.loads((DATA / "games_meta.json").read_text(encoding="utf-8"))["videos"]
UA = "EngawaStage8Research/1.0 (academic research; contact: github.com/kizoku777)"
ok = 0; res = {}
for k, v in gm.items():
    dst = GAMES / f"{k}.webm"; sha = v.get("sha256"); url = v.get("url")
    if dst.exists() and dst.stat().st_size > 10000 and (not sha or sha256_file(dst) == sha):
        ok += 1; res[k] = "exists"; continue
    got = False
    for attempt in range(4):
        try:
            tmp = Path(str(dst) + ".part")
            with requests.get(url, stream=True, timeout=600, headers={"User-Agent": UA, "Referer": "https://commons.wikimedia.org/"}) as r:
                if r.status_code != 200:
                    log(f"{k} attempt {attempt} http {r.status_code}"); time.sleep(8 * (attempt + 1)); continue
                with open(tmp, "wb") as f:
                    for ch in r.iter_content(1 << 20):
                        if ch: f.write(ch)
            if sha and sha256_file(tmp) != sha:
                log(f"{k} sha mismatch"); tmp.unlink(missing_ok=True); time.sleep(4); continue
            tmp.replace(dst); got = True; break
        except Exception as e:
            log(f"{k} attempt {attempt} err {repr(e)[:120]}"); time.sleep(6 * (attempt + 1))
    res[k] = "downloaded" if got else "failed"
    if got: ok += 1
    log(f"GAME {k} {res[k]} {dst.stat().st_size if dst.exists() else 0}")
    time.sleep(3)
mm = json.loads((OUT / "longvideo_prep" / "media_meta.json").read_text(encoding="utf-8"))
lvb = mm.get("lvb", {})
print("RESULT=" + json.dumps({"games_ok": ok, "n_games": len(gm), "games": res, "lvb_with_subs": sum(1 for x in lvb.values() if (x.get("subtitle_text") or "").strip()), "lvb_n": len(lvb), "fix_key": "lvb_subtitle_fix" in mm}, ensure_ascii=False))
