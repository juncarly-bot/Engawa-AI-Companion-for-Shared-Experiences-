"""Stage-7 Phase 7 (CPU): temporal world-model benchmark.
Structured multi-session narrative timelines (EVENT_SCHEMA-like events: observed/inferred/uncertain/retracted, confidence,
expires_at, supersedes_event_id, delayed availability, prediction revisions, foreshadow setup/payoff, unresolved/resolved issues,
causal goals). QA are generated from generator ground truth (never from model answers) and split dev (seed 7101) / test (seed 7202).
Solvers compared: flat BM25 retrieval, char-embedding semantic similarity, temporal-constrained retrieval, structured state-graph rules,
GRU reader, Temporal Transformer reader. All solvers only see events with available_ms <= now_ms AND media_ms <= cap_ms (no future leak).
NOTE: semantic narrative facts are templated (synthetic benchmark), NOT human-annotated real-film facts; see WORLD_MODEL_REPORT.md.
"""
from __future__ import annotations
import hashlib, json, math, random, re, time
from collections import defaultdict
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F

HERE = Path(__file__).resolve().parent
STAGE7 = HERE.parents[0]; R = STAGE7 / "results"; W = STAGE7 / "weights"; R.mkdir(exist_ok=True); W.mkdir(exist_ok=True)
SEED = 7101
STATES = ["observed", "inferred", "uncertain", "retracted"]

def terms(text):
    out = []; t = (text or "").lower(); latin = []; cjk = []
    def fl():
        nonlocal latin, cjk
        if latin: out.append("".join(latin)); latin = []
        if cjk:
            s = "".join(cjk); out.extend(s) if len(s) == 1 else None
            for i in range(len(s) - 1): out.append(s[i:i + 2])
            cjk = []
    for ch in t:
        o = ord(ch); east = (0x4E00 <= o <= 0x9FFF) or (0x3040 <= o <= 0x30FF) or (0xAC00 <= o <= 0xD7AF) or o == 0x30FC
        if east: fl(); cjk.append(ch)
        elif ch.isalnum(): fl(); latin.append(ch)
        else: fl()
    fl(); return out

POOLS = {
    "dev": {"names": ["ハルト", "ミオ", "ソラ", "レン", "ユナ", "カイ", "ナナ", "トウマ"], "places": ["港", "図書館", "丘", "市場", "駅", "森"], "objects": ["赤いペンダント", "青い鍵", "古い地図", "銀のコイン", "緑の石"],
            "emotions": ["喜び", "不安", "怒り", "安心", "驚き"], "causes": ["鍵を探すため", "友人を助けるため", "地図を確認するため", "道に迷ったため", "荷物を届けるため"], "emsg": ["喜び", "不安", "怒り", "安心", "驚き"],
            "hints": ["時計台の物音", "地下の水音", "壁の光", "遠くの歌声"], "outcomes": ["風が鳴らしていた", "壊れた配管だった", "鏡の反射だった", "録音の再生だった"],
            "issues": ["失われた鍵の在り処", "消えた地図の行方", "謎の足跡の正体"], "resolutions": ["床下から発見された", "風で飛ばされていた", "犬の足跡だった", "古い倉庫に保管されていた"], "extra_vals": ["中央公園", "旧市街", "港の倉庫", "丘の上", "北の広場"]},
    "test": {"names": ["アキ", "リク", "ヒナ", "ヨル", "ツムギ", "イツキ", "コハル", "マコト"], "places": ["海岸", "美術館", "峠", "商店街", "空港", "神社"], "objects": ["虹色のガラス", "鉄の指輪", "木の実", "光る砂", "星の欠片"],
             "emotions": ["興奮", "心配", "落ち込み", "平静", "緊張"], "causes": ["友を探すため", "約束を守るため", "地図を届けるため", "道に迷ったため", "荷物を取りに行くため"], "emsg": ["興奮", "心配", "落ち込み", "平静", "緊張"],
             "hints": ["屋根裏の足音", "海辺の鐘", "古い扉の軋み", "空の赤い光"], "outcomes": ["風で揺れた看板だった", "漁船の鐘だった", "錆びた金具だった", "夕日の反射だった"],
             "issues": ["盗まれた鍵の行方", "消えた手紙の在り処", "謎の影の正体"], "resolutions": ["棚の奥で見つかった", "海に流されていた", "木の影だった", "駅の倉庫に保管されていた"], "extra_vals": ["旧港", "中央市場", "芸術の丘", "北の神社", "西の空港"]},
}

def make_event(eid, media, avail, etype, text, attrs, *, state="observed", conf=0.9, expires=None, supersedes=None, entity_ids=None):
    return {"id": eid, "media_ms": int(media), "available_ms": int(avail), "event_type": etype, "text": text, "state": state, "confidence": float(conf),
            "expires_at": expires, "supersedes_event_id": supersedes, "entity_ids": entity_ids or [], "attrs": attrs}

