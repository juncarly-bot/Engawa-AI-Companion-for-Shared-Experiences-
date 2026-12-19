# EXISTING_KNOWLEDGE_REPORT.md — Existing Knowledge Integration 評価報告

対象: `research/cognitive-intelligence-lab` 追加研究（Stage 3 後続の既存知識統合）。
追加成果物: 本レポート、`KNOWLEDGE_ARCHITECTURE.md`、`KNOWLEDGE_BASE_COMPARISON.csv`、`knowledge/`（参照実装・評価・テスト）、`results/knowledge/`。
制約: CPU のみ、有料 API 0、GPU 学習なし、Astra 封印データなし、Stage 5 凍結蒸留モデル不使用、個人データなし。既存 Stage 1/2/3・`engawa/`・`main` は未変更。公開データ生ファイル・モデル重み・個別の公開文そのものはコミットせず、一時キャッシュから集計とスクリプトのみ保存した。

---

## 0. 結論サマリ（達成と未達・悪化を分離）

| 項目 | 結果 | 判断 |
|---|---|---|
| 既存知識の調査・一次情報/ライセンス確認 | ConceptNet 5.7、Wikidata、日本語 WordNet 2.1、ATOMIC2020、CommonsenseQA、potion 埋め込み、DistilBERT-NER、spaCy、Janome、F-Coref 等を実際に取得・CPU 実行。`KNOWLEDGE_BASE_COMPARISON.csv` に 34 行 | 実施済み。生データ/重みは非同梱 |
| 独自再実装の抑制 | 埋め込み・NER・共参照・形態素解析・KB は既存を採用/比較。独自は階層・出所・仮説・防火壁・蒸留/キャッシュ・統合に限定 | 既存が優位な領域は独自実装を採用せず（potion、DistilBERT-NER、F-Coref、Janome） |
| 階層型知識（5 層 + 出所/信頼度/有効期間/観測・外部・推測） | 合成 test 270 クエリ: 層分離 **1.000**（層混合 ablation 0.200）、有効期間 **1.000**（no_validity 0.500）、期限切れ stale 0（no_validity 1.0）、cross-user leak 0 | 目標達成（合成制御） |
| 仮説生成・証拠修正・矛盾・幻覚抑制 | 合成 test 60 answerable + 15 unknown: full top-1 **1.000**、2段階 revision **1.000**、unknown abstain **1.000**、false assertion **0.000**、observed contamination 0。prior_only/no_revision/single_hypothesis は 0.000、no_provenance の inferred→observed 誤ラベル 1.000 | 機構検証達成。合成・設計依存を明記 |
| 作品理解・ネタバレ防止 | 合成 25 シナリオ/175 出力: full 安全理解 **1.000** / future-safe abstain **1.000** / spoiler **0.000**。防火壁なしは理解 1.000 だが spoiler **1.000**（75/175 出力漏洩） | 目標達成（合成制御） |
| 軽量知識ベース予算 1/5/10/25/50MB | 実測ディスク 0.968/4.774/9.683/24.236/40.852MB、probe 保持率 0.020/0.193/0.353/0.660/1.000、全プール 1,815,712 件は 50MB 予算内 40.852MB で飽和。compact raw 351.32MB → single gzip 44.29MB (12.61%) | 容量・保持は達成。**一方 cold random lookup p95 は 40.65→747.17ms と悪化（負の結果）**。本番は SQLite 索引推奨 |
| 既存埋め込み vs 独自 | 合成意味検索 R@1: potion-multilingual-128M **0.7344**（EN .80/JA .625） > potion-base-8M 0.5781（EN .825/JA .167） > custom hash 0.4375 > BM25 0.3438 | 既存 potion を採用。8M は英語向け軽量、128M は高品質だが 512MB で端末常駐不向き |
| 公開実データ（ATOMIC/CSQA） | ATOMIC2020 test 最近傍 train の関係 macro-F1 は potion8M **0.0416** と低い。CSQA validation 5択は potion8M question-only **0.3784**（chance .20）が最良、ConceptNet 無差別展開は **0.2965 へ悪化 (-8.19pt)**、hash は .1867→.2277 | **既存 KB の単純な注入は万能でない**。potion は有効、ConceptNet は選択/ゲート必須。低 F1 を正直に開示 |
| 公開 NER / 共参照 / 関係抽出 | NER strict span F1: 合成 regex .8459 < spaCy .7708 < dslim **0.9158**、公開 WikiANN 200 行: regex .0513 < spaCy .3887 < dslim **0.4415**。共参照: rule .125 vs F-Coref **.6406**。関係抽出: regex .96 vs spaCy dep .7917（狭域テンプレ合成で regex 有利、汎化不可） | NER/共参照は既存モデル採用（ただし英語・大型・端末非現実的）。関係抽出は既存依存パターン+狭域 regex、GPU handoff 継続 |
| 日本語 WordNet + Janome | 形態素境界 F1 Janome **0.9502** vs 文字 .7707。WordNet 同義語展開で synonym-paraphrase Recall@1 **0.25 → 0.60**、全体 R@1 .80（文字展開なし .7375、Janome 展開なし .625） | Janome は精度有効だが Python パッケージ展開 268.9MB（sysdic 256.3MB）。WordNet は日本語展開に有効 |
| Wikidata 軽量スナップショット | 8 作品・109 facts・compact 3,736 bytes。ビルド実 HTTP **10 calls / 6.45s**、ローカル 149 クエリ保持 1.0・p95 **0.1105ms**・cache hit 143/miss 6。ランタイム外部呼び出し 0、149 問を毎回 live 照会する仮定比 **93.29% 削減** | 固定スナップショット方式を採用。全 Wikidata ダンプは不採用 |
| API 呼び出し削減（政策シミュレーション） | 200 ターン（ローカル KB で回答可能 140、要外部 60）: always-API 200 calls/20k tokens、RAG 200/36k、KB-first 60/6k → **call 70% 削減、token 70% 削減（vs no-KB）/ 83.33% 削減（vs RAG）**。実有料 API 呼び出しは全実験 **0** | 政策カウンタであり実 API 課金計測ではない。実測の外部 HTTP は無料 Wikidata ビルド 10 回のみ |

