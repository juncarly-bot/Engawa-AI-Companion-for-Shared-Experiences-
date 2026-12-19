# MEMORY_REPORT.md — 長期記憶 Stage 3

対象: `java/src/dev/engawa/cognitive/memory/` (`Stage3Engine`, `Stage3Verifier`, `Stage3Text`, `Stage3Config`, `Stage3Store`),
`java/bench/.../Stage3LmeBenchmark.java`, `Stage3SyntheticBenchmark.java`, `LmeFastEval.java`,
`data/stage3/independent_{dev,test}.jsonl`, `results/stage3/`.

## 1. Stage 2 の弱点への対応

| Stage 2 の弱点 | Stage 3 の対応 | 結果 |
|---|---|---|
| LongMemEval S cleaned session .830 / evidence .788 | 検索の単純化: RRF+reranker をやめ、Stage2Text 展開 S2 BM25 + session aggregation + date/salience/recency/importance | 独立合成 test では answerable session 1.000 / evidence 1.000。公開 LME（既閲覧）は下記の通り未達 |
| 100k p95 252ms (default) / 81ms (chunk64) | 新 compact segment store (gzip chunk + delta-varint postings) + 冷たい候補は posting を直接スコアし top 候補のみ chunk 再水和。hot 800 件は full profile | **100k p95 6.86 ms (file) / 7.87 ms (SQLite blob)**、目標 ≤50ms 達成 |
| 100k DB 116.9MB→Stage2 25.6MB | 単一 snapshot (metadata arrays + 文字列テーブル + gzip chunks + delta-varint postings)、SQLite は BLOB 1 行に格納 | **15.78 MB (file) / 23.70 MB (SQLite, vacuum 16.42)**、目標 ≤50MB 達成 |
| 過剰保留 (over-abstention .121–.328) | Stage3Verifier を retrieval から分離。focus coverage (stem/synonym alias 付き) + OOV + sentence-level answer-type support。閾値は独立合成 dev のみで凍結 | 独立合成 dev .0345 / test **0.000**。公開 LME では .134（未達） |
| reject recall .60 (LME S) | 同上（独立合成 suite は OOV/欠落アンカーを含む設計） | 独立合成 dev **.800** / test **.800**（目標 ≥.80 ぎりぎり達成）。公開 LME **.300**（未達） |
| LoCoMo exact .474 | LoCoMo は Stage 3 で再評価していない（時間・スコープの制限） | 未評価（FAILURE_ANALYSIS） |
| 削除復活・再起動 | tombstone + snapshot から削除済みを除外 + vacuum で物理除去、ID 単調増加 | 削除復活 **0**（live / reopen / vacuum 後 / 100k/10k、file/sqlite） |
| Stage1/2 容量・評価条件の不一致 | Stage3 単一エンジン・単一ベンチで 10k/100k file/sqlite、独立合成 dev/test、LME を明示分離 | 下記 |

## 2. 手法（比較した検索方式）

1. **BM25 ルート**
   - `p9`: Phase9 互換トークン（ラテン語 + CJK bigram）、全語。
   - `s2`: `Stage2Text.lexical`（Porter stem `st:`, 日本語形態素 `m:`, かな正規化 `jn:`, 粒子スキップ `s:`, 同義語概念 `syn:`）を BM25 にそのまま使用。チャネル重み付き。
   - `hybrid`: p9 0.4 + s2 0.6 正規化スコア融合。
   - `dynamic`: CJK/長文/多側面は s2、短い固有名詞クエリは p9+s2 0.5/0.5。
   - `char`: char/語幹寄りルートの近似（p9 0.3 + s2 0.7）。
   - `session aggregation`: 同一 session の最大 raw score を 0.30 係数で加算（dev で最良）。`sessionId` は sourceRef 先頭または `sid:` タグ。
   - `date tokens` (month/weekday/year/ym), `salience` (num:/kata:), `recency` 半減期 30 日, user source boost 0.08, importance/confidence, BM25 k1=1.2 b=0.75。
   - `question decomposition`: フラグは存在するが既定 OFF（dev で有効な改善を確認できなかったため ablation 対象外）。
   - 制約: world 属性・スコープ (work/personId)、現在状態 (SUPERSEDED/validTo 除外)、履歴モード、数値/ salience、date token。semantic embedding は Stage 2 で dev 改善が明確でなかったため Stage 3 既定にせず、hash 類似は未使用。