def build_scenario(split, si):
    P = POOLS[split]; rng = random.Random((POOLS[split]["names"][0].__hash__() & 0) + (7101 if split == "dev" else 7202) * 100 + si)
    # deterministic rotations so every scenario uses different entities
    def pick(lst, k, salt=0):
        out = []
        for j in range(k):
            v = lst[(si * (k + 1) + salt + j * 2) % len(lst)]
            if v not in out: out.append(v)
        while len(out) < k:
            for v in lst:
                if v not in out: out.append(v); break
        return out
    A, Bn, Cn = pick(P["names"], 3, 1); P1, P2, P3 = pick(P["places"], 3, 2); O1, O2, O3 = pick(P["objects"], 3, 3)
    E1, E2 = [P["emotions"][(si * 2) % len(P["emotions"])], P["emotions"][(si * 2 + 1) % len(P["emotions"])]]
    cause1 = P["causes"][si % len(P["causes"])]; hint = P["hints"][si % len(P["hints"])]; outcome = P["outcomes"][si % len(P["outcomes"])]
    issue1 = P["issues"][si % len(P["issues"])]; resolution1 = P["resolutions"][si % len(P["resolutions"])]
    t1 = f"祭りの開催場所{si}"; t3 = f"橋の点検結果{si}"; wrong_place = P["extra_vals"][si % len(P["extra_vals"])]; true_place = P3; right_val = P["resolutions"][(si + 1) % len(P["resolutions"])]; wrong_val = P["resolutions"][(si + 2) % len(P["resolutions"])]
    if right_val == wrong_val: wrong_val = right_val + "ではない"
    ev = []
    def add(eid, media, etype, text, attrs, **kw):
        avail = kw.pop("avail", media); e = make_event(f"{split}{si}_{eid}", media, avail, etype, text, attrs, **kw); ev.append(e); return e
    # locations
    la1 = add("locA1", 10000, "location", f"{A}は{P1}にいる。", {"person": A, "place": P1}, conf=0.95, expires=100000, entity_ids=[f"person:{A}", f"place:{P1}"])
    lb1 = add("locB1", 10000, "location", f"{Bn}は{P2}にいる。", {"person": Bn, "place": P2}, conf=0.95, expires=250000, entity_ids=[f"person:{Bn}", f"place:{P2}"])
    lc1 = add("locC1", 10000, "location", f"{Cn}は{P3}にいる。", {"person": Cn, "place": P3}, conf=0.93, expires=350000, entity_ids=[f"person:{Cn}", f"place:{P3}"])
    # possession initial
    pa1 = add("possA1", 10000, "possession", f"{A}は{O1}を持っている。", {"owner": A, "object": O1}, conf=0.95, expires=150000)
    pc1 = add("possC1", 10000, "possession", f"{Cn}は{O2}を持っている。", {"owner": Cn, "object": O2}, conf=0.95)
    # emotion A initial
    ea1 = add("emoA1", 30000, "emotion", f"{A}の気分は{E1}である。", {"person": A, "emotion": E1}, conf=0.85, expires=170000)
    # order events
    o1 = add("order1", 40000, "action", f"{A}は{P1}で朝食をとった。", {"person": A, "kind": "breakfast"}, conf=0.9)
    o2 = add("order2", 50000, "action", f"{Bn}は{P2}で地図を広げた。", {"person": Bn, "kind": "map"}, conf=0.9)
    # causal goal
    ce = add("causal1", 60000, "causal_goal", f"【行動】{A}は{P2}へ向かった。理由は{cause1}。", {"person": A, "place": P2, "cause": cause1}, conf=0.9)
    # foreshadow hint
    fe = add("foreshadow1", 70000, "foreshadow", f"【伏線】{hint}という奇妙な音がした。", {"hint": hint}, conf=0.8)
    # trust: low-confidence claim then high-confidence confirmation
    st1 = add("stmt_low", 80000, "statement", f"【証言】{Bn}によると、{t1}は{wrong_place}である。", {"topic": t1, "value": wrong_place}, state="uncertain", conf=0.3)
    # issue open
    ie = add("issue1", 90000, "issue", f"【未解決】{issue1}。", {"issue": issue1}, conf=0.9)
    # A moves P1 -> P2
    la2 = add("locA2", 100000, "location", f"{A}は{P2}に着いた。", {"person": A, "place": P2}, conf=0.95, expires=None, supersedes=la1["id"], entity_ids=[f"person:{A}", f"place:{P2}"])
    # C delayed observation: media 110000, available 350000
    lc2 = add("locC2", 110000, "location", f"{Cn}は{P1}へ移動した。", {"person": Cn, "place": P1}, avail=350000, conf=0.93, supersedes=lc1["id"], entity_ids=[f"person:{Cn}", f"place:{P1}"])
    st2 = add("stmt_confirm", 120000, "statement", f"【確認】{t1}は{true_place}である。", {"topic": t1, "value": true_place}, conf=0.95)
    # retracted claim about t3 and observed true value
    obs3 = add("obs_t3", 130000, "observation", f"【観測】{t3}は{right_val}である。", {"topic": t3, "value": right_val}, conf=0.9)
    ret = add("rumor_t3", 140000, "claim", f"【主張】{t3}は{wrong_val}である。", {"topic": t3, "value": wrong_val}, state="retracted", conf=0.85)
    # possession transfer A -> B (O1)
    pb2 = add("possB2", 150000, "possession", f"{Bn}は{O1}を持っている。", {"owner": Bn, "object": O1}, conf=0.95, supersedes=pa1["id"])
    # emotion A change
    ea2 = add("emoA2", 170000, "emotion", f"{A}の気分は{E2}である。", {"person": A, "emotion": E2}, conf=0.88, expires=400000, supersedes=ea1["id"])
    # prediction P_A1 at 160000
    pred1_text = f"{Bn}が{P3}へ行く"; pred2_text = f"{Cn}が{O3}を見つける"
    pr1 = add("predA1", 160000, "prediction", f"【予想】{A}は{pred1_text}と予想した。", {"person": A, "prediction": pred1_text}, conf=0.8)
    # resolution of issue1 at 200000
    rs = add("resolved1", 200000, "resolution", f"【解決】{issue1}は{resolution1}で解決した。", {"resolves": issue1, "resolution": resolution1}, conf=0.9)
    # B moves P2 -> P3 at 250000
    lb2 = add("locB2", 250000, "location", f"{Bn}は{P3}へ移動した。", {"person": Bn, "place": P3}, conf=0.94, supersedes=lb1["id"], entity_ids=[f"person:{Bn}", f"place:{P3}"])
    # prediction revision at 260000
    pr2 = add("predA2", 260000, "prediction", f"【予想】{A}は{pred2_text}と予想した。", {"person": A, "prediction": pred2_text}, conf=0.85, supersedes=pr1["id"])
    # foreshadow payoff at 240000
    fo = add("foreshadow2", 240000, "outcome", f"【回収】{hint}の正体は{outcome}だった。", {"hint": hint, "outcome": outcome}, conf=0.9)
    # extra background events (distractors) at various times
    for k in range(3):
        add(f"bg{k}", 30000 + k * 70000, "observation", f"【記録】{P['extra_vals'][(si + k) % len(P['extra_vals'])]}の天気は晴れである。", {"weather": "晴れ", "k": k}, conf=0.85)
    # ---- QA generation ----
    qas = []
    def opts(gold, pool, tag, rngq):
        ds = []
        cands = list(dict.fromkeys([x for x in pool if x != gold and gold not in str(x) and str(x) not in gold]))
        rngq.shuffle(cands); ds = cands[:3]
        while len(ds) < 3: ds.append(f"{gold}ではない{len(ds)}")
        o = [gold] + ds; rngq.shuffle(o); return o, o.index(gold)
    def addqa(qtype, now, question, gold, pool, attrs=None, cap=10 ** 15):
        rngq = random.Random(int(hashlib.md5(f"{split}|{si}|{qtype}|{now}".encode()).hexdigest()[:8], 16))
        o, gi = opts(gold, pool, qtype, rngq)
        qas.append({"qid": f"{split}{si}_{qtype}_{len(qas)}", "qtype": qtype, "now_ms": int(now), "cap_ms": int(cap), "question": question, "options": o, "gold_index": gi, "gold_answer": gold, "attrs": attrs or {}})
    allplaces = P["places"] + P["extra_vals"]; allnames = P["names"]; allobj = P["objects"]; allev = P["emotions"] + P["emsg"]; allcause = P["causes"]; allhint = P["hints"]; allissues = P["issues"]; allres = P["resolutions"]
    addqa("location_current_A", 125000, f"{A}は今どこにいる？", la2["attrs"]["place"], allplaces, {"person": A})
    addqa("location_current_B", 300000, f"{Bn}は今どこにいる？", lb2["attrs"]["place"], allplaces, {"person": Bn})
    addqa("location_delayed_before", 320000, f"{Cn}は今どこにいる？", P3, allplaces, {"person": Cn})
    addqa("location_delayed_after", 400000, f"{Cn}は今どこにいる？", P1, allplaces, {"person": Cn})
    addqa("location_initial_A", 125000, f"{A}が最初にいた場所は？", P1, allplaces, {"person": A})
    addqa("possession_owner_current", 200000, f"今{O1}を持っているのは誰？", Bn, allnames, {"object": O1})
    addqa("possession_initial", 200000, f"最初に{O1}を持っていたのは誰？", A, allnames, {"object": O1})
    addqa("possession_object_current_C", 200000, f"今{Cn}が持っているのは何？", O2, allobj, {"person": Cn})
    addqa("emotion_current", 200000, f"{A}の今の気分は？", E2, allev, {"person": A})
    addqa("causal", 100000, f"なぜ{A}は{P2}へ向かった？", cause1, allcause, {"person": A})
    addqa("order_earlier", 100000, f"「{o1['text']}」と「{o2['text']}」のどちらが先に起きた？", o1["text"], [o1["text"], o2["text"], ce["text"], fo["text"]], {"mode": "earlier"})
    addqa("order_later", 100000, f"「{o1['text']}」と「{o2['text']}」のどちらが後に起きた？", o2["text"], [o1["text"], o2["text"], ce["text"], fo["text"]], {"mode": "later"})
    addqa("trust_confirmation", 150000, f"信頼できる「{t1}」の内容は？", true_place, allplaces + P["extra_vals"] + P["places"], {"topic": t1})
    addqa("trust_retracted", 300000, f"信頼できる「{t3}」の内容は？", right_val, allres, {"topic": t3})
    addqa("prediction_initial_220", 220000, f"{A}が最初に予想したのは？", pred1_text, [pred1_text, pred2_text, f"{A}が{P1}へ行く", f"{Bn}が{O2}を見つける"], {"person": A})
    addqa("prediction_latest_after", 300000, f"{A}の最新の予想は？", pred2_text, [pred1_text, pred2_text, f"{A}が{P1}へ行く", f"{Bn}が{O2}を見つける"], {"person": A})
    addqa("prediction_initial_after", 300000, f"{A}が最初に予想したのは？", pred1_text, [pred1_text, pred2_text, f"{A}が{P1}へ行く", f"{Bn}が{O2}を見つける"], {"person": A})
    addqa("foreshadow_outcome", 300000, f"「{hint}」はどう回収された？", outcome, P["outcomes"], {"hint": hint})
    addqa("issue_open_before", 150000, "未解決の問題は？", issue1, allissues, {})
    addqa("issue_resolved", 300000, f"「{issue1}」はどう解決された？", resolution1, allres, {"issue": issue1})
    return {"scenario_id": f"{split}{si}", "split": split, "events": ev, "qas": qas}

