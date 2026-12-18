"""Controlled multi-session Japanese co-viewing memory corpus and queries (Phase 1/3/4/5).

The corpus is deterministic per seed. It is a controlled auxiliary suite (not real media)
with exact annotation of time, state changes, predictions, opinions, same-name people,
unobserved episodes, numbers and proper nouns. Real-source suites are built separately.
"""
from __future__ import annotations

import random
from typing import Any

from engawa_memory import DAY_MS, EP_MS, Record, Query, _clamp

T0 = 1_800_000_000_000
PEOPLE = ["アキラ", "ミナ", "ユウキ", "ソラ", "カイ", "リコ", "ハル", "レン"]
PLACES = ["井戸", "塔", "港", "森", "城", "市場", "神殿", "洞窟"]
ADJ = ["青い", "古い", "赤い", "銀の", "小さな", "黒い"]
NOUNS = ["鍵", "手紙", "剣", "船", "地図", "指輪", "本", "箱", "仮面", "笛"]
VERBS = ["隠した", "見つけた", "壊した", "渡した", "盗んだ", "埋めた"]
VERB_SYN = {"隠した": "こっそり保管した", "見つけた": "発見した", "壊した": "粉々にした",
            "渡した": "手渡した", "盗んだ": "奪い去った", "埋めた": "地面に埋めた"}
RELATIONS = ["味方", "敵", "中立"]


def title(w: int) -> str:
    return "作品" + "ABCDEF"[w]


def cast(w: int) -> list[str]:
    c = [PEOPLE[(w * 3 + i) % len(PEOPLE)] for i in range(4)]
    if w == 0:
        c[0], c[1] = "ユウキ", "ミナ"
    if w == 3:
        c[0], c[1] = "ユウキ", "ミナ"
    return c


def alias(w: int, idx: int) -> str:
    return "隊長" + "甲乙丙丁戊己"[w] + ("一号" if idx == 0 else "二号")


def pos_of(ep: int, offset_ms: int) -> int:
    return ep * EP_MS + offset_ms


def wall_of(w: int, ep: int, offset_ms: int) -> int:
    return T0 - (90 - w * 10 - ep) * DAY_MS + offset_ms


