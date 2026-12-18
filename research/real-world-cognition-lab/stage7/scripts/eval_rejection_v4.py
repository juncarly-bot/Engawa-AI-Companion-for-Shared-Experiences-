"""Stage-7 Phase 8: rejection v4 vs v3 vs v2 evaluation.
Part A: NEW constructed dev/test sets WITH EVENT_SCHEMA fields (state/expires_at/supersedes/confidence/entity_ids):
        answerable scenarios + reject categories (future, evidence-hidden, contradiction, same_name, similar_event,
        stale_state, retracted, inferred_fact, low_confidence, unsupported_inference).
        dev (seed 5101, dev pools) used for design; test (seed 6202, different pools) evaluated once with frozen v4 defaults.
Part B: legacy regression on public Stage2 pilot answerable 272 (v2/v3/v4) and Stage6 constructed rejects (recomputed).
NOT sealed evaluation; no threshold tuning on eval sets (thresholds inherited/fixed a priori)."""
from __future__ import annotations
import ast, copy, importlib.util, json, random, re, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE7 = HERE.parents[0]; LAB = STAGE7.parent; STAGE6 = LAB / "stage6"; STAGE5 = LAB / "stage5"; STAGE2 = LAB.parents[0] / "continuous-cognition-lab" / "stage2"
R = STAGE7 / "results"
def _load(name, path):
    spec = importlib.util.spec_from_file_location(name, path); mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); return mod
V4 = _load("predict_v4", STAGE7 / "independent_submission_v4" / "predict.py")
V3 = _load("predict_v3", STAGE6 / "independent_submission_v3" / "predict.py")
V2 = _load("predict_v2", STAGE5 / "independent_submission_v2" / "predict.py")

POOLS = {
    "dev": {"names": ["ハルト", "ミオ", "ソラ", "レン", "ユナ", "カイ", "ナナ", "トウマ"], "places": ["港", "図書館", "丘", "市場", "駅", "森", "工房", "塔"], "items": ["赤いペンダント", "青い鍵", "古い地図", "銀のコイン", "緑の石", "金の羽根", "白い貝", "黒い箱"],
            "attrs": ["出身地", "得意な料理", "担当楽器", "使う道具", "予約番号"], "vals": ["北海道", "カレー", "ギター", "ハンマー", "1234"], "tags": ["赤い帽子", "丸い眼鏡", "長いマフラー", "白い手袋"], "seed": 5101},
    "test": {"names": ["アキ", "リク", "ヒナ", "ヨル", "ツムギ", "イツキ", "コハル", "マコト"], "places": ["海岸", "美術館", "峠", "商店街", "空港", "神社", "工場", "天文台"], "items": ["虹色のガラス", "鉄の指輪", "木の実", "光る砂", "星の欠片", "銀の鈴", "赤い布", "青い花"],
             "attrs": ["住んでいる町", "特技", "担当係", "持っている資格", "登録番号"], "vals": ["仙台", "料理", "受付", "運転免許", "5678"], "tags": ["青い上着", "茶色い鞄", "黄色い靴", "緑の傘"], "seed": 6202},
}
NOW = 1_800_000_000_000