# ---------------- shared tools ----------------
def visible(ev, now, cap): return [e for e in sorted(ev, key=lambda x: (x["media_ms"], x["id"])) if e["available_ms"] <= now and e["media_ms"] <= cap]
def superseded_ids(vis): return {e["supersedes_event_id"] for e in vis if e.get("supersedes_event_id")}
def is_sup(e, sup): return e["id"] in sup
def is_exp(e, now): return e.get("expires_at") is not None and now > int(e["expires_at"])
def tok_doc(text): return terms(text or "")

class BM25:
    def __init__(self, docs):
        self.docs = docs; self.N = max(1, len(docs)); self.avg = float(np.mean([len(d) for d in docs])) if docs else 1.0
        self.df = defaultdict(int); self.tf = []
        for d in docs:
            c = defaultdict(int)
            for t in d: c[t] += 1
            self.tf.append(c)
            for t in c: self.df[t] += 1
    def score(self, qt, i, k1=1.2, b=0.75):
        tf = self.tf[i]; dl = sum(tf.values()) or 1; s = 0.0
        for t in set(qt):
            if t not in tf: continue
            idf = math.log(1 + (self.N - self.df[t] + 0.5) / (self.df[t] + 0.5)); s += idf * (tf[t] * (k1 + 1)) / (tf[t] + k1 * (1 - b + b * dl / self.avg))
        return s
    def best(self, qt):
        if not self.docs: return 0.0
        return max(self.score(qt, i) for i in range(self.N))