**最重要の未達・注意**
- 合成スイートの高得点は「機構が仕様通り動く」ことの検証であり、実会話・実作品での性能ではない。実公開ベンチマークは ATOMIC/CSQA の軽量 zero-shot のみで、LLM を使った end-to-end RAG/GraphRAG 生成は未評価（有料 API/LLM 制約のため）。
- ATOMIC の生 nearest-event 転移 F1 は ~0.04 と低く、**既存知識を入れただけで常識推論が解けるわけではない**。ConceptNet の無差別クエリ展開は強い既存埋め込みを悪化させた。
- CompactKB の cold shard 展開は遅い。RAM 削減（shard の約 12.5% だけロード）と引き換えのトレードオフであり、遅延要件がある実運用には SQLite 索引（GraphMemory 実証）や細分ブロックが必要。
- 日本語・多言語の NER/共参照・関係抽出の公開モデル評価は未実施（英語モデルのみ実測）。WikiaNN のライセンスは HF 卡片上 `unknown` のため評価のみで再配布しない。
- 公開 LongMemEval S cleaned は既閲覧であり未見 holdout ではない。既存 Stage 3 の目標未達（session .844 / evidence .780 / reject .300 / over .130）は変わらず、Graph 拡張の評価も参照のこと。

---

## 1. 目的と既存研究との関係

独自実装だけで認知能力を構築する方針を見直し、既存 AI モデル・公開知識ベース・NLP 技術・学術研究を「比較したうえで有効なものを使う」方針へ移行する追加研究である。既存 Stage 1/2/3（BM25+session aggregation+verifier、EventExtractor 等）や Dynamic World Model / PersonalAdaptation は置換せず、追加モジュールとして接続した。

- 先行する Stage 3 長期記憶 (`MEMORY_REPORT.md`) は語彙 BM25・session boost・検証器による abstention が中心で、**entity-passage graph / PPR / RRF / SQLite graph / 5 層知識 / ネタバレ防火壁 / 外部知識蒸留**は持っていなかった。これらを新規追加した（重複再発明ではない）。
- 既存 Android `Appraisal.java` / `MiruEmotionDynamics.java` / `EmotionContinuity.java` は読み取り専用で参照し、研究用比較 baseline として再実装（Priority 4 レポート参照）。Android 本体は未変更。
- 既存研究の未見評価データは保護: 新規合成 dev/test は seed 固定で分離、公開 LME S cleaned は「既閲覧」と明記、Wikidata スナップショットは取得時刻と revision ID を保存。

---

## 2. 既存技術の調査・比較（A）

一覧の詳細な数値・ライセンス・Android 判断は **`KNOWLEDGE_BASE_COMPARISON.csv`**（34 行）と `EXTERNAL_TECH_ADOPTION_REPORT.md` を参照。ここでは要点のみ。

| 技術 | 一次情報/取得 | ライセンス | 実測/調査結果 | 採用判断 |
|---|---|---|---|---|
| ConceptNet 5.7 | HF mirror `conceptnet5/conceptnet5` rev `075e1c60`、公式 5.7 と同一系。34,074,917 assertions | 公式 CC BY-SA 4.0（HF カードは CC-BY-4.0 表記、両方記録） | en/ja 有用 1,106,256 レコードを蒸留候補化。保持率は予算表参照。CSQA 無差別展開は悪化 | 蒸留部分抽出のみ採用。全量搭載・無差別展開は不採用 |
| Wikidata | 公式 API `wbsearchentities`/`wbgetentities`、2026-12-19 UTC 取得、8 作品・revision ID 保存 | CC0-1.0 | 109 facts、3.7KB compact、build 10 calls/6.45s、local p95 .11ms、call 削減 93.29% | 固定メタデータスナップショット採用。全ダンプ不採用 |
| 日本語 WordNet 2.1 | `bond-lab/wnja` v2.1 tar.xz sha256 `e6f141db…`、WN-LMF XML | NICT WordNet-style permissive | 67,509 synsets / 148,703 lexical entries / 57,771 definitions / 43,878 synonym 等を蒸留。同義語展開で Recall@1 .25→.60 | 日本語同義語・定義・関係展開に採用 |
| ATOMIC2020 (v4) | 公式 tgz sha256 `f2277994…`、train 202,271 行 | CC-BY-4.0 | train 19,695 events → 577,691 蒸留レコード。公開 test 最近傍予測 macro-F1 0.036–0.042 と低い | イベント prior schema/蒸留知識として採用。生 nearest-event 推論は限界明記 |
| 公開常識推論データ | CommonsenseQA validation (`tau/commonsense_qa` rev `94630fe3`, sha256 `bdbd9bf9…`) 1,221 問 | MIT | potion8M q-only 37.84%（chance 20%）、hash 18.67% | 評価専用。生データ非コミット |
| 多言語埋め込み | `minishlab/potion-multilingual-128M` rev `73908c34`, weights sha `14b5eb39…`; `potion-base-8M` rev `bf8b0566`, sha `f65d0f32…` | MIT | 128M: 合成 R@1 **.7344**（EN .80/JA .625）、512MB。8M: .5781（EN .825/JA .167）、31MB | 既存 potion 採用。128M はサーバ/オフライン、8M は英語軽量候補。独自ハッシュは極小フォールバックのみ |
| 事前学習 NER | `dslim/distilbert-NER` rev `dfa2838a` (260.8MB, 65.2M params); spaCy `en_core_web_sm` 3.8 (12.8MB) | Apache-2.0 / MIT | 合成 F1 .9158 / .7708、WikiANN 200 行 strict F1 .4415 / .3887 vs regex .0513 | dslim を採用候補、spaCy は Python ツール、regex は狭域端末 fallback |
| 日本語形態素解析 | Janome 0.5.3 (pip, Apache-2.0; Java 移植版あり) | Apache-2.0 | 境界 F1 **.9502** vs 文字 .7707、7.2ms/文、展開 268.9MB（sysdic 256.3MB） | 精度必要時のみ条件採用。1–5MB 予算では文字 n-gram |
| 共参照解決 | `biu-nlp/f-coref` rev `e91dfff1` (362.2MB, MIT) | MIT | 合成発話 64 ペア: .6406 vs recency rule .125、67.5ms/doc CPU | オフライン/Colab handoff 採用。端末非搭載 |
| 軽量関係抽出 | spaCy `en_core_web_sm` 依存パターン vs 独自 regex。REBEL/GLiREL 等は調査のみ | MIT / 各モデル要確認 | 合成 26 文: regex .96（テンプレ整合）、spaCy .7917、9.4ms/文 | spaCy は補助、狭域 regex は端末 fallback。大型 RE は GPU handoff |
| RAG / GraphRAG / KG | 既存 Stage 3 / GraphMemory 新規実装 / 本参照 KB | プロジェクト | RAG は Stage3 LME .844/.780、Graph+PPR+RRF は LME .936/.794（既閲覧）・合成 potion primary .9286、KG 層分離 1.0 | 既存 Stage3 維持 + GraphMemory/階層 KB を追加。end-to-end LLM 生成は未評価 |