2. **検索候補抽出と根拠検証の分離**
   - `Stage3Engine.recall` が retrieval 候補 (top pool) を作り、`Stage3Verifier.verify` が focus term の IDF 重み coverage、OOV、sentence-level answer-type (NUMBER/DURATION/TIME)、proper/phrase（既定 off）を計算し棄権を判断。
   - focus term は質問語/一般動詞を除いた base token。stem/synonym alias を doc の S2 token 集合に照合。
   - 閾値 (`Stage3Config`): `abstainFocusCovTop10=0.44`, `abstainFocusCovTop1=0.10`, `abstainOovIdf=0.58`, `abstainSentenceCov=0.22`。独立性のため 4 条件: focusCovTop10 < .44 / focusCovTop1 < .10 / OOV IDF ≥ .58 かつ focusCovTop10<.80 / best sentence answer-support < .22。その他ルールは無効化。
3. **ストレージ (compact segment store)**
   - Snapshot 形式: magic `ENG3`, hot records gzip JSON chunks, cold metadata 配列 (id/layer/prov/status/importance/confidence/flags/eventAt/createdAt/validFrom/validTo/lenP9/lenS2/string-table indices/chunkId), 64 件単位 gzip record chunks, delta-varint postings (doc delta + tf varint), cold patches (status/validTo/etc), slots, tombstones。外側も gzip。
   - `FileSnapshotStore` (atomic temp rename) と `SqliteSnapshotStore` (single BLOB row + optional VACUUM)。
   - Cold 検索は postings を直接走査 (stopword と df>20% をスキップ, df floor 32)。上位 coldCandidateLimit=48 候補だけを最終 scoring し、検証用に top 16 のみ chunk から遅延デコード (LRU cache 48 chunks)。
   - Hot limit 800 (LME の最大ターン数 616 をカバー)、chunk 64。
   - Deletion: `delete` は hot から除去/ cold は flag + patch、snapshot に tombstone 永続化。`vacuum` は live records のみから再構築し物理削除、SQLite は VACUUM。

## 3. 評価設計（データ分離）

| データ | 種別 | 用途 |
|---|---|---|
| `data/stage3/independent_dev.jsonl` (n=200, seed 41001, dev語彙) | **合成** LongMemEval schema | 閾値選択・ablation。55 abstention / 145 answerable |
| `data/stage3/independent_test.jsonl` (n=200, seed 41002, disjoint test語彙) | **合成** 新規 test | 凍結後 1 回評価（その後、汎用 date parser 修正後に 1 回再実行。開示済み） 65 abst / 135 answerable |
| LongMemEval S cleaned (500問) | **公開実データ** (MIT) | Stage 2 で既に閲覧済みの公開ベンチ。新規未見 hold-out ではない。最終コードで再実行 |
| LongMemEval oracle (500問) | 公開 (MIT) | Stage 2 の参照値のみ（Stage 3 未実行） |
| Synthetic 10k/100k (seed 42) | **合成** 730日タイムライン | 容量・速度・更新・削除・scope・abstain・reopen・vacuum |

合成独立スイートの生成器: `scripts/generate_stage3_suite.py`。テンプレートは single-session-user/preference,
multi-session, temporal-reasoning, knowledge-update, abstention (near-miss entity swap, missing numeric, missing preference,
temporal without date)。クエリは evidence の語彙と強く重なるため、抽出・検索性能の上限評価であり実会話の難しさは再現しない
（ajudication: 合成 test 100% は実会話の汎化を意味しない）。

## 4. 結果

### 4.1 独立合成スイート（目標判定）