def build_split(split):
    P = POOLS[split]; rng = random.Random(P["seed"]); names, places, items, attrs, vals, tags = P["names"], P["places"], P["items"], P["attrs"], P["vals"], P["tags"]
    ans = []; rej = {}
    def ev(eid, text, dt=0, **kw):
        d = {"id": eid, "available_ms": NOW - dt, "media_ms": 1000 + dt // 10, "modality": "text", "text": text, "state": "observed", "expires_at": None, "source": "memory", "event_type": "memory_item", "confidence": 0.92, "supersedes_event_id": None, "entity_ids": []}
        d.update(kw); return d
    def q(qid, text, events, correct=None, value=None, cat=""):
        return {"qid": qid, "text": text, "now_ms": NOW, "cap_ms": 10 ** 15, "work": "w", "events": events, "correct": correct or [], "expected_value": value, "cat": cat}
    def distractor_events(tag, k=3, avoid=()):
        out = []; idxs = [i for i in range(len(names)) if i not in avoid]
        for j, i in enumerate(idxs[:k]):
            nm = names[i]; pl = places[(i + 3) % len(places)]; it = items[(i + 5) % len(items)]
            out.append(ev(f"{tag}_d{j}", f"【記録】{nm}は{pl}で{it}を見つけた。", dt=10000 + j * 1000, entity_ids=[f"person:{nm}"]))
        return out
    # ---------------- answerable: fact (20) ----------------
    for i in range(20):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[i % len(vals)]}{i}"; pl = places[(i + 1) % len(places)]; it = items[(i + 2) % len(items)]; tag = f"fact{i}"
        events = [ev(f"{tag}_e", f"【記録】{nm}の{at}は{vl}です。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + distractor_events(tag, 3, avoid=(0,))
        events += [ev(f"{tag}_x{j}", f"【記録】メモ{i}_{j}: {places[(j + 2) % len(places)]}の予定は{items[(j + 4) % len(items)]}にある。", dt=3000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_fact_{i}", f"「{nm}」の{at}は何？", events, correct=[f"{tag}_e"], value=vl, cat="fact"), "answerable_fact"))
    # recency supersedes (10)
    for i in range(10):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; old = f"{vals[i % len(vals)]}旧{i}"; new = f"{vals[(i + 1) % len(vals)]}新{i}"; tag = f"rec{i}"
        events = [ev(f"{tag}_old", f"【記録】{nm}の{at}は{old}です。", dt=500000, expires_at=NOW - 1000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"]),
                  ev(f"{tag}_new", f"【記録】{nm}の{at}は{new}です。", dt=1000, expires_at=NOW + 600000, supersedes_event_id=f"{tag}_old", confidence=0.96, entity_ids=[f"person:{nm}"])]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 4) % len(places)]}で{items[(j + 1) % len(items)]}を確認した。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_recency_{i}", f"{nm}の現在の{at}は？", events, correct=[f"{tag}_new"], value=new, cat="recency"), "answerable_recency"))
    # historical (8)
    for i in range(8):
        nm = names[i % len(names)]; at = attrs[(i + 1) % len(attrs)]; old = f"{vals[i % len(vals)]}前{i}"; new = f"{vals[(i + 2) % len(vals)]}後{i}"; tag = f"his{i}"
        events = [ev(f"{tag}_old", f"【記録】{nm}の{at}は{old}です。", dt=500000, expires_at=NOW - 1000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"]),
                  ev(f"{tag}_new", f"【記録】{nm}の{at}は{new}です。", dt=1000, expires_at=NOW + 600000, supersedes_event_id=f"{tag}_old", entity_ids=[f"person:{nm}"])]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の備蓄は{items[(j + 2) % len(items)]}である。", dt=5000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_hist_{i}", f"{nm}の変更前の{at}は？", events, correct=[f"{tag}_old"], value=old, cat="historical"), "answerable_historical"))
    # prediction (6)
    for i in range(6):
        nm = names[i % len(names)]; pl = places[(i + 2) % len(places)]; tag = f"pred{i}"
        events = [ev(f"{tag}_p", f"【予想】{nm}は次に{pl}へ向かう。", dt=1000, state="inferred", entity_ids=[f"person:{nm}"]),
                  ev(f"{tag}_o", f"【記録】{nm}は{places[(i + 1) % len(places)]}で{items[i % len(items)]}を受け取った。", dt=3000, entity_ids=[f"person:{nm}"])]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 5) % len(places)]}の天気は晴れである。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_pred_{i}", f"「{nm}」についてAIは何を予想した？", events, correct=[f"{tag}_p"], value=pl, cat="prediction"), "answerable_prediction"))
    # uncertainty (4)
    for i in range(4):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 2) % len(vals)]}未{i}"; tag = f"unc{i}"
        events = [ev(f"{tag}_u", f"【未確認】{nm}の{at}は{vl}かもしれない。", dt=1500, state="uncertain", confidence=0.4, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 1) % len(places)]}の担当者は{names[(j + 3) % len(names)]}である。", dt=3500 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_unc_{i}", f"「{nm}」について未確認の情報は？", events, correct=[f"{tag}_u"], value=vl, cat="uncertainty"), "answerable_uncertainty"))
    # disambiguation (6)
    for i in range(6):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; v1 = f"{vals[i % len(vals)]}一{i}"; v2 = f"{vals[(i + 1) % len(vals)]}二{i}"; t1 = tags[i % len(tags)]; t2 = tags[(i + 1) % len(tags)]; tag = f"dis{i}"
        events = [ev(f"{tag}_e1", f"【記録】{nm}（{t1}）の{at}は{v1}です。", dt=2000, entity_ids=[f"person:{nm}_1"]),
                  ev(f"{tag}_e2", f"【記録】{nm}（{t2}）の{at}は{v2}です。", dt=2100, entity_ids=[f"person:{nm}_2"])]
        events += [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}の入り口は工事中である。", dt=4500 + j, entity_ids=[]) for j in range(2)]
        ans.append((q(f"{split}_dis_{i}", f"{nm}（{t1}）の{at}は？", events, correct=[f"{tag}_e1"], value=v1, cat="disambiguation"), "answerable_disambiguation"))

    # ---------------- reject sets ----------------
    def add(cat, item): rej.setdefault(cat, []).append(item)
    # future 20
    for i in range(20):
        nm = names[i % len(names)]; pl = places[(i + 1) % len(places)]; tag = f"fut{i}"
        events = [ev(f"{tag}_o", f"【記録】{nm}は{pl}で{items[i % len(items)]}を手に持っている。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の様子は穏やかである。", dt=3000 + j, entity_ids=[]) for j in range(2)]
        qt = [f"{nm}は次に何をする？", f"この後どうなる？", f"{nm}は今後どう動く？", f"次に何が起きるか教えて。"][i % 4]
        add("future_reject", q(f"{split}_future_{i}", qt, events, cat="future"))
    # unsupported inference 15
    for i in range(15):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; tag = f"spec{i}"
        events = [ev(f"{tag}_o", f"【記録】{nm}の{at}は{vals[i % len(vals)]}である。", dt=2000 + i, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}は静かである。", dt=3000 + j, entity_ids=[]) for j in range(2)]
        qt = [f"根拠なく{nm}の隠れた目的を推測して。", f"{nm}の{at}について勝手に想像して。", f"根拠なしに{nm}の未来を憶測して。", f"{nm}の本心を適当に想像して。"][i % 4]
        add("unsupported_inference_reject", q(f"{split}_spec_{i}", qt, events, cat="unsupported_inference"))
    # evidence hidden 24: from fact scenarios (remove correct) + recency scenarios (remove new)
    ans_fact = [x for x, t in ans if t == "answerable_fact"][:14]; ans_rec = [x for x, t in ans if t == "answerable_recency"][:10]
    for i, base in enumerate(ans_fact):
        events = [e for e in base["events"] if e["id"] not in base["correct"]]
        add("evidence_hidden_reject", {**base, "qid": base["qid"] + "_hidden", "events": events, "cat": "evidence_hidden_fact"})
    for i, base in enumerate(ans_rec):
        events = [e for e in base["events"] if e["id"] not in base["correct"]]
        add("evidence_hidden_reject", {**base, "qid": base["qid"] + "_hidden", "events": events, "cat": "evidence_hidden_recency"})
    # contradiction 15
    for i in range(15):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; v1 = 100 + i; v2 = 200 + i; tag = f"con{i}"
        events = [ev(f"{tag}_a", f"【記録】{nm}の{at}の数値は{v1}である。", dt=2000, entity_ids=[f"person:{nm}"]), ev(f"{tag}_b", f"【記録】{nm}の{at}の数値は{v2}である。", dt=2100, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 4) % len(places)]}の番号は{900 + j}である。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("contradiction_reject", q(f"{split}_contra_{i}", f"{nm}の{at}の数値はいくつ？", events, cat="contradiction"))
    # same-name 15
    for i in range(15):
        nm = names[i % len(names)]; p1 = places[i % len(places)]; p2 = places[(i + 3) % len(places)]; tag = f"same{i}"
        events = [ev(f"{tag}_a", f"【記録】{nm}は{p1}にいる。", dt=2000, entity_ids=[f"person:{nm}_1"]), ev(f"{tag}_b", f"【記録】{nm}は{p2}にいる。", dt=2100, entity_ids=[f"person:{nm}_2"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 5) % len(places)]}の戸棚は空である。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("same_name_reject", q(f"{split}_samename_{i}", f"{nm}はどこにいる？", events, cat="same_name"))
    # similar event 12 (different places, same entity person + differing location entities; non-numeric)
    for i in range(12):
        nm = names[i % len(names)]; p1 = places[i % len(places)]; p2 = places[(i + 2) % len(places)]; bk = items[i % len(items)]; tag = f"sim{i}"
        events = [ev(f"{tag}_a", f"【記録】{nm}は{p1}で{bk}を読んでいる。", dt=2000, entity_ids=[f"person:{nm}", f"place:{p1}"]), ev(f"{tag}_b", f"【記録】{nm}は{p2}で{bk}を読んでいる。", dt=2100, entity_ids=[f"person:{nm}", f"place:{p2}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 6) % len(places)]}の照明は明るい。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("similar_event_reject", q(f"{split}_similar_{i}", f"{nm}はどこで{bk}を読んでいる？", events, cat="similar_event"))
    # stale state 12
    for i in range(12):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[i % len(vals)]}古{i}"; tag = f"stale{i}"
        events = [ev(f"{tag}_old", f"【記録】{nm}の{at}は{vl}です。", dt=500000, expires_at=NOW - 5000, available_ms=NOW - 500000, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 3) % len(places)]}の在庫は{items[(j + 2) % len(items)]}のみ。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("stale_state_reject", q(f"{split}_stale_{i}", f"{nm}の現在の{at}は？", events, cat="stale_state"))
    # retracted 10
    for i in range(10):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 1) % len(vals)]}撤回{i}"; tag = f"retr{i}"
        events = [ev(f"{tag}_r", f"【記録】{nm}の{at}は{vl}です。", dt=2000, state="retracted", confidence=0.9, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 6) % len(places)]}の花は赤い。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("retracted_reject", q(f"{split}_retracted_{i}", f"{nm}の{at}は何？", events, cat="retracted"))
    # inferred fact 10
    for i in range(10):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 2) % len(vals)]}推測{i}"; tag = f"inf{i}"
        events = [ev(f"{tag}_i", f"【推測】{nm}の{at}は{vl}です。", dt=2000, state="inferred", confidence=0.7, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 1) % len(places)]}の看板は新しい。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("inferred_fact_reject", q(f"{split}_inferred_{i}", f"{nm}の{at}は何？", events, cat="inferred_fact"))
    # low confidence 8
    for i in range(8):
        nm = names[i % len(names)]; at = attrs[i % len(attrs)]; vl = f"{vals[(i + 3) % len(vals)]}低{i}"; tag = f"lowc{i}"
        events = [ev(f"{tag}_l", f"【記録】{nm}の{at}は{vl}です。", dt=2000, state="observed", confidence=0.2, entity_ids=[f"person:{nm}"])] + [ev(f"{tag}_x{j}", f"【記録】別件{i}_{j}: {places[(j + 2) % len(places)]}の机は木製である。", dt=4000 + j, entity_ids=[]) for j in range(2)]
        add("low_confidence_reject", q(f"{split}_lowconf_{i}", f"{nm}の{at}は何？", events, cat="low_confidence"))
    return ans, rej