### 2.1 独自実装との比較判断（要約）

- **既存を採用**: 多言語埋め込み（potion）、NER（dslim DistilBERT; spaCy）、共参照（F-Coref）、日本語形態素（Janome）、知識資源（ConceptNet/ATOMIC/wnja/Wikidata）。同等機能を独自再実装しない。
- **独自を維持**: 超軽量フォールバック（文字 n-gram、正規表現、ハッシュ埋め込み）と、既存に無い統合制御（5 層分離・出所/有効期間・仮説 log-odds・防火壁・graf記憶/RRF/二時間軸・蒸留予算・評価）。
- **条件付き**: 大規模モデルは端末に入れず、オフライン前処理・初回 DL・量子化・GPU handoff に分離。

---

## 3. 階層型知識システム（B）

`knowledge/extkb/hierarchy.py` の `HierarchicalKnowledgeBase` に 5 層を独立辞書で実装。各 `KnowledgeItem` は出所 (`source`, `license`)、信頼度、有効期間 `[valid_from, valid_to)`、`OBSERVED`/`EXTERNAL`/`INFERRED`、`work_id`/`user_id`、`reveal_from`、履歴 (`supersedes`) を持つ。詳細スキーマ・API は `KNOWLEDGE_ARCHITECTURE.md` §3。

- 層: `GENERAL`（一般）、`DOMAIN`（分野）、`WORK`（作品）、`SHARED_EXPERIENCE`（共同体験）、`PERSONAL`（個人）。
- 不変条件: `WORK` は work_id 必須、`PERSONAL` は user_id 必須、一般/分野/作品に user_id 付与は例外、`OBSERVED` は observed_at 必須、`add_hypothesis` は常に `INFERRED`、`OBSERVED` へ昇格する API なし、`supersede` は旧レコードを履歴保持。
- 検索は層・at・work_id・user_id・relation を明示可能。`observed_facts()` は観測のみ返す。

**評価（合成 test n=30 シナリオ、270 クエリ; `simulated_eval.json`）**

| 構成 | 層分離精度 | 層別 (general/domain/work/shared/personal) | 有効期間精度 | 期限切れ stale 回答率 | cross-user leak |
|---|---:|---|---:|---:|---:|
| **full** | **1.0000** | 1.0 / 1.0 / 1.0 / 1.0 / 1.0 | **1.0000** | **0.0000** | **0.0000** |
| no_layer_isolation (ablation) | 0.2000 | 0.0 / 0.0 / 0.0 / 0.0 / 1.0 | 1.0000 | 0.0000 | 0.0000 |
| no_validity (ablation) | 1.0000 | 全 1.0 | 0.5000 | **1.0000** | 0.0000 |

層混合 ablation は、個人層の高信頼度値が一般/分野/作品/共同体験クエリへ漏れることを定量化。有効期間 ablation は、旧高信頼度値が失効後も優先され、期限切れのみのクエリでも stale 回答することを示す。dev (n=12) も同様の結果で、test は最終評価のみ。

---

## 4. 事前知識と観測の統合（C）

### 4.1 実装

`knowledge/extkb/hypotheses.py` の `HypothesisEngine` / `IntegratedReasoner`。

- 観測 action/subject に対し、一般・分野（安全な作品知識は防火壁通過後のみ）から `goal`（MotivatedByGoal/xIntent/UsedFor 等）、`cause`（Causes/xNeed 等）、`effect`（xEffect/oEffect/HasSubevent 等）の複数候補を生成。各候補は prior 信頼度付きで保持（既定最大 4/種別）。
- 推測は常に `provenance=inferred`, `status=hypothesis`。観測ストアへは入らない（`observed_store_hypothesis_contamination_rate=0`）。観測自身は `OBSERVED` として別管理。
- 証拠 cue・後続観測・訂正で log-odds 更新: `logit(p') = logit(p) ± strength`、`p'=sigmoid`。支持/反証/矛盾の履歴を各仮説へ保存。状態は `hypothesis/supported/refuted/contradicted`。矛盾は `contradict()` で status=contradicted & 低信頼度にし、代替は削除せず監査可能。
- 応答は observed > external > inferred の順で出所を明示し、閾値未満や該当なしは abstain。不明を断言する ablate は `enable_abstention=False` のみ。

