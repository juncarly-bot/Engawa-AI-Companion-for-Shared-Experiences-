"""Stage-3 integrated memory M_v3: M_v1 + causal/purpose/foreshadow resolvers.
Queries see only QueryInput fields; answer keys/type are never passed in."""
from __future__ import annotations
import copy, math, re, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
COG = HERE.parents[1]
STAGE2 = COG / "stage2"
sys.path.insert(0, str(STAGE2 / "scripts"))
sys.path.insert(0, str(COG / "scripts"))
from engawa_memory import terms, Record, valid_at, EP_MS  # noqa: E402
from stage2_memory import M_v1, QueryInput, infer_intent  # noqa: E402

CAUSAL_RE = re.compile(r"なぜ|目的|理由|原因|何のため|ために|どうして")
FORE_RE = re.compile(r"伏線|回収|予告")


class M_v3(M_v1):
    def __init__(self, records, embedder=None, use_dense=False, use_type=True, use_time=True,
                 use_av_boost=True, use_causal=True, use_foreshadow=True, use_goal=True):
        super().__init__(records, embedder=embedder, use_dense=use_dense, use_type=use_type,
                         use_time=use_time, use_av_boost=use_av_boost, causal_hops=0)
        self.use_causal = use_causal
        self.use_foreshadow = use_foreshadow
        self.use_goal = use_goal
        # prebuild foreshadow effect scoring corpus: effect + cause text concatenated
        self._fore_model = None
        if use_foreshadow:
            fx = []
            for rid, r in self.records.items():
                if r.cause and r.cause in self.records and not r.deleted:
                    c = self.records[r.cause]
                    rc = copy.deepcopy(r)
                    rc.text = r.text + " " + c.text
                    rc.id = rid
                    fx.append(rc)
            if fx:
                self._fore_model = M_v1(fx)

    def _goal_candidates(self, q: QueryInput):
        qterms = set(terms(q.text))
        as_of = q.cap_pos if q.cap_pos >= 0 else self.max_pos
        cands = []
        for rid, r in self.records.items():
            if r.deleted or r.kind != "fact" or not r.text.startswith("目標"):
                continue
            if q.work and r.work and r.work != q.work:
                continue
            if q.now_ms > 0 and r.recorded_at > q.now_ms:
                continue
            if q.cap_pos >= 0 and r.pos >= 0 and r.pos > q.cap_pos:
                continue
            # only goals valid at the queried viewing position (current active goal)
            if r.pos >= 0 and not valid_at(r, as_of):
                continue
            rt = set(terms(r.text)) & qterms
            rt = {t for t in rt if t not in ("目標", "目的", "理由", "原因", "のこ", "こと", "とは")}
            if rt:
                cands.append((len(rt), rid))
        cands.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in cands]

    def _foreshadow_rank(self, q: QueryInput):
        motif = re.split(r"の?(?:伏線|予告|回収)|は|が|を|って", q.text)[0]
        motif = motif.strip("「」『』 ") or q.text
        qchars = {c for c in motif if c not in "のをにはがとはもでへや、。？?！! "}
        best = None; best_score = -1.0
        for rid, r in self.records.items():
            if r.deleted or not r.cause or r.cause not in self.records:
                continue
            if q.work and r.work and r.work != q.work:
                continue
            if q.now_ms > 0 and r.recorded_at > q.now_ms:
                continue
            if q.cap_pos >= 0 and r.pos >= 0 and r.pos > q.cap_pos:
                continue
            c = self.records[r.cause]
            combined = r.text + " " + c.text
            chars = set(combined)
            q_chars_hit = sum(1 for ch in qchars if ch in chars)
            if not qchars:
                continue
            score = q_chars_hit / len(qchars)
            # small preference for explicit causal link and closer-story payoff
            if score > best_score or (score == best_score and best is not None and r.pos < self.records[best].pos):
                best_score, best = score, rid
        return [best] if best and best_score > 0 else []

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        base = super().rank(q, k + 10)
        text = q.text
        extra = []
        # causal/purpose: follow explicit cause edges of top effect candidates
        if self.use_causal and CAUSAL_RE.search(text) and infer_intent(text) not in ("order",):
            top_for_links = list(base[:15])
            # also include lexical top candidates that may be effects slightly below top
            for rid in top_for_links:
                r = self.records.get(rid)
                if r and r.cause and r.cause in self.records and not self.records[r.cause].deleted:
                    c = self.records[r.cause]
                    if (not q.work or c.work == q.work) and (q.now_ms <= 0 or c.recorded_at <= q.now_ms) \
                            and (q.cap_pos < 0 or c.pos < 0 or c.pos <= q.cap_pos):
                        extra.append(r.cause)
            if self.use_goal and re.search(r"目的|何のため|ために", text):
                goals = self._goal_candidates(q)
                if goals:
                    # require at least moderate overlap (>=2 terms) or only one candidate
                    qterms = set(terms(text))
                    best = goals[0]
                    ov = len(set(terms(self.records[best].text)) & qterms)
                    if len(goals) == 1 or ov >= 2:
                        extra.insert(0, best)
            # for "なぜ/理由/原因" also consider effect->cause when candidate top record itself has cause
        # foreshadow/payoff: choose effect record whose concatenated effect+cause text best matches motif query
        if self.use_foreshadow and FORE_RE.search(text):
            topfx = self._foreshadow_rank(q)
            if topfx:
                extra.insert(0, topfx[0])
        # dedupe preserving order: linked answers first, then base
        out = []
        for rid in extra + base:
            if rid not in out and rid in self.records and not self.records[rid].deleted:
                out.append(rid)
        return out[:k]
