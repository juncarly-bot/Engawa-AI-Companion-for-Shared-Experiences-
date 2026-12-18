"""Phase 1: large synthetic PROCEDURAL development corpus (32 works / 16 genres,
2 sessions x 30 min, 7-day gap). Explicitly synthetic; never mixed with Stage-2
independent pilot or Astra sealed evaluation. Used for tracking/world-model/
memory-rehydration/teacher-quality development, not to claim real-world accuracy."""
from __future__ import annotations
import csv, gzip, hashlib, json, math, random
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
OUT = STAGE3 / "data" / "dev_worlds"; OUT.mkdir(parents=True, exist_ok=True)
GENRES = ["racing", "puzzle", "cooking", "rpg", "strategy", "platformer", "rhythm", "sports",
          "horror", "adventure", "quiz", "card", "farming", "shooting", "mystery", "sandbox"]
NAMES = {"racing": ["SkyCircuit", "NeonDrift"], "puzzle": ["GlyphBox", "LumenPath"], "cooking": ["SpiceLab", "BentoRush"],
         "rpg": ["RuneVale", "StarOath"], "strategy": ["HexDominion", "IronTide"], "platformer": ["JumpLoop", "CloudStep"],
         "rhythm": ["BeatOrbit", "PulseLine"], "sports": ["GoalArena", "CourtZero"], "horror": ["NightCorridor", "HollowBell"],
         "adventure": ["MistHarbor", "EchoIsle"], "quiz": ["QuizForge", "KnowSpark"], "card": ["DeckDuel", "DrawTactic"],
         "farming": ["SproutFarm", "HarvestMoonX"], "shooting": ["AsteroidRun", "LaserGrid"], "mystery": ["ClueHouse", "AlibiRoom"],
         "sandbox": ["BlockMeadow", "BuildAtlas"]}
ENTITY_POOL = [f"anon_{i:02d}" for i in range(1, 41)]
AUDIO_TYPES = ["歓声", "拍手", "泣き声", "笑い声", "悲鳴", "驚き", "ため息", "緊張音", "効果音", "BGM変化", "無音", "環境雑音", "複数人発話", "機械音"]
T0 = 1_800_000_000_000
DAY = 86_400_000


