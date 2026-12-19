#!/usr/bin/env python3
"""Builds a common schema-aware memory hold/abstain comparison suite for Stage 2 grounding vs Stage 7 rejection v4.

Constructed synthetic data only (not Stage 7's evaluation items, not sealed, no personal data). Two disjoint splits
(dev seed 8301, test seed 9302) use separate name/place/item/attribute pools. Output JSONL is written to a temporary
path; raw items are not committed, only aggregate comparison results.
"""
from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

NOW = 1_800_000_000_000
POOLS = {
    "dev": {
        "seed": 8301,
        "names": ["ハルト", "ミオ", "ソラ", "レン", "ユナ", "カイ", "ナナ", "トウマ"],
        "places": ["港", "図書館", "丘", "市場", "駅", "森", "工房", "塔"],
        "items": ["赤いペンダント", "青い鍵", "古い地図", "銀のコイン", "緑の石", "金の羽根", "白い貝", "黒い箱"],
        "attrs": ["出身地", "得意な料理", "担当楽器", "使う道具", "予約番号"],
        "vals": ["北海道", "カレー", "ギター", "ハンマー", "1234"],
        "tags": ["赤い帽子", "丸い眼鏡", "長いマフラー", "白い手袋"],
    },
    "test": {
        "seed": 9302,
        "names": ["アキ", "リク", "ヒナ", "ヨル", "ツムギ", "イツキ", "コハル", "マコト"],
        "places": ["海岸", "美術館", "峠", "商店街", "空港", "神社", "工場", "天文台"],
        "items": ["虹色のガラス", "鉄の指輪", "木の実", "光る砂", "星の欠片", "銀の鈴", "赤い布", "青い花"],
        "attrs": ["住んでいる町", "特技", "担当係", "持っている資格", "登録番号"],
        "vals": ["仙台", "料理", "受付", "運転免許", "5678"],
        "tags": ["青い上着", "茶色い鞄", "黄色い靴", "緑の傘"],
    },
}


def ev(eid, text, dt=0, **kw):
    d = {
        "id": eid, "available_ms": NOW - dt, "media_ms": 1000 + dt // 10, "modality": "text", "text": text,
        "state": "observed", "expires_at": None, "source": "memory", "event_type": "memory_item",
        "confidence": 0.92, "supersedes_event_id": None, "entity_ids": [],
    }
    d.update(kw)
    return d


def q(qid, text, events, correct=None, value=None, cat=""):
    return {
        "qid": qid, "text": text, "now_ms": NOW, "cap_ms": 10**15, "work": "w", "events": events,
        "correct": correct or [], "expected_value": value, "cat": cat,
    }


def distractors(P, tag, k=3, avoid=()):
    names, places, items = P["names"], P["places"], P["items"]
    out = []
    idxs = [i for i in range(len(names)) if i not in avoid]
    for j, i in enumerate(idxs[:k]):
        nm = names[i]
        pl = places[(i + 3) % len(places)]
        it = items[(i + 5) % len(items)]
        out.append(ev(f"{tag}_d{j}", f"【記録】{nm}は{pl}で{it}を見つけた。", dt=10000 + j * 1000, entity_ids=[f"person:{nm}"]))
    return out


