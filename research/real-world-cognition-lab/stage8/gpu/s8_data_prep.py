"""Stage-8 Phase 1 data acquisition & verification (Colab CPU/network job).

Parts (S8_PARTS env or --parts): videos, games, qa, fsd
  videos: public CC/PD films + animations + educational videos (Wikimedia Commons, archive.org, Blender Foundation)
  games : Wikimedia Commons gameplay videos of open-source games (Stage7 5 titles + new titles)
  qa    : LongVideoBench validation public subset -> 500+ QA benchmark with videos + subtitles (excludes videos used by Long-Video Teacher Lab)
  fsd   : FSD50K (Zenodo/HF mirror) CC0/CC-BY real recordings subset (>=5000 clips) with per-clip license manifest
Raw media are kept only in /content/s8_work (never committed). Metadata/SHA256 manifests go to /content/s8_outputs/data_prep.
"""
import argparse, concurrent.futures as cf, csv, hashlib, io, json, os, re, shutil, subprocess, sys, tarfile, time, zipfile
from pathlib import Path
import requests

OUT = Path("/content/s8_outputs/data_prep"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work"); WORK.mkdir(parents=True, exist_ok=True)
H = {"User-Agent": "EngawaStage8Research/1.0 (academic research; contact: engawa-research@example.invalid)"}
SEED = 808

def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")

def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()

def dl(url, path, timeout=600, retries=3, min_bytes=1000):
    path = Path(path); path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists() and path.stat().st_size >= min_bytes: return True, path.stat().st_size
    for att in range(retries):
        try:
            with requests.get(url, stream=True, headers=H, timeout=timeout) as r:
                if r.status_code in (200, 206):
                    with open(path, "wb") as f:
                        for ch in r.iter_content(1 << 20): f.write(ch)
                    if path.stat().st_size >= min_bytes: return True, path.stat().st_size
                else:
                    log(f"dl HTTP {r.status_code} {url[:100]}")
        except Exception as e:
            log(f"dl err att{att} {path.name}: {repr(e)[:120]}")
        time.sleep(2 + 2 * att)
    return False, 0

def probe(path):
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration,size,bit_rate:stream=codec_type,codec_name,width,height,r_frame_rate", "-of", "json", str(path)], capture_output=True, text=True, timeout=120)
        j = json.loads(r.stdout or "{}")
        fmt = j.get("format", {}); streams = j.get("streams", [])
        v = next((s for s in streams if s.get("codec_type") == "video"), None)
        a = next((s for s in streams if s.get("codec_type") == "audio"), None)
        return {"duration_s": round(float(fmt.get("duration", 0) or 0), 2), "width": v.get("width") if v else None, "height": v.get("height") if v else None,
                "vcodec": v.get("codec_name") if v else None, "has_audio": bool(a), "acodec": a.get("codec_name") if a else None}
    except Exception as e:
        return {"error": repr(e)[:120]}

# ============================================================ videos
# url list verified 2026-12-19; licenses recorded from source pages at acquisition time
FILMS = {
    # Stage7 reference films (CC-BY Blender open movies) - included for reproducibility of baseline & new splits
    "bbb": {"title": "Big Buck Bunny", "domain": "animation_3d", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://peach.blender.org/",
            "url": "https://media.w3.org/2010/05/bunny/movie.mp4", "used_in_stage7": "train_old"},
    "tos": {"title": "Tears of Steel", "domain": "sci_fi_film_dialogue", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://mango.blender.org/",
            "url": "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "used_in_stage7": "train_old"},
    "ed": {"title": "Elephants Dream", "domain": "animation_3d", "license": "CC-BY-2.5 (Blender Foundation)", "page": "https://orange.blender.org/",
           "url": "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "used_in_stage7": "train_old"},
    "sintel": {"title": "Sintel", "domain": "animation_3d", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://durian.blender.org/",
               "url": "https://archive.org/download/Sintel/sintel-2048-stereo_512kb.mp4", "used_in_stage7": "new_independent"},
    "spring": {"title": "Spring", "domain": "animation_3d", "license": "CC-BY-4.0 (Blender Animation Studio)", "page": "https://spring.blender.org/",
               "url": "https://archive.org/download/spring_blenderopenmovie/Spring%20-%20Blender%20Open%20Movie%20-%20YouTube.mp4", "used_in_stage7": "new_independent"},
    "cosmos": {"title": "Cosmos Laundromat: First Cycle", "domain": "animation_3d", "license": "CC-BY-4.0 (Blender Foundation)", "page": "https://cosmoslaundromat.blender.org/",
               "url": "https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Cosmos%20Laundromat%20-%20First%20Cycle.%20Official%20Blender%20Foundation%20release..mp4", "used_in_stage7": "new_independent"},
    "spritefright": {"title": "Sprite Fright", "domain": "animation_3d", "license": "CC-BY-4.0 (Blender Studio)", "page": "https://studio.blender.org/films/sprite-fright/",
                     "url": "https://archive.org/download/sprite-fright-2021/Sprite%20Fright%20%282021%29.mp4", "used_in_stage7": "new_independent"},
    "agent327": {"title": "Agent 327: Operation Barbershop", "domain": "animation_3d", "license": "CC-BY-4.0 (Blender Foundation)", "page": "https://agent327.blender.org/",
                 "url": "https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Agent%20327_%20Operation%20Barbershop.mp4", "used_in_stage7": "new_independent"},
    # Stage8 new acquisitions
    "sita": {"title": "Sita Sings the Blues", "domain": "animation_2d_musical_dialogue", "license": "CC0 (Wikimedia Commons page; original film CC BY-SA 3.0 Nina Paley)", "page": "https://commons.wikimedia.org/wiki/File:Sita_Sings_the_Blues.webm",
             "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/e/e4/Sita_Sings_the_Blues.webm/Sita_Sings_the_Blues.webm.480p.vp9.webm", "used_in_stage7": None},
    "night": {"title": "Night of the Living Dead (1968)", "domain": "live_action_film_dialogue", "license": "Public Domain (archive.org item license)", "page": "https://archive.org/details/PhantasmagoriaTheater-NightOfTheLivingDead1968321-3",
              "url": "https://archive.org/download/PhantasmagoriaTheater-NightOfTheLivingDead1968321-3/PhantasmagoriaTheater-NightOfTheLivingDead1968321_512kb.mp4", "used_in_stage7": None},
    "hgf": {"title": "His Girl Friday (1940)", "domain": "live_action_film_dialogue", "license": "Public Domain (archive.org item license)", "page": "https://archive.org/details/HisGirlFriday",
            "url": "https://archive.org/download/HisGirlFriday/MoviePowderPresentsHisGirlFriday_512kb.mp4", "used_in_stage7": None},
    "general": {"title": "The General (1926)", "domain": "live_action_silent_film", "license": "Public Domain (published 1926; archive.org item)", "page": "https://archive.org/details/TheGeneral720p1926",
                "url": "https://archive.org/download/TheGeneral720p1926/TheGeneral720p.ogv", "used_in_stage7": None},
    "plan9": {"title": "Plan 9 from Outer Space (1959)", "domain": "live_action_film_dialogue", "license": "CC0/Public Domain (archive.org item)", "page": "https://archive.org/details/plan-9-from-outer-space",
              "url": "https://archive.org/download/plan-9-from-outer-space/plan-9-from-outer-space.mp4", "used_in_stage7": None},
    "caminandes1": {"title": "Caminandes 1: Llama Drama", "domain": "animation_3d", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://archive.org/details/Caminandes1LlamaDrama",
                    "url": "https://archive.org/download/Caminandes1LlamaDrama/01_llama_drama_1080p.mp4", "used_in_stage7": None},
    "caminandes2": {"title": "Caminandes 2: Gran Dillama", "domain": "animation_3d", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://archive.org/details/Caminandes2GranDillama",
                    "url": "https://archive.org/download/Caminandes2GranDillama/02_gran_dillama_1080p.mp4", "used_in_stage7": None},
    "caminandes3": {"title": "Caminandes 3: Llamigos", "domain": "animation_3d", "license": "CC-BY-3.0 (Blender Foundation)", "page": "https://archive.org/details/CaminandesLlamigos",
                    "url": "https://archive.org/download/CaminandesLlamigos/Caminandes_%20Llamigos-1080p.mp4", "used_in_stage7": None},
    "nasa_ice": {"title": "NASA Weekly Arctic Sea Ice Age 1984-2019", "domain": "educational_science", "license": "Public Domain (NASA; Wikimedia Commons)", "page": "https://commons.wikimedia.org/wiki/File:NASA-WeeklyArcticSeaIceAge-1984-2019.webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/2/2b/NASA-WeeklyArcticSeaIceAge-1984-2019.webm", "used_in_stage7": None},
    "nasa_comet": {"title": "NASA Interstellar Comet 2I/Borisov Hubble", "domain": "educational_science", "license": "Public Domain (NASA; Wikimedia Commons)", "page": "https://commons.wikimedia.org/wiki/File:Video-NASA-InterstellarComet-2IBorisov-HubbleST-20191016.webm",
                   "url": "https://upload.wikimedia.org/wikipedia/commons/1/13/Video-NASA-InterstellarComet-2IBorisov-HubbleST-20191016.webm", "used_in_stage7": None},
    "nasa_oceans": {"title": "Draining the Oceans (NASA video)", "domain": "educational_science", "license": "CC-BY-3.0 (NASA; Wikimedia Commons)", "page": "https://commons.wikimedia.org/wiki/File:Draining_the_Oceans_video_by_NASA.webm",
                    "url": "https://upload.wikimedia.org/wikipedia/commons/a/aa/Draining_the_Oceans_video_by_NASA.webm", "used_in_stage7": None},
}

GAMES = {
    # Stage7 existing titles (Wikimedia Commons)
    "supertux": {"game": "SuperTux", "title": "Gameplay of SuperTux (8 Minutes)", "split_s7": "dev", "page": "https://commons.wikimedia.org/wiki/File:Gameplay_of_SuperTux_(8_Minutes).webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/2/24/Gameplay_of_SuperTux_%288_Minutes%29.webm/Gameplay_of_SuperTux_%288_Minutes%29.webm.360p.mpeg4.mov"},
    "hedgewars": {"game": "Hedgewars", "title": "Hedgewars gameplay", "split_s7": "dev", "page": "https://commons.wikimedia.org/wiki/File:Hedgewars_gameplay.webm",
                  "url": "https://upload.wikimedia.org/wikipedia/commons/c/ca/Hedgewars_gameplay.webm"},
    "minetest": {"game": "Minetest/Luanti", "title": "Labyrinth Minetest cave easy", "split_s7": "dev", "page": "https://commons.wikimedia.org/wiki/File:Labyrinth_Minetest_5.6.1_Labyrinth_cave_easy_2023.01.06_-_12.32.52.03.webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/5/59/Labyrinth_Minetest_5.6.1_Labyrinth_cave_easy_2023.01.06_-_12.32.52.03.webm"},
    "0ad_test": {"game": "0 A.D.", "title": "0 A.D. Gameplay-Test 15052019", "split_s7": "test_unseen", "page": "https://commons.wikimedia.org/wiki/File:0_A.D._-_Gameplay-Test_15052019_Full-HD.webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/b/bc/0_A.D._-_Gameplay-Test_15052019_Full-HD.webm/0_A.D._-_Gameplay-Test_15052019_Full-HD.webm.1080p.vp9.webm"},
    "0ad_alpha12": {"game": "0 A.D.", "title": "0 A.D. Alpha 12 Loucetios", "split_s7": "test_unseen", "page": "https://commons.wikimedia.org/wiki/File:0_A.D._Alpha_12_Loucetios.webm",
                    "url": "https://upload.wikimedia.org/wikipedia/commons/4/49/0_A.D._Alpha_12_Loucetios.webm"},
    "stk": {"game": "SuperTuxKart", "title": "Benchmark SuperTuxKart Base Profile", "split_s7": "test_unseen", "page": "https://commons.wikimedia.org/wiki/File:Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm",
            "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/b/b3/Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm/Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm.480p.vp9.webm"},
    # Stage8 new titles (Wikimedia Commons)
    "xonotic": {"game": "Xonotic", "title": "Xonotic 0.8.2 gameplay", "page": "https://commons.wikimedia.org/wiki/File:Xonotic_0-8-2_gameplay.webm",
                "url": "https://upload.wikimedia.org/wikipedia/commons/b/b9/Xonotic_0-8-2_gameplay.webm"},
    "openarena": {"game": "OpenArena", "title": "OpenArena 0.8.8 gameplay", "page": "https://commons.wikimedia.org/wiki/File:OpenArena_0.8.8_gameplay.webm",
                  "url": "https://upload.wikimedia.org/wikipedia/commons/6/60/OpenArena_0.8.8_gameplay.webm"},
    "tuxracer_ingo": {"game": "Tux Racer", "title": "Tux Racer gameplay (Ingo's Speedway)", "page": "https://commons.wikimedia.org/wiki/File:Tux_Racer_gameplay_(Ingo%27s_Speedway).webm",
                      "url": "https://upload.wikimedia.org/wikipedia/commons/d/de/Tux_Racer_gameplay_%28Ingo%27s_Speedway%29.webm"},
    "tuxracer_path": {"game": "Tux Racer", "title": "Tux Racer gameplay (Path of Daggers)", "page": "https://commons.wikimedia.org/wiki/File:Tux_Racer_gameplay_(Path_of_Daggers).webm",
                      "url": "https://upload.wikimedia.org/wikipedia/commons/3/33/Tux_Racer_gameplay_%28Path_of_Daggers%29.webm"},
    "redeclipse": {"game": "Red Eclipse", "title": "Red Eclipse 1.5 Gameplay 1", "page": "https://commons.wikimedia.org/wiki/File:Red_Eclipse_1,5_Gameplay_1.webm",
                   "url": "https://upload.wikimedia.org/wikipedia/commons/3/34/Red_Eclipse_1%2C5_Gameplay_1.webm"},
    "gigalomania": {"game": "Gigalomania", "title": "Gigalomania Gameplay", "page": "https://commons.wikimedia.org/wiki/File:Gigalomania_-_Gameplay_(PC%E2%A7%B8UHD)_(kgLUlxtxfh8).webm",
                    "url": "https://upload.wikimedia.org/wikipedia/commons/6/60/Gigalomania_-_Gameplay_%28PC%E2%A7%B8UHD%29_%28kgLUlxtxfh8%29.webm"},
    "anarch": {"game": "Anarch", "title": "Anarch Level 1 sample gameplay", "page": "https://commons.wikimedia.org/wiki/File:Anarch_-_Level_1_sample_gameplay.webm",
               "url": "https://upload.wikimedia.org/wikipedia/commons/8/8e/Anarch_-_Level_1_sample_gameplay.webm"},
}

def commons_license(page_title):
    try:
        r = requests.get("https://commons.wikimedia.org/w/api.php", params={"action": "query", "format": "json", "titles": page_title, "prop": "imageinfo", "iiprop": "extmetadata|url|size|user"}, headers=H, timeout=40)
        j = r.json(); pg = next(iter(j["query"]["pages"].values())); ii = (pg.get("imageinfo") or [{}])[0]; em = ii.get("extmetadata", {})
        def g(k):
            v = em.get(k, {}); return v.get("value") if isinstance(v, dict) else None
        return {"license_short": g("LicenseShortName"), "artist": re.sub("<[^>]+>", "", g("Artist") or "")[:80], "credit": re.sub("<[^>]+>", "", g("Credit") or "")[:80], "canonical_url": ii.get("url"), "descriptionurl": ii.get("descriptionurl")}
    except Exception as e:
        return {"error": repr(e)[:100]}

def part_videos():
    meta = {}
    keys = list(FILMS.keys())
    def job(k):
        info = dict(FILMS[k]); ext = ".ogv" if info["url"].endswith(".ogv") else ".mp4"
        path = WORK / "media" / f"{k}{ext}"
        ok, n = dl(info["url"], path)
        rec = {**info, "key": k, "local_path": str(path), "downloaded": ok, "bytes": n}
        if ok:
            rec.update(probe(path)); rec["sha256"] = sha256_file(path)
        meta[k] = rec
        log(f"VIDEO {k} ok={ok} bytes={n/1e6:.1f}MB dur={rec.get('duration_s')} audio={rec.get('has_audio')}")
    t0 = time.time()
    with cf.ThreadPoolExecutor(max_workers=5) as ex:
        list(ex.map(job, keys))
    total_s = sum(v.get("duration_s", 0) for v in meta.values())
    summary = {"n_works": len(meta), "n_downloaded": sum(1 for v in meta.values() if v.get("downloaded")), "total_duration_s": round(total_s, 1), "total_duration_min": round(total_s / 60, 1),
               "total_bytes": sum(v.get("bytes", 0) for v in meta.values()), "domains": sorted(set(v["domain"] for v in meta.values())), "elapsed_s": round(time.time() - t0, 1),
               "note": "Raw media kept only on ephemeral Colab VM /content/s8_work/media; not committed. Licenses from source pages at acquisition (2026-12-19)."}
    sj("videos_meta.json", {"summary": summary, "videos": meta})
    log("VIDEOS DONE " + json.dumps(summary))

def part_games():
    meta = {}
    def job(k):
        info = dict(GAMES[k]); path = WORK / "games" / f"{k}.webm"
        ok, n = dl(info["url"], path)
        lic = commons_license(info["page"]) if info["page"].startswith("https://commons.wikimedia.org/wiki/File:") else {}
        # page title for API has underscores; convert to File:... with spaces not required
        rec = {**info, "key": k, "local_path": str(path), "downloaded": ok, "bytes": n, **lic}
        if ok:
            rec.update(probe(path)); rec["sha256"] = sha256_file(path)
        meta[k] = rec
        log(f"GAME {k} ok={ok} bytes={n/1e6:.1f}MB dur={rec.get('duration_s')} lic={lic.get('license_short')}")
    with cf.ThreadPoolExecutor(max_workers=5) as ex:
        list(ex.map(job, list(GAMES.keys())))
    titles = sorted(set(v["game"] for v in meta.values() if v.get("downloaded")))
    summary = {"n_videos": sum(1 for v in meta.values() if v.get("downloaded")), "n_titles": len(titles), "titles": titles,
               "total_duration_s": round(sum(v.get("duration_s", 0) for v in meta.values()), 1), "total_bytes": sum(v.get("bytes", 0) for v in meta.values()),
               "stage7_titles": sorted(set(v["game"] for v in meta.values() if v.get("split_s7"))), "stage8_new_titles": sorted(set(v["game"] for k, v in meta.items() if not v.get("split_s7") and v.get("downloaded")))}
    sj("games_meta.json", {"summary": summary, "videos": meta})
    log("GAMES DONE " + json.dumps(summary))

LV_EXCLUDE = ['60-ADf8OL9A', 'TFbGLEZ4qt0', 'JIoE18JYGcM', '9m4wi5gPdHg', 'HAED3riiZkw', 'JLBsG65WoVU', 'T15Kv6dtYO0', '_Y1pW77M3Pg', 'GuEptwLiAvs', 'E7FSg22MdKE', 'IGmuaY1jB1w', 'QPth_xqBXGY', '51dUUxFOjDE', 'LfUsGv-ESbc', '61SYvhojGvg']

def part_qa():
    qp = OUT / "lvb_val.json"
    if not qp.exists():
        r = requests.get("https://huggingface.co/datasets/Jialuo21/LongVideoBench/resolve/main/lvb_val.json", headers=H, timeout=120); qp.write_bytes(r.content)
    lvb = json.loads(qp.read_text(encoding="utf-8"))
    tree = requests.get("https://huggingface.co/api/datasets/Jialuo21/LongVideoBench/tree/main/videos?recursive=false", headers=H, timeout=120).json()
    sizes = {x["path"].split("/")[-1].replace(".mp4", ""): x.get("size") for x in tree if x["type"] == "file"}
    byv = {}
    for q in lvb: byv.setdefault(q["video_id"], []).append(q)
    # available, exclude long-video-lab ids, keep long buckets 600/3600
    avail = {v: qs for v, qs in byv.items() if v in sizes and v not in LV_EXCLUDE and qs[0].get("duration_group") in (600, 3600)}
    # deterministic selection to reach >=500 questions: all 600-group questions (<=10min) sorted by video size; then 3600-group cheapest videos
    selected = []; sel_vids = []
    q600 = sorted([v for v, qs in avail.items() if qs[0].get("duration_group") == 600], key=lambda v: (sizes[v], v))
    for v in q600:
        selected += avail[v]; sel_vids.append(v)
    n600 = len(selected)
    q3600 = sorted([v for v, qs in avail.items() if qs[0].get("duration_group") == 3600], key=lambda v: (sizes[v], v))
    for v in q3600:
        if len(selected) >= 520: break
        selected += avail[v]; sel_vids.append(v)
    selected = selected[:520]
    sel_vids = sorted(set(x["video_id"] for x in selected))
    vmeta = []
    for v in sel_vids:
        qs = byv[v]; vmeta.append({"video_id": v, "duration_s": qs[0].get("duration"), "duration_group": qs[0].get("duration_group"), "topic_category": qs[0].get("topic_category"),
                                   "hf_bytes": sizes.get(v), "video_url": f"https://huggingface.co/datasets/Jialuo21/LongVideoBench/resolve/main/videos/{v}.mp4", "n_questions": len(qs)})
    # subtitles tar
    sub_dir = WORK / "lvb_subs"; sub_dir.mkdir(parents=True, exist_ok=True)
    tar_path = WORK / "subtitles.tar"
    if not tar_path.exists():
        ok, n = dl("https://huggingface.co/datasets/lccshunli/LongVideoBench/resolve/main/subtitles.tar", tar_path, timeout=900); log(f"subtitles.tar ok={ok} {n/1e6:.1f}MB")
    if tar_path.exists():
        with tarfile.open(tar_path) as t: t.extractall(sub_dir)
    sub_index = {}
    sd = sub_dir / "subtitles"
    if sd.exists():
        for p in sd.glob("*_en.json"): sub_index[p.name.replace("_en.json", "")] = p
    for vm in vmeta:
        sp = sub_index.get(vm["video_id"]); vm["subtitle_available"] = bool(sp); vm["subtitle_local"] = str(sp) if sp else None; vm["n_subtitle_segments"] = len(json.loads(sp.read_text(encoding="utf-8"))) if sp else 0
    questions = []
    for q in selected:
        questions.append({"qa_id": q.get("id") or f"{q['video_id']}_{len(questions)}", "video_id": q["video_id"], "question": q["question"], "question_wo_referring_query": q.get("question_wo_referring_query"),
                          "candidates": q["candidates"], "correct_choice": q["correct_choice"], "correct_text": q["candidates"][q["correct_choice"]] if isinstance(q.get("correct_choice"), int) and 0 <= q["correct_choice"] < len(q["candidates"]) else None,
                          "position": q.get("position"), "topic_category": q.get("topic_category"), "question_category": q.get("question_category"), "level": q.get("level"), "type": q.get("type"),
                          "duration_group": q.get("duration_group"), "duration_s": q.get("duration"), "starting_timestamp_for_subtitles": q.get("starting_timestamp_for_subtitles"), "subtitle_path": q.get("subtitle_path")})
    man = {"schema": "engawa-stage8-qa520-v1", "source": "LongVideoBench validation split (public, CC-BY-NC-SA-4.0, research/non-commercial)", "dataset_url": "https://huggingface.co/datasets/longvideobench/LongVideoBench",
           "mirror_annotation": "https://huggingface.co/datasets/Jialuo21/LongVideoBench", "subtitle_mirror": "https://huggingface.co/datasets/lccshunli/LongVideoBench",
           "selection_rule": "Available val videos on public HF mirrors, excluding the 15 video ids used by Long-Video Teacher Lab; all questions from <=10min bucket sorted by video size, then questions from 10-60min bucket (cheapest videos first) until >=520; capped at 520.",
           "excluded_long_video_lab_ids": LV_EXCLUDE, "n_questions": len(questions), "n_videos": len(vmeta), "n_videos_with_subtitles": sum(1 for v in vmeta if v["subtitle_available"]),
           "total_video_bytes": sum(v["hf_bytes"] or 0 for v in vmeta), "by_duration_group": {str(g): sum(1 for q in questions if q["duration_group"] == g) for g in (600, 3600)},
           "n_excluded_available_questions": 0}
    sj("qa520_manifest.json", man); sj("qa520_questions.json", {"schema": man["schema"], "questions": questions, "videos": vmeta})
    log("QA DONE " + json.dumps({k: v for k, v in man.items() if k not in ("excluded_long_video_lab_ids",)})[:600])

def part_fsd():
    # metadata zip
    zpath = WORK / "FSD50K.metadata.zip"
    if not zpath.exists():
        ok, n = dl("https://zenodo.org/records/4060432/files/FSD50K.metadata.zip?download=1", zpath, timeout=600); log(f"FSD meta ok={ok} {n}")
    z = zipfile.ZipFile(zpath)
    dev_info = json.loads(z.read("FSD50K.metadata/dev_clips_info_FSD50K.json")); eval_info = json.loads(z.read("FSD50K.metadata/eval_clips_info_FSD50K.json"))
    def rows(name):
        return list(csv.DictReader(io.TextIOWrapper(z.open(name), encoding="utf-8")))
    dev_rows = rows("FSD50K.metadata/collection/collection_dev.csv"); eval_rows = rows("FSD50K.metadata/collection/collection_eval.csv")
    COMM_OK = {"http://creativecommons.org/publicdomain/zero/1.0/", "http://creativecommons.org/licenses/by/3.0/"}
    license_counts = {}
    for split, info in (("dev", dev_info), ("eval", eval_info)):
        c = {}
        for f, v in info.items(): c[v.get("license")] = c.get(v.get("license"), 0) + 1
        license_counts[split] = c
    import random
    rng = random.Random(SEED)
    def select(rs, info, target):
        cand = [r for r in rs if info.get(r["fname"], {}).get("license") in COMM_OK]
        rng.shuffle(cand)
        chosen = []; cov = {}
        # greedy balanced by labels
        for _ in range(target):
            best = None; best_key = None
            # scan a window of candidates for the least-covered class combination
            for r in cand[:400]:
                labs = r["labels"].split(",")
                key = (min(cov.get(l, 0) for l in labs), len(labs))
                if best_key is None or key < best_key:
                    best_key = key; best = r
            if best is None: break
            cand.remove(best); chosen.append(best)
            for l in best["labels"].split(","): cov[l] = cov.get(l, 0) + 1
        return chosen, cov
    sdev, cov_dev = select(dev_rows, dev_info, 3300)
    seval, cov_eval = select(eval_rows, eval_info, 2300)
    log(f"FSD selected dev {len(sdev)} eval {len(seval)}; dev classes {len(cov_dev)} eval classes {len(cov_eval)}")
    adir = WORK / "audio" / "fsd50k"; adir.mkdir(parents=True, exist_ok=True)
    tasks = []
    for split, chosen in (("dev", sdev), ("eval", seval)):
        for r in chosen:
            f = r["fname"]
            tasks.append({"split": split, "fname": f, "url": f"https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/clips/{split}/{f}.wav", "path": adir / split / f"{f}.wav",
                          "license": (dev_info if split == "dev" else eval_info)[f]["license"], "labels": r["labels"], "mids": r["mids"]})
    def dlt(t):
        ok, n = dl(t["url"], t["path"], timeout=180, retries=4, min_bytes=500)
        if ok:
            t["bytes"] = n; t["sha256"] = sha256_file(t["path"]); t["meta"] = probe_wav(t["path"])
        t["ok"] = ok; return t
    from scipy.io import wavfile
    def probe_wav(p):
        try:
            sr, x = wavfile.read(str(p)); return {"sr": int(sr), "n_samples": int(len(x)), "duration_s": round(len(x) / float(sr), 3)}
        except Exception as e:
            return {"error": repr(e)[:80]}
    t0 = time.time(); done = 0
    with cf.ThreadPoolExecutor(max_workers=24) as ex:
        futs = [ex.submit(dlt, t) for t in tasks]
        for fu in cf.as_completed(futs):
            t = fu.result(); done += 1
            if done % 500 == 0: log(f"FSD dl {done}/{len(tasks)} elapsed {time.time()-t0:.0f}s ok={sum(1 for x in tasks if x.get('ok'))}")
    ok_tasks = [t for t in tasks if t.get("ok")]
    with open(OUT / "fsd50k_selected_manifest.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f); w.writerow(["split", "fname", "labels", "mids", "license", "bytes", "sr", "duration_s", "sha256", "url"])
        for t in sorted(ok_tasks, key=lambda x: (x["split"], x["fname"])):
            m = t.get("meta", {})
            w.writerow([t["split"], t["fname"], t["labels"], t["mids"], t["license"], t["bytes"], m.get("sr"), m.get("duration_s"), t["sha256"], t["url"]])
    summary = {"dataset": "FSD50K (Fonseca et al. 2022), Freesound clips, 200 classes", "source": "Zenodo record 4060432 metadata; audio via HuggingFace mirror Fhrozen/FSD50k (individual CC0/CC-BY-3.0 clips only)",
               "total_dataset_clips": {"dev": 40966, "eval": 10231}, "license_counts_full": license_counts, "downloaded_commercial_friendly_only": ["CC0 1.0", "CC-BY 3.0"],
               "selected": {"dev": len(sdev), "eval": len(seval)}, "downloaded_ok": {"dev": sum(1 for t in ok_tasks if t["split"] == "dev"), "eval": sum(1 for t in ok_tasks if t["split"] == "eval")},
               "failed": len(tasks) - len(ok_tasks), "total_bytes": sum(t["bytes"] for t in ok_tasks), "total_duration_h": round(sum(t.get("meta", {}).get("duration_s", 0) for t in ok_tasks) / 3600, 2),
               "class_coverage_selected": {"dev": len(cov_dev), "eval": len(cov_eval)}, "elapsed_s": round(time.time() - t0, 1),
               "note": "Non-commercial (CC-BY-NC 3.0) and Sampling+ clips were NOT downloaded; only CC0/CC-BY-3.0 for Android-friendly licensing."}
    sj("fsd50k_summary.json", summary); log("FSD DONE " + json.dumps(summary)[:700])

if __name__ == "__main__":
    ap = argparse.ArgumentParser(); ap.add_argument("--parts", default=os.environ.get("S8_PARTS", "videos,games,qa,fsd")); a, _unknown = ap.parse_known_args()
    parts = a.parts.split(",")
    for p in parts:
        log(f"=== PART {p} ===")
        try:
            {"videos": part_videos, "games": part_games, "qa": part_qa, "fsd": part_fsd}[p]()
        except Exception as e:
            import traceback; log(f"PART {p} FAILED {e!r}\n{traceback.format_exc()[-1500:]}")
            sj(f"error_{p}.json", {"error": repr(e), "traceback": traceback.format_exc()[-3000:]})
    log("ALL REQUESTED PARTS FINISHED")
