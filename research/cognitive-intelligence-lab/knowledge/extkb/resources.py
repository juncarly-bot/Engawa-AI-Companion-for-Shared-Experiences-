"""Offline parsers/distillers for public knowledge resources (never shipped in full).

All functions take a local cache directory (downloaded by the reproduction script to a temp
directory, not committed): ConceptNet 5.7 parquet shards, ATOMIC2020 CSVs, Japanese WordNet 2.1
WN-LMF XML. They return compact KnowledgeItem dicts suitable for ``build_sharded_kb``.
Licenses: ConceptNet CC BY-SA 4.0, ATOMIC CC BY 4.0, Japanese WordNet WordNet-style permissive.
"""
from __future__ import annotations

import csv
import hashlib
import json
import os
import re
import unicodedata
import urllib.parse
import xml.etree.ElementTree as ET
import zlib
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any, Dict, Iterable, Iterator, List, Optional, Tuple


def _hid(prefix: str, *parts: Any) -> str:
    h = hashlib.sha1("|".join(str(p) for p in parts).encode("utf-8")).hexdigest()[:12]
    return f"{prefix}:{h}"


def _clean_concept(raw: str) -> Tuple[str, str]:
    """Return (lang, cleaned term) from a ConceptNet URI like /c/en/foo/n."""
    if not isinstance(raw, str) or not raw.startswith("/c/"):
        return "", ""
    parts = raw.split("/")
    # ['', 'c', lang, term, pos?]
    if len(parts) < 4:
        return "", ""
    lang = parts[2]
    term = parts[3]
    if len(parts) > 4 and parts[4] in ("n", "v", "a", "r", "s"):
        pass
    term = urllib.parse.unquote(term).replace("_", " ").strip()
    term = re.sub(r"\s+", " ", term)
    return lang, term


def _has_japanese(s: str) -> bool:
    return bool(re.search(r"[\u3040-\u30ff\u3400-\u9fff]", s or ""))


CONCEPTNET_REL_MAP = {
    "/r/IsA": "is_a", "/r/PartOf": "part_of", "/r/HasA": "has_a", "/r/UsedFor": "used_for",
    "/r/CapableOf": "capable_of", "/r/AtLocation": "at_location", "/r/Causes": "causes",
    "/r/HasSubevent": "has_subevent", "/r/HasPrerequisite": "has_prerequisite",
    "/r/MotivatedByGoal": "motivated_by_goal", "/r/Desires": "desires",
    "/r/CausesDesire": "causes_desire", "/r/HasProperty": "has_property",
    "/r/ReceivesAction": "receives_action", "/r/MannerOf": "manner_of",
    "/r/HasFirstSubevent": "has_first_subevent", "/r/HasLastSubevent": "has_last_subevent",
    "/r/SimilarTo": "similar_to", "/r/Antonym": "antonym", "/r/Synonym": "synonym",
    "/r/RelatedTo": "related_to", "/r/DistinctFrom": "distinct_from",
    "/r/InstanceOf": "instance_of", "/r/DefinedAs": "defined_as", "/r/MadeOf": "made_of",
    "/r/Entails": "entails", "/r/CreatedBy": "created_by", "/r/NotDesires": "not_desires",
    "/r/NotCapableOf": "not_capable_of", "/r/NotHasProperty": "not_has_property",
    "/r/genre": "genre", "/r/genus": "genus", "/r/influencedBy": "influenced_by",
    "/r/occupation": "occupation", "/r/language": "language", "/r/field": "field",
    "/r/knownFor": "known_for", "/r/product": "product", "/r/capital": "capital",
    "/r/SymbolOf": "symbol_of",
}
CONCEPTNET_PRIORITY = {
    "motivated_by_goal": 0.95, "causes": 0.96, "is_a": 0.92, "used_for": 0.9, "at_location": 0.88,
    "part_of": 0.86, "capable_of": 0.84, "has_prerequisite": 0.86, "desires": 0.84,
    "causes_desire": 0.86, "has_subevent": 0.82, "has_property": 0.82, "has_a": 0.82,
    "antonym": 0.8, "synonym": 0.78, "similar_to": 0.66, "related_to": 0.48, "instance_of": 0.8,
    "defined_as": 0.84, "made_of": 0.82, "entails": 0.8, "created_by": 0.8, "manner_of": 0.72,
    "receives_action": 0.7, "distinct_from": 0.72, "genre": 0.8, "genus": 0.8,
    "occupation": 0.8, "language": 0.78, "field": 0.78, "known_for": 0.8, "product": 0.78,
    "capital": 0.86, "influenced_by": 0.76, "symbol_of": 0.68, "not_desires": 0.6,
    "not_capable_of": 0.58, "not_has_property": 0.58, "has_first_subevent": 0.72,
    "has_last_subevent": 0.72,
}