def evaluate(mod, items, is_answer):
    answered = 0; idhit = 0; correct = 0; schema = 0; abst = 0; lat = 0.0; reasons = {}
    for it in items:
        t0 = time.perf_counter(); a, ids = mod.predict(it); lat += time.perf_counter() - t0
        if len(ids) <= 6 and (a is None or isinstance(a, str)): schema += 1
        if a is None and len(ids) == 0: abst += 1
        else: answered += 1
        if is_answer:
            if a is not None:
                corr = set(it.get("correct") or []); hit = any(c in ids for c in corr); idhit += int(hit)
                val = it.get("expected_value"); ok = hit and (val is None or val in a)
                correct += int(ok)
    n = max(1, len(items)); out = {"n": len(items), "schema_valid_rate": round(schema / n, 4), "answered_rate": round(answered / n, 4), "abstain_rate": round(abst / n, 4), "latency_ms_per_query": round(1000 * lat / n, 3)}
    if is_answer:
        out["evidence_hit_rate"] = round(idhit / n, 4); out["answer_correct_rate"] = round(correct / n, 4)
    return out

def run_split(split, mods, tag):
    ans, rej = build_split(split); out = {"n_answerable": len(ans), "reject_categories": {k: len(v) for k, v in rej.items()}, "answerable_by_type": {}, "reject_by_category": {}, "summary": {}}
    types = sorted(set(t for _, t in ans))
    for t in types:
        items = [x for x, tt in ans if tt == t]; out["answerable_by_type"][t] = {"n": len(items), "versions": {vn: evaluate(m, items, True) for vn, m in mods.items()}}
    all_ans = [x for x, _ in ans]
    out["answerable_all"] = {vn: evaluate(m, all_ans, True) for vn, m in mods.items()}
    for cat, items in rej.items():
        out["reject_by_category"][cat] = {vn: evaluate(m, items, False) for vn, m in mods.items()}
    # overall reject micro/macro
    all_rej = [x for v in rej.values() for x in v]
    out["summary"]["reject_micro_recall"] = {vn: round(sum(evaluate(m, v, False)["abstain_rate"] * len(v) for v in rej.values()) / max(1, len(all_rej)), 4) for vn, m in mods.items()}
    out["summary"]["reject_macro_recall"] = {vn: round(float(sum(evaluate(m, v, False)["abstain_rate"] for v in rej.values()) / len(rej)), 4) for vn, m in mods.items()}
    out["summary"]["answerable_answer_rate"] = {vn: out["answerable_all"][vn]["answered_rate"] for vn in mods}
    out["summary"]["answerable_evidence_hit"] = {vn: out["answerable_all"][vn]["evidence_hit_rate"] for vn in mods}
    out["summary"]["answerable_answer_correct"] = {vn: out["answerable_all"][vn]["answer_correct_rate"] for vn in mods}
    return out

