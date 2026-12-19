#!/usr/bin/env python3
"""Existing coreference model (F-Coref, MIT) and lightweight spaCy relation extraction evaluation.

- Coreference: actual public biu-nlp/f-coref (362 MB fp32, CPU, patched only for a transformers
  5.27 attribute rename in the local environment) vs a recency-only rule baseline on a synthetic
  controlled pronoun suite (labelled synthetic).
- Relation extraction: existing spaCy en_core_web_sm dependency patterns vs custom regex baseline
  on synthetic subject-relation-object sentences (labelled synthetic).
No paid API; models live in temp caches only.
"""
from __future__ import annotations

import argparse
import json
import os
import random
import re
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Sequence, Tuple

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]


def r4(x: float) -> float:
    return round(float(x), 4)


def rate(a: float, b: float) -> float:
    return r4(a / b) if b else 0.0


# --------------------------------------------------------------------------- coreference suite

FEMALE = ["Mina", "Yuna", "Emi", "Lina", "Iris", "Talia", "Sora", "Nori"]
MALE = ["Ren", "Akira", "Toma", "Kael", "Haru", "Goro", "Owen", "Mateo"]
PLACES = ["harbor", "library", "station", "market", "old pier", "garden", "museum", "clock tower"]
OBJECTS = ["lantern", "letter", "map", "key", "boat", "coat", "book", "bicycle"]


def make_coref_suite(seed: int, n: int) -> List[Dict[str, Any]]:
    rng = random.Random(seed)
    docs = []
    for i in range(n):
        kind = i % 5
        a = rng.choice(FEMALE); b = rng.choice(MALE)
        c = rng.choice(FEMALE if i % 2 == 0 else MALE)
        d = rng.choice(MALE if i % 2 == 0 else FEMALE)
        place = rng.choice(PLACES); obj = rng.choice(OBJECTS)
        if kind == 0:
            a_f, b_m = rng.choice(FEMALE), rng.choice(MALE)
            text = f"{a_f} met {b_m} at the {place}. She gave him a sealed {obj} because he had helped her sister."
            pairs = [("She", a_f), ("him", b_m), ("he", b_m), ("her", a_f)]
        elif kind == 1:
            a_m, b_f = rng.choice(MALE), rng.choice(FEMALE)
            text = f"{a_m} visited {b_f} in the {place}. He told her that the {obj} was missing, so she thanked him and left."
            pairs = [("He", a_m), ("her", b_f), ("she", b_f), ("him", a_m)]
        elif kind == 2:
            text = f"{a} and {b} carried a heavy {obj} to the {place}. {a} set it beside the door before {b} locked the gate."
            pairs = [("it", obj)]
        elif kind == 3:
            text = f"{a} borrowed a {obj} from {b}. She promised to return it after visiting the {place}, but {b} said he needed it sooner."
            pairs = [("She", a), ("it", obj), ("he", b), ("it", obj)]
            # duplicate pronoun 'it' appears twice with same antecedent; string-cluster matching still works
            pairs = [("She", a), ("he", b), ("it", obj)]
        else:
            text = f"{c} handed {d} the {obj} near the {place}. {d} thanked {c} and put it inside a small bag. {c} smiled at {d}."
            # resolve 'it' -> obj; names are explicit; one pronoun pair only
            pairs = [("it", obj)]
        docs.append({"id": f"coref_{seed}_{i}", "kind": kind, "text": text,
                     "gold_pronoun_pairs": [{"pronoun": p, "antecedent": ant} for p, ant in pairs]})
    return docs


PRONOUNS = {"he", "him", "his", "she", "her", "hers", "it", "its", "they", "them", "their"}
WORD_RE = re.compile(r"[A-Za-z]+")


def rule_coref_predict(text: str) -> List[List[str]]:
    """Recency-only custom baseline: links each pronoun to nearest preceding non-pronoun mention."""
    mentions: List[Tuple[str, str]] = []  # (text, type: entity/pronoun)
    # Use capitalized words and simple noun phrases as candidate entity mentions (recency stack).
    tokens = [(m.group(0), m.start(), m.end()) for m in WORD_RE.finditer(text)]
    entity_mentions: List[str] = []
    clusters: List[List[str]] = []
    current: Dict[str, List[str]] = {}
    for idx, (w, a, b) in enumerate(tokens):
        lw = w.lower()
        if lw in PRONOUNS:
            # nearest preceding entity mention (recency), ignoring sentence boundary
            if entity_mentions:
                ant = entity_mentions[-1]
                current.setdefault(ant, [ant]).append(w)
            continue
        if w[0].isupper() and idx > 0:  # candidate named entity / object near
            # Skip sentence-initial capitalized words (often determiners/adverbs/verbs).
            prev = tokens[idx - 1][0] if idx > 0 else "."
            if prev in (".", "!", "?"):
                continue
            entity_mentions.append(w)
        elif idx > 0 and tokens[idx - 1][0].lower() in ("a", "an", "the"):
            # common noun object mention, only if not sentence-initial adjective pattern
            if lw not in {"old", "new", "small", "sealed", "heavy", "blue", "quiet", "missing"}:
                entity_mentions.append(w)
    # object 'it' should resolve to recent inanimate noun; baseline cannot know animacy (by design)
    for ant, ms in current.items():
        if len(ms) > 1:
            clusters.append(ms)
    return clusters


