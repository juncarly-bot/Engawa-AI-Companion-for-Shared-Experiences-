"""Stage-3 independent-evaluation submission predictor.
Implements the public protocol: one independent query, receives only visible events
(id, available_ms, media_ms, modality, text). Pure Python stdlib; no file/network access,
no logging of inputs, no state carried across queries. Returns (short answer or None, ids<=6).
"""
import base64, math, re, unicodedata

STOP = {"こと", "もの", "ため", "よう", "のこ", "とは", "です", "ます", "した", "して", "する", "いる", "ある", "ない"}
QUESTION = ("何", "なに", "誰", "だれ", "どこ", "いつ", "なぜ", "どう", "どちら", "どれ", "どの", "ですか", "でしょうか", "？", "?")


def norm(s):
    return unicodedata.normalize("NFKC", s or "").lower()


def terms(raw):
    """CJK character bigrams + latin/digit words."""
    out = []
    text = norm(raw)
    latin = []
    cjk = []

    def fl_latin():
        if latin:
            out.append("".join(latin)); latin.clear()

    def fl_cjk():
        if cjk:
            s = "".join(cjk)
            if len(s) == 1:
                out.append(s)
            for i in range(len(s) - 1):
                out.append(s[i:i + 2])
            cjk.clear()

    for ch in text:
        o = ord(ch)
        east = (0x4E00 <= o <= 0x9FFF or 0x3400 <= o <= 0x4DBF or 0x3040 <= o <= 0x30FF or 0xAC00 <= o <= 0xD7AF or o == 0x30FC)
        if east:
            fl_latin(); cjk.append(ch)
        elif ch.isalnum():
            fl_cjk(); latin.append(ch)
        else:
            fl_latin(); fl_cjk()
    fl_latin(); fl_cjk()
    return out


def relevance(q, d):
    a, b = set(terms(q)) - STOP, set(terms(d))
    return len(a & b)


def infer_intent(q):
    if re.search(r"ユーザー|エンガワ|engawa|感想|意見|好き|印象", q, re.I): return "opinion"
    if re.search(r"予想|予測|見込み|どうなると思", q): return "prediction"
    if re.search(r"実際|本当|結局|結果|判明|事実", q): return "fact"
    if re.search(r"なぜ|目的|理由|原因|何のため|ために|どうして", q): return "causal"
    if re.search(r"伏線|回収|予告", q): return "foreshadow"
    if re.search(r"どちらが先|どちらが後|先に起きた|後に起きた|最初に|最後に", q): return "order"
    return "general"


def infer_kind(text):
    t = text or ""
    if t.startswith("【予想】"): return "prediction"
    if t.startswith("【結果】") or "目標" in t[:6]: return "fact"
    if t.startswith("目標"): return "fact"
    if re.search(r"ユーザー|Engawa|エンガワ", t): return "opinion"
    if t.startswith("【映像") or t.startswith("【音声"): return "av"
    return "event"


def short_answer(q, text):
    t = re.sub(r"^(?:【[^】]*】|目標\s*[:：]?|ユーザーは|Engawaは|エンガワは)\s*", "", text or "").strip()
    if not t: return None
    # split into clauses and choose the one with highest query overlap
    parts = [p.strip() for p in re.split(r"[。！？!?;\n]", t) if p.strip()]
    if not parts: return t[:80]
    best = max(parts, key=lambda p: (relevance(q, p), -len(p)))
    if len(best) > 90:
        best = best[:90].rstrip() + "…"
    return best or None


def _bm25_scores(q, events, k1=1.2, b=0.75):
    qterms = list(dict.fromkeys(set(terms(q)) - STOP))
    docs = {}
    df = {}
    total_len = 0
    for e in events:
        tf = {}
        for w in terms(e.get("text", "")):
            tf[w] = tf.get(w, 0) + 1
        docs[e["id"]] = (tf, sum(tf.values()))
        total_len += sum(tf.values())
        for w in qterms:
            if w in tf: df[w] = df.get(w, 0) + 1
    n = max(1, len(events))
    avg = total_len / n if total_len else 1.0
    out = {}
    for e in events:
        tf, dl = docs[e["id"]]
        s = 0.0
        for w in qterms:
            f = tf.get(w, 0)
            if f:
                idf = math.log(1 + (n - df.get(w, 0) + 0.5) / (df.get(w, 0) + 0.5))
                s += idf * f * (k1 + 1) / (f + k1 * (1 - b + b * dl / max(1e-9, avg)))
        if s > 0: out[e["id"]] = s
    return out