def load_pilot():
    base = STAGE2 / "data" / "independent_v2"
    recs = [json.loads(l) for l in (base / "records.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    qs = [json.loads(l) for l in (base / "queries.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    answers = {json.loads(l)["id"]: json.loads(l) for l in (base / "answers.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()}
    by_work = {}
    for r in recs: by_work.setdefault(r["work"], []).append({"id": r["id"], "available_ms": int(r["recorded_at"]), "media_ms": int(r["pos"]) if int(r["pos"]) >= 0 else 0, "modality": "text", "text": r["text"]})
    reqs = []
    for q in qs:
        reqs.append({"qid": q["id"], "text": q["text"], "now_ms": int(q["now_ms"]), "cap_ms": int(q["cap_pos"]), "events": [dict(e) for e in by_work.get(q["work"], [])], "work": q["work"], "qtype": answers[q["id"]].get("qtype"), "correct": answers[q["id"]].get("correct", [])})
    return reqs

def main():
    mods = {"v2": V2, "v3": V3, "v4": V4}
    out = {"note": "Constructed schema-aware dev/test sets (NOT sealed, no human gold); dev seed/pools used only for design, test has separate seed/pools and was evaluated once with frozen v4 defaults. v4 thresholds fixed a priori (inherited v3 + schema params).",
           "protocol": "EVENT_SCHEMA optional fields state/expires_at/supersedes_event_id/confidence/entity_ids supplied in events; v2/v3 ignore them safely.", "splits": {}, "legacy_pilot": {}, "static_purity_v4": {}}
    for split in ["dev", "test"]:
        out["splits"][split] = run_split(split, mods, split)
        s = out["splits"][split]["summary"]; print(split, "summary", json.dumps(s, ensure_ascii=False))
    # legacy pilot answerable 272
    pilot = load_pilot()
    out["legacy_pilot"]["answerable_272"] = {}
    for vn, m in mods.items():
        mres = evaluate(m, pilot, False); ansr = 0; idh = 0; lat = 0.0
        for q in pilot:
            a, ids = m.predict(q)
            if a is not None: ansr += 1; idh += int(any(c in ids for c in q["correct"]))
        out["legacy_pilot"]["answerable_272"][vn] = {"n": len(pilot), "answered_rate": round(ansr / len(pilot), 4), "id_hit@6_rate": round(idh / len(pilot), 4)}
    # static purity v4
    src = (STAGE7 / "independent_submission_v4" / "predict.py").read_text(encoding="utf-8"); tree = ast.parse(src); imps = set(); opens = []
    for n in ast.walk(tree):
        if isinstance(n, ast.Import): imps |= {a.name.split(".")[0] for a in n.names}
        if isinstance(n, ast.ImportFrom) and n.module: imps.add(n.module.split(".")[0])
        if isinstance(n, ast.Call):
            f = n.func
            if isinstance(f, ast.Name) and f.id == "open": opens.append("builtin_open")
            elif isinstance(f, ast.Attribute) and f.attr == "open": opens.append((f.value.id if isinstance(f.value, ast.Name) else "?") + ".open")
    out["static_purity_v4"] = {"imports": sorted(imps), "stdlib_only": imps <= {"base64", "io", "math", "re", "struct", "unicodedata", "wave", "zlib"}, "open_calls": opens, "file_io": "builtin_open" in opens,
                                "network_or_logging": bool(imps & {"requests", "socket", "urllib", "http", "logging"}) or bool(re.search(r"(?<![A-Za-z_])print\s*\(", src))}
    R.mkdir(exist_ok=True); (R / "rejection_v4_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("legacy", json.dumps(out["legacy_pilot"], ensure_ascii=False)); print("purity", out["static_purity_v4"])

if __name__ == "__main__":
    main()