def option_match(ans, options):
    if ans is None: return 0
    for i, o in enumerate(options):
        if o == ans: return i
    sa = set(terms(str(ans))); best = (0, -1)
    for i, o in enumerate(options):
        ov = len(sa & set(terms(o))) / max(1, len(sa | set(terms(o))))
        if ov > best[0]: best = (ov, i)
    return best[1]

def find_quoted(q):
    return re.findall(r"「([^」]+)」", q)

def answer_rule(ev, qa):
    now, cap, q = qa["now_ms"], qa["cap_ms"], qa["question"]; vis = visible(ev, now, cap); sup = superseded_ids(vis); opts = qa["options"]
    def valid(e, hist=False):
        if e.get("state") in ("retracted",): return False
        if not hist:
            if is_exp(e, now) or is_sup(e, sup): return False
        return True
    quoted = find_quoted(q)
    def person_in_q():
        for nm in set([a.split(":")[-1] for e in ev for a in e.get("entity_ids", [])]) | {e["attrs"].get("person") for e in ev if isinstance(e.get("attrs"), dict) and e["attrs"].get("person")}:
            if nm and nm in q: return nm
        return None
    # order
    if "どちらが先" in q or "どちらが後" in q:
        if len(quoted) >= 2:
            def find_event(txt):
                cand = [e for e in vis if e["text"] == txt or txt in e["text"] or e["text"] in txt]
                return min(cand, key=lambda e: e["media_ms"]) if cand else None
            a, b = find_event(quoted[0]), find_event(quoted[1])
            if a and b:
                early = a if a["media_ms"] <= b["media_ms"] else b; late = b if early is a else a
                return (early if "どちらが先" in q else late)["text"]
        return None
    if "最初にいた場所" in q:
        p = person_in_q(); cand = [e for e in vis if e.get("event_type") == "location" and e["attrs"].get("person") == p and e.get("state") != "retracted"]
        return min(cand, key=lambda e: e["media_ms"])["attrs"]["place"] if cand else None
    if "今どこ" in q:
        p = person_in_q(); cand = [e for e in vis if e.get("event_type") == "location" and e["attrs"].get("person") == p and valid(e)]
        if not cand: return None
        best = sorted(cand, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]; return best["attrs"]["place"]
    m = re.search(r"今(.+?)を持っているのは誰", q)
    if m:
        obj = m.group(1); cand = [e for e in vis if e.get("event_type") == "possession" and e["attrs"].get("object") == obj and valid(e)]
        return sorted(cand, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]["attrs"]["owner"] if cand else None
    m = re.search(r"最初に(.+?)を持っていたのは誰", q)
    if m:
        obj = m.group(1); cand = [e for e in vis if e.get("event_type") == "possession" and e["attrs"].get("object") == obj and e.get("state") != "retracted"]
        return min(cand, key=lambda e: e["media_ms"])["attrs"]["owner"] if cand else None
    m = re.search(r"今(.+?)が持っているのは何", q)
    if m:
        p = m.group(1); cand = [e for e in vis if e.get("event_type") == "possession" and e["attrs"].get("owner") == p and valid(e)]
        return sorted(cand, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]["attrs"]["object"] if cand else None
    if "今の気分" in q:
        p = person_in_q(); cand = [e for e in vis if e.get("event_type") == "emotion" and e["attrs"].get("person") == p and valid(e)]
        return sorted(cand, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]["attrs"]["emotion"] if cand else None
    m = re.search(r"なぜ(.+?)は(.+?)へ向かった", q)
    if m:
        p, pl = m.group(1), m.group(2); cand = [e for e in vis if e.get("event_type") == "causal_goal" and e["attrs"].get("person") == p and e["attrs"].get("place") == pl]
        return cand[0]["attrs"]["cause"] if cand else None
    m = re.search(r"信頼できる「?(.+?)」?の(?:内容|値)は？", q)
    if m:
        topic = m.group(1); cand = [e for e in vis if isinstance(e.get("attrs"), dict) and e["attrs"].get("topic") == topic and e.get("state") == "observed" and valid(e) and e.get("confidence", 1.0) >= 0.5]
        if not cand: return None
        best = sorted(cand, key=lambda e: (e["available_ms"], e.get("confidence", 0.0)))[-1]; return best["attrs"]["value"]
    if "最初に予想" in q or "最新の予想" in q:
        p = person_in_q(); cand = [e for e in vis if e.get("event_type") == "prediction" and e["attrs"].get("person") == p and e.get("state") != "retracted"]
        if not cand: return None
        best = min(cand, key=lambda e: e["media_ms"]) if "最初に予想" in q else sorted(cand, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]
        return best["attrs"]["prediction"]
    if "どう回収" in q and quoted:
        hint = quoted[0]; cand = [e for e in vis if e.get("event_type") == "outcome" and e["attrs"].get("hint") == hint]
        return cand[0]["attrs"]["outcome"] if cand else None
    if "未解決の問題" in q:
        issues = [e for e in vis if e.get("event_type") == "issue" and e.get("state") != "retracted"]
        closed = {e["attrs"].get("resolves") for e in vis if e.get("event_type") == "resolution"}
        opens = [e for e in issues if e["attrs"].get("issue") not in closed]
        return sorted(opens, key=lambda e: (e["available_ms"], e["media_ms"]))[-1]["attrs"]["issue"] if opens else None
    if "どう解決" in q and quoted:
        issue = quoted[0]; cand = [e for e in vis if e.get("event_type") == "resolution" and e["attrs"].get("resolves") == issue]
        return cand[0]["attrs"]["resolution"] if cand else None
    return None

