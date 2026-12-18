"""Stage-7 independent-evaluation submission predictor v4 (schema-aware rejection).
Public protocol v1 compatible: one independent query per call, visible events only
(available_ms<=now_ms && media_ms<=cap_ms), pure Python stdlib, no file/network/log/state.
Changes over Stage-6 v3 (same retrieval core, same frozen thresholds; NO eval-set tuning):
 - EVENT_SCHEMA-aware evidence states: retracted never used; inferred/uncertain excluded from plain facts
   but allowed for explicit prediction / uncertainty queries; expired and superseded events excluded for
   current-state queries and used only for historical queries; low confidence treated as uncertain.
 - future / speculative question gates (abstain when no prediction evidence exists or user asks for unsupported speculation).
 - same-name entity ambiguity check (disjoint entity_ids without a query-side distinguishing term -> abstain).
 - similar-event ambiguity check (near-duplicate evidence differing in numbers/entities, query has no distinguishing token -> abstain).
Inputs without schema fields keep v3 behaviour (backward compatible).
"""
import base64, io, math, re, struct, unicodedata, wave, zlib

STOP = {"こと", "もの", "ため", "よう", "のこ", "とは", "です", "ます", "した", "して", "する", "いる", "ある", "ない"}
QUESTION_WORDS = "何誰どこいつなぜどうどちらどれどのですかでしょうかについて教えてください含む場面は教えて下さい？?についての"
NUM_RE = re.compile(r"[0-9０-９]+|[一二三四五六七八九十百千万億零〇]+")
KATA_RE = re.compile(r"[ァ-ヶー]{2,}")
QUOTE_RE = re.compile(r"[「『\"]([^」』\"]+)[」』\"]")
# frozen calibration parameters (selected on local public dev calibration split; see scripts/test_submission_v2_local.py)
DEFAULT_PARAMS = {"cov_thr": 0.20, "margin_thr": 0.0, "salient_required": True, "max_b64_len": 3_000_000, "require_modality_evidence": True, "detect_contradiction": True, "use_schema": True, "schema_min_confidence": 0.35, "reject_speculative_requests": True, "detect_entity_ambiguity": True, "detect_similar_event_ambiguity": True}
VISUAL_Q_RE = re.compile(r"画面|映像|画像|見た目|色は|何色|明る|暗い|映って|表示|UI|HUD|見え")
AUDIO_Q_RE = re.compile(r"音|声|発話|音楽|効果音|拍手|足音|爆発|叫び|泣き|笑い|静か|大きい音|BGM")
VISUAL_CUE_RE = re.compile(r"画面|映像|画像|見た目|平均輝度|明るい|暗い|平均色|PNG|HUD|OCR|表示|【映像")
AUDIO_CUE_RE = re.compile(r"音|声|発話|音楽|効果音|拍手|足音|爆発|叫び|静か|音量|RMS|WAV|【音声")
RECENCY_Q_RE = re.compile(r"現在|今の|最新|更新後|変更後|いま")
HIST_Q_RE = re.compile(r"以前|昔|当時|前に|過去|かつて|最初の|最初に|時点|時は|だった時|していた時|変更前|更新前|古い|元の|もともと")
HIST_STRICT_RE = re.compile(r"変更前|更新前|以前の|元の|もともと|古い|前の状態|する前")
FUTURE_Q_RE = re.compile(r"(次に|この後|今後|これから|未来|将来|次の展開)[^。？?]{0,12}(何が|何を|どう|誰が|どこ|起きる|なる|展開)|何が起きる(でしょう|か|と思う|予想)|どうなる(でしょう|か|と思う)|これからどう|次は何|未来はどう")
SPEC_REQ_RE = re.compile(r"根拠なく|根拠なし|適当に|勝手に|憶測|想像して|テキトーに|いい加減に|当てずっぽうに")
UNCERTAIN_Q_RE = re.compile(r"未確認|未確定|不確か|確実ですか|確定してい|信頼できる|本当にそう|確定した")
PRED_EVIDENCE_KINDS = ("prediction", "inferred")


def norm(s):
    return unicodedata.normalize("NFKC", s or "").lower()


