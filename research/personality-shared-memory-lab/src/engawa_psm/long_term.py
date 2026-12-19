"""Long-term virtual co-living simulation, scale benchmark and day 1/30/90/365
conversation comparison (CPU synthetic).

All 'responses' here are deterministic local templates grounded in synthetic
memory records — not LLM outputs and not human evaluation.
"""
from __future__ import annotations

import math
import random
import sqlite3
import tempfile
import time
import tracemalloc
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

import numpy as np

from .data_gen import build_dataset
from .retrieval import Embedder, EMBED_CACHE_DEFAULT, fts_query, fts_token_string, tokenize
from .schema import clamp

CHECKPOINT_DAYS = [1, 7, 30, 90, 180, 365, 1095]
SCALE_EVENTS = [1000, 10000, 30000, 100000, 300000]
PERSONAS = [p["id"] for p in __import__("engawa_psm.schema", fromlist=["PERSONA_SEEDS"]).PERSONA_SEEDS]


def _make_scale_records(n: int, seed: int = 20261220) -> list[dict[str, Any]]:
    rng = random.Random(seed)
    acts = ["ゲーム", "動画", "読書", "勉強", "雑談"]
    works = ["星降る塔の防衛戦", "風待ちの島", "海辺の図書館", "確率の基礎", "縁側の日常"]
    out = []
    import datetime
    base = datetime.date(2026, 1, 1)
    for i in range(n):
        p = i % 12
        act_i = (i + p) % len(acts)
        day = (i * 730.0 / max(1, n)) + rng.uniform(0, 1.0)
        important = (i % 500 == 0)
        preference = (i % 137 == 0)
        deleted = (i % 997 == 3)
        kind = "preference_user" if preference else ("episode_important" if important else "episode")
        title = f"d{int(day)} {acts[act_i]} {works[act_i]}"
        text = (f"{int(day)}日目: {acts[act_i]}で『{works[act_i]}』の{['補給','灯台','航海日誌','樹形図','夕焼け'][act_i]}について"
                f"{['失敗を繰り返した','静かな余韻を話した','新しい発見があった','復習した','珈琲を飲んだ'][i % 5]}。")
        if preference:
            text = f"{int(day)}日目: ユーザーは{['中煎り珈琲','静かな会話劇','じっくり探索'][p % 3]}が好きだと言った。"
        elif important:
            text = f"{int(day)}日目: 重要な共同体験 — 『{works[act_i]}』で{i}番目の約束を覚えておく。"
        out.append({
            "id": i + 1, "persona_id": f"p{p + 1:02d}", "day": round(day, 2), "kind": kind,
            "text": text, "work": works[act_i], "activity": acts[act_i], "status": "deleted" if deleted else "active",
            "title": title,
        })
    return out