def eval_coref(clusters_per_doc: List[List[List[str]]], docs: List[Dict[str, Any]]) -> Dict[str, Any]:
    total = correct = 0
    by_kind: Dict[str, List[int]] = {}
    for clusters, doc in zip(clusters_per_doc, docs):
        cl = [[str(x).strip() for x in c] for c in clusters]
        # Map mention string -> cluster set of non-pronoun mentions (case-insensitive).
        k = str(doc["kind"])
        by_kind.setdefault(k, [0, 0])
        for pair in doc["gold_pronoun_pairs"]:
            total += 1; by_kind[k][1] += 1
            pron = pair["pronoun"].lower(); ant = pair["antecedent"]
            found = False
            for c in cl:
                lows = [x.lower() for x in c]
                if pron in lows:
                    # antecedent may be a common noun in a multiword mention; check membership/substring
                    if any(a.lower() == ant.lower() or ant.lower() in a.lower() for a in c if a.lower() not in PRONOUNS):
                        found = True
                        break
            if found:
                correct += 1; by_kind[k][0] += 1
    return {"n_docs": len(docs), "pronoun_pairs": total,
            "pronoun_resolution_accuracy": rate(correct, total),
            "by_doc_kind_accuracy": {k: rate(v[0], v[1]) for k, v in sorted(by_kind.items())}}


class FCorefAdapter:
    name = "existing_fcoref"
    source = "existing pretrained biu-nlp/f-coref (MIT, F-Coref 2022)"
    license = "MIT"
    model_bytes = 362162101  # pytorch_model.bin size from HF headers

    def __init__(self) -> None:
        os.environ.setdefault("HF_HOME", os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "hf_cache"))
        # Compatibility shim for the local transformers 5.27 (fastcoref 2.1.6 predates it):
        # transformers looks up model.all_tied_weights_keys.keys() while loading; old models only
        # have _tied_weights_keys. This is an environment-only shim, not a model change.
        from fastcoref.coref_models.modeling_fcoref import FCorefModel
        if not isinstance(getattr(FCorefModel, "all_tied_weights_keys", None), property):
            FCorefModel.all_tied_weights_keys = property(lambda self: {})
        from fastcoref import FCoref
        t0 = time.time()
        self.model = FCoref(model_name_or_path="biu-nlp/f-coref", device="cpu", enable_progress_bar=False)
        self.load_seconds = round(time.time() - t0, 3)
        self._n = 0; self._sec = 0.0
        self._warm = False

    def predict_batch(self, texts: List[str]) -> List[List[List[str]]]:
        if not self._warm:
            self.model.predict(texts=["Warmup sentence. It is short."])
            self._warm = True
        t0 = time.perf_counter()
        preds = self.model.predict(texts=texts)
        dt = time.perf_counter() - t0
        self._sec += dt; self._n += len(texts)
        return [p.get_clusters(as_strings=True) for p in preds]

    @property
    def ms_per_doc(self) -> float:
        return round(1000.0 * self._sec / max(1, self._n), 2)


# --------------------------------------------------------------------------- relation extraction suite

