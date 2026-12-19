"""Fix LVB subtitles in media_meta.json: the LongVideoBench subtitles.tar JSON entries use {"start","end","line"}
(not {"timestamp","text"}), so the first media_prep pass produced 0 segments for all 212 videos.
This script reparses the already-extracted /content/s8_work/lvb_subs/subtitles/*.json and updates media_meta.json
(and per-video meta files) without redoing frames/VMME ASR/OCR. Target runtime ~10s CPU."""
import json, statistics, time
from pathlib import Path
OUT = Path("/content/s8_outputs/longvideo_prep/media_meta.json")
SUBS = Path("/content/s8_work/lvb_subs/subtitles")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def parse_hms(s):
    s = str(s).strip().replace(",", "."); parts = s.split(":")
    try:
        if len(parts) == 3: return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
        if len(parts) == 2: return int(parts[0]) * 60 + float(parts[1])
        return float(parts[0])
    except Exception: return None
def fmt_ts(t): return f"{int(t // 60):02d}:{int(t % 60):02d}"
def fmt_lvb_subs(path, clip_end, max_chars=15000):
    if not path.exists(): return "", 0, 0
    try: arr = json.loads(path.read_text(encoding="utf-8"))
    except Exception: return "", 0, 0
    lines = []; n_raw = len(arr) if isinstance(arr, list) else 0
    for e in (arr if isinstance(arr, list) else []):
        if not isinstance(e, dict): continue
        if "timestamp" in e:
            ts = e.get("timestamp") or [0, 0]
            try: st, en = float(ts[0]), float(ts[1])
            except Exception: continue
            txt = (e.get("text") or "").strip()
        else:
            st = parse_hms(e.get("start")); en = parse_hms(e.get("end", e.get("start")))
            txt = (e.get("line") or e.get("text") or "").strip()
            if st is None or en is None: continue
            if en < st: en = st
        if not txt or en < 0 or st > clip_end: continue
        lines.append(f"[{fmt_ts(max(0.0, min(st, clip_end)))}] {txt}")
    text = "\n".join(lines)
    if len(text) > max_chars: text = text[:max_chars].rsplit("\n", 1)[0] + "\n...[transcript truncated]"
    return text, len(lines), n_raw
d = json.loads(OUT.read_text(encoding="utf-8"))
lvb = d["lvb"]; n_ok = 0; chars = []; missing = []; raw_counts = []
for vid, m in lvb.items():
    dur = float(m.get("clip_end_s") or m.get("duration_s") or 0)
    sp = SUBS / f"{vid}_en.json"
    if not sp.exists(): missing.append(vid)
    stext, nsub, nraw = fmt_lvb_subs(sp, dur)
    m["subtitle_text"] = stext; m["n_subtitle_segments"] = nsub; m["subtitle_chars"] = len(stext)
    try: (Path("/content/s8_work/media_meta") / f"lvb_{vid}.json").write_text(json.dumps(m, ensure_ascii=False), encoding="utf-8")
    except Exception: pass
    if nsub > 0: n_ok += 1; chars.append(len(stext))
    raw_counts.append(nraw)
    # capture one example for local inspection
    if n_ok == 1:
        d["_lvb_subtitle_sample"] = {"video_id": vid, "n_raw": nraw, "n_segments": nsub, "head": stext[:400]}
stat = {"fix_time": time.strftime("%Y-%m-%d %H:%M:%S"), "n_videos": len(lvb), "n_with_subs": n_ok, "n_missing_files": len(missing),
        "min_chars": min(chars) if chars else None, "median_chars": round(statistics.median(chars), 1) if chars else None, "max_chars": max(chars) if chars else None,
        "sample": d.get("_lvb_subtitle_sample")}
d["lvb_subtitle_fix"] = {"note": "Reparsed LongVideoBench subtitles.tar JSON ({start,end,line}) after initial parser returned 0 segments; frames/VMME unchanged.", **{k: v for k, v in stat.items() if k not in ("sample",)}}
OUT.write_text(json.dumps(d, ensure_ascii=False), encoding="utf-8")
Path("/content/s8_outputs/longvideo_prep/lvb_subtitle_stats.json").write_text(json.dumps(stat, ensure_ascii=False, indent=2), encoding="utf-8")
log(f"LVB SUBS FIXED {n_ok}/{len(lvb)} missing {len(missing)}")