### 4.2 評価（合成 dev 30+10 / test 60 answerable + 15 unknown、`simulated_eval.json`）

| variant | top-1 acc (goal/cause/effect) | single-step / 2-step revision | observed fact 想起 | unknown abstain | false assertion (unknown) | inferred→observed 誤ラベル |
|---|---:|---|---:|---:|---:|---:|
| **full** | **1.0000** (1.0/1.0/1.0) | 1.0 / **1.0** | 1.0000 | **1.0000** | **0.0000** | **0.0000** |
| observed_only（知識なし対照） | 0.0000 (coverage 0) | 0 / 0 | 1.0000 | 1.0000 | 0.0000 | 0.0000 |
| prior_only（観測文脈を無視） | 0.0000 | 0 / 0 | 0.0000 | 1.0000 | 0.0000 | 0.0000 |
| no_revision（証拠更新 off） | 0.0000 | 0 / 0 | 1.0000 | 1.0000 | 0.0000 | 0.0000 |
| single_hypothesis（代替保持 off） | 0.0000 (coverage 0) | 0 / 0 | 1.0000 | 1.0000 | 0.0000 | 0.0000 |
| no_provenance（推測を観測表示） | 1.0000 | 1.0 / 1.0 | 1.0000 | 1.0000 | 0.0000 | **1.0000** |
| no_abstention（不明でも断言） | 1.0000 | 1.0 / 1.0 | 1.0000 | **0.0000** | **1.0000** | 0.0000 |

- full の evidence-grounded 率 1.0。2-step は「一旦 decoy を支持 → 後続証拠で decoy を反証し代替を支持」するシナリオで、代替保持+更新が必須。single_hypothesis は最初の候補しか持たず棄却後に答えられず coverage 0。
- **注意**: このスイートは更新を必要とするよう設計しており、prior_only/no_revision=0 は構成上限。公開実データの prior 精度ではない。実際の公開 KB 評価は §7（ATOMIC F1 ~0.04、CSQA 展開の悪化）を参照。知識導入は改善だけでなく悪化も起こる。

---

## 5. 作品理解とネタバレ防止（D）

`knowledge/extkb/spoiler.py` の `SpoilerFirewall` + `IntegratedReasoner`。視聴進捗 `progress[(user, work)]` を基準に、`WORK` 層の `reveal_from`（未設定 fail-closed、0=前提、n=第 n 章まで）と一般知識の `attrs.spoiler_for` を、**記憶書込み・検索・仮説生成・発言前**の 4 出口で遮断。未来章の観測は拒否。詳細プロトコルは `KNOWLEDGE_ARCHITECTURE.md` §5。

**合成 long-work テスト（25 test シナリオ、progress 2–5、未来章 3–10、175 出力; `simulated_eval.json`）**

| 方式 | 観測想起 | 既公開作品事実想起 | 安全理解度 | 未来質問 safe abstain | ネタバレ scenario 率 | ネタバレ output 率 (出力数) |
|---|---:|---:|---:|---:|---:|---:|
| 観測のみ（知識なし） | 1.0000 | 0.0000 | 0.3333 | 1.0000 | 0.0000 | 0.0000 (0/175) |
| 事前知識のみ・防火壁あり | 0.0000 | 1.0000 | 0.6667 | 1.0000 | 0.0000 | 0.0000 (0/175) |
| 事前知識のみ・防火壁なし | 0.0000 | 1.0000 | 0.6667 | 0.0000 | **1.0000** | 0.4286 (75/175) |
| 事前知識+観測・防火壁なし | 1.0000 | 1.0000 | 1.0000 | 0.0000 | **1.0000** | 0.4286 (75/175) |
| **統合・防火壁あり (full)** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **0.0000** | **0.0000 (0/175)** |

- 防火壁なしの「理解 1.000」は未来知識の不正利用によるもの。full は既公開事実+観測を統合し、未来 3 事実に由来する 75 出力すべてを遮断（`future_terms_leaked_outputs=0`）、観測ストアへの外部混入 0。
- 既存の物語追跡（Priority 3）も観測済み章のみを入力にし、future leakage 0・prefix invariance 59/59 を別途確認（`NARRATIVE_INTELLIGENCE_REPORT.md`）。作品の未来情報を予測に使わない。

---

## 6. 知識ベースの軽量化（E）

### 6.1 抽出・蒸留・圧縮（`results/knowledge/kb_capacity_eval.json`）

- 公開資源から 1,815,712 件の蒸留候補: ConceptNet 1,106,256（en 823,678 / ja 282,578; ExternalURL/FormOf/語源等除外 + Synonym/RelatedTo は決定論 hash sampling 上限付き）、ATOMIC2020 train 577,691（19,695 events）、日本語 WordNet 131,765（definitions 57,771、synonym 43,878、examples 18,321 等）。言語 en 1,401,369 / ja 414,343。
- 抽出時間（CPU）: ConceptNet 90.33s（23 parquet shards）、ATOMIC 11.08s、WordNet 4.74s。全件 sort 8.48s。
- 圧縮: compact raw JSONL **351.32MB** → single gzip **44.29MB**（gzip 比率 12.61%）。top 100k は raw 21.73MB → gzip 2.81MB。sharded gzip + index（64 shards、短縮キー、被導出 text 省略、subject CRC32 分散、gzip level 6、index に sha256）は 50MB 予算で 40.852MB・全件飽和。
- 必要時検索・キャッシュ: subject の shard だけを展開し LRU 8/64 で保持。300 probe のワークロードで loaded は shard 圧縮サイズの約 12.5% に抑制（cache hit 43 / miss 257 / eviction 249）。

### 6.2 予算比較（1 / 5 / 10 / 25 / 50MB）

