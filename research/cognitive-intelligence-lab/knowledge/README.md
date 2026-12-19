# knowledge/ — Existing knowledge integration research (CPU, no paid API)

Reference library + reproducible evaluations for the additional research:
- `extkb/`: dependency-free reference runtime (`hierarchy.py` 5-layer store, `spoiler.py` watched-progress firewall, `hypotheses.py` multi-hypothesis/evidence/reasoner, `compact.py` budgeted sharded gzip KB + LRU, `resources.py` public KB distillers).
- `tests/test_extkb.py`: 12 contract tests (stdlib only).
- `bench/`: data preparation and evaluations. External model/benchmark dependencies are **evaluation-only** and not runtime requirements.
- Reports: `../EXISTING_KNOWLEDGE_REPORT.md`, `../KNOWLEDGE_ARCHITECTURE.md`, `../EXTERNAL_TECH_ADOPTION_REPORT.md`, `../KNOWLEDGE_BASE_COMPARISON.csv`.

## Environment used

- Windows 11, CPU only, JDK 17 (for Java extensions), Python 3.15 research venv.
- Python packages (evaluation only): `numpy scipy scikit-learn pyarrow model2vec janome torch transformers spacy fastcoref requests`; `spacy` model `en_core_web_sm==3.8.0` wheel. Models/data go to a temp cache (`%LOCALAPPDATA%\Temp\opencode\...`) and are never committed.
- No paid API is called. Wikidata build in `run_public_kb_eval.py` uses the free public Wikidata API (actual HTTP calls counted in the result JSON).

## Reproduce

```powershell
$ROOT = "research/cognitive-intelligence-lab"       # run from repo worktree root
# 1) fetch pinned public data/models into the temp cache (SHA-256 checked; ~1.3 GB total)
python -X utf8 "$ROOT\knowledge\bench\prepare_public_data.py"
# optional: WikiANN/CSQA used by ner/public_kb eval (WikiANN rows fetched by script on first run)

# 2) contract tests (stdlib only)
python -X utf8 "$ROOT\knowledge\tests\test_extkb.py"     # 12 tests OK

# 3) controlled simulated prior-knowledge suite (no external API/models)
python -X utf8 "$ROOT\knowledge\bench\run_simulated_eval.py"
# 4) actual public models/resources (CPU local; no paid API)
python -X utf8 "$ROOT\knowledge\bench\run_embedding_eval.py"          # potion vs hash vs BM25
python -X utf8 "$ROOT\knowledge\bench\run_ner_eval.py"                # dslim/Spacy/regex; synthetic + WikiANN 200
python -X utf8 "$ROOT\knowledge\bench\run_wordnet_janome_eval.py"     # Janome + wnja
python -X utf8 "$ROOT\knowledge\bench\run_coref_relex_eval.py"        # F-Coref + spaCy dep RE
python -X utf8 "$ROOT\knowledge\bench\run_kb_capacity_eval.py"        # 1/5/10/25/50MB budgets (~10 min first run)
python -X utf8 "$ROOT\knowledge\bench\run_public_kb_eval.py"          # CSQA + ConceptNet + Wikidata snapshot
python -X utf8 "$ROOT\knowledge\bench\build_knowledge_csv.py"         # KNOWLEDGE_BASE_COMPARISON.csv
```

Result files are written under `results/knowledge/`. Scripts default to the temp cache paths created by `prepare_public_data.py`; pass the `--*-dir/--*-path` flags shown in `--help`/source if the cache is elsewhere.

## Disclosures

- Simulated structured suite and synthetic retrieval/NER/coref/RE scenarios are synthetic, labeled in each JSON/report; they are not public benchmarks.
- Public LongMemEval S cleaned is previously viewed, not an unseen holdout; see `../DATA_LEAKAGE_AUDIT.md` and reports.
- Raw public data and model weights are not committed. WikiANN license is unknown on its HF card (evaluation only, not redistributed).
- `CompactKB` cold random-access latency is a documented negative result; use SQLite indexing for latency-critical on-device retrieval.