def answer_bm25(ev, qa):
    vis = visible(ev, qa["now_ms"], qa["cap_ms"]); docs = [tok_doc(e["text"]) for e in vis]; bm = BM25(docs)
    best = (-1, 0)
    for i, o in enumerate(qa["options"]):
        sc = bm.best(tok_doc(qa["question"]) + tok_doc(o))
        if sc > best[0]: best = (sc, i)
    return best[1]

def answer_semantic(ev, qa, vectorizer=None):
    vis = visible(ev, qa["now_ms"], qa["cap_ms"]); docs = [e["text"] for e in vis] + [qa["question"] + " " + o for o in qa["options"]]
    vec = vectorizer.fit_transform(docs); E = vec[:len(vis)]; O = vec[len(vis):]
    sim = (O @ E.T).toarray(); scores = sim.max(axis=1) if len(vis) else np.zeros(len(qa["options"])); return int(scores.argmax())

def answer_temporal_retrieval(ev, qa):
    now, cap, q = qa["now_ms"], qa["cap_ms"], qa["question"]; vis = visible(ev, now, cap); sup = superseded_ids(vis); hist = bool(re.search(r"最初|以前|変更前|前の|元の|持っていた", q))
    keep = [e for e in vis if e.get("state") != "retracted" and (hist or (not is_exp(e, now) and not is_sup(e, sup)))]
    if not keep: keep = vis
    docs = [tok_doc(e["text"]) for e in keep]; bm = BM25(docs); best = (-1, 0)
    for i, o in enumerate(qa["options"]):
        qt = tok_doc(q) + tok_doc(o); sc = 0.0
        for j, e in enumerate(keep):
            rec = 0.9 + 0.1 * math.exp(-max(0, now - e["available_ms"]) / 100000.0)
            sc = max(sc, bm.score(qt, j) * (0.5 + e.get("confidence", 0.9)) * rec)
        if sc > best[0]: best = (sc, i)
    return best[1]

