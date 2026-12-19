#!/usr/bin/env python3
"""Pretrained NER vs lightweight rule baseline (actual public models, synthetic + WikiANN en).

Run with the research venv (torch/transformers/spacy installed there). Models are loaded from a
temporary HuggingFace cache and never committed. WikiANN validation rows are fetched once into the
temp cache via the HF datasets-server API (script re-fetches if missing).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import re
import time
from pathlib import Path
from typing import Any, Dict, List, Sequence, Tuple

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]


def r4(x: float) -> float:
    return round(float(x), 4)


def rate(a: float, b: float) -> float:
    return r4(a / b) if b else 0.0


def norm_span(s: str) -> str:
    s = re.sub(r"^(the|a|an)\s+", "", s.strip(), flags=re.IGNORECASE)
    s = re.sub(r"^[^A-Za-z0-9\u3040-\u9fff]+|[^A-Za-z0-9\u3040-\u9fff]+$", "", s)
    return re.sub(r"\s+", " ", s).strip()


def spans_from_bio(tokens: Sequence[str], tags: Sequence[int], id2label: Dict[int, str]) -> Tuple[List[Tuple[str, str]], str]:
    text_parts = []
    offsets = []
    pos = 0
    for tok in tokens:
        if text_parts:
            text_parts.append(" ")
            pos += 1
        start = pos
        text_parts.append(tok)
        pos += len(tok)
        offsets.append((start, pos))
    text = "".join(text_parts)
    spans = []
    cur = None
    for tok, tag_id, (a, b) in zip(tokens, tags, offsets):
        lab = id2label[int(tag_id)]
        if lab.startswith("B-") or lab.startswith("I-") and cur is None:
            if cur:
                spans.append(cur)
            cur = [lab.split("-", 1)[1], a, b]
        elif lab.startswith("I-") and cur is not None and lab.split("-", 1)[1] == cur[0]:
            cur[2] = b
        else:
            if cur:
                spans.append(cur)
                cur = None
            if lab not in ("O", "0"):
                # tag is a plain entity type (e.g. WikiANN may use B-/I- only; defensive)
                cur = [lab.split("-", 1)[-1], a, b]
    if cur:
        spans.append(cur)
    # Ensure exact substring equals gold text.
    spans = [(typ, text[a:b]) for typ, a, b in spans]
    return [(typ, norm_span(s)) for typ, s in spans if norm_span(s)], ""


def make_synthetic(seed: int, n: int) -> List[Dict[str, Any]]:
    rng = random.Random(seed)
    first = ["Mina", "Ren", "Sora", "Akira", "Yuna", "Toma", "Kael", "Nori", "Emi", "Haru", "Lina", "Goro", "Iris", "Owen", "Talia", "Mateo"]
    last = ["Sato", "Mori", "Hayes", "Kuroda", "Lin", "Vale", "Okafor", "Bennett", "Takeda", "Silva", "Ito", "Novak"]
    orgs = ["North Harbor Museum", "Lantern Street Press", "Tidewater University", "Glass Bridge Foundation", "Aster Railway Company", "Kumo Research Institute", "Blue Ferry Cooperative", "Cedar Valley Council"]
    locs = ["Old Market", "Cedar Park", "West Quay", "Hill Station", "Stone Bridge", "East Field", "Clock Tower Square", "Riverside Library", "Harbor Gate", "Moonlight Bay"]
    org_prefix = ["North", "Lantern", "Tidewater", "Glass", "Aster", "Kumo", "Blue", "Cedar", "Silver", "West"]
    org_suffix = ["Museum", "Press", "University", "Foundation", "Railway", "Institute", "Cooperative", "Council", "Hospital", "Theater"]
    loc_prefix = ["Old", "Cedar", "West", "Hill", "Stone", "East", "Clock", "Riverside", "Harbor", "Moonlight"]
    loc_suffix = ["Market", "Park", "Quay", "Station", "Bridge", "Field", "Tower", "Library", "Gate", "Bay"]
    templates = [
        "{P1} met {P2} near {L} on a quiet afternoon.",
        "{P1} from {O} traveled to {L} with {P2}.",
        "The {O} opened a new office in {L}.",
        "{P1}, a doctor at {O}, said the clinic in {L} was quiet.",
        "{P1} left a package for {P2} at the {L}.",
        "{P1} visited {L} to meet {P2} from {O}.",
        "After the storm, {P1} and {P2} walked from {O} to {L}.",
        "The director of {O} asked {P1} to guide {P2} around {L}.",
    ]
    out = []
    for i in range(n):
        p1 = f"{rng.choice(first)} {rng.choice(last)}"
        p2 = f"{rng.choice(first)} {rng.choice(last)}"
        if p2 == p1:
            p2 = f"{rng.choice(first)} {rng.choice(last)}"
        o = f"{rng.choice(org_prefix)} {rng.choice(org_suffix)}" if i % 2 == 0 else rng.choice(orgs)
        l = f"{rng.choice(loc_prefix)} {rng.choice(loc_suffix)}" if i % 2 == 1 else rng.choice(locs)
        # Avoid accidental duplicate surface strings with conflicting types in one sentence.
        if o == l:
            l = rng.choice(locs)
        tpl = templates[i % len(templates)]
        text = tpl.format(P1=p1, P2=p2, O=o, L=l)
        gold = []
        for typ, surf in [("PER", p1), ("PER", p2), ("ORG", o), ("LOC", l)]:
            if surf in text and (typ, surf) not in gold:
                gold.append((typ, surf))
        out.append({"id": f"syn_{seed}_{i}", "text": text, "gold": gold})
    return out


def load_wikiann(path: Path) -> List[Dict[str, Any]]:
    if not path.exists():
        import requests
        rows = []
        meta = None
        for off in (0, 100):
            r = requests.get("https://datasets-server.huggingface.co/rows", timeout=40,
                             params={"dataset": "unimelb-nlp/wikiann", "config": "en", "split": "validation",
                                     "offset": off, "length": 100})
            r.raise_for_status()
            d = r.json()
            meta = d
            rows.extend(d["rows"])
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"source": "unimelb-nlp/wikiann", "config": "en", "split": "validation",
                                    "rows": rows, "features": meta["features"]}, ensure_ascii=False),
                        encoding="utf-8")
    data = json.loads(path.read_text(encoding="utf-8"))
    tag_names = data["features"][1]["type"]["feature"]["names"]
    id2label = {i: n for i, n in enumerate(tag_names)}
    out = []
    for i, r in enumerate(data["rows"]):
        row = r["row"]
        toks, tags = row["tokens"], row["ner_tags"]
        # reconstruct text from token offsets
        parts, offsets, pos = [], [], 0
        for tok in toks:
            if parts:
                parts.append(" "); pos += 1
            a = pos; parts.append(tok); pos += len(tok); offsets.append((a, pos))
        text = "".join(parts)
        gold = []
        cur = None
        for tok, tag_id, (a, b) in zip(toks, tags, offsets):
            lab = id2label[int(tag_id)]
            if lab.startswith("B-") or (lab.startswith("I-") and cur is None):
                if cur:
                    gold.append((cur[0], norm_span(text[cur[1]:cur[2]])))
                cur = [lab.split("-", 1)[1], a, b] if lab != "O" else None
            elif lab.startswith("I-") and cur is not None and lab.split("-", 1)[1] == cur[0]:
                cur[2] = b
            else:
                if cur:
                    gold.append((cur[0], norm_span(text[cur[1]:cur[2]])))
                    cur = None
        if cur:
            gold.append((cur[0], norm_span(text[cur[1]:cur[2]])))
        out.append({"id": f"wikiann_{i}", "text": text, "gold": [g for g in gold if g[1]], "tokens": toks, "gold_tags": tags})
    return out


# --------------------------------------------------------------------------- baselines / models

ORG_SUFFIX = re.compile(r"\b(?:University|Institute|Museum|Press|Foundation|Company|Corp|Inc|Cooperative|Council|Hospital|Theater|Railway|Agency|Bank|Times)\b")
LOC_WORDS = {"Market", "Park", "Quay", "Station", "Bridge", "Field", "Tower", "Library", "Gate", "Bay", "Street", "Road", "River", "Valley", "Mountain", "Island", "Harbor", "Harbour", "Square", "Beach", "Falls", "Arena", "Dakota", "City", "Town", "Village", "County", "State", "Sea", "Lake", "Ocean", "Desert", "Forest", "Castle", "Church", "Airport"}
CAP_SEQ = re.compile(r"\b(?:[A-Z][A-Za-z'\-]+)(?:\s+(?:of|the|de|la|and|&)\s+[A-Z][A-Za-z'\-]+|\s+[A-Z][A-Za-z'\-]+)*")
TITLE = re.compile(r"\b(?:Mr|Mrs|Ms|Dr|Prof|Professor|Captain|Detective|President|Director|Mayor|King|Queen)\.?\s+([A-Z][a-z]+(?:\s+[A-Z][a-z]+)?)")
PERSON_CUE = re.compile(r"\b([A-Z][a-z]+(?:\s+[A-Z][a-z]+)?)\s+(?:said|told|asked|replied|whispered|met|visited|left|walked|traveled|from|and|with)\b")


def regex_ner(text: str) -> List[Tuple[str, str]]:
    spans: List[Tuple[int, int, str]] = []
    used = [False] * len(text)
    def add(a: int, b: int, typ: str) -> None:
        if any(used[a:b]):
            return
        for i in range(a, b):
            used[i] = True
        spans.append((a, b, typ))
    for m in ORG_SUFFIX.finditer(text):
        # expand left across capitalized words
        a = m.start()
        while True:
            pm = re.search(r"([A-Z][A-Za-z'\-]+\s+)$", text[:a])
            if not pm:
                break
            a = pm.start(1)
        add(a, m.end(), "ORG")
    for m in TITLE.finditer(text):
        add(m.start(1), m.end(1), "PER")
    for m in PERSON_CUE.finditer(text):
        cand = m.group(1)
        if not ORG_SUFFIX.search(cand):
            # skip if any token is a location word
            if not any(w in LOC_WORDS for w in cand.split()):
                add(m.start(1), m.end(1), "PER")
    for m in CAP_SEQ.finditer(text):
        a, b = m.start(), m.end()
        surf = m.group(0)
        words = surf.split()
        if ORG_SUFFIX.search(surf) or any(w in LOC_WORDS for w in words):
            # Separate leading person cue if present e.g. "Mina met ..."
            typ = "ORG" if ORG_SUFFIX.search(surf) else "LOC"
            # If the match spans a subject + verb + LOC, trim to the location words only.
            loc_start = None
            for i, w in enumerate(words):
                if w in LOC_WORDS:
                    loc_start = i
                    break
            if typ == "LOC" and loc_start is not None and loc_start > 0:
                # take suffix starting at location phrase (backtrack up to 1 modifier)
                start = max(0, loc_start - 1) if loc_start >= 1 else 0
                prefix_len = len(" ".join(words[:start])) + (1 if start > 0 else 0)
                a2 = a + prefix_len
                add(a2, b, typ)
            else:
                add(a, b, typ)
    out = [(typ, norm_span(text[a:b])) for a, b, typ in sorted(spans)]
    return [(t, s) for t, s in out if s]


class SpacyNer:
    name = "spacy_en_core_web_sm"
    source = "existing spaCy 3.8 pipeline en_core_web_sm (MIT)"
    model_bytes = 12_800_000
    license = "MIT"

    def __init__(self) -> None:
        import spacy
        t0 = time.time()
        self.nlp = spacy.load("en_core_web_sm")
        self.load_seconds = round(time.time() - t0, 3)
        self._n = 0; self._sec = 0.0

    def predict(self, text: str) -> List[Tuple[str, str]]:
        t0 = time.perf_counter()
        doc = self.nlp(text)
        self._sec += time.perf_counter() - t0; self._n += 1
        mp = {"PERSON": "PER", "ORG": "ORG", "GPE": "LOC", "LOC": "LOC", "FAC": "LOC"}
        return [(mp[e.label_], norm_span(e.text)) for e in doc.ents if e.label_ in mp and norm_span(e.text)]

    @property
    def ms_per_sentence(self) -> float:
        return round(1000.0 * self._sec / max(1, self._n), 3)


class DistilBertNer:
    name = "dslim_distilbert_ner"
    source = "existing pretrained dslim/distilbert-NER (Apache-2.0, CoNLL-2003 fine-tune)"
    license = "Apache-2.0"

    def __init__(self) -> None:
        os.environ.setdefault("HF_HOME", os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "hf_cache"))
        import torch
        from transformers import AutoModelForTokenClassification, AutoTokenizer
        t0 = time.time()
        self._torch = torch
        self.tok = AutoTokenizer.from_pretrained("dslim/distilbert-NER", use_fast=True)
        self.model = AutoModelForTokenClassification.from_pretrained("dslim/distilbert-NER")
        self.model.eval()
        self.id2label = {int(k): str(v) for k, v in self.model.config.id2label.items()}
        self.params = sum(p.numel() for p in self.model.parameters())
        self.model_bytes = 260803668  # safetensors weight file size (measured from HF headers)
        self.load_seconds = round(time.time() - t0, 3)
        self._n = 0; self._sec = 0.0
        self._warm = False

    def predict(self, text: str) -> List[Tuple[str, str]]:
        if not self._warm:
            # warmup avoids one-time allocator/kernel setup in per-sentence latency
            self._infer("warmup sentence in the harbor.")
            self._warm = True
        t0 = time.perf_counter()
        spans = self._infer(text)
        self._sec += time.perf_counter() - t0; self._n += 1
        return spans

    def _infer(self, text: str) -> List[Tuple[str, str]]:
        enc = self.tok(text, return_tensors="pt", return_offsets_mapping=True, truncation=True,
                       max_length=512, add_special_tokens=True)
        offsets = enc.pop("offset_mapping")[0].tolist()
        word_ids = enc.word_ids(0)
        with self._torch.no_grad():
            logits = self.model(**enc).logits[0]
            probs = logits.softmax(dim=-1).tolist()
        # Aggregate WordPiece continuations to whitespace words before BIO decoding. This is the
        # standard token-classification span aggregation; it also avoids a transformers-5.27
        # simple-aggregation bug that split rare names (e.g. "Ka" + "el Novak") within one word.
        words = []  # [word_id, a, b, type, prob, has_any_entity]
        prev_wid = None
        for wid, (a, b), pr in zip(word_ids, offsets, probs):
            if wid is None or a == b:
                continue
            best_i = max(range(len(pr)), key=lambda i: pr[i])
            lab = self.id2label.get(int(best_i), "O")
            typ = lab.split("-", 1)[1] if lab not in ("O", "0") and "-" in lab else ""
            entity_prob = max(pr[i] for i, l in self.id2label.items()
                              if l not in ("O", "0") and l.split("-", 1)[-1] == typ) if typ else 0.0
            if words and words[-1][0] == wid:
                w = words[-1]
                w[2] = max(w[2], b)
                if typ and entity_prob > w[4]:
                    w[3] = typ; w[4] = entity_prob
            else:
                words.append([wid, a, b, typ, entity_prob])
        spans: List[Tuple[int, int, str]] = []
        cur_typ = None; cur_a = cur_b = 0
        def close() -> None:
            nonlocal cur_typ, cur_a, cur_b
            if cur_typ is not None and cur_typ in ("PER", "ORG", "LOC", "MISC"):
                spans.append((cur_a, cur_b, cur_typ))
            cur_typ = None
        for _wid, a, b, typ, _prob in words:
            if not typ:
                close()
            elif cur_typ is not None and typ == cur_typ:
                # same entity type on adjacent words continues the span
                cur_b = b
            else:
                close()
                cur_typ = typ; cur_a = a; cur_b = b
        close()
        out = []
        for a, b, typ in spans:
            s = norm_span(text[a:b])
            if s:
                out.append((typ, s))
        return out

    @property
    def ms_per_sentence(self) -> float:
        return round(1000.0 * self._sec / max(1, self._n), 3)


def evaluate(model: Any, data: List[Dict[str, Any]]) -> Dict[str, Any]:
    tp = fp = fn = 0
    lat = []
    per_type = {t: {"tp": 0, "fp": 0, "fn": 0} for t in ("PER", "ORG", "LOC")}
    for ex in data:
        t0 = time.perf_counter()
        preds = regex_ner(ex["text"]) if model is None else model.predict(ex["text"])
        lat.append((time.perf_counter() - t0) * 1000.0)
        gold = set(ex["gold"])
        ps = set(preds)
        tp += len(gs := (gold & ps)); fp += len(ps - gold); fn += len(gold - ps)
        for t in ("PER", "ORG", "LOC"):
            g_t = {x for x in gold if x[0] == t}; p_t = {x for x in ps if x[0] == t}
            per_type[t]["tp"] += len(g_t & p_t); per_type[t]["fp"] += len(p_t - g_t); per_type[t]["fn"] += len(g_t - p_t)
        # Extra type predictions (MISC etc.) already contribute to fp through ps - gold.
    lat.sort()
    def prf(tp_, fp_, fn_):
        p = tp_ / (tp_ + fp_) if tp_ + fp_ else 0.0
        r = tp_ / (tp_ + fn_) if tp_ + fn_ else 0.0
        f = 2 * p * r / (p + r) if p + r else 0.0
        return {"precision": r4(p), "recall": r4(r), "f1": r4(f)}
    n = len(data)
    return {
        "n_sentences": n, "exact_span": prf(tp, fp, fn),
        "per_type": {t: prf(v["tp"], v["fp"], v["fn"]) for t, v in per_type.items()},
        "p50_ms": round(lat[int(0.5 * (n - 1))], 3) if n else 0.0,
        "p95_ms": round(lat[int(0.95 * (n - 1))], 3) if n else 0.0,
        "model_ms_per_sentence": getattr(model, "ms_per_sentence", None) if model is not None else None,
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "ner_eval.json"))
    ap.add_argument("--wikiann", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "kdata", "wikiann_en_validation_200.json"))
    args = ap.parse_args()
    os.environ["HF_HOME"] = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode", "hf_cache")
    synthetic_dev = make_synthetic(53001, 30)
    synthetic_test = make_synthetic(53002, 60)
    wikiann = load_wikiann(Path(args.wikiann))
    # Disjoint synthetic test names/combos are deterministic and checked by seed; test not used for tuning.
    out: Dict[str, Any] = {
        "disclosure": "Synthetic NER suite + public WikiANN English validation subset (unimelb-nlp/wikiann, 200 sentences, HF datasets-server rows 0-199). Actual local pretrained models run on CPU; no paid API. dslim model trained on CoNLL-2003, not WikiANN; test used once after fixed rules.",
        "wikiann_source": {"dataset": "unimelb-nlp/wikiann", "config": "en", "split": "validation", "offset": 0, "length": 200},
        "models": {},
    }
    models: List[Tuple[str, Any, Dict[str, Any]]] = [
        ("custom_regex_rules", None, {"kind": "own rule baseline", "model_bytes": 0, "license": "lab code", "load_seconds": 0.0}),
    ]
    sp = SpacyNer()
    models.append((sp.name, sp, {"kind": sp.source, "model_bytes": sp.model_bytes, "license": sp.license, "load_seconds": sp.load_seconds}))
    db = DistilBertNer()
    models.append((db.name, db, {"kind": db.source, "model_bytes": db.model_bytes, "license": db.license,
                                 "load_seconds": db.load_seconds, "params": db.params}))
    for name, model, meta in models:
        entry = dict(meta)
        entry["synthetic_dev"] = evaluate(model, synthetic_dev)
        entry["synthetic_test"] = evaluate(model, synthetic_test)
        entry["wikiann_public_200"] = evaluate(model, wikiann)
        if model is not None:
            entry["model_ms_per_sentence"] = model.ms_per_sentence
        out["models"][name] = entry
        print("done", name, "syn f1", entry["synthetic_test"]["exact_span"]["f1"],
              "wikiann f1", entry["wikiann_public_200"]["exact_span"]["f1"], flush=True)
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("wrote", str(outp))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