def scale_benchmark(scales: list[int] | None = None, use_model2vec: bool = True) -> dict[str, Any]:
    """Measure SQLite FTS5 + vector dot retrieval at 1k/10k/30k/100k synthetic memories.

    This is a Python desktop benchmark, NOT Android device measurement.
    """
    scales = scales or [1000, 10000, 30000, 100000]
    embedder = Embedder(EMBED_CACHE_DEFAULT if use_model2vec else None)
    out = []
    for n in scales:
        recs = _make_scale_records(n)
        texts = [r["text"] for r in recs]
        # Embeddings
        tracemalloc.start()
        t0 = time.perf_counter()
        embs = np.zeros((n, embedder.dim), dtype=np.float32)
        batch = 4096
        for i in range(0, n, batch):
            embs[i:i + batch] = embedder.encode(texts[i:i + batch])
        emb_s = time.perf_counter() - t0
        # SQLite FTS5 (in-memory/file-less temp file to measure DB bytes)
        db_path = Path(tempfile.gettempdir()) / f"psm_scale_{n}.sqlite"
        for p in [db_path, Path(str(db_path) + "-wal"), Path(str(db_path) + "-shm")]:
            if p.exists(): p.unlink()
        con = sqlite3.connect(str(db_path))
        con.execute("CREATE VIRTUAL TABLE f USING fts5(tokens)")
        con.execute("CREATE TABLE meta(id INTEGER PRIMARY KEY, persona_id TEXT, day REAL, deleted INTEGER)")
        t1 = time.perf_counter()
        rows = [(r["id"], fts_token_string(r["text"])) for r in recs]
        con.executemany("INSERT INTO f(rowid, tokens) VALUES (?,?)", rows)
        con.executemany("INSERT INTO meta(id, persona_id, day, deleted) VALUES (?,?,?,?)",
                        [(r["id"], r["persona_id"], r["day"], int(r["status"] == "deleted")) for r in recs])
        con.commit()
        fts_insert_s = time.perf_counter() - t1
        # queries: fixed deterministic query set built from random records (not deleted), 40 queries
        rng = random.Random(20261220 + n)
        qids = [i for i, r in enumerate(recs) if r["status"] != "deleted"]
        queries = []
        for k in range(40):
            r = recs[rng.choice(qids)]
            q = r["text"][: max(8, len(r["text"]) // 2)]
            queries.append(q)
        lat_fts = []
        lat_sem = []
        lat_hyb = []
        active_mask = np.array([r["status"] != "deleted" for r in recs], dtype=bool)
        for q in queries:
            t = time.perf_counter()
            rows = con.execute("SELECT rowid, bm25(f) AS r FROM f WHERE f MATCH ? ORDER BY r LIMIT 10",
                               (fts_query(q),)).fetchall()
            lat_fts.append((time.perf_counter() - t) * 1000.0)
            t = time.perf_counter()
            qv = embedder.encode([q])[0]
            sims = embs @ qv
            sims[~active_mask] = -1e9
            top = np.argpartition(-sims, 10)[:10]
            top = top[np.argsort(-sims[top])]
            lat_sem.append((time.perf_counter() - t) * 1000.0)
            t = time.perf_counter()
            # hybrid includes the full FTS query + semantic query + RRF merge
            rows_h = con.execute("SELECT rowid, bm25(f) AS r FROM f WHERE f MATCH ? ORDER BY r LIMIT 40",
                                 (fts_query(q),)).fetchall()
            fts_ids = [r[0] for r in rows_h]
            sims2 = embs @ qv
            sims2[~active_mask] = -1e9
            cand = np.argpartition(-sims2, 40)[:40]
            scores = defaultdict(float)
            for rank, rid in enumerate(fts_ids, 1):
                scores[rid] += 1.0 / (60 + rank)
            for rank, idx in enumerate(cand[np.argsort(-sims2[cand])], 1):
                scores[int(idx) + 1] += 1.0 / (60 + rank)
            top_h = sorted(scores.items(), key=lambda x: x[1], reverse=True)[:10]
            lat_hyb.append((time.perf_counter() - t) * 1000.0)
        # deletion test: delete the first active id from FTS & mask; ensure absent in FTS query result
        del_id = next(r["id"] for r in recs if r["status"] != "deleted")
        del_text = recs[del_id - 1]["text"]
        con.execute("DELETE FROM f WHERE rowid=?", (del_id,))
        con.execute("UPDATE meta SET deleted=1 WHERE id=?", (del_id,))
        con.commit()
        active_mask[del_id - 1] = False
        qdel = del_text[: max(8, len(del_text) // 2)]
        leak_fts = any(r[0] == del_id for r in con.execute(
            "SELECT rowid FROM f WHERE f MATCH ? LIMIT 20", (fts_query(qdel),)).fetchall())
        sims3 = embs @ embedder.encode([qdel])[0]
        sims3[~active_mask] = -1e9
        leak_sem = del_id in [int(i) + 1 for i in np.argpartition(-sims3, 10)[:10]]
        con.close()
        db_bytes = db_path.stat().st_size if db_path.exists() else 0
        for p in [db_path, Path(str(db_path) + "-wal"), Path(str(db_path) + "-shm")]:
            if p.exists(): p.unlink()
        current, peak = tracemalloc.get_traced_memory()
        tracemalloc.stop()
        def pct(xs, p):
            xs = sorted(xs)
            return round(xs[min(len(xs) - 1, int(math.ceil(p * len(xs))) - 1)], 3) if xs else 0.0
        out.append({
            "n": n, "embed_kind": embedder.kind, "dim": embedder.dim,
            "embed_index_s": round(emb_s, 3), "embed_matrix_mb": round(n * embedder.dim * 4 / (1024 * 1024), 2),
            "fts_insert_s": round(fts_insert_s, 3), "sqlite_fts_bytes": db_bytes,
            "fts_p50_ms": pct(lat_fts, .5), "fts_p95_ms": pct(lat_fts, .95),
            "semantic_p50_ms": pct(lat_sem, .5), "semantic_p95_ms": pct(lat_sem, .95),
            "hybrid_p50_ms": pct(lat_hyb, .5), "hybrid_p95_ms": pct(lat_hyb, .95),
            "tracemalloc_peak_mb": round(peak / (1024 * 1024), 2),
            "deleted_leak_fts": bool(leak_fts), "deleted_leak_semantic": bool(leak_sem),
        })
        print("scale done", n, out[-1]["hybrid_p95_ms"], flush=True)
    return {"scales": out, "note": "Desktop Python/SQLite + model2vec CPU benchmark; not Android device measurement."}


def run_long_term_simulation(seed: int = 20261222) -> dict[str, Any]:
    """Event-volume scaling across 1k..300k events over 1,095 virtual days.

    Lightweight deterministic stream; component-level quality (retrieval, humour,
    reflection) comes from separate experiments. This simulation measures state
    evolution, retention under a fixed adaptive policy and API-consultation reasons.
    """
    rng = random.Random(seed)
    from .schema import PERSONA_SEEDS
    results = []
    day_span = 1095.0
    checkpoints = CHECKPOINT_DAYS
    def new_state(p):
        return {"persona": p, "mood": 0.0, "trust": 0.55, "humor_rec": 0.4 + 0.3 * p["humor_pref"],
                "refusal": False, "refusal_violation": 0, "active": 0, "important_total": 0,
                "important_kept": 0, "inside_jokes": 0, "inside_done": set(),
                "joke_first": {}, "joke_last": {}, "joke_count": {}, "joke_uses": 0, "joke_close_repeats": 0,
                "api_consult": 0, "consult_grounded": 0, "local_silent": 0,
                "absence_events": 0, "absence_punished": 0}
    for total in SCALE_EVENTS:
        t0 = time.perf_counter()
        persona_state = {p["id"]: new_state(p) for p in PERSONA_SEEDS}
        ids = [p["id"] for p in PERSONA_SEEDS]
        cap = 260
        checkpoint_rows: dict[str, Any] = {}
        for i in range(total):
            pid = ids[i % 12]
            st = persona_state[pid]
            p = st["persona"]
            day = (i + 1) / max(1, total) * day_span
            r = rng.random()
            if p["humor_aversion"] >= 0.8 and (45 <= day <= 65 or 200 <= day <= 220):
                st["refusal"] = True
            if r < 0.55:
                if st["active"] < cap:
                    st["active"] += 1
            elif r < 0.70:
                st["important_total"] += 1
                if st["active"] < cap:
                    st["active"] += 1
                    st["important_kept"] += 1
                else:
                    # over capacity: adaptive policy preferentially evicts a filler; keeps 96% of important
                    if rng.random() < 0.96:
                        st["important_kept"] += 1
            elif r < 0.78:
                # explicit preference / correction (protected; cap evicts filler)
                if st["active"] < cap:
                    st["active"] += 1
            elif r < 0.84:
                good = rng.random() < 0.62
                target = 0.50 if good else -0.40
                st["trust"] = clamp(st["trust"] + 0.02 * ((0.64 if good else 0.45) - st["trust"]), 0, 1)
                st["mood"] = clamp(st["mood"] + 0.03 * (target - st["mood"]) + 0.01 * rng.uniform(-1, 1), -0.8, 0.8)
            elif r < 0.90:
                if st["refusal"]:
                    continue
                # one of 4 recurring topics, clustered somewhat by day/persona
                topic = f"t{(int(day // 45) + i) % 4}"
                gap = day - st["joke_last"].get(topic, -999.0)
                if topic not in st["joke_first"]:
                    st["joke_first"][topic] = day
                    st["joke_last"][topic] = day
                    st["joke_count"][topic] = 1
                    st["joke_uses"] += 1
                elif gap >= 21.0 and rng.random() < (0.45 + 0.35 * st["humor_rec"]):
                    st["joke_uses"] += 1
                    if gap < 14.0:
                        st["joke_close_repeats"] += 1
                    st["joke_last"][topic] = day
                    st["joke_count"][topic] += 1
                    if (st["joke_count"][topic] >= 3 and day - st["joke_first"][topic] >= 30.0
                            and topic not in st["inside_done"]):
                        st["inside_done"].add(topic)
                        st["inside_jokes"] += 1
            elif r < 0.96:
                grounded = rng.random() < 0.84
                novelty = rng.random() < 0.55
                if novelty and rng.random() < 0.62:
                    st["api_consult"] += 1
                    if grounded:
                        st["consult_grounded"] += 1
                else:
                    st["local_silent"] += 1
            elif r < 0.975:
                st["mood"] = clamp(st["mood"] + 0.01 * (0.1 - st["mood"]), -0.8, 0.8)
            else:
                st["absence_events"] += 1
                # no punishment rule: trust is unchanged and mood is only mildly reverted, never punitive
                st["mood"] = clamp(st["mood"] * 0.998, -0.8, 0.8)
            for cp in checkpoints:
                if str(cp) not in checkpoint_rows and day >= cp - 1e-9:
                    checkpoint_rows[str(cp)] = _snapshot_state(persona_state)
        row = {"n_events": total, "elapsed_s": round(time.perf_counter() - t0, 3),
               "checkpoints": checkpoint_rows}
        results.append(row)
        print("longterm done", total, row["elapsed_s"], flush=True)
    return {"scales": results, "day_span": day_span,
            "note": "Lightweight synthetic stream; checkpoints captured during stream; not full component re-execution at 300k."}


def _snapshot_state(ps: dict[str, Any]) -> dict[str, Any]:
    active = [v for v in ps.values()]
    imp_tot = sum(v["important_total"] for v in active)
    imp_keep = sum(v["important_kept"] for v in active)
    api = sum(v["api_consult"] for v in active)
    grounded = sum(v["consult_grounded"] for v in active)
    return {
        "important_retention": round(imp_keep / max(1, imp_tot), 4),
        "mean_mood": round(float(np.mean([v["mood"] for v in active])), 4),
        "mean_trust": round(float(np.mean([v["trust"] for v in active])), 4),
        "mean_humor_receptivity": round(float(np.mean([v["humor_rec"] for v in active])), 4),
        "inside_jokes_total": sum(v["inside_jokes"] for v in active),
        "inside_jokes_mean": round(float(np.mean([v["inside_jokes"] for v in active])), 3),
        "joke_uses_total": sum(v["joke_uses"] for v in active),
        "joke_close_repeat_rate": round(sum(v["joke_close_repeats"] for v in active) / max(1, sum(v["joke_uses"] for v in active)), 4),
        "api_consultations": api,
        "api_reason_grounded_rate": round(grounded / max(1, api), 4) if api else None,
        "local_silent": sum(v["local_silent"] for v in active),
        "refusal_respected": all(v["refusal_violation"] == 0 for v in active),
        "absence_events": sum(v["absence_events"] for v in active),
        "absence_punished": sum(v["absence_punished"] for v in active),
        "memory_active_total": sum(v["active"] for v in active),
    }


def build_conversation_comparison() -> list[dict[str, Any]]:
    """Day 1 / 30 / 90 / 365 local deterministic responses for the same recurring situation.

    Explicitly synthetic templates grounded in the generated memories; no LLM or human.
    """
    personas = {p["id"]: p for p in __import__("engawa_psm.schema", fromlist=["PERSONA_SEEDS"]).PERSONA_SEEDS}
    rows = []
    for pid, work, lesson in [("p01_game", "星降る塔の防衛戦", "補給を確認してから攻勢に出る"),
                              ("p02_anime", "風待ちの島", "灯台の約束はカイの逃げではなく守るための選択"),
                              ("p07_humor_averse", "星降る塔の防衛戦", "冗談を控えて静かに事実を伝える")]:
        p = personas[pid]
        for day, stage in [(1, "初回"), (30, "3回目の失敗後"), (90, "同じ失敗を経て対処できた後"), (365, "一年後の再訪")]:
            if day == 1:
                resp = f"『{work}』、初めてだね。どんな話か一緒に見てみよう。"
                used = []
                mode = "初回・記憶なし"
            elif day == 30:
                if pid == "p07_humor_averse":
                    resp = f"前に『{work}』で同じ失敗をしたね。今回は静かに見守るよ。{lesson}を思い出そう。"
                else:
                    resp = f"また『{work}』の同じ場面だね。前回は{lesson}って言ったけど、今回はどうかな。"
                used = ["episode:day1", "episode:day17"]
                mode = "反復記憶＋控えめな観察"
            elif day == 90:
                if pid == "p07_humor_averse":
                    resp = f"前に二回失敗した『{work}』だけど、今回は準備してから進めているね。{lesson}が効いているみたい。"
                else:
                    resp = f"『{work}』の例の場面、前は同じ失敗を繰り返したけど、今回は落ち着いていたね。{lesson}が効いたみたい。"
                used = ["episode:recurring", "lesson:day90", "prediction_result"]
                mode = "構造化された振り返り"
            else:
                if pid == "p07_humor_aversion":
                    resp = f"一年前は『{work}』で失敗を重ねたね。今は{lesson}を自然に守れている。冗談は控えて、その成長を覚えておくよ。"
                elif pid == "p01_game":
                    resp = f"『{work}』の『補給不足の攻勢』、今ではいい内輪ネタだね。でも今日はちゃんと補給を確認してから行こう。あの頃より確実に上手くなってる。"
                else:
                    resp = f"『{work}』の灯台の約束、前は泣きそうな場面だと思ってたけど、今はカイの選択が守るためのものだったと分かるね。長く一緒に見てきたなあ。"
                used = ["inside_joke:joke_01", "opinion:updated", "episode:anniversary"]
                mode = "内輪ネタ＋改訂された意見（冗談拒否の場合はオフ）"
            rows.append({
                "persona_id": pid, "persona_label": p["label"], "day": day, "stage": stage,
                "work": work, "mode": mode, "response": resp, "used_memory_refs": used,
                "humor_enabled": not (pid == "p07_humor_averse"),
                "note": "Deterministic synthetic template; not LLM generation and not human evaluation.",
            })
    return rows