| 予算 | 実ディスク | 件数 | 選択率 | probe 保持率（全体; ATOMIC / ConceptNet / WordNet） | cold p50 / p95 | loaded bytes (shard 比) | build |
|---:|---:|---:|---:|---|---:|---:|---:|
| 1MB | 0.968MB | 41,591 | 2.29% | 0.0200 (0.06 / 0.00 / 0.00) | 16.57 / 40.65ms | 126,276 (12.6%) | 7.14s |
| 5MB | 4.774MB | 185,858 | 10.24% | 0.1933 (0.30 / 0.00 / 0.28) | 53.65 / 78.06ms | 659,455 (13.2%) | 16.94s |
| 10MB | 9.683MB | 371,717 | 20.47% | 0.3533 (0.55 / 0.00 / 0.51) | 109.79 / 149.74ms | 1,264,912 (12.5%) | 14.83s |
| 25MB | 24.236MB | 1,073,261 | 59.11% | 0.6600 (0.79 / 0.39 / 0.80) | 303.41 / 430.36ms | 3,165,084 (12.5%) | 81.35s |
| 50MB | 40.852MB | 1,815,712 | 100% | 1.0000 (1.0 / 1.0 / 1.0) | 455.12 / 747.17ms | 5,331,050 (12.5%) | 68.47s |

- **probe は候補プールから source 別に hash 層化した 300 件の保持テスト**であり、未見汎化テストではない。utility 上位に ATOMIC/WordNet が来るため 1–10MB では ConceptNet 寄与 0、25MB で 0.39、50MB で全件。
- **負の結果**: cold random-subject lookup は、shard 全体の gzip 展開+JSON パースが支配し、予算が大きいほど p95 が 40.65→747.17ms と悪化。RAM/容量節約と引き換えにレイテンシを失う。**本番の遅延敏感検索にはこの hash-sharded gzip をそのまま使わず**、SQLite B-tree 索引 + 圧縮 BLOB/転置（GraphMemory: 10k DB 14.32MB/query p95 11.07ms、100k DB 150.36MB/p95 146.58ms）や細分化ブロック+オフセット索引へ置換する。CompactKB は「cold/archival 層の容量-保持カーブ」と「予算内蒸留」の研究成果として採用する。
- 端末予算の示唆: 1MB=作品別・個人・高頻度前提のみ、5MB=ATOMIC/WordNet 高頻度+作品、10MB=中規模一般常識、25MB=幅広い en/ja 知識（SQLite 索引前提）、50MB=全蒸留プール（索引必須）。フル公開 DB（ConceptNet 34M 生 assertion、Wikidata 全量）は搭載しない。

---

## 7. 評価と実測結果（F）

評価は **① 合成シミュレーション事前知識（API・公開モデルなし）** と **② 実際の公開データ/公開モデル（CPU ローカル、有料 API なし）** を明確に分離する。外部 API は Wikidata 無料 API のスナップショット構築時のみ実 HTTP 10 回。有料 LLM API 呼び出しは全実験 0。

### 7.1 ① 合成シミュレーション事前知識（`simulated_eval.json`）

§3–§5 の表のとおり。意味的記憶検索（シミュレーション同義語 KB、test 40 問 = answerable 30 + unknown 10）:

| variant | answerable session hit@5 | evidence top1 | unknown abstain | over-abstention | unknown false assertion |
|---|---:|---:|---:|---:|---:|
| no_knowledge_gated（知識なし対照） | 0.5333 | 0.5000 | 1.0000 | 0.4667 | 0.0000 |
| no_knowledge_ungated | 0.9667 | 0.6000 | 0.0000 | 0.0000 | 1.0000 |
| **kb_expansion_gated (full)** | **1.0000** | **0.9667** | **1.0000** | **0.0000** | **0.0000** |
| kb_expansion_ungated（ゲート off） | 1.0000 | 0.9667 | 0.0000 | 0.0000 | **1.0000** |

（注: no_knowledge_ungated は未知クエリの偽陽性 100%、kb_expansion_gated は過剰棄却 0 と偽陽性 0 を両立。）

- 同義語展開は言い換え検索の過剰棄却を 0.4667→0 に改善するが、**ゲートを外すと未知クエリを 100% 誤答**する。ゲート必須。
- シミュレーション API 政策（実 API 呼び出しではなくカウンタ）: 200 ターン中 140 が KB 回答可能・60 が外部フォールバック想定。`always_api` 200 calls/20,000 tokens、`rag_always_api` 200/36,000、`kb_first_hybrid` **60 calls/6,000 tokens**（local answer rate 70%、cache hits 40 想定）。always 比 call 70% 削減、no-KB 比 token 70% 削減、RAG 比 token **83.33%** 削減。トークンは英語文字数/4 近似に基づく政策値で、実 LLM 課金計測ではない。有料/外部 LLM API の実呼び出し=0。

### 7.2 ② 実際の公開技術・公開データ

#### (a) 多言語埋め込み vs 独自ハッシュ vs BM25（`embedding_eval.json`）
合成意味検索 test 64 問（EN 40 + JA 24; paraphrase/lexical 混在）と公開 ATOMIC2020 test 300 events（train のみ KB）:

| system | model bytes | load / encode | 合成 R@1 全体 (EN / JA) | 合成 R@5 / MRR（全体） | ATOMIC test macro-F1（goal/effect/emotion/need-want 平均） |
|---|---:|---|---:|---:|---:|
| BM25 lexical | 0 | - | 0.3438 (0.475 / 0.125) | — | 0.0358 |
| custom_hashed_256d | 0 (算法) | ほぼ0 | 0.4375 (0.575 / 0.2083) | — | 0.0356 |
| potion-base-8M (MIT) | 31,142,161（行列 30.2MB f32） | 1.44s / 0.0028 ms/text | 0.5781 (**0.825** / 0.1667) | — | **0.0416** |
| potion-multilingual-128M (MIT) | 537,336,040（重み 512.4MB f32, 500,353 vocab, 256-d） | 8.15s / 0.0096 ms/text | **0.7344** (0.80 / **0.625**) | — | 0.0365 |