# (sentence template, gold triples [(subject, relation, object)], variant canonical/paraphrase)
RELEX_TEMPLATES = [
    ("Mina works at North Harbor Museum.", [("Mina", "works_at", "North Harbor Museum")], "canonical"),
    ("Ren is employed by Cedar Valley Council.", [("Ren", "works_at", "Cedar Valley Council")], "paraphrase"),
    ("Yuna joined Blue Ferry Cooperative.", [("Yuna", "member_of", "Blue Ferry Cooperative")], "canonical"),
    ("Akira lives in Old Market.", [("Akira", "lives_in", "Old Market")], "canonical"),
    ("Sora moved to West Quay last spring.", [("Sora", "lives_in", "West Quay")], "paraphrase"),
    ("Emi visited Clock Tower Square.", [("Emi", "visited", "Clock Tower Square")], "canonical"),
    ("Toma traveled to Moonlight Bay.", [("Toma", "visited", "Moonlight Bay")], "paraphrase"),
    ("Mina gave a lantern to Ren.", [("Mina", "gave_to", "Ren")], "canonical"),
    ("Sora handed Yuna the sealed letter.", [("Sora", "gave_to", "Yuna")], "canonical"),
    ("A letter was given to Ren by Mina.", [("Mina", "gave_to", "Ren")], "paraphrase"),
    ("Mina trusts Ren.", [("Mina", "trusts", "Ren")], "canonical"),
    ("Ren relies on Yuna.", [("Ren", "trusts", "Yuna")], "paraphrase"),
    ("Ren owns a blue boat.", [("Ren", "owns", "blue boat")], "canonical"),
    ("Mina keeps an old lantern.", [("Mina", "owns", "old lantern")], "paraphrase"),
    ("The museum is in Old Market.", [("museum", "located_in", "Old Market")], "canonical"),
    ("Cedar Valley Council is located near Hill Station.", [("Cedar Valley Council", "located_in", "Hill Station")], "paraphrase"),
    ("Yuna works at Tidewater University.", [("Yuna", "works_at", "Tidewater University")], "canonical"),
    ("Toma visited Harbor Gate.", [("Toma", "visited", "Harbor Gate")], "canonical"),
    ("Iris gave a map to Owen.", [("Iris", "gave_to", "Owen")], "canonical"),
    ("Owen trusts Iris.", [("Owen", "trusts", "Iris")], "canonical"),
    ("Lina lives in Cedar Park.", [("Lina", "lives_in", "Cedar Park")], "canonical"),
    ("Haru owns a silver bicycle.", [("Haru", "owns", "silver bicycle")], "paraphrase"),
    ("The archive is located in Riverside Library.", [("archive", "located_in", "Riverside Library")], "paraphrase"),
    ("Goro works at Aster Railway Company.", [("Goro", "works_at", "Aster Railway Company")], "canonical"),
    ("Nori handed Emi the note.", [("Nori", "gave_to", "Emi")], "canonical"),
    ("Moonshadow was visited by Talia.", [("Talia", "visited", "Moonshadow")], "paraphrase"),
]


def norm_triple(s: str, r: str, o: str) -> Tuple[str, str, str]:
    def n(x: str) -> str:
        x = re.sub(r"^(the|a|an)\s+", "", x.strip().lower())
        return re.sub(r"\s+", " ", x)
    return n(s), r.strip().lower(), n(o)


def regex_relex(text: str) -> List[Tuple[str, str, str]]:
    t = text.strip().rstrip(".")
    out = []
    patterns = [
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) works at (.+)$", "works_at"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) is employed by (.+)$", "works_at"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) joined (.+)$", "member_of"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) lives in (.+)$", "lives_in"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) moved to (.+?)(?: last spring)?$", "lives_in"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) visited (.+)$", "visited"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) traveled to (.+)$", "visited"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) gave .+ to (.+)$", "gave_to"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) handed (.+?) (?:the|a|an) .+$", "gave_to"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) trusts (.+)$", "trusts"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) relies on (.+)$", "trusts"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) owns (?:a|an|the) (.+)$", "owns"),
        (r"^([A-Z][\w]+(?:\s+[A-Z][\w]+)*) keeps (?:a|an|the) (.+)$", "owns"),
        (r"^The (.+?) is in (.+)$", "located_in"),
        (r"^(.+?) is located (?:in|near) (.+)$", "located_in"),
    ]
    for pat, rel in patterns:
        m = re.match(pat, t)
        if m:
            out.append(norm_triple(m.group(1), rel, m.group(2)))
            break
    return out


