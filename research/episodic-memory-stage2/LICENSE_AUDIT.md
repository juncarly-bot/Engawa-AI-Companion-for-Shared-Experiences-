# Stage 2 License Audit (非法的助言ではない)

Last updated: 2026-12-19. Scope: `research/episodic-memory-stage2/` only. Raw datasets, model weights and third-party binaries are **not committed**; only manifests/hashes/results derived from them are stored.

## 1. Data used in Stage 2

| Data | Source / pin | License | Committed? | Use |
|---|---|---|---|---|
| Constructed independent suite (`IndependentSuiteGenerator`, dev/test EN+JA) | Original synthetic scenarios authored in this study (seeds 7101/7102/9203/9204) | Original study content; no persons or PII | Code only; generated JSONL only ephemeral | Primary dev/test retrieval, grounding, abstention, corrections, ambiguity, multi-session, multi-work co-viewing, deletions |
| Synthetic benchmark (`SyntheticGenerator`, seeds 42 etc.) | Original Stage 1 synthetic generator, reused unchanged for comparability | Original study content | Code only; results JSON only | 100k scale quality/capacity/latency regression |
| LoCoMo (`locomo10.json`) | `github.com/snap-research/locomo`, commit `3eb6f2c585f5e1699204e3c3bdf7adc5c28cb376`, raw SHA-256 `79fa87e90f04081343b8c8debecb80a9a6842b76a7aa537dc9fdf651ea698ff4`, 2,805,274 bytes | **CC-BY-NC-4.0** (research / non-commercial only) | **No** raw JSON or prepared JSONL. Derived aggregate metrics and failure samples (short snippets) only under `results/locomo/` | Independent English long-conversation evaluation (dev = conv-26/30; held-out = other 8), grounded/abstention diagnostics |
| LoCoMo external vectors (`locomo_vectors.tsv`) | Produced locally on CPU from `minishlab/potion-multilingual-128M` (`73908c3438cf03b6a01bcb9611d62b23d0726f08`, model sha256 `14b5eb39cb4ce5666da8ad1f3dc6be4346e9b2d601c073302fa0a31bf7943397`) | Model card: **MIT** (verify model card at use); base distillation corpus is `minishlab/M2V_base_output`/wordfreq-derived (check upstream terms before redistribution) | **No** vectors, no model weights | Explored as optional `DenseEmbeddingProvider` reference; not part of the frozen default (built-in pure-Java embedding is default) |
| LongMemEval-cleaned | Hugging Face `xiaowu0162/longmemeval-cleaned`, revision `98d7416c24c778c2fee6e6f3006e7a073259d48f`; `longmemeval_oracle.json` sha256 `821a2034…8620c`, `longmemeval_s_cleaned.json` sha256 `d6f21ea9…a442` | **MIT** (dataset card / LongMemEval repository) | **No** raw or prepared JSONL (temp only); aggregate metrics/logs only | Independent English long-term memory retrieval + abstention; no tuning on it |
| Stage 7 v4 public files (`predict.py`, `interface.py`, `config.json`) | `Engawa-research-stage7` commit `3c7b11402918d754f870baec31c1290b8d9d4330`; raw SHA-256 in `data/DATA_MANIFEST.json` | Self-authored Stage 7 research submission (no third-party weights bundled in those files) | **No** raw files; only derived comparison JSON + short model card markdown; comparison script downloads pinned raw files into a temp dir | Unified hold-schema comparison against Stage 7 v4 rejection logic |
| Aozora Bunko (Stage 1 only) | Public domain (Natsume Soseki, died 1916) | Public domain | Stage 1 results only; **not re-run in Stage 2** | Reported as Stage 1 context, not a Stage 2 result |

### Caveats
- LoCoMo is **CC-BY-NC-4.0**: any use of LoCoMo results or derived data is limited to non-commercial research with attribution. Do not redistribute prepared JSONL/raw text; keep using `scripts/prepare_locomo.py` with pinned commit/hash.
- LongMemEval is a public benchmark; contamination of pretrained LLMs is possible, but Stage 2 does **not** use an LLM at inference (retrieval only), so answer memorization is not applicable. Some short failure snippets derived from public data remain in result JSONs (MIT / CC-BY-NC terms apply).
- The optional potion/multilingual static model was probed on CPU only; no weights are committed. Its license/upstream terms must be re-verified before commercial redistribution.

## 2. Runtime / benchmark dependencies (not bundled)

| Dependency | Version / SHA-256 | License | Use |
|---|---|---|---|
| `org.xerial:sqlite-jdbc` | 3.46.1.3 / `4a4832720a65eaf7f4d6fd7ede52087b994dc5633c076f9e994dc0c8b4b0b4fa` | Apache-2.0 | Desktop benchmark only (`JdbcSqliteStore`) |
| `org.slf4j:slf4j-api` / `slf4j-nop` | 2.0.16 / `a12578dd…` / `deca6c04…` | MIT | sqlite-jdbc logging binding |
| Python + `numpy` | environment-provided | BSD-3-Clause (numpy) | `train_reranker.py`, data prep, summarization |
| `model2vec` (temporary venv, optional) | pip-installed locally | MIT/Apache-2.0 (verify package) | Only to encode optional external vectors; **not required** to reproduce Stage 2 results |

- Core Java library (`java/src/dev/engawa/episodic/*.java` except `JdbcSqliteStore`) uses **JDK standard library only**.
- Android: use `android.database.sqlite.SQLiteDatabase` adapter (Android framework); no sqlite-jdbc is shipped to Android.

## 3. Reference works / algorithms

| Reference | License | Stage 2 usage |
|---|---|---|
| Stage 1 `research/episodic-memory-relationship` (`49727d0`) | Study's own research | Direct starting point; classes copied into Stage 2 and evolved; Stage 1 files unmodified on branch |
| Porter stemmer (M.F. Porter, 1980) | Public algorithm | Pure-Java implementation authored for this study |
| BM25 / RRF / logistic regression / hashed subword embeddings | Public algorithms | Original implementations |
| Stage 7 v4 (`3c7b114…`) | Study's own research | Pinned comparison target only (raw files read in temp by script); unmodified |
| LongMemEval | MIT | Metric definitions / data |
| LoCoMo (ACL 2024) | CC-BY-NC-4.0 | Data + metric definitions |
| mem0 / Graphiti (Stage 1 references) | Apache-2.0 | No code copied in Stage 2 |

## 4. Compliance notes

- No paid APIs, no Colab/cloud GPU, no Astra sealed data, no PC Companion Bridge, no on-device general LLM, no VOICEVOX.
- Existing research directories, `main`, and Android production code are untouched; Stage 2 lives only in `research/episodic-memory-stage2/` in a separate worktree/branch.
- This audit is engineering documentation, not legal advice.