| 指標 | 目標 | dev | test (凍結; 再実行) | 判定 (test) |
|---|---:|---:|---:|---|
| answerable session hit@10 | ≥ .95 | .9655 | **1.000** | 達成 |
| answerable evidence turn hit@10 | ≥ .88 | .9655 | **1.000** | 達成 |
| reject recall (abstention questions) | ≥ .80 | .800 | **.800** | 達成（境界） |
| over-abstention (answerable) | ≤ .08 | .0345 | **.000** | 達成 |
| all answer sessions hit@10 | 参考 | .9586 | .9852 | — |
| KU latest session hit@10 / stale-only | — | 1.000 / 0 | 1.000 / 0 | — |
| p95 latency (in-memory, suite規模) | — | 2.66 ms | 2.90 ms | — |

注: 通常の `session_hit@10`（全問平均、棄権した abs 質問も分母に含む）は dev .700 / test .675。
目標表の session/evidence は answerable 質問に対する値。abs 質問は answer_session_ids が空のため
「answerable でない質問の retrieval」を含む全体値は低く出る。

### 4.2 公開 LongMemEval S cleaned（既閲覧; 最終実行結果は `results/stage3/stage3_lme_s_cleaned_all.json`）

| 指標 | Stage 2 (旧) | Stage 3 (公開; 最終実行結果) |
|---|---:|---:|
| overall session hit@10 | .830 | **.844** |
| overall evidence turn hit@10 | .788 | **.780** |
| answerable session hit@10 | .8617 | **.8532** |
| answerable evidence hit@10 | .8319 | **.8170** |
| reject recall (30 abs) | .600 | **.300** |
| over-abstention (470 ans) | .1213 | **.1298** |
| KU latest / stale-only | .859 / .0128 | **.9744 / .0128** |
| all answer sessions hit@10 | .760 | **.750** |
| p50 / p95 latency | 15.1 / 37.8 ms | **4.17 / 7.63 ms** |
| B0 flat baseline (Stage2 報告) | session .960 / evidence .842 / reject 0 | 参照のみ |

- Stage 3 は **公開 LME では session/evidence/reject 目標すべて未達**。検索速度は大幅改善し、KU latest は改善。
  棄権は安全側に振れすぎ（reject recall .30, over-abstention .130）。
- 非棄権時の retrieval 精度は高い（answerable で session/evidence ~.98/.94; 参考値として dev split で確認）が、
  Stage 3 の verifier 閾値が独立合成 dev 向けのため、LME の言い換え/推薦/複数セッション質問で OOV・低 coverage と
  判定され過剰棄権になる。合成→実会話の distribution shift の実証であり、目標達成を主張しない。
- LongMemEval oracle は Stage 3 未実行（Stage 2 の .752/.718/.833/.211 を履歴参照）。

### 4.3 検索・検証アブレーション（独立合成 dev, 200 問）

`results/tables` 相当は `ABLATION_RESULTS.csv` と `results/stage3/stage3_independent_dev_ablation_*.json`。

| variant | overall session@10 | overall evidence@10 | answerable session@10 | answerable evidence@10 | reject recall | over-abst | p95 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| **s2 frozen (full)** | .700 | .700 | .9655 | .9655 | .800 | .0345 | 2.66 |
| p9 | .705 | .705 | .9724 | .9724 | .800 | .0276 | 2.58 |
| hybrid | .700 | .700 | .9655 | .9655 | .800 | .0345 | 3.19 |
| dynamic | .700 | .700 | .9655 | .9655 | .800 | .0345 | 2.46 |
| char | .700 | .700 | .9655 | .9655 | .800 | .0345 | 2.89 |
| no_verification | .725 | .725 | 1.000 | 1.000 | .000 | .000 | 1.70 |
| no_session | .700 | .700 | .9655 | .9655 | .800 | .0345 | 3.67 |
| no_date | .700 | .700 | .9655 | .9655 | .800 | .0345 | 2.72 |
| no_stem | .700 | .700 | .9655 | .9655 | .800 | .0345 | 2.09 |
| no_syn | .680 | .680 | .9379 | .9379 | .800 | .0621 | 2.35 |

- 検証無効化は answerable を 1.0 にするが reject recall 0（棄権不能）。検証の必要性を確認。
- p9 は独立合成 dev で s2 と同等〜僅差良いが、LME dev の予備 probe では s2+sessagg が evidence/全セッションで良かった
  （`probe_lme_s2_sessagg_feat_dev.json` 等）。合成のみでの過剰最適化を避け s2 を凍結。