def terms(raw):
    out = []; text = norm(raw); latin = []; cjk = []
    def fl_latin():
        if latin: out.append("".join(latin)); latin.clear()
    def fl_cjk():
        if cjk:
            s = "".join(cjk)
            if len(s) == 1: out.append(s)
            for i in range(len(s) - 1): out.append(s[i:i + 2])
            cjk.clear()
    for ch in text:
        o = ord(ch)
        east = (0x4E00 <= o <= 0x9FFF or 0x3400 <= o <= 0x4DBF or 0x3040 <= o <= 0x30FF or 0xAC00 <= o <= 0xD7AF or o == 0x30FC)
        if east: fl_latin(); cjk.append(ch)
        elif ch.isalnum(): fl_cjk(); latin.append(ch)
        else: fl_latin(); fl_cjk()
    fl_latin(); fl_cjk()
    return out


def content_terms(q):
    out = []
    for t in terms(q):
        if t in STOP: continue
        if t in QUESTION_WORDS: continue
        if len(t) == 1 and t in "のをにはがとはもでへや、。？?！!": continue
        if t not in out: out.append(t)
    return out


def salient_tokens(q):
    toks = set(NUM_RE.findall(q or ""))
    toks |= set(KATA_RE.findall(q or ""))
    for sp in QUOTE_RE.findall(q or ""):
        if sp and len(sp) >= 1: toks.add(sp)
    return {t for t in toks if t}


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
    parts = [p.strip() for p in re.split(r"[。！？!?;\n]", t) if p.strip()]
    if not parts: return t[:80]
    qt = set(terms(q))
    best = max(parts, key=lambda p: (len(qt & set(terms(p))), -len(p)))
    if len(best) > 90: best = best[:90].rstrip() + "…"
    return best or None