def extract_conceptnet(parquet_dir: str | Path, *, synonym_cap: int = 220000,
                       related_cap: int = 220000, max_term_len: int = 80) -> List[Dict[str, Any]]:
    """Extract high-value English/Japanese ConceptNet edges with deterministic caps.

    Excludes huge etymological/URL/context relations. Synonym and RelatedTo edges are hash-sampled
    (uniform deterministic) and capped so the candidate pool spans >50 MB compressed without
    importing the 34M-edge database wholesale.
    """
    import pyarrow.compute as pc
    import pyarrow.parquet as pq

    files = sorted(Path(parquet_dir).glob("*.parquet"))
    skip = {"/r/ExternalURL", "/r/FormOf", "/r/DerivedFrom", "/r/EtymologicallyRelatedTo",
            "/r/EtymologicallyDerivedFrom", "/r/HasContext"}
    out: List[Dict[str, Any]] = []
    syn_n = rel_n = 0
    syn_stride, rel_stride = 13, 10
    for p in files:
        tbl = pq.read_table(p, columns=["rel", "arg1", "arg2", "weight"])
        if tbl.num_rows == 0:
            continue
        a = tbl["arg1"]
        mask = pc.or_(pc.starts_with(a, "/c/en/"), pc.starts_with(a, "/c/ja/"))
        rel = tbl["rel"]
        rl = rel.to_pylist()
        # Keep only allowed relations and en/ja source concepts.
        keep_rel = [r for r in rl if r not in skip and r in CONCEPTNET_REL_MAP]
        if not keep_rel:
            continue
        ft = tbl.filter(mask).to_pylist()
        for row in ft:
            r = row["rel"]
            if r in skip or r not in CONCEPTNET_REL_MAP:
                continue
            lang, subj = _clean_concept(row["arg1"])
            if lang not in ("en", "ja") or not subj or len(subj) > max_term_len:
                continue
            # Require arg2 to be a concept (any language); clean target surface.
            tlang, obj = _clean_concept(row["arg2"])
            if not obj or len(obj) > max_term_len:
                continue
            rel_name = CONCEPTNET_REL_MAP[r]
            if rel_name == "synonym":
                if zlib.crc32((row["arg1"] + "|" + row["arg2"]).encode("utf-8")) % syn_stride != 0:
                    continue
                if syn_n >= synonym_cap:
                    continue
                syn_n += 1
            elif rel_name == "related_to":
                if zlib.crc32((row["arg1"] + "|" + row["arg2"]).encode("utf-8")) % rel_stride != 0:
                    continue
                if rel_n >= related_cap:
                    continue
                rel_n += 1
            try:
                weight = float(row["weight"] or 1.0)
            except (TypeError, ValueError):
                weight = 1.0
            conf = round(min(0.95, 0.66 + 0.11 * max(0.0, min(2.0, weight))), 4)
            prior = CONCEPTNET_PRIORITY.get(rel_name, 0.62)
            utility = round(0.55 * prior + 0.35 * conf + (0.05 if weight >= 2.0 else 0.0) + (0.02 if lang == "ja" else 0.0), 4)
            out.append({
                "id": _hid("cn", lang, rel_name, subj, obj), "layer": "general", "subject": subj,
                "relation": rel_name, "object": obj, "provenance": "external",
                "source": "ConceptNet 5.7", "license": "CC-BY-SA-4.0", "confidence": conf,
                "lang": lang, "status": "active", "utility": utility,
                "attrs": {"raw_relation": r, "weight": weight, "source_lang": lang,
                          "target_lang": tlang},
            })
    return out