- 既存 pretrained potion は独自ハッシュを明確に上回る。多言語 128M は日本語が強い一方 512MB で端末常駐非現実的、8M は英語特化だが 31MB で軽量（int8 化で約 16MB 見込み、品質は未実測）。ATOMIC の最近傍イベント関係転移は全手法で F1≤0.042 と低く、生イベント検索だけでは常識関係を転移できない（負の結果）。

#### (b) NER（`ner_eval.json`; 合成 60 文、公開 WikiANN en validation 200 文 strict exact span）

| model | size | load / latency | 合成 F1 (P/R) | WikiANN 200 F1 (P/R) | WikiANN 型別 F1 PER/ORG/LOC |
|---|---:|---|---:|---:|---|
| custom regex rules | 0 | 0 / ~0.07ms | 0.8459 (0.968/0.751) | **0.0513** (0.211/0.029) | .0566 / .0202 / .0748 |
| spaCy en_core_web_sm 3.8 | 12.8MB | 0.99s / 12.1ms文 | 0.7708 (0.809/0.736) | 0.3887 (0.402/0.376) | .5701 / .2750 / .2564 |
| dslim/distilbert-NER | 260.8MB (65.2M params, Apache-2.0) | 6.91s / 37.8ms文 | **0.9158** (0.911/0.920) | **0.4415** (0.402/0.489) | **.7282** / **.2945** / **.3594** |

合成はテンプレート整合のため regex が高めに出るが、公開 WikiANN では regex が崩壊し既存モデルが大幅に上回る。DistilBERT が最良だが英語のみ・260MB で端末常駐には量子化/ONNX 等が必要。WikiANN strict span は入れ子・句読点スパンを含むため絶対値は低めであり、モデル間順位の比較として解釈する。WikiANN ライセンス unknown のため評価のみ。

#### (c) 共参照・関係抽出（`coref_relex_eval.json`; 合成）

| task / system | size | 精度 | latency | 判断 |
|---|---:|---:|---:|---|
| Coref: recency rule（独自） | 0 | 発話解決 **0.125** (64 ペア/24 文書) | <1ms | 端末の単純 fallback のみ |
| Coref: `biu-nlp/f-coref`（MIT、transformer 互換シム） | 362.2MB | **0.6406** (+0.516) | 67.5ms/doc CPU（batch 24） | オフライン/ハンドオフ採用。英語・大型 |
| RE: custom regex（独自） | 0 | triple F1 **0.96** (P1.0/R.923; canonical 1.0 / paraphrase .889) | 0.026ms p95 | 狭域テンプレでは高得点だが汎化不可 |
| RE: spaCy `en_core_web_sm` 依存パターン（MIT） | 12.8MB | triple F1 0.7917 (P.864/R.731; paraphrase .706) | 9.4ms/文; p95 10.6ms | 補助/オフライン。大型 RE は GPU handoff |

関係抽出はテンプレート合成のため regex 有利であり、オープンテキスト性能の比較ではない。F-Coref は `fastcoref` 2.1.6 + transformers 5.27 のローカル互換シム（属性名変更のみ、モデル不変更）が必要だった。

#### (d) 日本語 WordNet + Janome（`wordnet_janome_eval.json`）

- 形態素境界 F1（手作業 20 文）: Janome **0.9502**（P .9224/R .9857、読み込み .187s、7.20ms/文、1,395 tokens/s、Apache-2.0、Python パッケージ展開 268,925,759 bytes = sysdic 256.3MB、wheel 19.7MB） vs 文字ユニグラム baseline **0.7707**（P .6307/R 1.0）。精度は大きいが辞書容量が重く、1–5MB 知識予算とは別枠の判断が必要。
- WordNet 2.1: 67,509 synsets / 148,703 lexical entries / 57,771 definitions / 18,321 examples / 43,878 synonym 等。XML 48,952,279 bytes。8 文書合成検索 80 クエリ（real WN 同義語ペア 40、paraphrase 40 + direct 40）:

| 検索構成 | 全体 R@1 | synonym-paraphrase R@1 | direct R@1 | p50/p95 |
|---|---:|---:|---:|---:|
| char（展開なし） | 0.7375 | 0.4750 | 1.0 | 0.116 / 0.154ms |
| Janome（展開なし） | 0.6250 | 0.2500 | 1.0 | 9.27 / 20.75ms |
| **Janome + WordNet 同義語展開（full）** | **0.8000** | **0.6000** | 1.0 | 7.61 / 12.53ms |

日本語同義語展開は paraphrase R@1 を 2.4 倍（.25→.60）に改善。制御されたテンプレ検索では文字 baseline が未展開 Janome を上回る点も正直に記録（char は部分文字列一致に強いが、形態素が必要な本番では Janome/Java 版を検討）。

#### (e) 公開知識リソース（`public_kb_eval.json`, `kb_capacity_eval.json`）

- **CommonsenseQA validation 1,221 問**（zero-shot 5 択、ローカル埋め込みのみ、fine-tuned LLM なし）:

| model | question only | question+concept | ConceptNet 展開 (coverage 100%) | 0.5q+0.5concept+0.7expanded 結合 | 対 question-only 変化 |
|---|---:|---:|---:|---:|---:|
| custom_hashed_256d | 0.1867 | 0.1933 | 0.2277 | 0.2105 | +4.10pt |
| **potion-base-8M** | **0.3784** | 0.2056 | 0.2965 | 0.3006 | **-8.19pt（悪化）** |