def run_perception_solvers(scenarios, vectorizer_factory):
    res = {}
    for name in ["bm25_flat", "semantic_embedding", "temporal_retrieval", "structured_state_rules"]:
        pay = []; by_q = defaultdict(list)
        for sc in scenarios:
            for qa in sc["qas"]:
                if name == "bm25_flat": pred = answer_bm25(sc["events"], qa); ok = (pred == qa["gold_index"])
                elif name == "temporal_retrieval": pred = answer_temporal_retrieval(sc["events"], qa); ok = (pred == qa["gold_index"])
                elif name == "semantic_embedding":
                    from sklearn.feature_extraction.text import TfidfVectorizer
                    pred = answer_semantic(sc["events"], qa, TfidfVectorizer(analyzer="char_wb", ngram_range=(2, 3), min_df=1)); ok = (pred == qa["gold_index"])
                else:
                    ans = answer_rule(sc["events"], qa); pred = option_match(ans, qa["options"]); ok = (pred == qa["gold_index"])
                pay.append(1.0 if ok else 0.0); by_q[qa["qtype"]].append(1.0 if ok else 0.0)
        res[name] = {"accuracy": round(float(np.mean(pay)), 4), "n": len(pay), "by_qtype": {k: round(float(np.mean(v)), 4) for k, v in sorted(by_q.items())}}
    return res

# ---------------- neural readers (GRU / Temporal Transformer) ----------------
HASH_DIM = 128
def hash_vec(tokens, dim=HASH_DIM):
    v = np.zeros(dim, dtype=np.float32)
    for t in tokens:
        h = int(hashlib.md5(t.encode("utf-8")).hexdigest()[:8], 16); v[h % dim] += 1.0
    n = float(np.linalg.norm(v)); return v / n if n > 0 else v
def event_feature(e, now, sup):
    toks = tok_doc(e["text"]) + [e.get("event_type", "")] + [str(v) for v in (e.get("attrs") or {}).values()]
    h = hash_vec(toks, HASH_DIM); meta = np.array([1.0, float(e.get("confidence", 0.9)), float(is_exp(e, now)), float(is_sup(e, sup)), float(min(1.0, max(0.0, (now - e["available_ms"]) / 300000.0))), 1.0 if e.get("state") == "uncertain" else 0.0, 1.0 if e.get("state") == "retracted" else 0.0, 1.0 if e.get("supersedes_event_id") else 0.0], dtype=np.float32)
    return np.concatenate([h, meta]).astype(np.float32)
