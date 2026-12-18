"""Build real-source Japanese memory evaluation suites from public, licensed material:
  - Tears of Steel (Blender Foundation, CC-BY 3.0) Japanese subtitles TOS-JP.srt
  - FLEURS ja_jp (Google, CC-BY 4.0) transcripts (test.tsv; raw data not committed)
  - Aozora Bunko public-domain novels: こころ / 坊っちゃん (夏目漱石)
AV observations for ToS are loaded from data/suites/tos_gpu_observations.json when present.
"""
from __future__ import annotations

import hashlib
import json
import random
import re
from pathlib import Path

from engawa_memory import DAY_MS, EP_MS, Record, Query

ROOT = Path(__file__).resolve().parents[1]
RAW = ROOT / "data_raw"
SUITES = ROOT / "data" / "suites"
T0 = 1_800_000_000_000

KANJI_NUM = "一二三四五六七八九十百千万億零〇"


def _norm(s: str) -> str:
    return re.sub(r"\s+", " ", s).strip()


# ----------------------------------------------------------------------------- Tears of Steel
def parse_srt(path: Path) -> list[dict]:
    text = path.read_text(encoding="utf-8-sig", errors="replace").replace("\r\n", "\n")
    out = []
    for block in re.split(r"\n\s*\n", text.strip()):
        lines = [l.strip() for l in block.split("\n") if l.strip()]
        if len(lines) < 3:
            continue
        try:
            idx = int(lines[0])
        except ValueError:
            continue
        m = re.match(r"(\d+):(\d+):(\d+)[,.](\d+)\s*-->\s*(\d+):(\d+):(\d+)[,.](\d+)", lines[1])
        if not m:
            continue
        g = [int(x) for x in m.groups()]
        start = g[0] * 3600000 + g[1] * 60000 + g[2] * 1000 + g[3]
        end = g[4] * 3600000 + g[5] * 60000 + g[6] * 1000 + g[7]
        out.append({"idx": idx, "start_ms": start, "end_ms": end, "text": _norm(" ".join(lines[2:]))})
    return out