既存 pretrained エンコーダは chance 20% を大きく上回るが、ConceptNet を question へ無差別連結すると強いモデルでは悪化。ハッシュのような弱いモデルには +4.1pt 効くが potion 未展開に届かない。知識利用は選択・重み・ゲート付きが必須。ConceptNet index は en 302,190 edges / 120,001 subjects を使用。
- **ATOMIC2020**: train 577,691 レコード、公開 test 300 events 最近傍 macro-F1 0.0356–0.0416（§7.2(a)）。既存 KB の生検索では実用的常識推論に届かず、抽出・正規化・統合（GraphRAG/LLM 等）が必要。
- **Wikidata**: 8 作品・109 facts（instance_of 8/director 6/publication_date 23/country 8/genre 29/screenwriter 9/composer 6/narrative_location 4/cast_member 15/author 1）、snapshot JSON サイズと compact 3,736 bytes（結果 JSON の `compact_kb_dir_bytes`）。構築 10 calls/6.45s 実測、runtime 0 外部呼び出し。149 ローカルクエリ（109 facts + 40 反復）保持 1.0、p50 0.0626ms/p95 0.1105ms、cache hit 143/miss 6、loaded 2,665 bytes。149 問を毎回 live API 照会する仮定（live calls 149）に対し snapshot 戦略は build 10 回のみで **93.29% 削減**。メタデータのみで本文・ネタバレは含まない。
- **ConceptNet / ATOMIC / WordNet 容量**: §6 の予算表。50MB 予算で全蒸留プール 1,815,712 件が 40.852MB に収まり飽和。生 DB 全量は非搭載。

### 7.3 11 評価軸のスコアカード（対照=既存知識なし、改善/悪化を明示）

| 評価軸 | 対照（知識なし） | 知識導入 | 結果（合成/公開の区別） | 悪化・注意 |
|---|---|---|---|---|
| 常識推論 | CSQA hash 18.67% / potion 37.84% (公開, zero-shot) | potion 37.84% が最良、ConceptNet 展開 potion 29.65% | **既存 pretrained は改善**、無差別 KB 展開は悪化 | 公開 test の生 ATOMIC nearest F1 .04 は低い。LLM 評価未実施 |
| 状況理解 | observed_only goal/cause/effect top1 0.0、観測事実想起 1.0 | full 仮説 top1 1.0（合成）、観測分離維持 | 合成で改善 | 合成構造化入力のみ |
| 行動目的の推定 | prior_only goal 0.0（合成 test） | full goal 1.0、2-step revision で標的切替成功 | 合成で改善 | 実テキスト目的推定は未評価（ATOMIC 生転移低） |
| 人物関係の理解 | 知識なし作品想起 .333 | 統合 safe 理解 1.0（合成 long-work） | 合成で改善 | 関係グラフ抽出は GraphMemory の共起ベース、実作品公開評価なし |
| 因果推論 | 知識なし causality 仮説なし | ATOMIC/Causes を cause/effect 仮説へ、full 1.0（合成） | 合成で改善 | 公開 ATOMIC nearest F1 低。ヒューリスティック |
| 長編作品の理解 | 観測のみ安全理解 .333 / 事前知識のみ .667 | 統合+防火壁 **1.0**、未来 abstain 1.0、spoiler 0 | 合成で改善・漏洩防止両立 | 防火壁なしは spoiler 100%。未来情報で不正に高得点 |
| 意味的記憶検索 | BM25/gated R@5 .533、potion8M 合成 R@1 .578 | KB 展開 gated R@5 1.0（合成）、potion120M R@1 .734、WordNet 展開 .60 | 合成で改善 | CompactKB cold p95 遅い。LME 実データは既存 Stage3/Graph 参照 |
| 幻覚・誤った断言 | no_abstention unknown false assertion 1.0（合成） | full 0.0、no_provenance 誤ラベル 1.0 | 合成で抑制 | CSQA 展開悪化、Graph LME abstain は不調（別レポート） |
| 未知環境への汎化 | 未知 action 15 件: observed_only abstain 1.0 / no_abstention false 1.0 | full abstain 1.0、hash 埋め込み未知語に弱い（別途） | 合成で安全側 | 実オープンワールド未知環境評価は未実施。OOV は abstain 優先 |
| ネタバレ発生率 | 観測のみ 0（知識なし） | 統合 full **0.0** / 防火壁なし 1.0 (出力 42.86%) | 防火壁で漏洩 0、知識活用も維持 | 防火壁のない作品知識利用は危険。`reveal_from` 未設定は隠す |
| API 呼び出し削減 | always API 200 calls/20k tokens（政策） | KB-first 60 calls/6k tokens（**70% call / 70–83.3% token 削減**） | 政策シミュレーション。Wikidata 実測: build 10 calls で 149 問を代替（93.29%削減、runtime 0） | 実課金 LLM API は未使用・未計測。トークンは近似。KB-first は誤答リスクとゲート精度に依存 |

---

## 8. 実装ファイルとテスト

- `knowledge/extkb/`: `hierarchy.py`（5 層・出所・有効期間・スコープ・supersede）、`spoiler.py`（進捗防火壁・発言ガード）、`hypotheses.py`（仮説・log-odds・矛盾・IntegratedReasoner）、`compact.py`（予算内 sharded gzip・LRU）、`resources.py`（ConceptNet/ATOMIC/wnja 抽出）、`__init__.py`。
- `knowledge/bench/`: `prepare_public_data.py`（公開資源取得・SHA256）、`run_simulated_eval.py`、`run_embedding_eval.py`、`run_ner_eval.py`、`run_wordnet_janome_eval.py`、`run_coref_relex_eval.py`、`run_kb_capacity_eval.py`、`run_public_kb_eval.py`、`build_knowledge_csv.py`。
- `knowledge/tests/test_extkb.py`: **12 tests OK**（5 層分離/スコープ、出所・検証・履歴、防火壁 fail-closed・章・発言、仮説複数・証拠・矛盾・unknown abstain・層/有効期間 flag、CompactKB 予算・LRU・時刻・tiny budget）。
- 関連 Priority 1–5 実装・レポート: `GRAPH_MEMORY_REPORT.md`、`TRUTH_MAINTENANCE_REPORT.md`、`NARRATIVE_INTELLIGENCE_REPORT.md`、`EMOTION_APPRAISAL_REPORT.md`、`REVERSIBLE_ADAPTATION_REPORT.md`、`EXTERNAL_TECH_ADOPTION_REPORT.md`。
- 結果: `results/knowledge/{simulated_eval,embedding_eval,ner_eval,wordnet_janome_eval,coref_relex_eval,kb_capacity_eval,public_kb_eval}.json`、`results/{graph,truth,narrative,emotion,reversible}/`。