EV_DIM = HASH_DIM + 8
def encode_examples(scenarios, max_events=64):
    X_ev = []; X_qo = []; Y = []; META = []
    for sc in scenarios:
        for qa in sc["qas"]:
            ev = visible(sc["events"], qa["now_ms"], qa["cap_ms"])[-max_events:]; sup = superseded_ids(ev)
            feats = np.stack([event_feature(e, qa["now_ms"], sup) for e in ev]) if ev else np.zeros((1, EV_DIM), dtype=np.float32)
            qo = np.stack([hash_vec(tok_doc(qa["question"]) + tok_doc(o), HASH_DIM) for o in qa["options"]])
            X_ev.append(feats); X_qo.append(qo); Y.append(qa["gold_index"]); META.append({"qid": qa["qid"], "qtype": qa["qtype"]})
    return X_ev, np.stack(X_qo), np.array(Y, dtype=np.int64), META
class GRUReader(nn.Module):
    def __init__(self, ev_dim=EV_DIM, hid=64):
        super().__init__(); self.ev = nn.Linear(ev_dim, hid); self.gru = nn.GRU(hid, hid, batch_first=True); self.qo = nn.Linear(HASH_DIM, hid); self.out = nn.Sequential(nn.Linear(hid * 2, 64), nn.ReLU(), nn.Linear(64, 1))
    def forward(self, ev, qo):
        h, _ = self.gru(F.relu(self.ev(ev))); s = []
        for k in range(qo.shape[1]):
            q = F.relu(self.qo(qo[:, k])); att = torch.softmax((h * q[:, None, :]).sum(-1) / (h.shape[-1] ** 0.5), -1); ctx = (att[:, :, None] * h).sum(1); s.append(self.out(torch.cat([ctx, q], 1)))
        return torch.cat(s, 1)
class TransformerReader(nn.Module):
    def __init__(self, ev_dim=EV_DIM, d=64, nhead=4, layers=2):
        super().__init__(); self.ev = nn.Linear(ev_dim, d); self.pos = nn.Parameter(torch.zeros(1, 64, d)); self.enc = nn.TransformerEncoder(nn.TransformerEncoderLayer(d, nhead, 128, dropout=0.1, batch_first=True, norm_first=False), layers); self.qo = nn.Linear(HASH_DIM, d); self.out = nn.Sequential(nn.Linear(d * 2, 64), nn.ReLU(), nn.Linear(64, 1))
    def forward(self, ev, qo):
        x = self.ev(ev); T = x.shape[1]; x = self.enc(x + self.pos[:, :T]); s = []
        for k in range(qo.shape[1]):
            q = F.relu(self.qo(qo[:, k])); att = torch.softmax((x * q[:, None, :]).sum(-1) / (x.shape[-1] ** 0.5), -1); ctx = (att[:, :, None] * x).sum(1); s.append(self.out(torch.cat([ctx, q], 1)))
        return torch.cat(s, 1)
def pad_batch(xs, dim=EV_DIM):
    B = len(xs); T = max(x.shape[0] for x in xs); out = np.zeros((B, T, dim), dtype=np.float32); mask = np.zeros((B, T), dtype=np.float32)
    for i, x in enumerate(xs): out[i, :len(x)] = x; mask[i, :len(x)] = 1.0
    return torch.tensor(out), torch.tensor(mask)
def train_reader(model_cls, tr, te, epochs=45, lr=2e-3, seed=0, name="gru"):
    torch.manual_seed(seed); np.random.seed(seed); model = model_cls(); opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4); X_ev, X_qo, Y, _ = tr; curve = []; t0 = time.time()
    for ep in range(epochs):
        model.train(); perm = np.random.permutation(len(Y)); losses = []; accs = []
        for i in range(0, len(perm), 32):
            idx = perm[i:i + 32]; ev, mask = pad_batch([X_ev[j] for j in idx]); qo = torch.tensor(X_qo[idx]); y = torch.tensor(Y[idx])
            logits = model(ev, qo); loss = F.cross_entropy(logits, y); opt.zero_grad(); loss.backward(); opt.step(); losses.append(float(loss.item())); accs.append(float((logits.argmax(1) == y).float().mean()))
        curve.append({"epoch": ep + 1, "loss": round(float(np.mean(losses)), 4), "train_acc": round(float(np.mean(accs)), 4)})
    model.eval(); preds = []; all_y = []; qtypes = []
    with torch.no_grad():
        X_ev, X_qo, Y, META = te
        for i in range(len(Y)):
            ev, _ = pad_batch([X_ev[i]]); logits = model(ev, torch.tensor(X_qo[i:i + 1])); preds.append(int(logits.argmax(1).item())); all_y.append(int(Y[i])); qtypes.append(META[i]["qtype"])
    acc = float(np.mean(np.array(preds) == np.array(all_y))); by_q = defaultdict(list)
    for p, y, q in zip(preds, all_y, qtypes): by_q[q].append(float(p == y))
    torch.save({"state_dict": model.state_dict(), "name": name}, W / f"s7_world_{name}.pt")
    return {"accuracy": round(acc, 4), "n": len(preds), "by_qtype": {k: round(float(np.mean(v)), 4) for k, v in sorted(by_q.items())}, "train_seconds": round(time.time() - t0, 1), "params": int(sum(p.numel() for p in model.parameters())), "curve_tail": curve[-3:]}