def _active_events(x):
    now = x.get("now_ms", 0); cap = x.get("cap_ms", 0)
    vis = [e for e in x.get("events", []) if e.get("available_ms", 0) <= now and e.get("media_ms", 0) <= cap]
    vis.sort(key=lambda e: (e.get("available_ms", 0), e.get("id", "")))
    return vis


def _order_answer(q, events):
    spans = re.findall(r"[「『\"]([^」』\"]+)[」』\"]", q)
    if len(spans) < 2:
        return None, []
    picked = []
    for sp in spans[:2]:
        sc = _bm25_scores(sp, events)
        if not sc:
            # fallback: character overlap similarity for short Japanese fragments
            qc = {c for c in norm(sp) if c not in "のをにはがとはもでへや、。？?！! "}
            sc = {}
            for e in events:
                tc = set(norm(e.get("text", "")))
                ov = len(qc & tc)
                if ov: sc[e["id"]] = float(ov)
        if not sc: return None, []
        best = min(sc, key=lambda i: (-sc[i], i))
        picked.append((best, sc[best]))
    if picked[0][0] == picked[1][0]: return None, []
    a = next(e for e in events if e["id"] == picked[0][0]); b = next(e for e in events if e["id"] == picked[1][0])
    early, late = (a, b) if a.get("media_ms", 0) <= b.get("media_ms", 0) else (b, a)
    want_late = bool(re.search(r"後に起きた|どちらが後|最後に起きた|直後", q))
    ans = late if want_late else early
    return ("後" if want_late else "先"), [ans["id"]]


def predict(x):
    q = x.get("text", "")
    events = _active_events(x)
    if not events:
        return None, []
    intent = infer_intent(q)
    text_events = [e for e in events if e.get("modality") == "text" and e.get("text")]
    if intent == "order":
        ans, ids = _order_answer(q, text_events)
        if ids or ans: return ans, ids[:6]
    # text evidence only (binary png/wav modalities are not decoded by this lightweight submission)
    pool = text_events
    if not pool:
        return None, []
    # type filtering inferred from text markers
    if intent == "fact":
        f = [e for e in pool if infer_kind(e.get("text", "")) != "prediction"]
        if f: pool = f
    elif intent == "prediction":
        f = [e for e in pool if infer_kind(e.get("text", "")) == "prediction"]
        if f: pool = f
    elif intent == "opinion":
        q_user = "ユーザー" in q
        f = [e for e in pool if infer_kind(e.get("text", "")) == "opinion" and (("ユーザー" in e.get("text", "")) == q_user)]
        if f: pool = f
    scores = _bm25_scores(q, pool)
    if not scores:
        # character-overlap fallback for short queries (e.g. 壁の色 -> 白い壁)
        qc = {c for c in norm(q) if c not in "のをにはがとはもでへや、。？?！! " and c not in "何誰どこいつなぜどう"}
        for e in pool:
            tc = set(norm(e.get("text", "")))
            ov = len(qc & tc)
            if ov:
                scores[e["id"]] = float(ov)
        if not scores:
            return None, []
    # causal / foreshadow helpers: if top record has explicit cause marker, keep causal text near top
    def recency_boost(e):
        dt = max(0.0, (x.get("now_ms", 0) - e.get("available_ms", 0)) / 1000.0)
        return 0.05 * math.pow(2.0, -dt / 600.0)
    ranked = sorted(scores.items(), key=lambda kv: (-(kv[1] + recency_boost(next(e for e in pool if e["id"] == kv[0]))), kv[0]))
    ids = [rid for rid, _ in ranked[:6]]
    top = next(e for e in pool if e["id"] == ids[0])
    answer = short_answer(q, top.get("text", ""))
    return answer, ids