ATOMIC_REL_PRIORITY = {
    "xintent": 0.96, "xeffect": 0.9, "oeffect": 0.9, "xreact": 0.86, "oreact": 0.86,
    "xwant": 0.86, "owant": 0.82, "xneed": 0.84, "xattr": 0.76,
}
ATOMIC_REL_MAP = {
    "xIntent": "xintent", "xEffect": "xeffect", "oEffect": "oeffect", "xReact": "xreact",
    "oReact": "oreact", "xWant": "xwant", "oWant": "owant", "xNeed": "xneed", "xAttr": "xattr",
}


def extract_atomic(atomic_dir: str | Path, *, split: str = "train") -> List[Dict[str, Any]]:
    """Aggregate ATOMIC2020 train (or dev) into event -> relation -> target records."""
    name = {"train": "v4_atomic_trn.csv", "dev": "v4_atomic_dev.csv", "test": "v4_atomic_tst.csv"}[split]
    path = Path(atomic_dir) / name
    agg: Dict[str, Dict[str, set]] = defaultdict(lambda: defaultdict(set))
    with open(path, encoding="utf-8", newline="") as f:
        rd = csv.DictReader(f)
        for row in rd:
            ev = (row.get("event") or "").strip()
            if not ev:
                continue
            for raw_col, rel in ATOMIC_REL_MAP.items():
                try:
                    vals = json.loads(row.get(raw_col) or "[]")
                except Exception:
                    vals = []
                for v in vals:
                    v = str(v).strip()
                    if not v or v.lower() == "none" or len(v) > 140:
                        continue
                    agg[ev][rel].add(v)
    out: List[Dict[str, Any]] = []
    for ev, rels in agg.items():
        for rel, vals in rels.items():
            # Sort for deterministic output; cap extreme fan-out (e.g. xAttr) to 20 targets.
            for v in sorted(vals)[:20]:
                prior = ATOMIC_REL_PRIORITY.get(rel, 0.78)
                conf = round(0.72 + 0.12 * prior, 4)
                utility = round(0.7 * prior + 0.2 * conf + 0.03, 4)
                out.append({
                    "id": _hid("at", rel, ev, v), "layer": "general", "subject": ev,
                    "relation": rel, "object": v, "provenance": "external",
                    "source": f"ATOMIC2020 {split}", "license": "CC-BY-4.0", "confidence": conf,
                    "lang": "en", "status": "active", "utility": utility,
                    "attrs": {"event_template": ev, "relation": rel},
                })
    return out


def parse_wordnet_ja(xml_path: str | Path) -> Dict[str, Any]:
    """Parse Japanese WordNet 2.1 WN-LMF XML into raw synset/lemma structures."""
    syn: Dict[str, Dict[str, Any]] = {}
    lemma_syn: Dict[str, List[str]] = defaultdict(list)
    pos = Counter()
    for ev, el in ET.iterparse(str(xml_path), events=("end",)):
        if el.tag == "LexicalEntry":
            lemma = None
            for c in el:
                if c.tag == "Lemma":
                    lemma = (c.get("writtenForm") or "").strip()
                elif c.tag == "Sense" and lemma is not None:
                    sid = c.get("synset") or ""
                    if sid:
                        lemma_syn[sid].append(lemma)
            el.clear()
        elif el.tag == "Synset":
            sid = el.get("id") or ""
            d = {"id": sid, "pos": el.get("partOfSpeech") or "", "defs": [], "examples": [], "rels": []}
            pos[d["pos"]] += 1
            for c in el:
                if c.tag == "Definition" and c.text:
                    d["defs"].append(c.text.strip())
                elif c.tag == "Example" and c.text:
                    d["examples"].append(c.text.strip())
                elif c.tag == "SynsetRelation":
                    d["rels"].append((c.get("relType") or "", c.get("target") or ""))
            if sid:
                syn[sid] = d
            el.clear()
    for sid, lemmas in lemma_syn.items():
        if sid in syn:
            seen = []
            for l in lemmas:
                if l and l not in seen:
                    seen.append(l)
            syn[sid]["lemmas"] = seen
        else:
            syn[sid] = {"id": sid, "pos": "", "defs": [], "examples": [], "rels": [], "lemmas": seen}
    return {"synsets": syn, "stats": {"synsets": len(syn), "lexical_entries": sum(len(v) for v in lemma_syn.values()),
                                        "pos": dict(pos)}}