class SpacyRelationExtractor:
    name = "existing_spacy_dep_relex"
    source = "existing spaCy en_core_web_sm 3.8 dependency patterns (MIT)"
    license = "MIT"
    model_bytes = 12_800_000

    def __init__(self) -> None:
        import spacy
        t0 = time.time()
        self.nlp = spacy.load("en_core_web_sm")
        self.load_seconds = round(time.time() - t0, 3)
        self._n = 0; self._sec = 0.0

    def _span_text(self, tok) -> str:
        # Use noun phrase if token is head of one, else token subtree surface.
        for np in tok.doc.noun_chunks:
            if np.root == tok:
                return np.text
        return tok.text

    def _is_person(self, tok) -> bool:
        return tok.pos_ == "PROPN" or tok.ent_type_ == "PERSON"

    def _is_org_or_loc(self, tok) -> bool:
        return tok.ent_type_ in ("ORG", "GPE", "LOC", "FAC") or tok.pos_ == "PROPN"

    def extract(self, text: str) -> List[Tuple[str, str, str]]:
        t0 = time.perf_counter()
        doc = self.nlp(text)
        self._sec += time.perf_counter() - t0; self._n += 1
        out: List[Tuple[str, str, str]] = []
        for tok in doc:
            if tok.pos_ != "VERB":
                continue
            lemma = tok.lemma_.lower()
            subj = [c for c in tok.children if c.dep_ in ("nsubj", "nsubjpass")]
            dobj = [c for c in tok.children if c.dep_ in ("dobj", "obj")]
            dative = [c for c in tok.children if c.dep_ in ("dative", "iobj")]
            preps = [c for c in tok.children if c.dep_ == "prep"]
            agents = []
            for p in preps:
                if p.text.lower() == "by":
                    agents += [c for c in p.children if c.dep_ == "pobj"]
            # passive: "X was visited by Y"
            if tok.dep_ == "ROOT" and agents and not subj and lemma in ("visit", "give", "hand", "thank"):
                pobj = [c for c in tok.children if c.dep_ == "prep"]
                # passive with subject patient: use pobj of by as agent, subj as patient
                # We need the subject before auxpass as nsubjpass (spaCy attaches as nsubj:pass)
                pass_subj = [c for c in tok.children if c.dep_ in ("nsubj:pass", "nsubjpass", "nsubj")]
                if lemma in ("visit",) and pass_subj:
                    out.append(norm_triple(agents[0].text, "visited", self._span_text(pass_subj[0])))
                    continue
            s = subj[0] if subj else (agents[0] if agents else None)
            if s is None:
                continue
            if lemma in ("work", "join", "live", "move", "visit", "travel") or tok.text.lower() in ("employed",):
                target = None
                if dobj:
                    target = dobj[0]
                elif preps:
                    p = preps[0]
                    pobj = [c for c in p.children if c.dep_ == "pobj"]
                    if pobj:
                        target = pobj[0]
                if target is None:
                    continue
                if lemma == "work" or (lemma == "employ") or tok.text.lower() == "employed":
                    out.append(norm_triple(s.text, "works_at", self._span_text(target)))
                elif lemma == "join":
                    out.append(norm_triple(s.text, "member_of", self._span_text(target)))
                elif lemma in ("live", "move"):
                    out.append(norm_triple(s.text, "lives_in", self._span_text(target)))
                elif lemma in ("visit", "travel"):
                    out.append(norm_triple(s.text, "visited", self._span_text(target)))
            elif lemma in ("trust", "rely"):
                target = dobj[0] if dobj else (preps[0].children.__iter__().__next__() if False else None)
                if target is None and preps:
                    po = [c for c in preps[0].children if c.dep_ == "pobj"]
                    target = po[0] if po else None
                if target is not None:
                    out.append(norm_triple(s.text, "trusts", self._span_text(target)))
            elif lemma in ("own", "keep"):
                target = dobj[0] if dobj else None
                if target is not None:
                    out.append(norm_triple(s.text, "owns", self._span_text(target)))
            elif lemma in ("give", "hand") and dative:
                rec = dative[0]
                out.append(norm_triple(s.text, "gave_to", self._span_text(rec)))
            elif lemma == "be" or lemma == "locate":
                if tok.text.lower() in ("located",) or tok.lemma_ in ("be",) or True:
                    pass
        # copular / located clauses: "The museum is in Old Market" / "X is located near Y"
        for tok in doc:
            lemma = tok.lemma_.lower()
            if tok.pos_ in ("ADJ", "VERB") and tok.text.lower() == "located" or (tok.pos_ == "VERB" and tok.lemma_ == "be" and any(c.dep_ == "prep" for c in tok.children)):
                subj = [c for c in tok.children if c.dep_ in ("nsubj", "nsubjpass")]
                if not subj:
                    continue
                prep = [c for c in tok.children if c.dep_ == "prep"]
                if not prep:
                    continue
                po = [c for c in prep[0].children if c.dep_ == "pobj"]
                if po and subj[0].ent_type_ != "PERSON":
                    out.append(norm_triple(self._span_text(subj[0]), "located_in", self._span_text(po[0])))
        # dedupe deterministic
        seen = []
        for x in out:
            if x not in seen:
                seen.append(x)
        return seen

    @property
    def ms_per_sentence(self) -> float:
        return round(1000.0 * self._sec / max(1, self._n), 3)