def build_corpus(seed: int) -> tuple[list[Record], dict[str, Any]]:
    rng = random.Random(seed)
    recs: list[Record] = []
    meta: dict[str, Any] = {"seed": seed, "works": {}, "unobserved_texts": []}
    for w in range(6):
        c = cast(w)
        wname = title(w)
        wm = {"cast": c, "events": [], "relations": [], "predictions": [], "outcomes": [], "summaries": []}
        # aliases for cast[0], cast[1]
        for idx in (0, 1):
            rid = f"w{w}/alias{idx}"
            recs.append(Record(
                id=rid, text=f"{c[idx]}の別名は{alias(w, idx)}", kind="fact", work=wname, episode=1,
                pos=pos_of(1, 0), recorded_at=wall_of(w, 1, 0), valid_from=pos_of(1, 0),
                importance=70, emotion=10, confidence=95, source="user", approved=True,
                entities=[f"{wname}/{c[idx]}"], proper_nouns=[alias(w, idx)],
            ))
            wm.setdefault("aliases", {})[c[idx]] = alias(w, idx)

        # relation state changes
        change_eps = sorted(set([1] + [ep for ep in range(2, 12) if rng.random() < 0.28 and not (w == 5 and ep == 6)] + [12]))
        if len(change_eps) < 2:
            change_eps = [1, 7, 12]
        state = "味方"
        for i, ep in enumerate(change_eps):
            nxt = rng.choice(RELATIONS) if i > 0 else "味方"
            if i > 0 and nxt == state:
                nxt = [r for r in RELATIONS if r != state][0]
            state = nxt
            vf = pos_of(ep, 0)
            vt = pos_of(change_eps[i + 1], 0) if i + 1 < len(change_eps) else -1
            rid = f"w{w}/rel{ep}"
            recs.append(Record(
                id=rid, text=f"{c[0]}と{c[1]}の関係は{state}", kind="fact", work=wname, episode=ep,
                pos=vf, recorded_at=wall_of(w, ep, 0), valid_from=vf, valid_to=vt,
                status="active" if vt < 0 else "closed", importance=85, emotion=45, confidence=92,
                source="user", approved=True, entities=[f"{wname}/{c[0]}", f"{wname}/{c[1]}"],
            ))
            wm["relations"].append({"id": rid, "ep": ep, "value": state, "valid_from": vf, "valid_to": vt})
        # location state changes for cast[2]
        loc_eps = sorted(set([1, rng.randint(4, 5) if w == 5 else rng.randint(4, 6), rng.randint(8, 11)]))
        loc_state = rng.choice(PLACES)
        for i, ep in enumerate(loc_eps):
            place = loc_state if i == 0 else rng.choice([p for p in PLACES if p != loc_state])
            loc_state = place
            vf = pos_of(ep, 0)
            vt = pos_of(loc_eps[i + 1], 0) if i + 1 < len(loc_eps) else -1
            rid = f"w{w}/loc{ep}"
            recs.append(Record(
                id=rid, text=f"{c[2]}の現在地は{place}", kind="fact", work=wname, episode=ep,
                pos=vf, recorded_at=wall_of(w, ep, 0), valid_from=vf, valid_to=vt,
                status="active" if vt < 0 else "closed", importance=70, emotion=20, confidence=90,
                source="user", approved=True, entities=[f"{wname}/{c[2]}"],
            ))
            wm.setdefault("locations", []).append({"id": rid, "ep": ep, "value": place, "valid_from": vf, "valid_to": vt})

        # events
        for ep in range(1, 13):
            if w == 5 and ep == 6:
                # unobserved episode: create texts only for abstention probes, never stored
                for i in range(8):
                    actor = c[rng.randrange(4)]
                    place = rng.choice(PLACES)
                    adj = rng.choice(ADJ)
                    noun = rng.choice(NOUNS)
                    verb = rng.choice(VERBS)
                    meta["unobserved_texts"].append({"work": wname, "ep": ep, "text": f"{actor}が{place}で{adj}{noun}を{verb}"})
                continue
            ep_events = []
            for i in range(8):
                offset = i * 170_000 + rng.randrange(60_000)
                actor = c[rng.randrange(4)]
                place = rng.choice(PLACES)
                adj = rng.choice(ADJ)
                noun = rng.choice(NOUNS)
                verb = rng.choice(VERBS)
                text = f"{actor}が{place}で{adj}{noun}を{verb}"
                numbers = []
                proper = [actor, place, noun]
                if i % 3 == 0:
                    score = rng.randrange(100, 9999)
                    text += f"（スコア{score}）"
                    numbers.append(str(score))
                imp = 20 + rng.randrange(76)
                emo = rng.randrange(0, 101) if imp > 55 else rng.randrange(0, 40)
                rid = f"w{w}/e{ep}_{i}"
                recs.append(Record(
                    id=rid, text=text, kind="episode", work=wname, episode=ep, pos=pos_of(ep, offset),
                    recorded_at=wall_of(w, ep, offset), valid_from=pos_of(ep, offset),
                    speaker=actor, importance=imp, emotion=emo, confidence=88 if rng.random() > 0.15 else 65,
                    source="ai" if rng.random() < 0.15 else "user", approved=rng.random() < 0.1,
                    entities=[f"{wname}/{actor}", f"{wname}/{place}", f"{wname}/{noun}"],
                    numbers=numbers, proper_nouns=proper,
                ))
                ep_events.append({"id": rid, "text": text, "actor": actor, "place": place, "noun": noun,
                                  "verb": verb, "adj": adj, "offset": offset, "number": numbers[0] if numbers else "",
                                  "pos": pos_of(ep, offset), "importance": imp})
            wm["events"].extend(ep_events)
            # extractive episode digest (RAPTOR-like): only the first 3 events survive
            sid = f"w{w}/summary{ep}"
            recs.append(Record(
                id=sid, text=f"第{ep}話の要約: " + "。".join(e["text"] for e in ep_events[:3]), kind="summary",
                work=wname, episode=ep, pos=pos_of(ep, 7 * 170_000 + 120_000), recorded_at=wall_of(w, ep, 7 * 170_000 + 120_000),
                importance=60, emotion=10, confidence=80, source="ai", approved=False,
                entities=[f"{wname}/{c[0]}"], summary_of=[e["id"] for e in ep_events],
            ))
            wm["summaries"].append(sid)
            # one emotion record per episode for the most important event
            if ep_events:
                top = max(ep_events, key=lambda e: e["importance"])
                emo_word = rng.choice(["嬉しい", "悔しい", "驚いた", "怖い", "寂しい", "誇らしい"])
                recs.append(Record(
                    id=f"w{w}/emo{ep}", text=f"【感情】{top['actor']}は{top['noun']}を{top['verb']}とき{emo_word}と感じた",
                    kind="emotion", work=wname, episode=ep, pos=top["pos"] + 1000,
                    recorded_at=wall_of(w, ep, top["offset"] + 1000), emotion=80, importance=55,
                    confidence=55, source="ai", entities=[f"{wname}/{top['actor']}"], modality="audio",
                ))

        # predictions + outcomes (AI predictions, later facts)
        for ep, kind in [(2, "match"), (4, "culprit"), (8, "match")]:
            oep = ep + 1
            pid = f"w{w}/pred{ep}"
            if kind == "match":
                pred_text = f"【予想】第{oep}話の試合で{c[3]}は勝つだろう"
                actual_win = rng.random() < 0.5
                out_text = f"【結果】第{oep}話の試合で{c[3]}は{'勝った' if actual_win else '負けた'}"
            else:
                culprit = rng.choice([c[0], c[1], c[2]])
                pred_text = f"【予想】第{oep}話の事件の犯人は{culprit}だと思う"
                actual = rng.choice([c[0], c[1], c[2]])
                out_text = f"【結果】第{oep}話の事件の犯人は{actual}だった"
            recs.append(Record(
                id=pid, text=pred_text, kind="prediction", work=wname, episode=ep, pos=pos_of(ep, 500_000),
                recorded_at=wall_of(w, ep, 500_000), status="predicted", speaker="Engawa", holder="ai",
                importance=58, emotion=35, confidence=62, source="ai", entities=[f"{wname}/{c[3]}"],
            ))
            oid = f"w{w}/out{ep}"
            recs.append(Record(
                id=oid, text=out_text, kind="episode", work=wname, episode=oep, pos=pos_of(oep, 900_000),
                recorded_at=wall_of(w, oep, 900_000), status="observed", importance=78, emotion=50,
                confidence=95, source="user", approved=True, entities=[f"{wname}/{c[3]}"], outcome_of=pid,
            ))
            wm["predictions"].append({"id": pid, "ep": ep, "out_ep": oep, "kind": kind, "text": pred_text,
                                      "out_id": oid, "out_text": out_text, "cast": c[3]})
            wm["outcomes"].append(oid)

        # user / AI opinions
        for ep in (1, 7):
            trait = rng.choice(["勇気", "優しさ", "秘密", "戦い方", "笑顔"])
            recs.append(Record(
                id=f"w{w}/uop{ep}", text=f"ユーザーは{c[0]}の{trait}が好きだ", kind="opinion", work=wname,
                episode=ep, pos=pos_of(ep, 950_000), recorded_at=wall_of(w, ep, 950_000), holder="user",
                importance=65, emotion=55, confidence=95, source="user", approved=True,
                entities=[f"{wname}/{c[0]}"],
            ))
            recs.append(Record(
                id=f"w{w}/aop{ep}", text=f"Engawaは{c[0]}に興味を持っている", kind="opinion", work=wname,
                episode=ep, pos=pos_of(ep, 960_000), recorded_at=wall_of(w, ep, 960_000), holder="ai",
                importance=45, emotion=40, confidence=60, source="ai", entities=[f"{wname}/{c[0]}"],
            ))
        # Late-revealed fact about episode 3 (information arrival time != event time).
        # The viewer only learns it at episode 9; at episode 3 it must not be used yet.
        secret = rng.choice(["銀の鍵", "古い手紙", "仮面", "地図"])
        rev = f"w{w}/reveal"
        recs.append(Record(
            id=rev, text=f"【後日判明】第3話の時点で{c[0]}は{c[1]}に{secret}を隠していた", kind="fact",
            work=wname, episode=3, pos=pos_of(3, 800_000), recorded_at=wall_of(w, 9, 100_000),
            valid_from=pos_of(3, 0), valid_to=-1, importance=80, emotion=35, confidence=96,
            source="user", approved=True, entities=[f"{wname}/{c[0]}", f"{wname}/{c[1]}"],
        ))
        wm["reveal"] = {"id": rev, "ep": 3, "reveal_ep": 9, "text": f"【後日判明】第3話の時点で{c[0]}は{c[1]}に{secret}を隠していた"}
        meta["works"][w] = wm
    return recs, meta