def _primary_ja_lemmas(lemmas: List[str]) -> List[str]:
    ja = [l for l in lemmas if _has_japanese(l)]
    return ja if ja else []


def extract_wordnet_ja(parsed: Dict[str, Any], *, synonym_cap: int = 60000) -> List[Dict[str, Any]]:
    syn = parsed["synsets"]
    out: List[Dict[str, Any]] = []
    syn_pairs = 0
    for sid, d in syn.items():
        lemmas = _primary_ja_lemmas(d.get("lemmas", []))
        if not lemmas:
            continue
        prim = lemmas[0]
        defs = [x for x in d.get("defs", []) if x]
        if defs:
            obj = defs[0][:180]
            out.append({
                "id": _hid("wnja", "def", sid), "layer": "general", "subject": prim,
                "relation": "definition", "object": obj, "provenance": "external",
                "source": "Japanese WordNet 2.1", "license": "WordNet-style permissive (NICT)",
                "confidence": 0.88, "lang": "ja", "status": "active", "utility": 0.8,
                "attrs": {"synset": sid, "pos": d.get("pos", "")},
            })
        for ex in d.get("examples", [])[:1]:
            out.append({
                "id": _hid("wnja", "ex", sid), "layer": "general", "subject": prim,
                "relation": "example", "object": ex[:180], "provenance": "external",
                "source": "Japanese WordNet 2.1", "license": "WordNet-style permissive (NICT)",
                "confidence": 0.82, "lang": "ja", "status": "active", "utility": 0.7,
                "attrs": {"synset": sid, "pos": d.get("pos", "")},
            })
        for other in lemmas[1:4]:
            if other == prim or syn_pairs >= synonym_cap:
                continue
            syn_pairs += 1
            out.append({
                "id": _hid("wnja", "syn", sid, prim, other), "layer": "general", "subject": prim,
                "relation": "synonym", "object": other, "provenance": "external",
                "source": "Japanese WordNet 2.1", "license": "WordNet-style permissive (NICT)",
                "confidence": 0.84, "lang": "ja", "status": "active", "utility": 0.76,
                "attrs": {"synset": sid, "pos": d.get("pos", "")},
            })
        # Synset relation edges (hypernym/hyponym/antonym/similar/meronym...)
        for rtype, target in d.get("rels", []):
            if target not in syn:
                continue
            tl = _primary_ja_lemmas(syn[target].get("lemmas", []))
            if not tl:
                continue
            rel = {"hypernym": "hypernym", "hyponym": "hyponym", "instance_hypernym": "hypernym",
                   "instance_hyponym": "hyponym", "antonym": "antonym", "similar": "similar_to",
                   "mero_part": "meronym", "holo_part": "holonym", "entails": "entails"}.get(rtype, rtype)
            utility = 0.86 if rel in ("hypernym", "hyponym", "antonym") else 0.72
            out.append({
                "id": _hid("wnja", "rel", rtype, sid, target), "layer": "general", "subject": prim,
                "relation": rel, "object": tl[0], "provenance": "external",
                "source": "Japanese WordNet 2.1", "license": "WordNet-style permissive (NICT)",
                "confidence": 0.85 if rel in ("hypernym", "hyponym") else 0.8, "lang": "ja",
                "status": "active", "utility": utility,
                "attrs": {"synset": sid, "target_synset": target, "raw_relation": rtype},
            })
    return out
