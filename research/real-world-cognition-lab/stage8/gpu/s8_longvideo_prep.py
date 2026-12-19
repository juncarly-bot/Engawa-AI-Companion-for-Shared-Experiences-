"""Stage-8 Phase 1/6/7 data download (Colab network job):
A) LongVideoBench val QA-520 videos from HF mirror Jialuo21/LongVideoBench (excluding Long-Video Teacher Lab's 15 ids).
B) Video-MME fusion subset (public mirror vid-modeling/videomme + lmms-eval/Video-MME annotations) with audio + subtitles.
Outputs -> /content/s8_outputs/longvideo_prep/{qa520_video_meta.json, vmme_fusion_questions.json, vmme_meta.json}; raw media ephemeral.
"""
import concurrent.futures as cf, csv, hashlib, io, json, os, random, subprocess, sys, time
from pathlib import Path
import requests

OUT = Path("/content/s8_outputs/longvideo_prep"); OUT.mkdir(parents=True, exist_ok=True)
PREPDIR = Path("/content/s8_outputs/data_prep")
WORK = Path("/content/s8_work"); LVB_DIR = WORK / "lvb_videos"; VMME_DIR = WORK / "vmme"
LVB_DIR.mkdir(parents=True, exist_ok=True); VMME_DIR.mkdir(parents=True, exist_ok=True)
H = {"User-Agent": "EngawaStage8Research/1.0 (academic research; contact: engawa-research@example.invalid)"}
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
def probe(p):
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration,size:stream=codec_type,codec_name,width,height", "-of", "json", str(p)], capture_output=True, text=True, timeout=120)
        j = json.loads(r.stdout or "{}"); fmt = j.get("format", {}); st = j.get("streams", [])
        v = next((s for s in st if s.get("codec_type") == "video"), None); a = next((s for s in st if s.get("codec_type") == "audio"), None)
        return {"duration_s": round(float(fmt.get("duration", 0) or 0), 2), "bytes": int(fmt.get("size", 0) or os.path.getsize(p)), "width": v.get("width") if v else None, "height": v.get("height") if v else None, "vcodec": v.get("codec_name") if v else None, "has_audio": bool(a), "acodec": a.get("codec_name") if a else None}
    except Exception as e: return {"error": repr(e)[:120]}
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
                else: log(f"HTTP {r.status_code} {url[:120]}")
        except Exception as e: log(f"dl err att{att} {path.name}: {repr(e)[:120]}")
        time.sleep(2 + 3 * att)
    return False

t_all = time.time()
# ---------------- A) LVB QA-520 videos ----------------
qad = json.loads((PREPDIR / "qa520_questions.json").read_text(encoding="utf-8")); videos = qad["videos"]
log(f"LVB QA-520 videos {len(videos)} total {sum(v['hf_bytes'] or 0 for v in videos)/1e9:.2f}GB")
meta = {}
def job_v(v):
    vid = v["video_id"]; p = LVB_DIR / f"{vid}.mp4"; t0 = time.time()
    ok = dl(v["video_url"], p, timeout=1200, retries=4, min_bytes=1000)
    rec = {**{k: v[k] for k in ("video_id", "duration_s", "duration_group", "topic_category", "hf_bytes", "n_questions", "subtitle_available")}, "ok": ok, "path": str(p)}
    if ok:
        rec["sha256"] = sha256_file(p); rec["bytes"] = p.stat().st_size; rec.update(probe(p)); rec["download_s"] = round(time.time() - t0, 1)
    meta[vid] = rec
    return rec
done = 0; t0 = time.time()
with cf.ThreadPoolExecutor(max_workers=16) as ex:
    for rec in ex.map(job_v, videos):
        done += 1
        if done % 20 == 0 or done == len(videos): log(f"LVB dl {done}/{len(videos)} ok={sum(1 for r in meta.values() if r.get('ok'))} elapsed {time.time()-t0:.0f}s bytes {sum(r.get('bytes',0) for r in meta.values())/1e9:.2f}GB")
okv = [r for r in meta.values() if r.get("ok")]
lv_summary = {"n_videos": len(videos), "downloaded": len(okv), "failed": [r["video_id"] for r in meta.values() if not r.get("ok")], "total_bytes": sum(r.get("bytes", 0) for r in okv), "total_duration_h": round(sum(r.get("duration_s", 0) for r in okv) / 3600, 2),
              "has_audio_count": sum(1 for r in okv if r.get("has_audio")), "note": "LongVideoBench val public mirror (research/non-commercial CC-BY-NC-SA 4.0); excludes 15 video ids used by Long-Video Teacher Lab.", "elapsed_s": round(time.time() - t_all, 1)}
sj("qa520_video_meta.json", {"summary": lv_summary, "videos": meta}); log("LVB SUMMARY " + json.dumps(lv_summary))

# ---------------- B) VMME fusion subset ----------------
try:
    import pyarrow.parquet as pq