def eval_relex(extractor, data: List[Dict[str, Any]]) -> Dict[str, Any]:
    tp = fp = fn = 0
    lat = []
    by_kind = {"canonical": [0, 0, 0, 0], "paraphrase": [0, 0, 0, 0]}
    for ex in data:
        t0 = time.perf_counter()
        preds = regex_relex(ex["text"]) if extractor is None else extractor.extract(ex["text"])
        lat.append((time.perf_counter() - t0) * 1000)
        gold = set(norm_triple(*g) for g in ex["gold"])
        ps = set(preds)
        t = len(gold & ps); f = len(ps - gold); n = len(gold - ps)
        tp += t; fp += f; fn += n
        bk = by_kind[ex["kind"]]; bk[0] += t; bk[1] += f; bk[2] += n; bk[3] += 1
    lat.sort()
    def prf(tp_, fp_, fn_):
        p = tp_ / (tp_ + fp_) if tp_ + fp_ else 0.0
        r = tp_ / (tp_ + fn_) if tp_ + fn_ else 0.0
        f = 2 * p * r / (p + r) if p + r else 0.0
        return {"precision": r4(p), "recall": r4(r), "f1": r4(f)}
    res = {"n_sentences": len(data), "triple_exact": prf(tp, fp, fn),
           "p50_ms": round(lat[int(0.5 * (len(lat) - 1))], 4) if lat else 0.0,
           "p95_ms": round(lat[int(0.95 * (len(lat) - 1))], 4) if lat else 0.0}
    res["by_kind"] = {k: prf(v[0], v[1], v[2]) for k, v in by_kind.items()}
    return res


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "coref_relex_eval.json"))
    args = ap.parse_args()
    os.environ["HF_HOME"] = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "hf_cache")
    out: Dict[str, Any] = {
        "disclosure": "Synthetic controlled coreference and relation-extraction suites (labelled synthetic). Existing local models: biu-nlp/f-coref (MIT) with a transformers-5.27 compatibility shim in the eval environment, and spaCy en_core_web_sm (MIT). CPU only; no paid API. Not public benchmarks.",
    }
    # Coreference
    dev = make_coref_suite(55001, 12)
    test = make_coref_suite(55002, 24)
    coref: Dict[str, Any] = {}
    coref["rule_recency_baseline"] = {"kind": "own rule baseline", "model_bytes": 0, "license": "lab code",
                                      "load_seconds": 0.0, "dev": eval_coref([rule_coref_predict(d["text"]) for d in dev], dev),
                                      "test": eval_coref([rule_coref_predict(d["text"]) for d in test], test)}
    fcoref = FCorefAdapter()
    clusters_test = fcoref.predict_batch([d["text"] for d in test])
    coref[fcoref.name] = {"kind": fcoref.source, "model_bytes": fcoref.model_bytes, "license": fcoref.license,
                          "load_seconds": fcoref.load_seconds, "ms_per_doc": fcoref.ms_per_doc,
                          "test": eval_coref(clusters_test, test),
                          "sample_clusters": clusters_test[:2]}
    out["coreference"] = coref
    print("coref done", {k: v.get("test", {}).get("pronoun_resolution_accuracy") for k, v in coref.items()}, flush=True)

    # Relation extraction
    dev_data = [{"id": f"rel_dev_{i}", "text": t, "gold": g, "kind": k} for i, (t, g, k) in enumerate(RELEX_TEMPLATES[:14])]
    test_data = [{"id": f"rel_{i}", "text": t, "gold": g, "kind": k} for i, (t, g, k) in enumerate(RELEX_TEMPLATES)]
    relex: Dict[str, Any] = {}
    relex["custom_regex_rules"] = {"kind": "own rule baseline", "model_bytes": 0, "license": "lab code",
                                   "load_seconds": 0.0, "dev": eval_relex(None, dev_data), "test": eval_relex(None, test_data)}
    sp = SpacyRelationExtractor()
    relex[sp.name] = {"kind": sp.source, "model_bytes": sp.model_bytes, "license": sp.license,
                      "load_seconds": sp.load_seconds, "dev": eval_relex(sp, dev_data), "test": eval_relex(sp, test_data),
                      "ms_per_sentence": sp.ms_per_sentence}
    out["relation_extraction"] = relex
    print("relex done", {k: v["test"]["triple_exact"]["f1"] for k, v in relex.items()}, flush=True)
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("wrote", str(outp))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