def build_tos(include_av: bool = True) -> tuple[list[Record], list[Query], dict]:
    subs = parse_srt(RAW / "TOS-JP.srt")
    work = "Tears of Steel"
    base = T0 - 3 * DAY_MS  # watched 3 days before "now"
    recs: list[Record] = []
    by_idx = {s["idx"]: s for s in subs}
    for s in subs:
        important = any(k in s["text"] for k in ("メモリ", "上書き", "90", "完了", "中止", "同期"))
        recs.append(Record(
            id=f"tos/sub{s['idx']}", text=s["text"], kind="episode", work=work, episode=1,
            pos=s["start_ms"], recorded_at=base + s["start_ms"], valid_from=s["start_ms"],
            speaker="", importance=85 if important else 55, emotion=40 if important else 20,
            confidence=95, source="user", approved=True, entities=[f"{work}/TearsOfSteel"],
        ))
    # Predictions (AI) and viewer opinions / emotion annotations
    ann = [
        Record(id="tos/pred_sync", text="【予想】ロボットのメモリ同期は失敗するだろう", kind="prediction", work=work,
               episode=1, pos=45_000, recorded_at=base + 45_000, status="predicted", holder="ai",
               importance=58, emotion=30, confidence=60, source="ai", entities=[f"{work}/TearsOfSteel"]),
        Record(id="tos/pred_start", text="【予想】メモリ上書きはまだ始まっていないだろう", kind="prediction", work=work,
               episode=1, pos=120_000, recorded_at=base + 120_000, status="predicted", holder="ai",
               importance=58, emotion=30, confidence=60, source="ai", entities=[f"{work}/TearsOfSteel"]),
        Record(id="tos/pred_90", text="【予想】メモリ上書きは90%まで進むだろう", kind="prediction", work=work,
               episode=1, pos=240_000, recorded_at=base + 240_000, status="predicted", holder="ai",
               importance=58, emotion=35, confidence=60, source="ai", entities=[f"{work}/TearsOfSteel"]),
        Record(id="tos/uopinion", text="ユーザーはトムのロボットハンドの場面が印象的だと言った", kind="opinion", work=work,
               episode=1, pos=700_000, recorded_at=base + 700_000, holder="user", importance=65, emotion=50,
               confidence=95, source="user", approved=True, entities=[f"{work}/Tom"]),
        Record(id="tos/aiopinion", text="Engawaはセリアの決断に興味を持っている", kind="opinion", work=work,
               episode=1, pos=710_000, recorded_at=base + 710_000, holder="ai", importance=45, emotion=40,
               confidence=60, source="ai", entities=[f"{work}/Celia"]),
        Record(id="tos/emo_sync", text="【感情】メモリ同期の完了に安堵した", kind="emotion", work=work, episode=1,
               pos=55_000, recorded_at=base + 55_000, emotion=60, importance=50, confidence=55, source="ai",
               entities=[f"{work}/Engawa"], modality="audio"),
        Record(id="tos/emo_final", text="【感情】メモリ上書き完了の場面に切なさを感じた", kind="emotion", work=work,
               episode=1, pos=540_000, recorded_at=base + 540_000, emotion=75, importance=55, confidence=55,
               source="ai", entities=[f"{work}/Engawa"], modality="audio"),
    ]
    recs.extend(ann)
    # Extractive summaries over groups of 6 subtitles (first 2 lines kept)
    group = 6
    ordered = sorted(subs, key=lambda s: s["start_ms"])
    for gi in range(0, len(ordered), group):
        grp = ordered[gi:gi + group]
        last = grp[-1]
        recs.append(Record(
            id=f"tos/summary{gi // group}", text="要約: " + " ".join(g["text"] for g in grp[:2]),
            kind="summary", work=work, episode=1, pos=last["start_ms"], recorded_at=base + last["start_ms"],
            importance=55, emotion=10, confidence=80, source="ai",
            entities=[f"{work}/TearsOfSteel"], summary_of=[f"tos/sub{g['idx']}" for g in grp],
        ))
    # Synchronized aliases for characters
    aliases = {"トム": f"{work}/Tom", "セリア": f"{work}/Celia", "キャプテン": f"{work}/Captain"}

    qs: list[Query] = []

    def add(qid, qtype, text, correct, wrong=None, cap=10**15, now=T0, span="", meta=None):
        qs.append(Query(id=qid, qtype=qtype, text=text, work=work, cap_pos=cap, now_ms=now,
                        correct=list(correct), wrong=list(wrong or []), answer_span=span, meta=meta or {}))

    end = 24 * 60_000
    add("tos/sync", "single_hop", "ロボットのメモリとの同期・ロック完了", ["tos/sub10"], ["tos/pred_sync"], end)
    add("tos/overwrite", "knowledge_update", "メモリ上書きは今どうなっている？", ["tos/sub69"], ["tos/sub34"],
        cap=510_000, now=base + 510_000)
    add("tos/complete", "single_hop", "メモリ上書き完了はいつ？", ["tos/sub73"], ["tos/sub69", "tos/sub34"], end)
    add("tos/apology", "paraphrase", "トムがセリアに謝罪した場面は？", ["tos/sub61"], [], end)
    add("tos/scared", "single_hop", "ロボットハンドが怖いと言わないでほしいのは誰？", ["tos/sub4", "tos/sub44"], [], end)
    add("tos/not_my_fault", "single_hop", "「俺の所為じゃない」は何度も言われた", ["tos/sub14", "tos/sub63"], [], end)
    add("tos/lesson", "single_hop", "ここから学ぶべき教訓がある", ["tos/sub75"], [], end)
    add("tos/captain", "single_hop", "キャプテンに中止命令を求めたのは？", ["tos/sub70"], [], end, span="キャプテン")
    add("tos/love", "single_hop", "愛を思い出させるよう言われたのは？", ["tos/sub32"], [], end)
    add("tos/world_changed", "single_hop", "世界が変わったと語った場面は？", ["tos/sub71"], [], end)
    add("tos/order_1", "order", "「メモリ上書き進行中！」と「メモリ上書き完了！」ではどちらが先に起きた？",
        ["tos/sub34"], ["tos/sub73"], end, meta={"which": "early"})
    add("tos/order_2", "order", "「メモリ上書き90％」と「メモリ上書き完了！」ではどちらが後に起きた？",
        ["tos/sub73"], ["tos/sub69"], end, meta={"which": "late"})
    add("tos/order_3", "order", "「中止！」と「メモリ上書き完了！」ではどちらが先に起きた？",
        ["tos/sub50"], ["tos/sub73"], end, meta={"which": "early"})
    add("tos/state_830", "temporal", "8分30秒時点でメモリ上書きは何％まで進んだ？", ["tos/sub69"], ["tos/sub34"],
        cap=510_000, now=base + 510_000, span="90")
    add("tos/state_457", "temporal", "4分57秒時点でメモリ上書きはどうなっていた？", ["tos/sub34"], ["tos/sub69", "tos/sub73"],
        cap=297_000, now=base + 297_000, span="進行中")
    add("tos/pf_sync_fact", "prediction_fact", "ロボットのメモリ同期は実際にどうなった？", ["tos/sub10"], ["tos/pred_sync"],
        end, meta={"intent": "fact"})
    add("tos/pf_sync_pred", "prediction_fact", "ロボットのメモリ同期についてAIは何を予想した？", ["tos/pred_sync"], ["tos/sub10"],
        end, meta={"intent": "prediction"})
    add("tos/pf_start_fact", "prediction_fact", "メモリ上書きは実際に始まっていた？", ["tos/sub34"], ["tos/pred_start"],
        end, meta={"intent": "fact"})
    add("tos/pf_ow_pred", "prediction_fact", "メモリ上書きについてAIは何を予想していた？", ["tos/pred_start", "tos/pred_90"],
        ["tos/sub34", "tos/sub69"], end, meta={"intent": "prediction"})
    add("tos/pf_90_fact", "prediction_fact", "メモリ上書きは実際に何％まで進んだ？", ["tos/sub69"], ["tos/pred_90"],
        end, meta={"intent": "fact"})
    add("tos/opinion_user", "opinion_holder", "ユーザーはトムのロボットハンドをどう思っている？", ["tos/uopinion"],
        ["tos/aiopinion"], end)
    add("tos/opinion_ai", "opinion_holder", "Engawaはセリアの決断にどんな印象？", ["tos/aiopinion"], ["tos/uopinion"], end)

    av_info = {"n_av": 0}
    if include_av:
        av_path = SUITES / "tos_gpu_observations.json"
        if av_path.exists():
            av = json.loads(av_path.read_text(encoding="utf-8"))
            for ob in av.get("observations", []):
                pos = int(ob["pos_ms"])
                text = ob["text"]
                ents = [f"{work}/{n}" for n in ("トム", "セリア", "ロボット", "マシン", "銃", "爆発") if n in text]
                recs.append(Record(
                    id=ob["id"], text=text, kind="visual" if ob.get("modality") == "visual" else "audio",
                    work=work, episode=1, pos=pos, recorded_at=base + pos, valid_from=pos,
                    importance=65, emotion=45, confidence=70, source="ai", entities=ents or [f"{work}/TearsOfSteel"],
                    keyframe=ob.get("keyframe", ""), modality=ob.get("modality", "visual"),
                ))
                av_info["n_av"] += 1
            # AV-only queries (authored after inspecting the teacher observations)
            qpath = SUITES / "tos_av_queries.json"
            if qpath.exists():
                for qd in json.loads(qpath.read_text(encoding="utf-8")):
                    qs.append(Query(id=qd["id"], qtype=qd["qtype"], text=qd["text"], work=work,
                                    cap_pos=qd.get("cap_ms", end), now_ms=T0,
                                    correct=qd["correct"], wrong=qd.get("wrong", []), meta={"av_only": True}))
    return recs, qs, {"n_subs": len(subs), "n_records": len(recs), **av_info}