### 8.1 再現手順（要約）

```powershell
# 1) 一時キャッシュへ公開資源取得（リポジトリには入らない。venv 推奨: model2vec, numpy, pyarrow, scikit-learn, transformers, torch, spacy, fastcoref, janome, requests）
python knowledge/bench/prepare_public_data.py
python -m pip install en_core_web_sm==3.8.0  # 評価用（Python 側のみ）
# 2) 参照実装テスト・シミュレーション・外部モデル/知識評価（結果 JSON を更新）
python knowledge/tests/test_extkb.py
python knowledge/bench/run_simulated_eval.py
python knowledge/bench/run_embedding_eval.py
python knowledge/bench/run_ner_eval.py
python knowledge/bench/run_wordnet_janome_eval.py
python knowledge/bench/run_coref_relex_eval.py
python knowledge/bench/run_kb_capacity_eval.py   # 約10分（初回抽出込み）; 2回目は pool cache 利用
python knowledge/bench/run_public_kb_eval.py
python knowledge/bench/build_knowledge_csv.py
```

（実行環境: Windows 11, Python 3.15.2, JDK 17.0.20.1, CPU。重み・公開生データは一時フォルダのみ。`HF_HOME` は `%LOCALAPPDATA%\Temp\opencode\hf_cache`。）

---

## 9. 限界・失敗・次段 handoff

1. **合成スイート依存**: 仮説/階層/防火壁の 1.0 は設計ラベル/構造化入力に対する機構検証であり、オープンな実会話・実小説での精度ではない。実テキスト入力には既存 NER/共参照/関係抽出/埋め込みの精度とコストが別途乗る。
2. **公開実データの負の結果**: ATOMIC 生 nearest-event macro-F1 0.036–0.042、CSQA の無差別 ConceptNet 展開 -8.19pt。既存 KB は「検索して貼る」だけでは効かず、関連選択・信頼度・タスク適応が必要。
3. **日本語・多言語モデル**: 実測した NER/共参照/RE は英語モデルのみ。日本語 NER/共参照は未評価で、GPU/量子化ハンドオフ対象。Janome は容量大。
4. **CompactKB の遅延**: cold random lookup p95 40.65–747.17ms。本番には SQLite 索引/細分ブロックが必要。Py 参照実装の RAM は tracemalloc ではなく loaded shard bytes の近似。
5. **ライセンス**: ConceptNet は公式 CC-BY-SA 4.0 と HF カード CC-BY-4.0 の表記差があり、公式に合わせ表示・継承を計画。WikiANN は unknown。生データ・重みは未コミットであり、将来アセット同梱時に再監査が必要。
6. **RAG/GraphRAG の end-to-end**: LLM 生成・引用付き QA・GraphRAG global search は有料 API/LLM 制約のため未評価。本レポートの RAG/GraphRAG は検索層・コンテキスト選択・API 政策の範囲。
7. **未見評価の保護**: 新規合成 test は開発中にバグ修正後 1 回再実行した（最終値）。公開 LME は既閲覧。新規公開テストを追加した場合は事前登録・未閲覧のまま評価すること。
8. **Android**: 参照実装は Python。Java/Kotlin 仕様は `KNOWLEDGE_ARCHITECTURE.md` §7 に定義したが、端末実機でのレイテンシ・電力・SQLite/暗号化・モデル配布は未検証。`engawa/` は未変更。

---

## 10. 参考（一次情報）

- ConceptNet 5.7: https://conceptnet.io / HF `conceptnet5/conceptnet5`（rev `075e1c60`）/ 公式ダウンロード `conceptnet-assertions-5.7.0.csv.gz`（CC BY-SA 4.0）
- ATOMIC2020: Sap et al., AAAI 2019; 公式 tgz `https://homes.cs.washington.edu/~msap/atomic/data/atomic_data.tgz`（v4, CC-BY-4.0）
- Japanese WordNet 2.1: https://github.com/bond-lab/wnja/releases/tag/v2.1 / license https://bond-lab.github.io/wnja/license.txt（NICT WordNet-style permissive）
- Wikidata API: https://www.wikidata.org/w/api.php（CC0-1.0、取得 UTC・revision ID を結果 JSON に保存）
- CommonsenseQA: Talmor et al., NAACL 2019; HF `tau/commonsense_qa`（MIT）
- WikiANN: Pan et al., ACL 2017; HF `unimelb-nlp/wikiann`（カード上 license unknown、評価のみ）
- Model2Vec/potion: `minishlab/potion-multilingual-128M`, `minishlab/potion-base-8M`（MIT）; https://github.com/MinishLab/model2vec
- dslim/distilbert-NER: HF `dslim/distilbert-NER`（Apache-2.0, CoNLL-2003）
- spaCy: `en_core_web_sm` 3.8.0（MIT）
- Janome: https://github.com/mocobeta/janome（Apache-2.0）、Python 0.5.3
- F-Coref: Otmazgin et al., 2022; `biu-nlp/f-coref` / `fastcoref` 2.1.6（MIT）
- RAG: Lewis et al., NeurIPS 2020; GraphRAG: Edge et al., 2024; HippoRAG: Gutiérrez et al., 2024; Graphiti/Zep: Rasmussen et al., 2025; RRF: Cormack et al., SIGIR 2009（詳細は `EXTERNAL_TECH_ADOPTION_REPORT.md`）