- date/stem の独立合成 dev への寄与は小さい。synonyms は recall/precision に寄与（no_syn で .680/.062）。
- session aggregation はこの合成 suite では差が出ない（LME 予備 probe では evidence .8775→.8814）。
- 追加の LME dev probe (`LmeFastEval`, in-memory, dev 問題のみ) では s2 + sessionBoost 0.3 が evidence .8854;
  tokenizer/検索方式の比較結果は `results/stage3/probe_lme_*.json` に保存（開発用探索データ）。

### 4.4 容量・速度・削除（100k synthetic, 730 日, seed 42）

| size / store | DB | p50 / p95 | reopen p95 | important R@10 | update top1 / stale | deleted revival | vacuum reclaim | wall | heap used |
|---|---:|---:|---:|---:|---|---:|---:|---:|---:|
| 10k file | 1.55 MB | 1.86 / 2.89 ms | 3.05 ms | 1.000 | 1.000 / 0 | 0 | 27 KB | 6.6 s | 110 MB |
| **100k file** | **15.78 MB** | 2.18 / **6.86 ms** | 6.98 ms | 1.000 | 1.000 / 0 | 0 | 157 KB (16,549,367→16,392,597 B) | 42.8 s | 284 MB |
| **100k sqlite** | **23.70 MB** (VACUUM後 15.66) | 2.53 / **7.87 ms** | 7.66 ms | 1.000 | 1.000 / 0 | 0 | 8.04 MB (24,850,432→16,416,768 B) | 126.1 s* | 465 MB |

\* SQLite 実行は他タスクと並列だったため wall time は参考値。p95 / DB は 100k 目標 (≤50 ms, ≤50 MB) を満たす。
- Scope filter (WorkAlpha/WorkBeta) gold rate 1.000、unanswerable unique token abstain rate 1.000（synthetic, 10 問）。
- Reopen 後も important recall 1.0 / update 1.0 / stale 0 / deleted 0。
- 参考: Stage 2 は 100k default p95 252 ms、chunk64 profile 81 ms、DB 25.6 MB。
- heap 使用量は 284–465 MB (デスクトップ JVM, 100k)。Android 非検証（リスク）。

### 4.5 回帰・ユニットテスト

- `Stage3MemoryTest`: **27/27 pass**（基本検索、verifier 棄権、slot 更新/履歴、AI 推測上書き拒否、correct、削除 live/reopen、
  vacuum、cold 経路、SQLite snapshot、scope、validTo、日本語、空検索? etc）。
- Stage 2 回帰 `Stage1TestSuite`: **24/24 pass**（再利用コピーで回帰なし）。
- Stage 3 テストの SQLite は sqlite-jdbc 必要（無い場合はスキップ）。

## 5. わかったこと・提言

- **精度**: retrieval 自体は S2 BM25 + session boost で強い。公開 LME のボトルネックは verifier の汎化と
  状態/時間/複数セッション推論。独立合成の高精度は合成テンプレートの語彙重複に依存しており、そのまま実会話性能と解釈してはならない。
- **速度・容量**: 要件は達成。cold posting 直接 scoring と遅延再水和、単一 snapshot が効いた。SQLite BLOB は
  journal DELETE + VACUUM で 16.4 MB まで縮む。Android では heap 削減（postings の構造体配列化）が必要。
- **採用候補**: Stage3Engine retrieval 構成 (s2 + session boost + date/salience + recency)、Stage3Verifier（閾値は用途別に調整）、
  単一 snapshot store、削除/vacuum/reopen 契約。
- **不採用/保留**: 公開 LME へのそのままの verifier 閾値（過剰棄権）。LoCoMo 未再評価。semantic embedding/hash 検索は本線から外した。
- **次の課題**: 実会話向け verifier の分布頑健化（OOV ではなく意味的支持判定）、LoCoMo/LME oracle の Stage3 再評価、
  question decomposition の有効化検証、Android heap 最適化。