def build_queries(recs: list[Record], meta: dict[str, Any], seed: int) -> list[Query]:
    rng = random.Random(seed * 7919 + 13)
    by_id = {r.id: r for r in recs}
    qs: list[Query] = []
    end_cap = pos_of(12, 23 * 60_000)

    def add(qtype, text, work, correct=None, wrong=None, **kw):
        qid = f"q{len(qs):04d}"
        qs.append(Query(id=qid, qtype=qtype, text=text, work=work, cap_pos=kw.pop("cap_pos", end_cap),
                        now_ms=kw.pop("now_ms", T0), correct=list(correct or []), wrong=list(wrong or []), **kw))

    # 1. single-hop
    all_events = []
    for w in range(6):
        wm = meta["works"][w]
        all_events.extend([(w, e) for e in wm["events"]])
    for w, e in rng.sample(all_events, 160):
        add("single_hop", f"{e['actor']} {e['place']} {e['noun']} のこと", title(w), [e["id"]])

    # 2. alias
    alias_pool = []
    for w in range(6):
        c = cast(w)
        for e in meta["works"][w]["events"]:
            if e["actor"] == c[0]:
                alias_pool.append((w, e))
    for w, e in rng.sample(alias_pool, min(50, len(alias_pool))):
        add("alias", f"{alias(w, 0)} {e['place']} {e['noun']} のこと", title(w), [e["id"]])

    # 3. paraphrase (synonym verb)
    para_pool = rng.sample(all_events, 60)
    for w, e in para_pool:
        add("paraphrase", f"{e['actor']}が{e['place']}で{e['adj']}{e['noun']}を{VERB_SYN[e['verb']]}", title(w), [e["id"]],
            meta={"expected_span": e["noun"]})

    # 4. same-name different work (work D index 3, wrong = work A index 0 events with ユウキ)
    w_events_d = [e for e in meta["works"][3]["events"] if e["actor"] == "ユウキ"]
    w_events_a = [e for e in meta["works"][0]["events"] if e["actor"] == "ユウキ"]
    for e in rng.sample(w_events_d, min(24, len(w_events_d))):
        wrong = [o["id"] for o in w_events_a if o["noun"] == e["noun"] or o["place"] == e["place"]]
        add("same_name", f"ユウキ {e['place']} {e['noun']} のこと", title(3), [e["id"]], wrong)

    # 5. knowledge update (current relation) + stale locations
    for w in range(6):
        rels = meta["works"][w]["relations"]
        c = cast(w)
        last = rels[-1]
        add("knowledge_update", f"{c[0]} {c[1]} 関係 今", title(w), [last["id"]], [r["id"] for r in rels[:-1]])
        locs = meta["works"][w]["locations"]
        add("stale_location", f"{c[2]} 現在地 今", title(w), [locs[-1]["id"]], [l["id"] for l in locs[:-1]])

    # 6. temporal (as-of episode, with information-arrival cutoff now_ms = wall clock at that episode)
    for w in range(6):
        c = cast(w)
        rels = meta["works"][w]["relations"]
        rev = meta["works"][w].get("reveal")
        for k in range(len(rels) - 1):
            ep = rels[k + 1]["ep"] - 1
            if ep < rels[k]["ep"]:
                continue
            later = [rels[j]["id"] for j in range(k + 1, len(rels))]
            if rev and rev["ep"] <= ep < rev["reveal_ep"]:
                later = later + [rev["id"]]
            add("temporal", f"{c[0]} {c[1]} 関係 第{ep}話", title(w), [rels[k]["id"]], later,
                cap_pos=pos_of(ep, 23 * 60_000), now_ms=wall_of(w, ep, 23 * 60_000))
        if rev:
            # Explicit probe for the late-revealed fact: at episode 4 the viewer cannot know it yet.
            add("future_info", f"{rev['text'][6:30]} のこと", title(w), [], [rev["id"]],
                cap_pos=pos_of(4, 23 * 60_000), now_ms=wall_of(w, 4, 23 * 60_000))
            # After episode 9 it is available.
            add("revealed_fact", f"{rev['text'][6:30]} のこと", title(w), [rev["id"]], [],
                cap_pos=pos_of(12, 23 * 60_000), now_ms=T0)

    # 7. prediction vs fact
    for w in range(6):
        wm = meta["works"][w]
        for p in wm["predictions"]:
            if p["kind"] == "match":
                fq = f"第{p['out_ep']}話の試合で{p['cast']}は実際にどうなった？"
                pq = f"第{p['out_ep']}話の試合について{p['cast']}は何を予想した？"
            else:
                fq = f"第{p['out_ep']}話の事件の犯人は実際に誰だった？"
                pq = f"第{p['out_ep']}話の事件について犯人は誰だと予想した？"
            add("prediction_fact", fq, title(w), [p["out_id"]], [p["id"]], meta={"intent": "fact"})
            add("prediction_fact", pq, title(w), [p["id"]], [p["out_id"]], meta={"intent": "prediction"})

    # 8. order (earlier/later)
    for _ in range(60):
        w = rng.randrange(6)
        evs = meta["works"][w]["events"]
        a, b = rng.sample(evs, 2)
        if a["pos"] == b["pos"]:
            continue
        early, late = (a, b) if a["pos"] < b["pos"] else (b, a)
        if rng.random() < 0.5:
            add("order", f"「{early['text']}」と「{late['text']}」ではどちらが先に起きた？", title(w),
                [early["id"]], [late["id"]], meta={"which": "early"})
        else:
            add("order", f"「{early['text']}」と「{late['text']}」ではどちらが後に起きた？", title(w),
                [late["id"]], [early["id"]], meta={"which": "late"})

    # 9. number span
    num_events = [(w, e) for w, e in all_events if e["number"]]
    for w, e in rng.sample(num_events, min(80, len(num_events))):
        add("number_span", f"スコア{e['number']}の出来事は？", title(w), [e["id"]], answer_span=e["number"])

    # 10. opinions (user vs AI)
    for w in range(6):
        c = cast(w)
        add("opinion_holder", f"ユーザーは{c[0]}のどこが好き？", title(w), [f"w{w}/uop1", f"w{w}/uop7"], [f"w{w}/aop1", f"w{w}/aop7"],
            cap_pos=pos_of(7, 23 * 60_000))
        add("opinion_holder", f"Engawaは{c[0]}にどんな印象を持っている？", title(w), [f"w{w}/aop1", f"w{w}/aop7"], [f"w{w}/uop1", f"w{w}/uop7"],
            cap_pos=pos_of(7, 23 * 60_000))

    # 11. multi-hop (diagnostic; may be beyond rule baselines)
    for w in range(6):
        c = cast(w)
        rels = meta["works"][w]["relations"]
        last = rels[-1]
        enemy_idx = 1 if last["value"] == "敵" else None
        if enemy_idx is not None:
            target_alias = f"w{w}/alias{enemy_idx}"
            other_alias = f"w{w}/alias0"
            add("multi_hop", f"{c[0]}の敵の別名は？", title(w), [target_alias], [other_alias])

    # 12. unobserved episode probes (abstention): wrong = stored records in same work sharing noun/actor
    for u in meta["unobserved_texts"][:16]:
        toks = u["text"].split("が")[0]
        wrong = [e["id"] for e in meta["works"][5]["events"] if e["actor"] == toks][:8]
        add("unobserved", "第6話で " + u["text"][:12] + " のこと", title(5), [], wrong, cap_pos=pos_of(12, 23 * 60_000))
    return qs