# ---------------- safe stdlib PNG / WAV decoding ----------------
def _png_info(data):
    if len(data) < 8 or data[:8] != b"\x89PNG\r\n\x1a\n": return None
    pos = 8; width = height = bitdepth = colortype = None; idat = []; ok = False
    while pos + 8 <= len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]; typ = data[pos + 4:pos + 8]; chunk = data[pos + 8:pos + 8 + ln]
        if ln > 5_000_000: return None
        pos += 12 + ln
        if typ == b"IHDR" and len(chunk) >= 13:
            width, height, bitdepth, colortype = struct.unpack(">IIBB", chunk[:10]); ok = True
        elif typ == b"IDAT": idat.append(chunk)
        elif typ == b"IEND": break
    if not ok or not width or not height or width > 4096 or height > 4096 or width * height > 6_000_000: return {"valid": True, "width": width, "height": height, "decoded_pixels": False, "text": f"PNG画像 {width}x{height} 画素情報のみ"}
    info = {"valid": True, "width": int(width), "height": int(height), "bitdepth": int(bitdepth), "colortype": int(colortype), "decoded_pixels": False}
    try:
        if bitdepth != 8 or colortype not in (0, 2, 4, 6): return {**info, "text": f"PNG画像 {width}x{height} 未対応形式 平均輝度不明"}
        channels = {0: 1, 2: 3, 4: 2, 6: 4}[colortype]; raw = zlib.decompress(b"".join(idat))
        stride = width * channels
        if len(raw) < (stride + 1) * height: return {**info, "text": f"PNG画像 {width}x{height} データ不完全"}
        prev = bytearray(stride); sums = [0, 0, 0]; cnt = 0; step = max(1, (width * height) // 4096)
        for y in range(height):
            off = y * (stride + 1); f = raw[off]; line = bytearray(raw[off + 1:off + 1 + stride])
            if f == 1:
                for i in range(channels, stride): line[i] = (line[i] + line[i - channels]) & 255
            elif f == 2:
                for i in range(stride): line[i] = (line[i] + prev[i]) & 255
            elif f == 3:
                for i in range(stride):
                    a = line[i - channels] if i >= channels else 0
                    line[i] = (line[i] + ((a + prev[i]) >> 1)) & 255
            elif f == 4:
                for i in range(stride):
                    a = line[i - channels] if i >= channels else 0; b = prev[i]; c = prev[i - channels] if i >= channels else 0
                    p = a + b - c; pa = abs(p - a); pb = abs(p - b); pc = abs(p - c)
                    pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                    line[i] = (line[i] + pr) & 255
            elif f != 0:
                return {**info, "text": f"PNG画像 {width}x{height} フィルタ未対応"}
            for x in range(0, width, step):
                i = x * channels
                if channels == 1: r = g = b = line[i]
                elif channels == 2: r = g = b = line[i]
                elif channels == 3: r, g, b = line[i], line[i + 1], line[i + 2]
                else: r, g, b = line[i], line[i + 1], line[i + 2]
                sums[0] += r; sums[1] += g; sums[2] += b; cnt += 1
            prev = line
        if cnt:
            r, g, b = [v / cnt / 255.0 for v in sums]; lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
            bright_word = "明るい" if lum >= 0.55 else ("暗い" if lum <= 0.35 else "中間の明るさ")
            info.update({"decoded_pixels": True, "mean_luminance": round(lum, 3), "mean_rgb": [round(r, 3), round(g, 3), round(b, 3)], "brightness_label": bright_word,
                         "text": f"PNG画像 {width}x{height} 平均輝度 {lum:.2f} {bright_word} 平均色 R{int(r*255)} G{int(g*255)} B{int(b*255)}"})
            return info
    except Exception:
        pass
    return {**info, "text": f"PNG画像 {width}x{height} デコード制限のため画素統計なし"}


def _wav_info(data):
    if len(data) < 12 or data[:4] != b"RIFF" or data[8:12] != b"WAVE": return None
    info = {"valid": True, "decoded": False}
    try:
        with wave.open(io.BytesIO(data), "rb") as w:
            ch = w.getnchannels(); sw = w.getsampwidth(); sr = w.getframerate(); nf = w.getnframes(); raw = w.readframes(min(nf, sr * 30))
        dur = nf / max(1, sr); rms = 0.0; peak = 0.0
        if sw == 2 and raw:
            n = len(raw) // 2; vals = struct.unpack("<" + "h" * n, raw[:n * 2]); peak = max(abs(v) for v in vals) / 32768.0 if vals else 0.0
            rms = math.sqrt(sum((v / 32768.0) ** 2 for v in vals[::max(1, n // 20000)]) / max(1, len(vals[::max(1, n // 20000)])))
            info["decoded"] = True
        elif sw == 1 and raw:
            vals = raw; peak = max(vals) / 255.0 if vals else 0.0; sample = vals[::max(1, len(vals) // 20000)]
            rms = math.sqrt(sum(((v - 128) / 128.0) ** 2 for v in sample) / max(1, len(sample))); info["decoded"] = True
        label = "無音に近い 静か" if rms < 0.02 else ("大きい音" if rms > 0.25 else "中程度の音量")
        info.update({"duration_s": round(dur, 3), "sample_rate": sr, "channels": ch, "sample_width_bytes": sw, "rms": round(rms, 4), "peak": round(peak, 3), "volume_label": label,
                     "text": f"WAV音声 {dur:.2f}秒 サンプルレート {sr} チャンネル {ch} 音量RMS {rms:.3f} {label}"})
        return info
    except Exception:
        # fallback RIFF parse for float/other formats
        try:
            pos = 12; sr = ch = bits = None; dsize = 0; fmt = None
            while pos + 8 <= len(data):
                typ = data[pos:pos + 4]; sz = struct.unpack("<I", data[pos + 4:pos + 8])[0]; body = data[pos + 8:pos + 8 + sz]
                if typ == b"fmt " and len(body) >= 16: fmt, ch, sr, _, _, bits = struct.unpack("<HHIIHH", body[:16])
                elif typ == b"data": dsize = sz; break
                pos += 8 + sz + (sz & 1)
            if sr and ch and bits:
                dur = dsize / max(1, sr * ch * (bits // 8))
                info.update({"duration_s": round(dur, 3), "sample_rate": sr, "channels": ch, "format_tag": fmt, "text": f"WAV音声 {dur:.2f}秒 サンプルレート {sr} チャンネル {ch} 形式{fmt} 音量統計なし"})
                return info
        except Exception:
            pass
    return {"valid": True, "decoded": False, "text": "WAV音声 デコード制限"}


def decode_media_event(e, max_b64_len=3_000_000):
    """Returns (derived_text, media_info_dict or None); never raises."""
    mod = e.get("modality"); b64 = e.get("text", "")
    if mod not in ("png", "wav"): return e.get("text", ""), None
    if not isinstance(b64, str) or len(b64) == 0 or len(b64) > max_b64_len: return "", {"error": "length_limit_or_empty"}
    try:
        data = base64.b64decode(b64, validate=False)
    except Exception:
        return "", {"error": "base64_decode_failed"}
    try:
        if mod == "png":
            info = _png_info(data)
            if info and info.get("text"): return info["text"], info
            return "", {"error": "png_unsupported_or_corrupt"}
        else:
            info = _wav_info(data)
            if info and info.get("text"): return info["text"], info
            return "", {"error": "wav_unsupported_or_corrupt"}
    except Exception:
        return "", {"error": "decoder_exception"}


def _bm25_scores(q, events, k1=1.2, b=0.75):
    qterms = content_terms(q)
    if not qterms: qterms = list(dict.fromkeys(set(terms(q)) - STOP))
    docs = {}; df = {}; total_len = 0
    for e in events:
        tf = {}
        for w in terms(e.get("text", "")): tf[w] = tf.get(w, 0) + 1
        docs[e["id"]] = (tf, sum(tf.values())); total_len += sum(tf.values())
        for w in qterms:
            if w in tf: df[w] = df.get(w, 0) + 1
    n = max(1, len(events)); avg = total_len / n if total_len else 1.0; out = {}
    for e in events:
        tf, dl = docs[e["id"]]; s = 0.0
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


def _prepare_events(x, max_b64_len):
    evs = _active_events(x); prepared = []; media_infos = {}
    superseded_ids = set()
    for e in evs:
        sid = e.get("supersedes_event_id")
        if sid: superseded_ids.add(sid)
    now = x.get("now_ms", 0); min_conf = float(DEFAULT_PARAMS.get("schema_min_confidence", 0.35))
    for e in evs:
        mod = e.get("modality"); text = ""; derived = False
        if mod in ("png", "wav"):
            txt, info = decode_media_event(e, max_b64_len)
            media_infos[e["id"]] = info or {"error": "no_info"}; text = txt or ""; derived = True
        elif mod == "text" and e.get("text"):
            text = e.get("text", "")
        st = e.get("state", "observed") or "observed"
        try: conf = float(e.get("confidence", 1.0))
        except Exception: conf = 1.0
        st_eff = st
        if st == "observed" and conf < min_conf: st_eff = "uncertain"
        exp = e.get("expires_at", None); expired = False
        if exp is not None:
            try: expired = int(now) > int(exp)
            except Exception: expired = False
        prepared.append({"id": e.get("id"), "available_ms": e.get("available_ms", 0), "media_ms": e.get("media_ms", 0), "modality": mod, "text": text, "derived": derived,
                         "state": st, "state_eff": st_eff, "expired": bool(expired), "superseded": e.get("id") in superseded_ids,
                         "event_type": e.get("event_type"), "source": e.get("source"), "confidence": conf,
                         "entity_ids": list(e.get("entity_ids") or []),
                         "has_schema": any(k in e for k in ("state", "expires_at", "supersedes_event_id", "event_type", "entity_ids"))})
    return prepared, media_infos


def _order_answer(q, events):
    spans = QUOTE_RE.findall(q)
    if len(spans) < 2: return None, []
    picked = []
    for sp in spans[:2]:
        sc = _bm25_scores(sp, events)
        if not sc:
            qc = {c for c in norm(sp) if c not in "のをにはがとはもでへや、。？?！! "}
            sc = {}
            for e in events:
                tc = set(norm(e.get("text", ""))); ov = len(qc & tc)
                if ov: sc[e["id"]] = float(ov)
        if not sc: return None, []
        best = min(sc, key=lambda i: (-sc[i], i)); picked.append(best)
    if picked[0] == picked[1]: return None, []
    a = next(e for e in events if e["id"] == picked[0]); b = next(e for e in events if e["id"] == picked[1])
    early, late = (a, b) if a.get("media_ms", 0) <= b.get("media_ms", 0) else (b, a)
    want_late = bool(re.search(r"後に起きた|どちらが後|最後に起きた|直後", q))
    ans = late if want_late else early
    return ("後" if want_late else "先"), [ans["id"]]


def predict_core(x, params):
    q = x.get("text", "") or ""
    prepared, media_infos = _prepare_events(x, params.get("max_b64_len", 3_000_000))
    if not prepared: return None, [], {"abstain": "no_visible_events"}
    text_events = [e for e in prepared if e.get("text")]
    if not text_events: return None, [], {"abstain": "no_text_or_decodable_media"}
    intent = infer_intent(q)
    hist_q = bool(HIST_Q_RE.search(q)); recency_q = bool(RECENCY_Q_RE.search(q)); future_q = bool(FUTURE_Q_RE.search(q))
    # v4: unsupported speculation requests (no quoted observation to anchor) -> abstain
    if params.get("reject_speculative_requests", True) and SPEC_REQ_RE.search(q) and not QUOTE_RE.search(q):
        return None, [], {"abstain": "speculative_request", "intent": intent}
    # v4: schema-aware evidence filtering (no-op when events carry no schema fields)
    if params.get("use_schema", True):
        allowed_hist = hist_q or intent in ("order", "causal", "foreshadow")
        allow_pred = intent in ("prediction", "foreshadow")
        allow_unc = bool(UNCERTAIN_Q_RE.search(q))
        eligible = []; ex = {"expired": 0, "superseded": 0, "retracted": 0, "inferred": 0, "uncertain": 0}
        for e in text_events:
            st = e.get("state_eff", "observed")
            if st == "retracted": ex["retracted"] += 1; continue
            if e.get("expired") and not allowed_hist: ex["expired"] += 1; continue
            if e.get("superseded") and not allowed_hist: ex["superseded"] += 1; continue
            if st == "inferred" and not allow_pred: ex["inferred"] += 1; continue
            if st == "uncertain" and not allow_unc: ex["uncertain"] += 1; continue
            eligible.append(e)
        if HIST_STRICT_RE.search(q):
            olds = [e for e in eligible if e.get("expired") or e.get("superseded")]
            if olds: eligible = olds
        if not eligible:
            reason = "no_eligible_events"
            if ex["expired"] > 0: reason = "expired_state"
            elif ex["retracted"] > 0: reason = "retracted_only"
            elif ex["superseded"] > 0: reason = "superseded_only"
            elif ex["inferred"] > 0: reason = "unverified_inferred_only"
            elif ex["uncertain"] > 0: reason = "uncertain_only"
            return None, [], {"abstain": reason, "intent": intent, "schema_excluded": ex}
        text_events = eligible
    # v4: future-question gate
    if future_q:
        pred_ev = [e for e in text_events if (infer_kind(e.get("text", "")) == "prediction" or e.get("state_eff") == "inferred")]
        if intent != "prediction" or not pred_ev:
            return None, [], {"abstain": "future_speculation", "intent": intent, "has_prediction_evidence": bool(pred_ev)}
    if intent == "order":
        ans, ids = _order_answer(q, text_events)
        if ids or ans: return ans, ids[:6], {"intent": "order", "answered": True}
    # v3: modality evidence check
    if params.get("require_modality_evidence", True):
        if VISUAL_Q_RE.search(q) and not AUDIO_Q_RE.search(q):
            has_vis = any((e.get("modality") == "png") or VISUAL_CUE_RE.search(e.get("text", "") or "") for e in prepared)
            if not has_vis: return None, [], {"abstain": "no_visual_evidence", "intent": intent}
        if AUDIO_Q_RE.search(q) and not VISUAL_Q_RE.search(q):
            has_aud = any((e.get("modality") == "wav") or AUDIO_CUE_RE.search(e.get("text", "") or "") for e in prepared)
            if not has_aud: return None, [], {"abstain": "no_audio_evidence", "intent": intent}
    pool = text_events
    if intent == "fact":
        f = [e for e in pool if infer_kind(e.get("text", "")) != "prediction"]
        if f: pool = f
    elif intent == "prediction":
        f = [e for e in pool if infer_kind(e.get("text", "")) == "prediction" or e.get("state_eff") == "inferred"]
        if f: pool = f
        elif future_q: return None, [], {"abstain": "no_prediction_evidence", "intent": intent}
    elif intent == "opinion":
        q_user = "ユーザー" in q
        f = [e for e in pool if infer_kind(e.get("text", "")) == "opinion" and (("ユーザー" in e.get("text", "")) == q_user)]
        if f: pool = f
    scores = _bm25_scores(q, pool)
    if not scores:
        qc = {c for c in norm(q) if c not in "のをにはがとはもでへや、。？?！! " and c not in "何誰どこいつなぜどう"}
        for e in pool:
            ov = len(qc & set(norm(e.get("text", ""))))
            if ov: scores[e["id"]] = float(ov)
        if not scores: return None, [], {"abstain": "no_lexical_evidence"}
    sal = salient_tokens(q); matched = {e["id"]: 0 for e in pool}; by_id = {e["id"]: e for e in pool}
    for e in pool:
        tx = e.get("text", "")
        if sal: matched[e["id"]] = sum(1 for t in sal if t in tx)
    if sal:
        for rid in list(scores):
            if matched.get(rid, 0) > 0: scores[rid] = scores[rid] * (1.0 + 0.35 * matched[rid])
    def recency_boost(e):
        dt = max(0.0, (x.get("now_ms", 0) - e.get("available_ms", 0)) / 1000.0)
        return 0.05 * math.pow(2.0, -dt / 600.0)
    ranked = sorted(scores.items(), key=lambda kv: (-(kv[1] + recency_boost(by_id[kv[0]])), kv[0]))
    qct = content_terms(q); qct_set = set(qct)
    # v4: same-name entity ambiguity (disjoint entity_ids, no query-side distinguishing term)
    if params.get("detect_entity_ambiguity", True) and len(ranked) >= 2 and not hist_q:
        top_e = by_id[ranked[0][0]]; top_ents = set(top_e.get("entity_ids") or [])
        if top_ents:
            tt = set(terms(top_e.get("text", "")))
            for rid, _ in ranked[1:6]:
                ce = by_id[rid]; c_ents = set(ce.get("entity_ids") or [])
                if not c_ents or not top_ents.isdisjoint(c_ents): continue
                te = set(terms(ce.get("text", "")))
                shared = {t for t in (tt & te & qct_set) if len(t) >= 2 and t not in STOP and t not in QUESTION_WORDS}
                if not shared: continue
                only_top = (tt - te) & qct_set; only_c = (te - tt) & qct_set
                if only_top or only_c: continue
                return None, [], {"abstain": "same_name_ambiguous_entities", "intent": intent, "entities": [sorted(top_ents), sorted(c_ents)]}
    # v3: contradiction detection among top candidates
    def _nums(txt): return set(NUM_RE.findall(txt or ""))
    def _tset(txt): return set(terms(txt or ""))
    if params.get("detect_contradiction", True) and len(ranked) >= 2:
        top_cands = [rid for rid, _ in ranked[:3]]
        conflict_pair = None; q_sal = salient_tokens(q)
        def _tok_in(tok, text):
            if tok and all(ch.isdigit() for ch in tok):
                return re.search(r"(?<![0-9０-９])" + re.escape(tok) + r"(?![0-9０-９])", text or "") is not None
            return tok in (text or "")
        def _cov(txt):
            st = set(terms(txt or "")); return (sum(1 for t in qct if t in st) / len(qct)) if qct else 1.0
        for i in range(len(top_cands)):
            for j in range(i + 1, len(top_cands)):
                ta = by_id[top_cands[i]].get("text", ""); tb = by_id[top_cands[j]].get("text", "")
                na, nb = _nums(ta), _nums(tb)
                if not na or not nb or na == nb: continue
                if q_sal:
                    okboth = True
                    for t in q_sal:
                        ctx = ("第" + t) if ("第" + t) in q else None
                        for tx in (ta, tb):
                            if ctx is not None:
                                if ctx not in tx: okboth = False
                            elif not _tok_in(t, tx): okboth = False
                    if not okboth: continue
                if _cov(ta) < 0.65 or _cov(tb) < 0.65: continue
                sa, sb = _tset(ta), _tset(tb); jac = len(sa & sb) / max(1, len(sa | sb))
                if jac >= 0.50:
                    conflict_pair = (top_cands[i], top_cands[j]); break
            if conflict_pair: break
        if conflict_pair:
            a, b = conflict_pair
            if RECENCY_Q_RE.search(q):
                ra, rb = by_id[a].get("available_ms", 0), by_id[b].get("available_ms", 0)
                chosen = a if ra >= rb else b; other = b if chosen == a else a
                ranked = [(chosen, scores.get(chosen, 0.0))] + [kv for kv in ranked if kv[0] not in (chosen, other)]
            else:
                return None, [], {"abstain": "contradictory_evidence", "intent": intent, "conflict_ids": [a, b]}
    # v4: similar-event ambiguity (near-duplicate top candidates differing in numbers or entity ids; query has no distinguishing token)
    if params.get("detect_similar_event_ambiguity", True) and len(ranked) >= 2 and not RECENCY_Q_RE.search(q):
        a = by_id[ranked[0][0]]; b = by_id[ranked[1][0]]; ta = a.get("text", ""); tb = b.get("text", "")
        ta_t = _tset(ta); tb_t = _tset(tb); jac = len(ta_t & tb_t) / max(1, len(ta_t | tb_t))
        ea = set(a.get("entity_ids") or []); eb = set(b.get("entity_ids") or [])
        def _covt(txt):
            st = _tset(txt); return (sum(1 for t in qct if t in st) / len(qct)) if qct else 1.0
        if _covt(ta) >= 0.65 and _covt(tb) >= 0.65 and (jac >= 0.65 or (bool(ea) and bool(eb) and ea != eb)):
            na, nb = _nums(ta), _nums(tb)
            q_nums = _nums(q); distinguishing = bool(q_nums & (na ^ nb)) if (na or nb) else False
            if ea and eb and ea != eb:
                # query mentions tokens unique to one candidate -> distinguishing
                if (ta_t - tb_t) & qct_set or (tb_t - ta_t) & qct_set: distinguishing = True
            conflict_val = (na != nb) or (bool(ea) and bool(eb) and ea != eb)
            if conflict_val and not distinguishing:
                return None, [], {"abstain": "similar_events_ambiguous", "intent": intent, "pair": [ranked[0][0], ranked[1][0]]}
    ids = [rid for rid, _ in ranked[:6]]
    top = by_id[ids[0]]
    qterms = content_terms(q); top_terms = set(terms(top.get("text", "")))
    coverage = (sum(1 for t in qterms if t in top_terms) / len(qterms)) if qterms else 1.0
    top_score = ranked[0][1]; second = ranked[1][1] if len(ranked) > 1 else 0.0
    margin = (top_score - second) / max(1e-9, top_score) if len(ranked) > 1 else 1.0
    salient_ok = True
    if sal:
        required_tokens = set(NUM_RE.findall(q)) | set(QUOTE_RE.findall(q))
        top_text = top.get("text", "")
        if required_tokens: salient_ok = all(t in top_text for t in required_tokens)
        else: salient_ok = any(t in top_text for t in sal)
    reason = {"intent": intent, "coverage": round(coverage, 3), "margin": round(margin, 3), "salient_ok": bool(salient_ok), "n_scored": len(ranked),
              "top_state": top.get("state_eff"), "top_expired": bool(top.get("expired")), "top_superseded": bool(top.get("superseded"))}
    if coverage < params.get("cov_thr", 0.0) or margin < params.get("margin_thr", 0.0) or (params.get("salient_required", True) and not salient_ok):
        return None, [], {**reason, "abstain": "calibrated_low_support"}
    answer = short_answer(q, top.get("text", ""))
    if answer is None: return None, [], {**reason, "abstain": "empty_answer"}
    return answer, ids[:6], {**reason, "answered": True, "top_id": top.get("id")}


def predict(x):
    """Public entry point: returns (answer|None, ids<=6). No state, no I/O."""
    answer, ids, _ = predict_core(x, DEFAULT_PARAMS)
    return answer, ids