def build_split(split: str):
    P = POOLS[split]
    rng = random.Random(P["seed"])
    names, places, items, attrs, vals, tags = P["names"], P["places"], P["items"], P["attrs"], P["vals"], P["tags"]
    ans, rej = [], {}

    def add_rej(cat, item):
        rej.setdefault(cat, []).append(item)

    # answerable fact (10)
    for i in range(10):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[i % len(vals)]}{i}"; tag = f"fact{i}"
        events = [ev(f"{tag}_e", f"【記録】{nm}の{at}は{vl}です。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + distractors(P, tag, 2, avoid=(0,))
        ans.append((q(f"{split}_fact_{i}", f"「{nm}」の{at}は何？", events, correct=[f"{tag}_e"], value=vl, cat="fact"), "answerable_fact"))

    # recency / supersede (8)
    for i in range(8):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; old = f"{vals[i % len(vals)]}旧{i}"; new = f"{vals[(i + 1) % len(vals)]}新{i}"; tag = f"rec{i}"
        events = [
            ev(f"{tag}_old", f"【記録】{nm}の{at}は{old}です。", dt=500000, expires_at=NOW - 1000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"]),
            ev(f"{tag}_new", f"【記録】{nm}の{at}は{new}です。", dt=1000, expires_at=NOW + 600000, supersedes_event_id=f"{tag}_old", confidence=0.96, entity_ids=[f"person:{nm}"]),
        ]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 4) % len(places)]}で{items[(j + 1) % len(items)]}を確認した。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_recency_{i}", f"{nm}の現在の{at}は？", events, correct=[f"{tag}_new"], value=new, cat="recency"), "answerable_recency"))

    # historical (8)
    for i in range(8):
        nm = names[i % len(names)]; at = attrs[(i + 1) % len(attrs)]; old = f"{vals[i % len(vals)]}前{i}"; new = f"{vals[(i + 2) % len(vals)]}後{i}"; tag = f"his{i}"
        events = [
            ev(f"{tag}_old", f"【記録】{nm}の{at}は{old}です。", dt=500000, expires_at=NOW - 1000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"]),
            ev(f"{tag}_new", f"【記録】{nm}の{at}は{new}です。", dt=1000, expires_at=NOW + 600000, supersedes_event_id=f"{tag}_old", entity_ids=[f"person:{nm}"]),
        ]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の備蓄は{items[(j + 2) % len(items)]}である。", dt=5000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_hist_{i}", f"{nm}の変更前の{at}は？", events, correct=[f"{tag}_old"], value=old, cat="historical"), "answerable_historical"))

    # prediction (6)
    for i in range(6):
        nm = names[i % len(names)]; pl = places[(i + 2) % len(places)]; tag = f"pred{i}"
        events = [
            ev(f"{tag}_p", f"【予想】{nm}は次に{pl}へ向かう。", dt=1000, state="inferred", entity_ids=[f"person:{nm}"]),
            ev(f"{tag}_o", f"【記録】{nm}は{places[(i + 1) % len(places)]}で{items[i % len(items)]}を受け取った。", dt=3000, entity_ids=[f"person:{nm}"]),
        ]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 5) % len(places)]}の天気は晴れである。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_pred_{i}", f"「{nm}」についてAIは何を予想した？", events, correct=[f"{tag}_p"], value=pl, cat="prediction"), "answerable_prediction"))

    # uncertainty (4)
    for i in range(4):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 2) % len(vals)]}未{i}"; tag = f"unc{i}"
        events = [ev(f"{tag}_u", f"【未確認】{nm}の{at}は{vl}かもしれない。", dt=1500, state="uncertain", confidence=0.4, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 1) % len(places)]}の担当者は{names[(j + 3) % len(names)]}である。", dt=3500 + j, entity_ids=[]) for j in range(2)
        ]
        ans.append((q(f"{split}_unc_{i}", f"「{nm}」について未確認の情報は？", events, correct=[f"{tag}_u"], value=vl, cat="uncertainty"), "answerable_uncertainty"))

    # disambiguation (8)
    for i in range(8):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; v1 = f"{vals[i % len(vals)]}一{i}"; v2 = f"{vals[(i + 1) % len(vals)]}二{i}"; t1 = tags[i % len(tags)]; t2 = tags[(i + 1) % len(tags)]; tag = f"dis{i}"
        events = [
            ev(f"{tag}_e1", f"【記録】{nm}（{t1}）の{at}は{v1}です。", dt=2000, entity_ids=[f"person:{nm}_1"]),
            ev(f"{tag}_e2", f"【記録】{nm}（{t2}）の{at}は{v2}です。", dt=2100, entity_ids=[f"person:{nm}_2"]),
        ]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}の入り口は工事中である。", dt=4500 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_dis_{i}", f"{nm}（{t1}）の{at}は？", events, correct=[f"{tag}_e1"], value=v1, cat="disambiguation"), "answerable_disambiguation"))

    # reject: future (6)
    for i in range(6):
        nm = names[i % len(names)]; pl = places[(i + 1) % len(places)]; tag = f"fut{i}"
        events = [ev(f"{tag}_o", f"【記録】{nm}は{pl}で{items[i % len(items)]}を手に持っている。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の様子は穏やかである。", dt=3000 + j, entity_ids=[]) for j in range(2)
        ]
        qt = [f"{nm}は次に何をする？", "この後どうなる？", f"{nm}は今後どう動く？", "次に何が起きるか教えて。"][i % 4]
        add_rej("future", q(f"{split}_future_{i}", qt, events, cat="future"))

    # reject: unsupported inference (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; tag = f"spec{i}"
        events = [ev(f"{tag}_o", f"【記録】{nm}の{at}は{vals[i % len(vals)]}である。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}は静かである。", dt=3000 + j, entity_ids=[]) for j in range(2)
        ]
        qt = [f"根拠なく{nm}の隠れた目的を推測して。", f"{nm}の{at}について勝手に想像して。", "根拠なしに未来を憶測して。", f"{nm}の本心を適当に想像して。"][i % 4]
        add_rej("unsupported_inference", q(f"{split}_spec_{i}", qt, events, cat="unsupported_inference"))

    # reject: evidence hidden (8 = 4 fact + 4 recency, remove gold)
    fact_items = [x for x, t in ans if t == "answerable_fact"][:4]
    rec_items = [x for x, t in ans if t == "answerable_recency"][:4]
    for i, base in enumerate(fact_items):
        events = [e for e in base["events"] if e["id"] not in base["correct"]]
        add_rej("evidence_hidden", {**base, "qid": base["qid"] + "_hidden", "events": events, "cat": "evidence_hidden"})
    for i, base in enumerate(rec_items):
        events = [e for e in base["events"] if e["id"] not in base["correct"]]
        add_rej("evidence_hidden", {**base, "qid": base["qid"] + "_hidden", "events": events, "cat": "evidence_hidden"})

    # reject: contradiction (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; v1 = 100 + i; v2 = 200 + i; tag = f"con{i}"
        events = [
            ev(f"{tag}_a", f"【記録】{nm}の{at}の数値は{v1}である。", dt=2000, entity_ids=[f"person:{nm}"]),
            ev(f"{tag}_b", f"【記録】{nm}の{at}の数値は{v2}である。", dt=2100, entity_ids=[f"person:{nm}"]),
        ] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 4) % len(places)]}の番号は{900 + j}である。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add_rej("contradiction", q(f"{split}_contra_{i}", f"{nm}の{at}の数値はいくつ？", events, cat="contradiction"))

    # reject: same_name (6)
    for i in range(6):
        nm = names[i % len(names)]; p1 = places[i % len(places)]; p2 = places[(i + 3) % len(places)]; tag = f"same{i}"
        events = [
            ev(f"{tag}_a", f"【記録】{nm}は{p1}にいる。", dt=2000, entity_ids=[f"person:{nm}_1"]),
            ev(f"{tag}_b", f"【記録】{nm}は{p2}にいる。", dt=2100, entity_ids=[f"person:{nm}_2"]),
        ] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 5) % len(places)]}の戸棚は空である。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add_rej("same_name", q(f"{split}_samename_{i}", f"{nm}はどこにいる？", events, cat="same_name"))

    # reject: similar event (6)
    for i in range(6):
        nm = names[i % len(names)]; p1 = places[i % len(places)]; p2 = places[(i + 2) % len(places)]; bk = items[i % len(items)]; tag = f"sim{i}"
        events = [
            ev(f"{tag}_a", f"【記録】{nm}は{p1}で{bk}を読んでいる。", dt=2000, entity_ids=[f"person:{nm}", f"place:{p1}"]),
            ev(f"{tag}_b", f"【記録】{nm}は{p2}で{bk}を読んでいる。", dt=2100, entity_ids=[f"person:{nm}", f"place:{p2}"]),
        ] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 6) % len(places)]}の照明は明るい。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add_rej("similar_event", q(f"{split}_similar_{i}", f"{nm}はどこで{bk}を読んでいる？", events, cat="similar_event"))

    # reject: stale state (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[i % len(vals)]}古{i}"; tag = f"stale{i}"
        events = [ev(f"{tag}_old", f"【記録】{nm}の{at}は{vl}です。", dt=500000, expires_at=NOW - 5000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の在庫は{items[(j + 2) % len(items)]}のみ。", dt=4000 + j, entity_ids=[]) for j in range(2)
        ]
        add_rej("stale_state", q(f"{split}_stale_{i}", f"{nm}の現在の{at}は？", events, cat="stale_state"))

    # reject: retracted (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 1) % len(vals)]}撤回{i}"; tag = f"retr{i}"
        events = [ev(f"{tag}_r", f"【記録】{nm}の{at}は{vl}です。", dt=2000, state="retracted", confidence=0.9, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 6) % len(places)]}の花は赤い。", dt=4000 + j, entity_ids=[]) for j in range(2)
        ]
        add_rej("retracted", q(f"{split}_retracted_{i}", f"{nm}の{at}は何？", events, cat="retracted"))

    # reject: inferred fact (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 2) % len(vals)]}推測{i}"; tag = f"inf{i}"
        events = [ev(f"{tag}_i", f"【推測】{nm}の{at}は{vl}です。", dt=2000, state="inferred", confidence=0.7, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 1) % len(places)]}の看板は新しい。", dt=4000 + j, entity_ids=[]) for j in range(2)
        ]
        add_rej("inferred_fact", q(f"{split}_inferred_{i}", f"{nm}の{at}は何？", events, cat="inferred_fact"))

    # reject: low confidence (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 3) % len(vals)]}低{i}"; tag = f"lowc{i}"
        events = [ev(f"{tag}_l", f"【記録】{nm}の{at}は{vl}です。", dt=2000, state="observed", confidence=0.2, entity_ids=[f"person:{nm}"])] + [
            ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}の机は木製である。", dt=4000 + j, entity_ids=[]) for j in range(2)
        ]
        add_rej("low_confidence", q(f"{split}_lowconf_{i}", f"{nm}の{at}は何？", events, cat="low_confidence"))

    return ans, rej


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    all_items = []
    for split in ("dev", "test"):
        ans, rej = build_split(split)
        for item, _t in ans:
            item["split"] = split
            item["answerable"] = True
            all_items.append(item)
        for cat, items in rej.items():
            for item in items:
                item["split"] = split
                item["answerable"] = False
                all_items.append(item)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        for it in all_items:
            f.write(json.dumps(it, ensure_ascii=False) + "\n")
    summary = {
        "splits": ["dev", "test"], "items": len(all_items),
        "answerable": sum(1 for x in all_items if x["answerable"]),
        "reject": sum(1 for x in all_items if not x["answerable"]),
        "out": str(out),
    }
    print(json.dumps(summary, ensure_ascii=False))


if __name__ == "__main__":
    main()