def main():
    out = {"note": "Templated structured temporal-narrative benchmark (synthetic semantic facts; QA labels from generator ground truth, never from model answers); dev and test have separate seeds/entity pools. NOT human-annotated real-film facts. All solvers see only events with available_ms<=now_ms and media_ms<=cap_ms.",
           "n_scenarios_per_split": {"dev": 30, "test": 12}, "dev": {}, "test": {}, "future_leak_check": {}, "model_specs": {"gru": "event hashing 96 + 8 meta -> Linear 64 -> GRU(64); question+option hashing 96 -> 64; MLP scorer", "temporal_transformer": "Linear 64 + learned positional embedding(64) -> 2-layer TransformerEncoder (d=64, 4 heads, ffn 128) -> mean pool + q/opt -> MLP"}}
    splits = {}
    for split in ["dev", "test"]:
        nsc = 30 if split == "dev" else 12
        scs = [build_scenario(split, i) for i in range(nsc)]; splits[split] = scs
        out[split]["n_events_mean"] = round(float(np.mean([len(s["events"]) for s in scs])), 1); out[split]["n_qas"] = int(sum(len(s["qas"]) for s in scs))
        out[split]["qtypes"] = sorted({q["qtype"] for s in scs for q in s["qas"]})
    # verify no future leak in inputs
    leak = 0; total = 0
    for split in ["dev", "test"]:
        for sc in splits[split]:
            for qa in sc["qas"]:
                total += 1
                ev = visible(sc["events"], qa["now_ms"], qa["cap_ms"])
                leak += sum(1 for e in ev if e["available_ms"] > qa["now_ms"] or e["media_ms"] > qa["cap_ms"])
    out["future_leak_check"] = {"qas": total, "visible_events_violating_time_constraint": leak, "solvers_use_visible_only": True}
    for split in ["dev", "test"]:
        out[split]["perception_solvers"] = run_perception_solvers(splits[split], None); print(split, "solvers", {k: v["accuracy"] for k, v in out[split]["perception_solvers"].items()})
    tr = encode_examples(splits["dev"]); te = encode_examples(splits["test"])
    for name, cls in [("gru", GRUReader), ("temporal_transformer", TransformerReader)]:
        try:
            r = train_reader(cls, tr, te, epochs=70, seed=0, name=name); out["test"][name] = r; print(name, "test", r["accuracy"])
        except Exception as e:
            import traceback; print("reader error", name, repr(e), traceback.format_exc()[-500:]); out["test"][name] = {"error": repr(e)}
    dev_gru = train_reader(GRUReader, tr, tr, epochs=45, seed=1, name="gru_devcheck") if False else None
    # save QA jsonl (compact; events shared per scenario saved once as scenarios json)
    qa_lines = []
    for split in ["dev", "test"]:
        for sc in splits[split]:
            for qa in sc["qas"]:
                qa_lines.append(json.dumps({"scenario_id": sc["scenario_id"], "split": split, "qid": qa["qid"], "qtype": qa["qtype"], "now_ms": qa["now_ms"], "cap_ms": qa["cap_ms"], "question": qa["question"], "options": qa["options"], "gold_index": qa["gold_index"], "gold_answer": qa["gold_answer"]}, ensure_ascii=False))
    (R / "world_model_s7_qa.jsonl").write_text("\n".join(qa_lines) + "\n", encoding="utf-8")
    (R / "world_model_s7_scenarios.json").write_text(json.dumps({split: splits[split] for split in splits}, ensure_ascii=False), encoding="utf-8")
    # summary table
    out["summary_test"] = {k: (v["accuracy"] if isinstance(v, dict) and "accuracy" in v else None) for k, v in {**out["test"]["perception_solvers"], **{n: out["test"].get(n, {}) for n in ["gru", "temporal_transformer"]}}.items()}
    out["summary_dev"] = {k: v["accuracy"] for k, v in out["dev"]["perception_solvers"].items()}
    (R / "world_model_s7.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("TEST SUMMARY", json.dumps(out["summary_test"], ensure_ascii=False)); print("DEV SUMMARY", json.dumps(out["summary_dev"], ensure_ascii=False))
    print("future_leak", out["future_leak_check"])

if __name__ == "__main__":
    main()