except Exception:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "pyarrow"], check=False)
    import pyarrow.parquet as pq
pq_path = WORK / "vmme_test.parquet"
if not pq_path.exists():
    r = requests.get("https://huggingface.co/datasets/lmms-eval/Video-MME/resolve/main/videomme/test-00000-of-00001.parquet", headers=H, timeout=120); pq_path.write_bytes(r.content)
tbl = pq.read_table(pq_path).to_pydict(); rows = []
for i in range(len(tbl["videoID"])):
    rows.append({"videoID": tbl["videoID"][i], "video_id": tbl["video_id"][i], "duration_cat": tbl["duration"][i], "domain": tbl["domain"][i], "sub_category": tbl["sub_category"][i], "question_id": tbl["question_id"][i], "task_type": tbl["task_type"][i], "question": tbl["question"][i], "options": tbl["options"][i], "answer": tbl["answer"][i]})
byv = {}
for r in rows: byv.setdefault(r["videoID"], []).append(r)
tree = requests.get("https://huggingface.co/api/datasets/vid-modeling/videomme/tree/main/data?recursive=false", headers=H, timeout=60).json()
avail = {x["path"].split("/")[-1].replace(".mp4", ""): x.get("size") for x in tree if x["type"] == "file" and x["path"].endswith(".mp4")}
cands = [v for v in byv if v in avail]
rng = random.Random(808)
# prefer domain diversity and moderate size
bydom = {}
for v in cands: bydom.setdefault(byv[v][0]["domain"], []).append(v)
chosen = []
for dom in sorted(bydom):
    vs = sorted(bydom[dom], key=lambda v: avail[v] or 0)
    chosen.append(vs[len(vs) // 3 if len(vs) > 2 else 0])
rest = [v for v in cands if v not in chosen]; rng.shuffle(rest)
chosen += sorted(rest, key=lambda v: avail[v] or 0)
chosen = list(dict.fromkeys(chosen))[:34]
log(f"VMME candidates {len(cands)} chosen {len(chosen)}")
vm_meta = {}
def job_vm(v):
    p = VMME_DIR / f"{v}.mp4"; sp = VMME_DIR / f"{v}.srt"; t0 = time.time()
    ok = dl(f"https://huggingface.co/datasets/vid-modeling/videomme/resolve/main/data/{v}.mp4", p, timeout=900, retries=3)
    oks = dl(f"https://huggingface.co/datasets/vid-modeling/videomme/resolve/main/subtitle/{v}.srt", sp, timeout=120, retries=3, min_bytes=20)
    rec = {"videoID": v, "ok": ok, "subtitle_ok": oks, "path": str(p), "subtitle_path": str(sp), "hf_bytes": avail.get(v), "domain": byv[v][0]["domain"], "duration_cat": byv[v][0]["duration_cat"], "n_q": len(byv[v])}
    if ok: rec.update(probe(p)); rec["sha256"] = sha256_file(p)
    vm_meta[v] = rec; return rec
with cf.ThreadPoolExecutor(max_workers=10) as ex: list(ex.map(job_vm, chosen))
with_audio = [r for r in vm_meta.values() if r.get("ok") and r.get("has_audio") and r.get("subtitle_ok") and (r.get("duration_s") or 0) >= 60]
with_audio.sort(key=lambda r: -r.get("bytes", 0))
with_audio = with_audio[:24]
sel_ids = {r["videoID"] for r in with_audio}
questions = []
for v in sorted(sel_ids, key=lambda x: x):
    for r in byv[v]:
        ans = (r["answer"] or "").strip().upper()[:1]; ai = "ABCD".index(ans) if ans in "ABCD" else None
        questions.append({"qa_id": r["question_id"], "video_id": v, "question": r["question"], "candidates": [str(o) for o in r["options"]], "correct_letter": ans, "correct_choice": ai, "correct_text": str(r["options"][ai]) if ai is not None else None,
                          "task_type": r["task_type"], "domain": r["domain"], "sub_category": r["sub_category"], "duration_cat": r["duration_cat"]})
vm_out = {"schema": "engawa-stage8-vmme-fusion-v1", "source": "Video-MME public evaluation set (lmms-eval/Video-MME annotations + vid-modeling/videomme mirror; research use)", "selection_rule": "available mirror videos intersected with VMME annotations; domain-stratified + size-preferring candidates; kept videos with audio track, subtitle SRT and duration>=60s; capped at 24",
          "n_videos": len(with_audio), "n_questions": len(questions), "videos": with_audio, "questions": questions}
sj("vmme_fusion_questions.json", vm_out)
sj("vmme_meta.json", {"all_candidates": vm_meta, "selected_ids": sorted(sel_ids)})
log(f"VMME fusion set videos {len(with_audio)} Q {len(questions)} durations {[round(v.get('duration_s',0)/60,1) for v in with_audio]}")
log("LONGVIDEO PREP DONE " + str(round(time.time() - t_all, 1)))
