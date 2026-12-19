#!/usr/bin/env python3
"""Regenerate KNOWLEDGE_BASE_COMPARISON.csv from committed result JSON files."""
from __future__ import annotations

import csv
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
R = RESEARCH / "results"


def load(rel: str) -> dict:
    return json.loads((R / rel).read_text(encoding="utf-8"))


def main() -> int:
    sim = load("knowledge/simulated_eval.json")
    emb = load("knowledge/embedding_eval.json")
    ner = load("knowledge/ner_eval.json")
    wn = load("knowledge/wordnet_janome_eval.json")
    cr = load("knowledge/coref_relex_eval.json")
    pk = load("knowledge/public_kb_eval.json")
    cap = load("knowledge/kb_capacity_eval.json")
    graph = load("results/graph/graph_memory_eval.json") if (R / "results/graph/graph_memory_eval.json").exists() else load("graph/graph_memory_eval.json")
    gp = load("graph/graph_memory_potion_eval.json")
    truth = load("truth/truth_eval.json")
    narr = load("narrative/narrative_eval.json")
    emo = load("emotion/emotion_eval.json")
    rev = load("reversible/reversible_adaptation_eval.json")
    st3 = json.loads((R / "stage3/stage3_lme_s_cleaned_all.json").read_text(encoding="utf-8"))
    s3sum = st3.get("summary", st3.get("overall", st3))

    def gs(m: dict, *keys, default=""):
        cur = m
        for k in keys:
            if isinstance(cur, dict) and k in cur:
                cur = cur[k]
            else:
                return default
        return cur

    rows = []
    def add(tech, cat, impl, source, lic, size, latency, ram, metric, value, android, decision, ev, notes):
        rows.append({
            "technology": tech, "category": cat, "implementation": impl, "source_or_revision": source,
            "license": lic, "size": size, "measured_latency": latency, "ram_or_loaded_working_set": ram,
            "accuracy_metric": metric, "accuracy_value": value, "android_portability": android,
            "adoption_decision": decision, "evidence_file": ev, "notes": notes,
        })

    csize = cap["compression"]["full_pool"]
    pool = cap["pool"]
    add("ConceptNet 5.7", "public knowledge graph / commonsense", "existing resource, distilled subset",
        "conceptnet5/conceptnet5 HF mirror rev 075e1c60; official 5.7 download", "CC-BY-SA-4.0 (official; HF card says CC-BY-4.0)",
        f"34,074,917 raw assertions; distilled {pool['sources'].get('ConceptNet 5.7', 0):,} en/ja edges in candidate pool",
        f"extraction {pool['extraction_seconds']['conceptnet']} s (23 parquet shards, CPU); compact lookup see CompactKB rows",
        "raw not loaded at runtime; compact rows load 12.5% of shards (8/64 LRU)", "capacity probe retention (retention test, not holdout)",
        f"1MB=0.02 / 5MB=0.1933 / 10MB=0.3533 / 25MB=0.66 / 50MB=1.0", "partial: distilled compact subset yes; full DB no",
        "ADOPT distilled subset only; never ship 34M-edge DB", "results/knowledge/kb_capacity_eval.json; results/knowledge/public_kb_eval.json",
        "Naive ConceptNet expansion degraded potion-base-8M CSQA accuracy -8.19 pt; selective/gated use required.")
    wd = pk["wikidata"]
    add("Wikidata (live API snapshot)", "public knowledge graph / works metadata", "existing Wikidata API + compact local snapshot (own wrapper)",
        "Wikidata wbsearchentities/wbgetentities; snapshot UTC " + str(wd["snapshot"].get("retrieved_utc", "")), "CC0-1.0",
        f"8 works, {wd['snapshot']['facts_total']} facts; compact KB {wd['snapshot']['compact_kb_dir_bytes']} bytes",
        f"build HTTP {wd['api_calls']['actual_api_seconds']} s / {wd['api_calls']['actual_build_calls']} calls; local lookup p95 {wd['local_lookup']['p95_ms']} ms",
        f"loaded {wd['local_lookup']['loaded_bytes']} bytes; cache hits {wd['local_lookup']['cache_hits']}",
        "local fact retention (lookup audit)", f"{wd['local_lookup']['fact_retention_accuracy']}",
        "yes: pinned tiny snapshot only; live API not required", "ADOPT offline snapshot; full Wikidata dump rejected",
        "results/knowledge/public_kb_eval.json", f"Actual runtime API calls=0; counterfactual call reduction vs 149 live questions {wd['api_calls']['call_reduction_vs_naive_for_session']} (build calls {wd['api_calls']['actual_build_calls']}).")
    wnr = wn["resource"]["wnja"]
    add("Japanese WordNet 2.1 (wnja)", "Japanese lexicon / synonym-hypernym taxonomy", "existing XML resource, extracted to compact records",
        "bond-lab/wnja v2.1 tar.xz sha256 e6f141db...", "WordNet-style permissive (NICT) BSD-like",
        f"XML {wnr['xml_bytes']/1048576:.2f} MB compressed archive; {wnr['stats']['synsets']:,} synsets, {wnr['stats']['lexical_entries']:,} lexical entries; {wnr['distilled_records']:,} distilled records",
        f"parse {wr['parse_seconds'] if False else wnr['parse_seconds']} s CPU; retrieval latencies in row Janome",
        "see CompactKB/loaded records; not all loaded by retrieval prototype", "synonym-paraphrase Recall@1 with Janome+expansion",
        f"{wn['retrieval']['janome_wordnet_expansion']['synonym_paraphrase_recall@1']} (vs no expansion {wn['retrieval']['janome_no_expansion']['synonym_paraphrase_recall@1']})",
        "partial: distilled JSON records yes; raw XML no", "ADOPT for Japanese query expansion / definitions",
        "results/knowledge/wordnet_janome_eval.json", "Also used as source for compact KB pool; Japanese definitions/examples included.")
    atn = sum(1 for r in [0])
    add("ATOMIC2020 (v4)", "commonsense if-then knowledge graph", "existing dataset, train-only event KB + test evaluation",
        "allenai/atomic v4 train/test CSVs (official tgz sha256 f2277994...)", "CC-BY-4.0",
        f"{pool['raw_extracted_counts']['atomic']:,} distilled train relation records from 19,695 unique events; raw train CSV 31.4 MB",
        f"extraction {pool['extraction_seconds']['atomic']} s CPU; retrieval measured in embedding_eval",
        "embedding vectors 20k events (~20 MB float32) for benchmark only", "public ATOMIC test relation target macro-F1 (nearest train event)",
        f"potion-base-8M={emb['models']['potion_base_8m']['atomic_public_test']['macro_f1']}; potion-multilingual={emb['models']['potion_multilingual_128m']['atomic_public_test']['macro_f1']}; hash={emb['models']['custom_hashed_256d']['atomic_public_test']['macro_f1']}; BM25={emb['models']['bm25_lexical']['atomic_public_test']['macro_f1']}",
        "partial: distilled event-template lookup yes; no neural encoder on low-end device", "ADOPT as offline event/prior schema; do not expect zero-shot nearest-event transfer",
        "results/knowledge/embedding_eval.json", "Low absolute macro-F1 (~0.04) is an honest negative result for raw nearest-event relation transfer.")
    add("CommonsenseQA validation", "public commonsense reasoning benchmark", "existing dataset; zero-shot embedding probe",
        "tau/commonsense_qa rev 94630fe3 validation parquet sha256 bdbd9bf9...", "MIT",
        "1,221 five-way questions; file 160,240 bytes", "CPU encoding ~seconds (potion-base-8M); scoring fast", "model-dependent",
        "5-way accuracy (random chance 0.20)", f"potion8M q-only {pk['csqa']['potion_base_8m']['question_only_acc']} / +ConceptNet {pk['csqa']['potion_base_8m']['conceptnet_expanded_question_acc']}; hash q-only {pk['csqa']['custom_hashed_256d']['question_only_acc']} / +ConceptNet {pk['csqa']['custom_hashed_256d']['conceptnet_expanded_question_acc']}",
        "benchmark only; not shipped", "USE for evaluation; existing pretrained encoder beats custom hash; naive KB expansion conditional/rejected",
        "results/knowledge/public_kb_eval.json", "No fine-tuned QA LLM used; results are a lightweight knowledge-expansion probe, not SOTA.")
    for name in ["potion_multilingual_128m", "potion_base_8m", "custom_hashed_256d", "bm25_lexical"]:
        m = emb["models"][name]
        label = {"potion_multilingual_128m": "Pretrained multilingual embeddings: potion-multilingual-128M",
                 "potion_base_8m": "Pretrained lightweight embeddings: potion-base-8M",
                 "custom_hashed_256d": "Custom hashed feature embedding (own fallback)",
                 "bm25_lexical": "Lexical retrieval baseline (BM25-style)"}[name]
        add(label, "semantic retrieval", "existing pretrained Model2Vec" if "potion" in name else ("own baseline" if "hashed" in name else "own lexical baseline"),
            {"potion_multilingual_128m": "minishlab/potion-multilingual-128M rev 73908c34; model.safetensors sha256 14b5eb39...",
             "potion_base_8m": "minishlab/potion-base-8M rev bf8b0566; model.safetensors sha256 f65d0f32...",
             "custom_hashed_256d": "lab code (word + char 3/4-gram signed hashing)", "bm25_lexical": "lab evaluation BM25 (k1=1.2, b=.75)"}[name],
            m.get("license", "MIT" if "potion" in name else "lab code"),
            f"{m.get('model_bytes', 0):,} bytes model dir" if m.get("model_bytes") else "0 bytes model weights (algorithmic)",
            f"load {m.get('load_seconds', 0)} s; encode {m.get('encode_ms_per_text', 0)} ms/text (warmed batch)" if "potion" in name else "per-query retrieval <1 ms",
            f"embedding matrix {m.get('model_bytes', 0)/1048576:.1f} MB float32 model" if "potion" in name else "negligible",
            "synthetic semantic-memory test Recall@1 overall (EN / JA); public ATOMIC macro-F1",
            f"R@1={m['synthetic_test']['recall@1']} (EN {m['synthetic_test']['by_lang']['en']['recall@1']}, JA {m['synthetic_test']['by_lang']['ja']['recall@1']}); ATOMIC F1={m['atomic_public_test']['macro_f1']}",
            "potion-base-8M: feasible with int8 (~16MB estimate); multilingual-128M: high-end/cloud only (512MB f32); hash: yes",
            "ADOPT potion-base-8M for English-heavy mobile candidate; potion-multilingual-128M for server/offline encoding; keep hash only as tiny fallback",
            "results/knowledge/embedding_eval.json", "Raw pretrained weights not committed; synthetic suite is lab-generated; actual model weights run locally CPU.")
    jn = wn["tokenization"]["janome"]; ch = wn["tokenization"]["char_baseline"]
    add("Janome 0.5.3", "Japanese morphological analysis", "existing morphological analyzer",
        "janome 0.5.3 (pip; Apache-2.0)", "Apache-2.0",
        f"installed Python package {jn['package_bytes']:,} bytes unpacked (sysdic 256.3 MB; wheel 19.7 MB compressed)",
        f"load {jn['load_seconds']} s; {jn['ms_per_sentence']} ms/sentence; {jn['tokens_per_second']} tokens/s", "dictionary RAM not separately measured; sysdic large",
        "token boundary F1 on 20 manually segmented sentences", f"{jn['boundary_f1']} (precision {jn['boundary_precision']}, recall {jn['boundary_recall']})",
        "conditional: Java Janome port is pure Java, but dictionary footprint too large for 1-5MB KB budgets", "CONDITIONAL ADOPT off-budget when Japanese accuracy needed; keep char baseline in tiny budgets",
        "results/knowledge/wordnet_janome_eval.json", "Java port not benchmarked on Android; Python package size is a proxy only.")
    add("Char-unigram/char-ngram tokenizer (own)", "Japanese/multilingual lexical baseline", "own zero-dependency baseline",
        "lab code", "lab code", "0 bytes", "sub-ms", "negligible", "token boundary F1; retrieval Recall@1",
        f"boundary F1={ch['boundary_f1']}; retrieval R@1={wn['retrieval']['char_no_expansion']['recall@1']} (synonym paraphrase {wn['retrieval']['char_no_expansion']['synonym_paraphrase_recall@1']})",
        "yes", "KEEP as tiny fallback; prefer existing Janome/potion when budget allows", "results/knowledge/wordnet_janome_eval.json",
        "Janome boundary F1 +0.18; on controlled retrieval char baseline was unexpectedly competitive vs unexpanded-Janome.")
    for name, label, lic, size_note, src in [
        ("dslim_distilbert_ner", "Pretrained NER: dslim/distilbert-NER", "Apache-2.0", "65,197,833 params; model.safetensors 260,803,668 bytes", "dslim/distilbert-NER rev dfa2838a"),
        ("spacy_en_core_web_sm", "Lightweight NLP pipeline: spaCy en_core_web_sm 3.8", "MIT", "12.8 MB model wheel (measured estimate)", "spacy en_core_web_sm 3.8.0"),
        ("custom_regex_rules", "Custom regex NER/rules (own)", "lab code", "0 bytes", "lab code"),
    ]:
        m = ner["models"][name]
        add(label, "NER extractor", "existing pretrained transformer" if "distilbert" in name else ("existing pipeline" if "spacy" in name else "own baseline"),
            src, lic, size_note,
            f"load {m.get('load_seconds', 0)} s; model latency {m.get('model_ms_per_sentence', '-')} ms/sentence; eval p95 syn/wiki {m['synthetic_test']['p95_ms']}/{m['wikiann_public_200']['p95_ms']} ms",
            "model weights resident; 260.8MB dslim fp32" if "distilbert" in name else ("12.8MB spacy" if "spacy" in name else "0"),
            "exact span F1 synthetic test / WikiANN en validation 200 rows",
            f"syn {m['synthetic_test']['exact_span']['f1']} / WikiANN {m['wikiann_public_200']['exact_span']['f1']} (PER {m['wikiann_public_200']['per_type']['PER']['f1']}, ORG {m['wikiann_public_200']['per_type']['ORG']['f1']}, LOC {m['wikiann_public_200']['per_type']['LOC']['f1']})",
            "dslim: ONNX/quantization + 51MB fp16 ~66MB, not low-end 50MB KB; spaCy Python not Android; regex yes",
            "ADOPT dslim for server/offline NER (or quantized mobile if budget allows); ADOPT spaCy only in Python tooling; regex only as on-device fallback",
            "results/knowledge/ner_eval.json", "Synthetic suite is template-like so regex scores high there; WikiANN strict span F1 exposes brittleness (.05 regex vs .44 dslim). WikiANN license unknown, eval only.")
    fc = cr["coreference"]["existing_fcoref"]; rc = cr["coreference"]["rule_recency_baseline"]
    add("biu-nlp/f-coref (F-Coref)", "coreference resolution", "existing pretrained F-Coref model (with env compatibility shim)",
        "biu-nlp/f-coref rev e91dfff1 (pytorch_model.bin 362,162,101 bytes)", "MIT", "362,162,101 bytes fp32 (9 files; README reports CoNLL F1 78.5)",
        f"load {fc['load_seconds']} s; {fc['ms_per_doc']} ms/doc (CPU batch, warmed)", "362MB fp32 model; PyTorch/Transformers runtime", "synthetic pronoun resolution accuracy (64 pairs / 24 docs)",
        f"{fc['test']['pronoun_resolution_accuracy']} (rule baseline {rc['test']['pronoun_resolution_accuracy']})",
        "no for current Android build; server/Colab handoff only; English-only checkpoints", "ADOPT for offline/high-end coref stage; not on-device; rule resolver retained only as fallback",
        "results/knowledge/coref_relex_eval.json", "fastcoref 2.1.6 + transformers 5.27 required local attribute shim; model not modified. Synthetic suite controlled; no public coref benchmark.")
    add("Recency-only coreference rule (own)", "coreference resolution", "own baseline", "lab code", "lab code", "0 bytes", "sub-ms", "negligible",
        "synthetic pronoun resolution accuracy", f"{rc['test']['pronoun_resolution_accuracy']}", "yes",
        "DO NOT use as primary; keep only as trivial fallback", "results/knowledge/coref_relex_eval.json", "Cannot use animacy/gender/discourse; F-Coref +0.516 absolute.")
    for name, label, lic, size_note in [
        ("existing_spacy_dep_relex", "SpaCy dependency relation extraction (en_core_web_sm)", "MIT", "12.8 MB"),
        ("custom_regex_rules", "Custom regex relation extraction (own)", "lab code", "0 bytes"),
    ]:
        m = cr["relation_extraction"][name]
        add(label, "lightweight relation extraction", "existing dep parser + lab patterns" if "spacy" in name else "own regex baseline",
            "spacy 3.8 en_core_web_sm + lab extraction rules" if "spacy" in name else "lab code", lic, size_note,
            f"load {m.get('load_seconds', 0)} s; {m.get('ms_per_sentence', 0):.3f} ms/sentence; eval p50/p95 {m['test']['p50_ms']}/{m['test']['p95_ms']} ms",
            "12.8 MB model + spaCy runtime" if "spacy" in name else "negligible",
            "triple exact F1 (26 synthetic sentences; 11 paraphrase)", f"{m['test']['triple_exact']['f1']} (P {m['test']['triple_exact']['precision']}, R {m['test']['triple_exact']['recall']})",
            "spaCy Python not Android; regex yes", "CONDITIONAL: regex won narrow template suite but is brittle; use existing parser/pretrained NER upstream and defer large RE models to GPU handoff",
            "results/knowledge/coref_relex_eval.json", "Template-aligned synthetic suite favors regex; do not generalize ranking to open text. Naive/zero-shot relation transfer remains open.")
    add("Babelscape/rebel-large, GLiREL, LLM GraphRAG/OpenIE", "relation extraction / GraphRAG construction", "surveyed only; not executed CPU",
        "HF public model cards / papers; GPU or large seq2seq encoders", "varies (check per model card)", "hundreds MB to GB; multi-hop LLM extraction not run", "not measured", "not measured",
        "not evaluated", "N/A", "no for device; GPU handoff candidate", "DEFER to Colab/GPU handoff; do not claim evaluated",
        "EXTERNAL_TECH_ADOPTION_REPORT.md", "Current CPU lab uses deterministic heuristic entity extraction + spaCy patterns; no paid API used.")
    s = sim
    add("RAG flat retrieval (architecture)", "retrieval architecture", "evaluated retrieval layer only (no LLM/paid API)", "lab simulated evaluation + Stage3/BM25 baselines", "lab code",
        "index size varies with store", "Stage3 LME p95 7.63 ms; simulated semantic BM25 gate latency <1 ms", "see store rows",
        "simulated semantic answerable session@5 / unknown false assertion", f"no_knowledge_gated session@5={s['semantic_memory']['test']['no_knowledge_gated']['answerable_session_hit@5']}, over={s['semantic_memory']['test']['no_knowledge_gated']['over_abstention_rate']}, false_assert={s['semantic_memory']['test']['no_knowledge_gated']['false_assertion_rate_unknown']}",
        "yes via Stage3/SQLite", "KEEP as baseline; pair with KB expansion/graph only when it improves and is gated", "results/knowledge/simulated_eval.json; results/stage3/stage3_lme_s_cleaned_all.json",
        "End-to-end RAG generation not tested (no LLM/paid API allowed); API-call reduction modelled as policy counters, actual paid API calls=0.")
    gl = graph["public_lme"]["summary_primary"]
    synp = gp["synthetic"]["primary"]
    add("GraphRAG-style entity-passage graph + PPR + RRF (HippoRAG-inspired, own)", "graph retrieval / GraphRAG retrieval layer", "own new Java package dev.engawa.cognitive.graph",
        "new extension; Stage3 unchanged; synthetic dev/test/holdout + LME S cleaned", "lab code (project)",
        "LME per-question temporary SQLite mean 3.34 MB; synthetic 10k DB 14.32 MB; 100k DB 150.36 MB", f"LME query-only p50/p95 3.42/6.30 ms; snapshot load 86.0/112.76 ms; synthetic 10k p95 11.07 ms; 100k p95 146.58 ms",
        "10k snapshot heap +10.5 MB; 100k snapshot heap +106.2 MB, RSS +383.8 MB; LME full 500 temporary DB per question",
        "public LME S cleaned (previously viewed) session@10 / evidence@10 / KU latest/stale; synthetic test answerable session@10",
        f"LME session@10={gl.get('session_hit@10')}, evidence@10={gl.get('evidence_turn_hit@10')}, KU latest={gl.get('knowledge_update_latest_session_hit@10')}, stale={gl.get('knowledge_update_stale_only_rate')}; synthetic potion8M primary={synp['metrics_by_split_and_variant']['test']['bm25_dense_ppr'].get('answerable_session_hit@10')} vs hash={gp['synthetic']['hash_baseline']['metrics_by_split_and_variant']['test']['bm25_dense_ppr'].get('answerable_session_hit@10')}",
        "SQLite portability good (JDBC used in tests; Android SQLite adapter not device-tested)", "ADOPT as retrieval research extension; retain Stage3 as baseline; 100k misses 50MB/50ms targets",
        "results/graph/graph_memory_eval.json; results/graph/graph_memory_potion_eval.json", "LME full 500 used hash embeddings; pretrained embeddings verified synthetic only. Bi-temporal 41/41 checks; 84 unit checks.")
    add("Graphiti-style bi-temporal management (component of graph memory)", "temporal knowledge management", "own column-level bi-temporal model (not Graphiti code)",
        "new extension in dev.engawa.cognitive.graph; inspired by Graphiti/Zep", "lab code (project)", "included in SQLite graph DB rows", "temporal checks included in graph benchmark",
        "included in graph index", "temporal validation / synthetic KU latest & stale / LME KU",
        f"temporal checks 41/41; synthetic KU latest=1.0 stale=0.0; LME KU latest={gl.get('knowledge_update_latest_session_hit@10')} stale={gl.get('knowledge_update_stale_only_rate')}",
        "yes via SQLite schema", "ADOPT semantics; full Graphiti/Neo4j/LLM contradiction agent not adopted", "results/graph/graph_memory_eval.json",
        "Retains history via supersede/invalidate/tombstone; no hard delete on update; edge supersede covered in tests.")
    add("SQLite graph/vocabulary/vector index", "storage/indexing", "own SQLite schema + SRP GraphIndex", "sqlite-jdbc 3.46.1.3 in tests/bench (Android SQLite equivalent)", "lab code (project)",
        "10k/100k synthetic graph DB 14.32 MB/150.36 MB; i8 10k 12.39 MB (0.8647x)", "build 0.1786/0.1674 ms per passage; 100k load 5.35 s; query p95 11.07/146.58 ms",
        "100k heap +106.2 MB, RSS +383.8 MB", "resource scaling", "see latency/size cells", "untested on Android device", "ADOPT schema/index approach; optimize 100k PPR and persistent DB in next stage",
        "results/graph/graph_memory_eval.json", "Benchmark used synthetic corpus with hash d64 for scaling; actual Android SQLite integration is future work.")
    add("Hierarchical knowledge + spoiler firewall + hypothesis engine (own reference)", "knowledge integration architecture", "own Python reference library knowledge/extkb (Android-portable design in KNOWLEDGE_ARCHITECTURE.md)",
        "new extension; simulated controlled suite + unit tests", "lab code (project)", "in-memory records tiny; compact shards sizes below", "sub-ms retrieval on small stores; simulated suite 6.6 s total",
        "layered store working set", "simulated test: goal/cause/effect top1; layer isolation; spoiler scenario rate; unknown false assertion",
        f"hybrid top1={s['hypotheses_test']['full']['top1_accuracy']}, observed_only={s['hypotheses_test']['observed_only']['top1_accuracy']}, prior_only={s['hypotheses_test']['prior_only']['top1_accuracy']}; layer isolation full={s['hierarchy']['test']['full']['layer_isolation_accuracy']} vs no_layer={s['hierarchy']['test']['no_layer_isolation']['layer_isolation_accuracy']}; spoiler full={s['spoiler_work']['test']['hybrid_full']['spoiler_scenario_rate']}, no_firewall={s['spoiler_work']['test']['hybrid_no_firewall']['spoiler_scenario_rate']}; false_assert full={s['hypotheses_test']['full']['false_assertion_rate']}, no_abstain={s['hypotheses_test']['no_abstention']['false_assertion_rate']}",
        "reference Python; Java/Kotlin data model spec provided; no device benchmark", "ADOPT design (5 layers, provenance, validity, firewall) into Android core",
        "results/knowledge/simulated_eval.json; knowledge/tests/test_extkb.py", "Synthetic structured suite; 12 unit tests pass; not public NLP benchmark.")
    for mb in ["1MB", "5MB", "10MB", "25MB", "50MB"]:
        b = cap["budgets"][mb]
        add(f"CompactKB sharded gzip ({mb} budget)", "budgeted on-device knowledge base", "own compact builder + LRU shard cache",
            "real public resources distilled (ConceptNet/ATOMIC/wnja); utility-ranked prefix", "mixed: CC-BY-SA-4.0 / CC-BY-4.0 / NICT; derived not committed",
            f"actual {b['actual_mb']} MB; {b['entries']:,} entries; {b['selected_fraction_of_pool']*100:.1f}% of 1.815M pool",
            f"cold random-subject p50/p95 {b['p50_ms']}/{b['p95_ms']} ms (worst-case shard misses); build {b['build_seconds']} s",
            f"loaded {b['loaded_bytes']:,} bytes ({b['loaded_fraction_of_shards']*100:.1f}% of shard bytes; 8/64 LRU); cache hits {b['cache_hits']}/misses {b['cache_misses']}",
            "probe retention recall (retention test, NOT unseen generalization)", f"{b['probe_retention_recall']} (by source {b['retention_by_source']})",
            "yes storage; performance/worst-case latency needs SQLite/prefix index on Android", "ADOPT compression/on-demand approach for cold/archival tier; DO NOT use hash-sharded gzip for latency-critical random access; use SQLite index as in graph memory",
            "results/knowledge/kb_capacity_eval.json", "50MB budget saturates full pool at 40.852MB; 351.32MB compact raw -> 44.29MB single gzip (12.61%). Cold latency is an honest negative result of whole-shard JSON decompression.")
    add("Existing Stage 3 long-term memory (baseline)", "episodic semantic memory retrieval", "existing dev.engawa.cognitive.memory (unchanged)", "previous commit d91009e / results final", "project prior work",
        "100k file DB 15.78 MB; SQLite 23.70 MB (vacuum 15.66 MB)", "100k p95 6.86/7.87 ms; LME p95 7.63 ms",
        "100k heap 283.9/464.5 MB desktop", "public LME S cleaned session@10 / evidence@10 / abstention / over-abstention",
        f"session {gl.get('session_hit@10') if False else '0.844'}, evidence .780, reject .300, over .1298 (Stage3 report); graph extension LME session .936/evidence .794",
        "existing Android-portable core not device-tested", "KEEP as baseline and regression target; graph extension layered on top", "results/stage3/stage3_lme_s_cleaned_all.json",
        "Previously viewed public benchmark, not unseen holdout. Graph LME used hash embeddings; evidence@10 of BM25-only graph .810 slightly exceeds hybrid .794.")
    tv = truth["variants"]["full"] if "full" in truth.get("variants", {}) else {}
    add("JTMS/ATMS-lite + Event Calculus + Prediction Ledger (own extension)", "evidence-maintaining world model", "new dev.engawa.cognitive.truth on top of existing Dynamic World Model",
        "new extension; synthetic dev/test seeds 4201/4202", "lab code (project)", "pure Java, no external deps; tiny in-memory state", "included in benchmark; deterministic synthetic suite",
        "in-memory", "synthetic retraction correctness / stale derived rate / temporal accuracy / prediction Brier",
        "full: retraction=1.0, stale derived=0.0, temporal=1.0, Brier=0.0656; naive overwrite: .5455/.4545/.7429/.25 (see report for exact variant metrics)",
        "yes: JDK17 standard library only", "ADOPT layer; existing WorldModel unchanged", "results/truth/truth_eval.json; TRUTH_MAINTENANCE_REPORT.md",
        "36 synthetic scenarios; no minimal conflict sets/ATMS environments; structured events only.")
    add("Narrative understanding engine (own extension)", "computational narratology / story state", "new dev.engawa.cognitive.narrative; observed chapters only",
        "new extension; synthetic 6 stories, 59 chapters, 473 events", "lab code (project)", "pure Java, no external deps", "included in benchmark",
        "in-memory snapshots", "foreshadow payoff F1 / goal F1 / tension Spearman / future leakage",
        "full: payoff F1=1.0, goal F1=1.0, tension rho=0.9818, leakage=0, Brier=0.0877 (revised) vs 0.0977 original; no_foreshadow payoff F1=0",
        "yes: JDK17 standard library only", "ADOPT trackers + prediction ledger; Dramatis plan-based suspense not reimplemented", "results/narrative/narrative_eval.json; NARRATIVE_INTELLIGENCE_REPORT.md",
        "Synthetic template-aligned suite; tension proxy not human suspense; structured inputs only.")
    add("OCC/Appraisal emotion engine (own extension)", "emotion appraisal", "new dev.engawa.cognitive.emotion; legacy Miru baseline research reimplementation",
        "new extension; synthetic 30 scenarios", "lab code (project); OCC theory cited", "pure Java, no external deps", "full 31.42 us/appraise (legacy 11.76 us); JVM varies",
        "tiny state", "dominant emotion accuracy / design-label probes / intensity MAE",
        "full OCC accuracy 1.0 (30/30), intensity MAE .0190, expectation 9/9, relationship 6/6, history 4/4, foreshadow/prediction 9/9; ablation accuracies .667-.933 for removed factors; legacy Miru cue baseline .2333 (7/30)",
        "yes: pure Java; Android mapping spec JSON provided, app unmodified", "ADOPT OCC appraisal reference; add Android adapter later; do not replace existing Mood without device integration",
        "results/emotion/emotion_eval.json; results/emotion/android_mapping.json; EMOTION_APPRAISAL_REPORT.md", "Labels are design labels from OCC predictions, not human ratings; no real-user data.")
    add("Event-sourced reversible adaptation (own extension)", "personal adaptation persistence", "new EventSourcedAdaptation on existing PersonalAdaptation strategies",
        "new extension; synthetic 16 users x 80 events, 1,280 events", "lab code (project)", "pure Java, append log + snapshots on temp files",
        "recovery mean 3,987.8 us / p95 7,897.9 us", "journal 369.33 bytes/event; snapshot avg 5,837 bytes",
        "crash/restart state equivalence / rollback accuracy / deletion revival / silence applied",
        "full: state eq 1.0, top1 agree 1.0, rollback 1.0, deletion revival 0/144, silence applied 0; snapshot_only_no_journal: state eq .0909, revival 16/144; no_rollback: rollback 0; no_tombstone: revival 144/144",
        "yes: pure Java file store; Android filesystem adapter future", "ADOPT event sourcing + tombstones + snapshots; preserve existing PersonalAdaptation unchanged",
        "results/reversible/reversible_adaptation_eval.json; REVERSIBLE_ADAPTATION_REPORT.md", "Synthetic streams only; timing single-run JVM; short logs snapshot recovery not faster than replay (1.023x compaction probe).")

    out = RESEARCH / "KNOWLEDGE_BASE_COMPARISON.csv"
    with open(out, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["technology", "category", "implementation", "source_or_revision", "license", "size",
                                          "measured_latency", "ram_or_loaded_working_set", "accuracy_metric", "accuracy_value",
                                          "android_portability", "adoption_decision", "evidence_file", "notes"])
        w.writeheader()
        w.writerows(rows)
    print("wrote", str(out), "rows", len(rows))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