# ----------------------------------------------------------------------------- FLEURS ja_jp
def load_fleurs(name: str) -> list[dict]:
    rows = []
    for line in (RAW / name).read_text(encoding="utf-8").splitlines():
        p = line.split("\t")
        if len(p) < 7:
            continue
        rows.append({"id": p[0], "file": p[1], "text": _norm(p[2]), "gender": p[6]})
    return rows


def build_fleurs(seed: int = 42) -> tuple[list[Record], list[Query], dict]:
    rows = load_fleurs("fleurs_ja_test.tsv")
    rng = random.Random(seed)
    rng.shuffle(rows)
    rows = [r for r in rows if len(r["text"]) >= 12][:450]
    work = "FLEURS_ja_long_sessions"
    recs: list[Record] = []
    offset = 0
    for i, r in enumerate(rows):
        sess = i // 150
        if i % 150 == 0:
            offset = 0
        dur = int(max(2500, min(9000, len(r["text"]) * 140)))
        pos = (sess + 1) * EP_MS + offset
        wall = T0 - (20 - sess * 6) * DAY_MS + offset
        rid = f"fleurs/{i:03d}"
        r["rid"] = rid
        r["sess"] = sess
        r["pos"] = pos
        recs.append(Record(id=rid, text=r["text"], kind="episode", work=work, episode=sess + 1,
                           pos=pos, recorded_at=wall, valid_from=pos, speaker=r["gender"],
                           importance=45, emotion=10, confidence=90, source="user",
                           entities=[f"{work}/session{sess + 1}"]))
        offset += dur + 2000
    # extractive summaries: group 10 utterances per session, keep first 3
    for sess in range(3):
        group_rows = [r for r in rows if r["sess"] == sess]
        for gi in range(0, len(group_rows), 10):
            grp = group_rows[gi:gi + 10]
            last = grp[-1]
            recs.append(Record(
                id=f"fleurs/summary{sess}_{gi // 10}",
                text="要約: " + "。".join(g["text"] for g in grp[:3]), kind="summary", work=work,
                episode=sess + 1, pos=last["pos"], recorded_at=T0 - (20 - sess * 6) * DAY_MS + last["pos"] % EP_MS,
                importance=45, emotion=5, confidence=80, source="ai", summary_of=[g["rid"] for g in grp],
                entities=[f"{work}/session{sess + 1}"],
            ))
    # queries
    qs: list[Query] = []
    num_re = re.compile(r"[0-9０-９]+(?:[.,．][0-9０-９]+)*(?:[%％]|年|年代|人|回|個|km|m|万|億|円|度|世紀|位)?")
    kata_re = re.compile(r"[ァ-ヴー]{3,}")
    end = (3 + 1) * EP_MS
    # number span queries
    num_hits = []
    for r in rows:
        m = num_re.search(r["text"])
        if m and len(m.group(0)) >= 1:
            num_hits.append((r, m.group(0)))
    rng.shuffle(num_hits)
    for k, (r, span) in enumerate(num_hits[:70]):
        masked = r["text"].replace(span, "何", 1)
        qs.append(Query(id=f"fleurs/num{k:03d}", qtype="number_span", text=masked, work=work,
                        cap_pos=end, now_ms=T0, correct=[r["rid"]], answer_span=span,
                        meta={"session": r["sess"] + 1}))
    # proper katakana span queries
    kat_hits = []
    for r in rows:
        for m in kata_re.finditer(r["text"]):
            span = m.group(0)
            if len(span) >= 3 and span not in ("コミュニティ",):
                kat_hits.append((r, span))
                break
    rng.shuffle(kat_hits)
    for k, (r, span) in enumerate(kat_hits[:70]):
        masked = r["text"].replace(span, "何", 1)
        qs.append(Query(id=f"fleurs/prop{k:03d}", qtype="proper_span", text=masked, work=work,
                        cap_pos=end, now_ms=T0, correct=[r["rid"]], answer_span=span,
                        meta={"session": r["sess"] + 1}))
    # keyword lookup (any record containing the keyword is a correct answer)
    kat_words = {}
    for r in rows:
        for m in kata_re.finditer(r["text"]):
            w = m.group(0)
            if len(w) >= 4:
                kat_words.setdefault(w, []).append(r["rid"])
    candidates = [(w, ids) for w, ids in kat_words.items() if 1 <= len(ids) <= 4]
    rng.shuffle(candidates)
    for k, (w, ids) in enumerate(candidates[:60]):
        qs.append(Query(id=f"fleurs/kw{k:03d}", qtype="keyword_lookup", text=f"「{w}」について話していた内容は？",
                        work=work, cap_pos=end, now_ms=T0, correct=ids, answer_span=w,
                        meta={"session": 0}))
    return recs, qs, {"n_utterances": len(rows), "n_records": len(recs), "n_queries": len(qs),
                      "source_sha256": hashlib.sha256((RAW / "fleurs_ja_test.tsv").read_bytes()).hexdigest()}