def main():
    rng = random.Random(20261220)
    manifest = []
    worlds_meta = []
    vis_n = aud_n = av_n = ev_n = 0
    rec_path = OUT / "records.jsonl.gz"
    event_path = OUT / "events.jsonl.gz"
    with gzip.open(rec_path, "wt", encoding="utf-8") as rf, gzip.open(event_path, "wt", encoding="utf-8") as ef:
        for gi, genre in enumerate(GENRES):
            for vi, name in enumerate(NAMES[genre]):
                wid = f"w{gi:02d}_{vi}"
                title = f"{name} [{genre}]"
                series = f"series_{genre}_{vi}"; layout = f"layout_{genre}_{vi}_{rng.randint(1,3)}"
                people = rng.sample(ENTITY_POOL, k=4)
                # latent world rules for development (different per work)
                rules = {
                    "primary_action": rng.choice(["boost", "shield", "scan", "dash", "build", "trade"]),
                    "resource_name": rng.choice(["エネルギー", "酸素", "素材", "コイン", "スタミナ"]),
                    "success_threshold": rng.randint(60, 140),
                    "hazard_interval_s": rng.randint(17, 43),
                    "goal_switch_s": rng.randint(450, 1100),
                }
                worlds_meta.append({"work_id": wid, "title": title, "genre": genre, "series": series, "layout": layout,
                                    "people": people, "rules": rules, "sessions": 2, "session_seconds": 1800,
                                    "synthetic": True})
                for sess in range(2):
                    session_base_media = sess * 1_800_000
                    wall_base = T0 - (14 - sess * 7) * DAY - gi * 3600_000 - vi * 600_000
                    # 360 ticks at 5s = 30 min
                    resource = 50 + rng.randint(-10, 20); hp = 100; score = 0; goal = "一次目標: " + rng.choice(["制覇する", "素材を集める", "謎を解く", "生き残る"])
                    goal_switched = False
                    entities_pos = {p: [rng.random() * 0.8 + 0.1, rng.random() * 0.8 + 0.1] for p in people}
                    seq = 0
                    for tick in range(360):
                        t = tick * 5000
                        media_ms = session_base_media + t
                        avail = wall_base + t + (250 if tick % 2 == 0 else 600)
                        # state evolve
                        if rng.random() < 0.18:
                            resource = max(0, resource + rng.choice([-7, -4, 3, 6, 9]))
                        if tick % 37 == 0:
                            hp = max(0, hp - rng.randint(3, 12))
                        if tick % 53 == 0:
                            hp = min(100, hp + 8)
                        if rng.random() < 0.35:
                            score += rng.randint(1, 15)
                        if not goal_switched and t >= rules["goal_switch_s"]:
                            goal = "二次目標: " + rng.choice(["防衛する", "退避する", "回収する", "追跡する"])
                            goal_switched = True
                        # camera drift (for tracking synthetic annotations)
                        cam = [round(0.003 * ((tick * 17) % 40), 4), round(0.002 * ((tick * 7) % 30), 4)]
                        for p in people:
                            x, y = entities_pos[p]
                            x = min(0.95, max(0.05, x + rng.uniform(-0.03, 0.03)))
                            y = min(0.95, max(0.05, y + rng.uniform(-0.03, 0.03)))
                            entities_pos[p] = [x, y]
                        status = "優勢" if score > 180 else ("劣勢" if hp < 40 else "互角")
                        vtext = (f"{title} {sess+1}セッション {t//60000:02d}:{(t//1000)%60:02d} "
                                 f"画面: 資源={rules['resource_name']}{resource} HP={hp} スコア={score} 状態={status} 目標={goal} "
                                 f"人物配置={';'.join(f'{p}@({entities_pos[p][0]:.2f},{entities_pos[p][1]:.2f})' for p in people)}")
                        vis_id = f"{wid}/s{sess}/v{tick:03d}"
                        rec = {"id": vis_id, "work_id": wid, "work": title, "genre": genre, "session": sess + 1,
                               "media_ms": media_ms, "available_ms": avail, "sequence": seq, "modality": "visual_observation",
                               "text": vtext, "confidence": round(rng.uniform(0.72, 0.96), 2), "source": "synthetic_oracle",
                               "split": "train_dev_synthetic_procedural",
                               "bbox": [[round(x, 3), round(y, 3), 0.08, 0.12] for x, y in entities_pos.values()]}
                        rf.write(json.dumps(rec, ensure_ascii=False) + "\n"); vis_n += 1; seq += 1
                        # visual event on state change
                        is_event = (tick % 4 == 0) or (hp < 40 and tick % 12 == 0) or (goal_switched and t == rules["goal_switch_s"])
                        if is_event:
                            etype = ("goal_change" if (goal_switched and t == rules["goal_switch_s"]) else
                                     "hazard" if tick % rules["hazard_interval_s"] == 0 else
                                     "low_hp" if hp < 40 else rng.choice(["score_change", "resource_change", "entity_action", "scene_shift"]))
                            ev = {"id": f"{wid}/s{sess}/e{tick:03d}", "work_id": wid, "work": title, "genre": genre,
                                  "session": sess + 1, "media_ms": media_ms, "available_ms": avail + 50, "sequence": seq,
                                  "event_type": etype, "importance": rng.randint(45, 95), "emotion": rng.randint(10, 90),
                                  "text": f"イベント:{etype} resource={resource} hp={hp} score={score} goal={goal}"}
                            ef.write(json.dumps(ev, ensure_ascii=False) + "\n"); ev_n += 1; seq += 1
                        # audio observations: every ~4 ticks => ~90/session => ~5760 total
                        if tick % 2 == 0:
                            atype = rng.choice(AUDIO_TYPES)
                            is_av = (tick % 4 == 0)
                            arec = {"id": f"{wid}/s{sess}/a{tick:03d}", "work_id": wid, "work": title, "genre": genre,
                                    "session": sess + 1, "media_ms": media_ms + 300, "available_ms": avail + 900, "sequence": seq,
                                    "modality": "audio_observation", "audio_type": atype, "is_av": bool(is_av),
                                    "text": f"音響観測:{atype}（{title} {sess+1}セッション {t//1000}秒付近）",
                                    "source": "synthetic_oracle", "split": "train_dev_synthetic_procedural"}
                            rf.write(json.dumps(arec, ensure_ascii=False) + "\n"); aud_n += 1
                            if is_av: av_n += 1
                manifest.append({"split": "train_dev_synthetic_procedural", "genre": genre, "work": title,
                                 "work_id": wid, "series": series, "people": "|".join(people), "layouts": layout,
                                 "sessions": 2, "session_minutes": 30, "session_gap_days": 7,
                                 "visual_observations": 720, "audio_observations": 180,
                                 "source": "Stage-3 self-authored procedural world simulator", "license": "self-authored synthetic (not human-annotated real media)",
                                 "status": "development_only_synthetic"})
    counts = {"works": len(worlds_meta), "genres": len(GENRES), "sessions": len(worlds_meta) * 2,
              "visual_observations": vis_n, "audio_observations": aud_n, "av_audio_events": av_n, "events": ev_n,
              "session_minutes": 30, "gap_days": 7, "synthetic": True}
    (OUT / "worlds.json").write_text(json.dumps({"worlds": worlds_meta, "counts": counts}, ensure_ascii=False, indent=2), encoding="utf-8")
    (OUT / "manifest.json").write_text(json.dumps({"counts": counts, "synthetic_notice": "Procedural synthetic development corpus. Not real media, not sealed evaluation, not mixed with Stage-2 pilot.", "files": {"records.jsonl.gz": hashlib.sha256(rec_path.read_bytes()).hexdigest(), "events.jsonl.gz": hashlib.sha256(event_path.read_bytes()).hexdigest()}}, ensure_ascii=False, indent=2), encoding="utf-8")
    with (OUT / "manifest.csv").open("w", newline="", encoding="utf-8-sig") as f:
        keys = ["split", "genre", "work", "work_id", "series", "people", "layouts", "sessions", "session_minutes", "session_gap_days", "visual_observations", "audio_observations", "source", "license", "status"]
        w = csv.DictWriter(f, fieldnames=keys); w.writeheader(); w.writerows(manifest)
    print(json.dumps(counts, ensure_ascii=False, indent=2))
    print("records.gz MB", round(rec_path.stat().st_size / 1e6, 2), "events.gz MB", round(event_path.stat().st_size / 1e6, 2))


if __name__ == "__main__":
    main()