# ----------------------------------------------------------------------------- Aozora Bunko
def build_aozora() -> tuple[list[Record], list[Query], dict]:
    recs: list[Record] = []
    qs: list[Query] = []
    meta = {}
    lexicon = ["先生", "清", "山嵐", "赤シャツ", "野だいこ", "マドンナ", "うらなり", "奥さん", "K", "坊っちゃん"]
    num_re = re.compile(r"(?:[0-9０-９]+|[一二三四五六七八九十百千万億〇零]+)(?:年|月|日|人|回|個|円|度|歳|階|丁目|番地|分|時間|里|町)?")
    for widx, (key, title) in enumerate([("kokoro", "こころ"), ("botchan", "坊っちゃん")]):
        raw = (RAW / f"{key}.txt").read_text(encoding="utf-8")
        raw = raw.replace('class="main_text">', "")
        raw = re.sub(r"《[^》]*》|［[^］]*］", "", raw)
        paras = [p.strip() for p in raw.split("\n") if len(p.strip()) >= 20]
        chunks = []
        buf = ""
        for p in paras:
            if len(buf) + len(p) > 420 and buf:
                chunks.append(buf.strip())
                buf = ""
            buf += p
        if buf:
            chunks.append(buf.strip())
        chunks = chunks[:420]
        rng = random.Random(100 + widx)
        rows = []
        for ci, ch in enumerate(chunks):
            sess = ci // 70
            if ci % 70 == 0:
                off = 0
            pos = (sess + 1) * EP_MS + off
            wall = T0 - (40 - sess * 5) * DAY_MS + off
            rid = f"{key}/c{ci:04d}"
            rows.append({"rid": rid, "text": ch, "sess": sess, "pos": pos, "wall": wall})
            recs.append(Record(id=rid, text=ch, kind="episode", work=title, episode=sess + 1, pos=pos,
                               recorded_at=wall, valid_from=pos, importance=50, emotion=20, confidence=92,
                               source="user", entities=[f"{title}/reading"], session=sess))
            off += 60_000
        # summaries: groups of 5 consecutive chunks in a session; keep first 2 chunks
        for sess in range((len(rows) - 1) // 70 + 1 if rows else 0):
            sr = [r for r in rows if r["sess"] == sess]
            for gi in range(0, len(sr), 5):
                grp = sr[gi:gi + 5]
                last = grp[-1]
                recs.append(Record(
                    id=f"{key}/summary{sess}_{gi // 5}", text="要約: " + grp[0]["text"][:160] + " " + (grp[1]["text"][:160] if len(grp) > 1 else ""),
                    kind="summary", work=title, episode=sess + 1, pos=last["pos"], recorded_at=last["wall"],
                    importance=50, emotion=10, confidence=80, source="ai",
                    summary_of=[g["rid"] for g in grp], entities=[f"{title}/reading"],
                ))
        end = (len(rows) // 70 + 3) * EP_MS
        # number span queries
        nh = []
        for r in rows:
            for m in num_re.finditer(r["text"]):
                s = m.group(0)
                if len(s) >= 2 and not s.isascii():
                    nh.append((r, s))
                    break
        rng.shuffle(nh)
        for k, (r, span) in enumerate(nh[:50]):
            masked = r["text"].replace(span, "何", 1)
            qs.append(Query(id=f"{key}/num{k:03d}", qtype="number_span", text=masked, work=title,
                            cap_pos=end, now_ms=T0, correct=[r["rid"]], answer_span=span))
        # proper name span queries (mask name with 誰)
        ph = []
        for r in rows:
            for name in lexicon:
                if name in r["text"] and len(name) >= 2:
                    ph.append((r, name))
                    break
        rng.shuffle(ph)
        for k, (r, span) in enumerate(ph[:50]):
            masked = r["text"].replace(span, "誰", 1)
            qs.append(Query(id=f"{key}/prop{k:03d}", qtype="proper_span", text=masked, work=title,
                            cap_pos=end, now_ms=T0, correct=[r["rid"]], answer_span=span))
        # keyword lookup by rare katakana/kanji compound (any occurrence in work is correct)
        kw_map = {}
        for r in rows:
            for m in re.finditer(r"[ァ-ヴー]{3,}|[一-龯]{2,4}", r["text"]):
                w = m.group(0)
                if len(w) >= 3:
                    kw_map.setdefault(w, []).append(r["rid"])
        cand = [(w, ids) for w, ids in kw_map.items() if 1 <= len(ids) <= 3]
        rng.shuffle(cand)
        for k, (w, ids) in enumerate(cand[:40]):
            qs.append(Query(id=f"{key}/kw{k:03d}", qtype="keyword_lookup", text=f"「{w}」が出てくる場面は？",
                            work=title, cap_pos=end, now_ms=T0, correct=ids, answer_span=w))
        meta[title] = {"chunks": len(rows)}
    meta["n_records"] = len(recs)
    meta["n_queries"] = len(qs)
    return recs, qs, meta


def write_suite(name: str, recs: list[Record], qs: list[Query], meta: dict) -> None:
    SUITES.mkdir(parents=True, exist_ok=True)
    payload = {
        "meta": meta,
        "records": [r.to_public() for r in recs],
        "queries": [q.__dict__ for q in qs],
    }
    p = SUITES / f"{name}.json"
    p.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
    print(f"{name}: records={len(recs)} queries={len(qs)} sha256={hashlib.sha256(p.read_bytes()).hexdigest()[:16]} meta={meta}")


if __name__ == "__main__":
    import sys, io
    sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8")
    tr, tq, tm = build_tos()
    write_suite("tos", tr, tq, tm)
    fr, fq, fm = build_fleurs()
    write_suite("fleurs", fr, fq, fm)
    ar, aq, am = build_aozora()
    write_suite("aozora", ar, aq, am)
