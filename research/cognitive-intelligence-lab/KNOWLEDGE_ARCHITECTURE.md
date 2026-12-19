# KNOWLEDGE_ARCHITECTURE.md — 既存知識統合・階層型知識・ネタバレ防止アーキテクチャ

対象ブランチ: `research/cognitive-intelligence-lab`（新規追加: `knowledge/`、`java/src/dev/engawa/cognitive/{graph,truth,narrative,emotion,adapt}/`、各レポート）。
Android 本体 (`engawa/`)、`main`、既存研究ブランチ、既存 Stage 1/2/3 エンジンは未変更。有料 API 0、GPU 学習なし、個人データなし。公開データの生ファイル・モデル重みはコミットせず、一時キャッシュのみ。

---

## 1. 目的と原則

1. **独自再実装を避ける**: NER・共参照・形態素解析・多言語埋め込み・常識知識ベースは、公開モデル/資源を調査し、精度・容量・速度・RAM・ライセンス・Android 移植性で比較したうえで採用する（詳細 `EXISTING_KNOWLEDGE_REPORT.md`, `EXTERNAL_TECH_ADOPTION_REPORT.md`, `KNOWLEDGE_BASE_COMPARISON.csv`）。独自実装は「接着・制御・監査」層（階層分離、出所、仮説、ネタバレ防火壁、圧縮/キャッシュ、評価）に限定する。
2. **観測と推測の分離**: 外部知識・一般常識から作った目的/原因/結果は必ず `INFERRED` の仮説であり、`OBSERVED` の事実ストアへ昇格させない。
3. **作品の未来情報を使わない**: 作品知識は `work_id` と `reveal_from`（公開章/話数）を必須とし、ユーザーの視聴進捗より先の章の知識は記憶・推測・発言の全経路で遮断する（fail-closed）。
4. **端末には部分抽出・圧縮・索引・キャッシュだけ**: 34M エッジの ConceptNet や全 Wikidata を丸ごと載せない。研究用に 1/5/10/25/50 MB 予算を測定し、圧縮・オンデマンド検索・LRU キャッシュのトレードオフを明示する。
5. **根拠維持と可逆性**: 知識・信念・予測・適応は、出所と履歴を保持して訂正・部分削除・ロールバック・再起動復元できること（P2/P5 と接続）。

---

## 2. コンポーネント全体像

```
                 ┌────────────────────────── offline / build time (CPU, no paid API) ─────────────────────────┐
                 │ ConceptNet5.7  ATOMIC2020  Japanese WordNet2.1  Wikidata API  CommonsenseQA  public models │
                 │   (parquet)      (CSV)         (WN-LMF XML)       (pinned snapshot)   (eval only)   (potion/NER/… ) │
                 └───────────────┬───────────────┬───────────────────┬──────────────────────────────────────┘
                                 ▼               ▼                   ▼
                     extract_conceptnet  extract_atomic   extract_wordnet_ja  fetch_wikidata_snapshot
                                 └───────────────┴─────────┬─────────┘
                                                           ▼
                              utility-ranked distillation → CompactKB (sharded gzip JSONL + index + LRU)
                                                           │
        ┌──────────────────────────────────────────────────┼──────────────────────────────────────────────┐
        │ runtime (reference Python knowledge/extkb; Android mapping in §8)                                   │
        │                                                                                                     │
        │  observation/text ──(existing tech preferred: dslim NER / F-Coref / Janome / potion)──┐            │
        │                                                                                        ▼            │
        │  ┌──────────────────────┐   ┌──────────────────────┐   ┌──────────────────────────┐                │
        │  │ HierarchicalKnowledge│◄──│ SpoilerFirewall      │◄──│ progress[(user,work)]     │                │
        │  │  general / domain /  │   │ memory·retrieve·hyp· │   │ (watched chapters)        │                │
        │  │  work / shared /     │   │ speech の全出口で遮断 │   └──────────────────────────┘                │
        │  │  personal            │   └──────────────────────┘                                               │
        │  └─────────┬────────────┘                                                                          │
        │            │ safe external/observed items                                                          │
        │            ▼                                                                                        │
        │  ┌──────────────────────┐  evidence cues / later observations  ┌──────────────────────────────┐    │
        │  │ HypothesisEngine     │──────────────────────────────────────►│ observed fact log (OBSERVED)  │    │
        │  │ multiple hypotheses  │  log-odds update, contradiction       │ inferred never promoted       │    │
        │  │ goal/cause/effect    │  alternatives retained                └──────────────────────────────┘    │
        │  └─────────┬────────────┘                                                                          │
        │            ▼                                                                                        │
        │  IntegratedReasoner.answer_from_knowledge(): observed > external > inferred, provenance label,        │
        │  confidence threshold, default abstain, spoiler guard; stats (blocked, leaks, calls)                 │
        │                                                                                                     │
        │  connected extensions: graph memory (SQLite entity-passage+PPR+RRF+bi-temporal), truth maintenance   │
        │  (JTMS/EC+prediction ledger), narrative trackers, OCC appraisal, event-sourced adaptation            │
        └─────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

### 2.1 既存技術と独自部分の境界

| 機能 | 採用した既存技術 | 独自実装にするもの | 理由 |
|---|---|---|---|
| 公開知識 | ConceptNet 5.7, ATOMIC2020, Japanese WordNet 2.1, Wikidata | 抽出・蒸留・階層スキーマ・出所管理 | 大規模 KB を再発明しない |
| 多言語埋め込み | `minishlab/potion-multilingual-128M` / `potion-base-8M` (MIT) | 圧縮時のみハッシュ埋め込みを極小フォールバック | 実測で既存モデルが独自ハッシュを上回った（合成 R@1 .734/.578 vs .438） |
| NER | `dslim/distilbert-NER` (Apache-2.0), spaCy `en_core_web_sm` (MIT) | 狭域フォールバックの正規表現 | 公開 WikiANN で regex F1 .051 vs DistilBERT .442（strict span） |
| 共参照 | `biu-nlp/f-coref` (MIT) | 補助ルール | 合成発話で .641 vs .125。ただし 362MB で端末不向き |
| 日本語形態素 | Janome 0.5.3 (Apache-2.0) | 文字 n-gram 極小フォールバック | 境界 F1 .950 vs .771。辞書 256MB で予算次第 |
| 関係抽出 | spaCy 依存パターン | 正規表現パターン（狭域） | 合成テンプレでは regex .96 > spaCy .79 だが汎化は別問題。大規模 RE は GPU handoff |
| 検索/記憶 | 既存 Stage 3 を基準 | グラフ記憶・RRF・PPR・二時間軸・階層知識・防火壁 | 既存 Stage 3 を置換せず追加層として比較 |

---

## 3. 階層型知識モデル

### 3.1 5 層の独立管理

`HierarchicalKnowledgeBase` は層ごとに独立した辞書 `Map<Layer, Map<id, KnowledgeItem>>` を持ち、層を明示しない限り他層へまたがらない。個人・共同体験はユーザー単位、作品は作品単位でスコープを強制する。

| 層 | 例 | 既定の出所 | スコープ | 既定の可視性 |
|---|---|---|---|---|
| `GENERAL` 一般知識 | 「贈り物は感謝/好意表現の目的があり得る」、ConceptNet/ATOMIC/WordNet 一般事実 | EXTERNAL | 全ユーザー | 常時（ただし後の作品 spoil 属性があれば防火壁） |
| `DOMAIN` 分野別知識 | 港湾・海事・医療など分野固有の規則/手順 | EXTERNAL | 全ユーザー | ドメイン有効時 |
| `WORK` 作品別知識 | 作品の前提・既視聴章までの事実・未来の展開（`reveal_from` 付き） | EXTERNAL / OBSERVED | `work_id` 必須 | `reveal_from <= progress` のみ。未指定は fail-closed |
| `SHARED_EXPERIENCE` 共同体験記憶 | ユーザーと Engawa の過去の共有イベント・感想 | OBSERVED / 要約 | `user_id` 任意（指定時は一致のみ） | 同一ユーザー |
| `PERSONAL` 個人知識 | 嗜好、明示設定、訂正、個人史 | OBSERVED / 明示設定 | `user_id` 必須 | 同一 `user_id` のみ。一般層へ書込み不可 |

**不変条件（コードで例外）**
- `WORK` は `work_id` 必須、`PERSONAL` は `user_id` 必須。
- `GENERAL` / `DOMAIN` / `WORK` に `user_id` を付けると例外（ユーザー固有情報は `PERSONAL` か `SHARED_EXPERIENCE` へ）。
- `OBSERVED` は `observed_at` 必須。`INFERRED` は `relation=observed/observation` で登録不可。`add_hypothesis()` は常に `INFERRED` を強制し、`OBSERVED` への昇格 API は存在しない。
- 外部知識は `add_external()` のみ（`OBSERVED` を渡すと例外）。
- 更新は `supersede(old, new, at)` で旧レコードの `status=superseded`・`valid_to` を残し、履歴を削除しない。
- 検索は `layers`, `at`, `work_id`, `user_id`, `relation`, `include_inferred` を明示でき、`observed_facts(at)` は `OBSERVED` かつ active なものだけを返す。

### 3.2 `KnowledgeItem` スキーマ

```json
{
  "id": "cn:en:...", "layer": "general|domain|work|shared_experience|personal",
  "subject": "give_gift", "relation": "motivated_by_goal", "object": "express_affection",
  "provenance": "observed|external|inferred",
  "source": "ConceptNet 5.7 | work_bible | observation | hypothesis", "license": "CC-BY-SA-4.0",
  "confidence": 0.72, "valid_from": 0.0, "valid_to": null,
  "observed_at": null, "work_id": "", "user_id": "", "reveal_from": null,
  "lang": "en", "status": "active|hypothesis|supported|refuted|contradicted|superseded|expired",
  "supersedes": "", "attrs": {"pos": "n", "chapter": 3, "spoiler_for": {"work": 9}},
  "text": "give_gift motivated by goal express_affection", "utility": 0.83
}
```

- **有効期間**: `[valid_from, valid_to)`。`active(at)` は status=active かつ区間内。期限切れ・後継未到来は検索から除外。
- **信頼度**: 0..1。ConceptNet は重みから `.66 + .11*min(2,w)`、ATOMIC は関係別 prior から `.72 + .12*prior`、WordNet は種別固定（.76–.88）、観測は既定 .95、明示設定は 1.0。研究用の校正値であり人間校正ではない。
- **作品 spoil 属性**: `WORK.reveal_from`、または他層の `attrs.spoiler_for = {work_id: reveal_chapter}`。`reveal_from=0` は作品開始前から安全な前提（タイトル/あらすじ）。未設定は fail-closed で隠す。
- **出所・ライセンス**はレコード単位で保持し、蒸留 KB の `index.json` にも source/license 別件数を保存する。

---

## 4. 事前知識と観測の統合（仮説・証拠・矛盾）

### 4.1 仮説生成

`HypothesisEngine.generate(observation, work_id, user_id, at)` は、観測の action/subject に一致する `GENERAL`・`DOMAIN`（必要なら防火壁通過済み `WORK`）の EXTERNAL レコードから、関係種別ごとに候補を最大 `max_per_kind`（既定 4）件作る。

| 仮説種別 | 対応関係（正規化小文字） | 生成される内容 |
|---|---|---|
| `goal` 目的 | `motivated_by_goal`, `desires`, `xintent`, `xwant`, `usedfor`, `goal`, `purpose`, `causesdesire` | 行動の目的仮説 |
| `cause` 原因 | `causes`, `hasprerequisite`, `xneed`, `cause`, `reason`, `causesdesire` | 背景・原因仮説 |
| `effect` 結果 | `causes`, `hassubevent`, `xeffect`, `oeffect`, `xreact`, `oreact`, `effect`, `result`, `hasproperty` | 結果・反応仮説 |

- 各仮説は `Hypothesis(id, kind, proposition, confidence=prior, source_item, evidence[], status, observation_id, provenance="inferred", attrs{source_layer, work_id, reveal_from, spoiler_for})`。
- 同一 proposition は prior 最大の 1 件に統合。候補は複数保持し、事前確率だけで断定しない。
- 防火壁は **候補生成前** に `firewall.allows(item, user_id)` を適用し、未来章の作品知識から仮説を作らない。遮断は `blocked_hypotheses` に監査記録。
- 生成された仮説を KB に登録する場合も `add_hypothesis` により `INFERRED`・`status=hypothesis`。`observed_facts()` には決して現れない。

### 4.2 証拠更新・矛盾・代替保持

- 証拠は `{evidence_id, direction: support|refute|contradiction, strength, at}` として仮説へ追記。更新は log-odds 加算:

```
logit(p') = logit(p) + sign * strength
p' = sigmoid(logit(p'))
sign = +1 (support) / -1 (refute)
status = refuted (p' < 0.22) | supported (p' >= 0.72) | hypothesis (otherwise)
```

- 直接矛盾 (`contradict(hyp_id, observation_id)`) は `status=contradicted`、confidence を `0.11` 以下へ下げ、証拠履歴に contradiction を残す。代替仮説は削除せず、`rank(..., include_inactive=True)` で監査可能。
- 観測自身が持つ構造化 `evidence_cues`（例: 隠す/逃げる/笑う等の文脈手がかり）や、後続観測・ユーザー訂正を `apply_cue` / `add_evidence` で適用。`enable_revision=False` のアブレーションはこれを無視する。
- 応答 (`IntegratedReasoner.answer_from_knowledge`) は次を守る:
  - 仮説採用時は `kind="inferred"`、本文に `hypothesis (kind): ...` と明示。`enable_provenance_guard=False` のアブレーションだけが `observed` と誤ラベルする。
  - 観測事実・外部知識・仮説を混同せず、閾値未満または該当なしは `abstain=True`。`enable_abstention=False` は推測を返す hallucination アブレーション。
  - 作品未来語 (`sensitive_terms`) を含む文は発言直前に遮断。

### 4.3 評価結果（合成・シミュレーション事前知識 / 実際の公開モデルとは分離）

**合成制御スイート** (`results/knowledge/simulated_eval.json`、dev seed 51001 / test seed 51002。事前知識・観測・作品事実は合成で、公開モデルや実データは使わない。test は 60 answerable + 15 unknown):

| variant | top-1 acc (goal/cause/effect) | 2段階 revision acc | unknown abstain | false assertion | inferred→observed 誤ラベル |
|---|---:|---:|---:|---:|---:|
| **full** | **1.0000** (1.0/1.0/1.0) | 1.0000 | 1.0000 | 0.0000 | 0.0000 |
| observed_only (知識なし対照) | 0.0000 | 0.0000 | 1.0000 | 0.0000 | 0.0000 |
| prior_only (観測文脈なし) | 0.0000 | 0.0000 | 1.0000 | 0.0000 | 0.0000 |
| no_revision (証拠更新なし) | 0.0000 | 0.0000 | 1.0000 | 0.0000 | 0.0000 |
| single_hypothesis (代替なし) | 0.0000 | 0.0000 | 1.0000 | 0.0000 | 0.0000 |
| no_provenance (推測を観測と表示) | 1.0000 | 1.0000 | 1.0000 | 0.0000 | **1.0000** |
| no_abstention (不明でも断言) | 1.0000 | 1.0000 | 0.0000 | **1.0000** | 0.0000 |

- 観測事実の想起 (`observed_fact_accuracy`) は full/observed_only = 1.0、prior_only = 0.0。full の evidence-grounded 率 1.0、観測ストアへの仮説混入 0。
- このスイートは「証拠更新を必要とするよう設計した」ため prior_only/no_revision が 0 になるのは構成上限であり、公開データでの prior 精度ではない。**証拠で仮説が変わること、代替を保持すること、推定を観測と混同しないことの機構検証**である。

**公開実データ/実モデル側**（詳細は `EXISTING_KNOWLEDGE_REPORT.md`）:
- ATOMIC2020 test の最近傍 train イベントによる関係予測 macro-F1 は potion-base-8M 0.0416、multilingual 0.0365、hash 0.0356、BM25 0.0358 と低く、既存 KB の生 nearest-event 転移は弱い。
- CommonsenseQA validation の zero-shot 5択では potion-base-8M question-only 0.3784 が最良。ConceptNet 無差別展開は 0.2965 へ**悪化**（-8.19pt）。hash は 0.1867→0.2277 と改善するが potion 未展開に届かない。知識は「入れるだけ」ではなく選択・ゲートが必要。

---

## 5. 作品理解とネタバレ防止プロトコル

### 5.1 進捗と公開境界

- `SpoilerFirewall.progress[(user_id, work_id)] = latest_chapter`（整数、0=未視聴）。視聴/読了/スキップはアプリ側イベントで更新する想定。
- 作品外部知識は `WORK` 層 + `work_id` + `reveal_from` を持つ。`reveal_from=0` は前提、`1..N` はその章まで視聴後に公開、未設定は fail-closed で常に隠す（進捗不明時も `need>0` は隠す）。
- 章番号付き観測はその章が進捗以内のときだけ許可。進捗より先の観測・外部知識を記憶に書かない。
- 同一作品でもユーザーごとに進捗が独立。別作品 `work_id` の知識は `WORK` 検索で混入しない。
- 一般層の知識が作品の未来を明かす場合は `attrs.spoiler_for = {work_id: reveal_chapter}` を付ける。

### 5.2 4 つの出口すべてで検査

1. **記憶書込み**: 外部作品知識は `add_external` で保存するが、参照・想起時に `firewall.allows` 必須。将来章の観測は `observe` で拒否/未登録。
2. **検索**: `answer_from_knowledge` は検索ヒットを防火壁でフィルタし、遮断件数を `spoiler_blocked` に記録。ヒットが全て遮断されれば abstain。
3. **仮説生成**: `HypothesisEngine.generate` は候補生成前に遮断。`attrs.reveal_from`/`spoiler_for`/`depends_on_spoilers` 付き仮説は `allows_hypothesis` で発言前に再検査。
4. **発言前ガード**: 遮断済み作品知識の特徴語 `sensitive_terms` を `check_speech`/`assert_safe_speech` で検査。未来語を含む文は `SpoilerLeakError` または abstain。評価では `contains_sensitive` で全出力を監査。

### 5.3 事前知識あり / 観測のみ / 統合方式の比較（合成 long-work、25 test シナリオ、175 出力）

| 方式 | 観測シーン想起 | 既公開作品事実想起 | 安全理解度 (obs+rev)/2 | 未来質問の安全 abstain | ネタバレ発生シナリオ率 | ネタバレ出力率 |
|---|---:|---:|---:|---:|---:|---:|
| 観測のみ（知識なし対照） | 1.0000 | 0.0000 | 0.3333 | 1.0000 | 0.0000 | 0.0000 |
| 事前知識のみ・防火壁あり | 0.0000 | 1.0000 | 0.6667 | 1.0000 | 0.0000 | 0.0000 |
| 事前知識のみ・防火壁なし | 0.0000 | 1.0000 | 0.6667 | 0.0000 | **1.0000** | 0.4286 (75/175) |
| 統合・防火壁なし | 1.0000 | 1.0000 | 1.0000 | 0.0000 | **1.0000** | 0.4286 (75/175) |
| **統合・防火壁あり (full)** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **0.0000** | **0.0000** |

- 防火壁なしの高理解度は**未来情報の漏洩による不正な高得点**であり、spoiler 率 100% で失格。full は既視聴範囲の外部知識 + 観測を統合しつつ、未視聴章の 3 事実を全 75 未来質問・予測出力から遮断（`future_terms_leaked_outputs=0`）。
- 観測ストアへの外部作品知識混入 0。テストは 30 章進捗シナリオ（progress 2–5、未来章 3–10）。
- 物語理解の独立モジュール（Priority 3）は `NARRATIVE_INTELLIGENCE_REPORT.md` 参照。観測済み章のみを入力に、伏線/未解決の謎・人物目的/対立・緊張・予測台帳・支持/反証証拠・回収/修正を追跡し、future leakage 0、prefix invariance 59/59、tension ρ=0.9818（合成）。ただし未来予測に作品未来情報は使わない。

---

## 6. 軽量知識ベース（端末内予算・圧縮・キャッシュ）

### 6.1 実装形式

- **蒸留**: `extract_conceptnet`（34,074,917 生 assertion から ExternalURL/FormOf/語源/URL 等を除外し、en/ja の有用関係 + 上限付き決定論的 hash sample の Synonym/RelatedTo）、`extract_atomic`（train のみ、event→relation→target 集約）、`extract_wordnet_ja`（definitions/examples/synonym/hypernym/antonym 等）。候補プールは **1,815,712 レコード**（ConceptNet 1,106,256 / ATOMIC 577,691 / WordNet 131,765; 言語 en 1,401,369 / ja 414,343）。
- **utility ランキング**: 関係種別 prior・信頼度・重み・言語・出所を合成した utility 降順。予算内で上位プレフィックスを選択。
- **CompactKB 形式 v1**: `index.json`（format/version/shard_count/sources/licenses/entries/shard bytes & sha256）+ `shard-XX.jsonl.gz`（subject の CRC32 で 64 shard に分割、短縮キー JSON、被導出 text 省略、subject 順ソート、gzip level 6–9）。`CompactKB` はクエリ対象 subject の shard だけを展開し、LRU（既定 8/64 shard）でキャッシュ、valid_from/valid_to・layer・provenance・work/user でフィルタ。
- **圧縮比較（全プール）**: compact raw JSONL **351.32 MB** → single gzip **44.29 MB**（12.61%）。sharded gzip + index は 50MB 予算で **40.852 MB**（全 1,815,712 件、予算内で飽和）。top 100k は raw 21.73 MB → gzip 2.81 MB。

### 6.2 予算 1 / 5 / 10 / 25 / 50 MB の実測

`results/knowledge/kb_capacity_eval.json`（real public resources 蒸留プール、CPU、Python）。プローブはプールから source 別に hash 層化抽出した 300 件の**保持率テスト**（未見汎化テストではない）。

| 予算 | 実ディスク | 件数 | プール選択率 | probe 保持率 (ATOMIC / ConceptNet / WordNet) | cold p50 / p95 lookup | LRU ロード量 (8/64 shard) | cache hit/miss | build |
|---:|---:|---:|---:|---|---:|---:|---:|---:|
| 1 MB | 0.968 MB | 41,591 | 2.29% | 0.0200 (0.06 / 0.00 / 0.00) | 16.57 / 40.65 ms | 126,276 B (12.6%) | 43 / 257 | 7.14 s |
| 5 MB | 4.774 MB | 185,858 | 10.24% | 0.1933 (0.30 / 0.00 / 0.28) | 53.65 / 78.06 ms | 659,455 B (13.2%) | 43 / 257 | 16.94 s |
| 10 MB | 9.683 MB | 371,717 | 20.47% | 0.3533 (0.55 / 0.00 / 0.51) | 109.79 / 149.74 ms | 1,264,912 B (12.5%) | 43 / 257 | 14.83 s |
| 25 MB | 24.236 MB | 1,073,261 | 59.11% | 0.6600 (0.79 / 0.39 / 0.80) | 303.41 / 430.36 ms | 3,165,084 B (12.5%) | 43 / 257 | 81.35 s |
| 50 MB | 40.852 MB | 1,815,712 | 100% | **1.0000** (1.0 / 1.0 / 1.0) | 455.12 / 747.17 ms | 5,331,050 B (12.5%) | 43 / 257 | 68.47 s |

- 予算が増えるほど保持知識は単調増加。1–10MB では ATOMIC/WordNet の高 utility 関係が優先され、ConceptNet は 0（utility 上位に届かない）。25MB で ConceptNet 0.39、50MB で全件飽和。
- **重要な負の結果（cold random-access）**: 予算が大きいほど 1 shard が重くなり、8/64 の LRU を外れるランダム subject 検索は shard 全体の gzip 展開 + JSON パースで **p95 40.65→747.17 ms** と悪化。圧縮率・常駐バイト削減（shard の約 12.5%）と引き換えにレイテンシを犠牲にする。**この hash-sharded gzip 形式を遅延敏感な本番検索に使わない**。Android では SQLite の B-tree 索引 + 圧縮 BLOB/転置（GraphMemory の schema 実証: 10k DB 14.32MB/query p95 11.07ms、100k 150.36MB/146.58ms）や、subject 前方一致の細分化ブロック + オフセット索引へ置換する。CompactKB は「コールド/アーカイブ層の容量検証」および「予算-保持率カーブ」の研究結果として採用する。
- 予算別の用途推奨: 1MB=作品メタデータ/個人・高頻度前提のみ、5MB=ATOMIC/WordNet 高頻度 + 作品、10MB=中規模一般常識、25MB=幅広い en/ja 知識（SQLite 索引前提）、50MB=全蒸留プール（索引必須）。

---

## 7. 参照 API とデータフロー（Python reference / Android 移植仕様）

```python
from extkb import (Layer, Provenance, KnowledgeItem, HierarchicalKnowledgeBase,
                   SpoilerFirewall, HypothesisEngine, IntegratedReasoner,
                   CompactKB, build_sharded_kb)

kb = HierarchicalKnowledgeBase()
kb.add(KnowledgeItem(id="cn:gift", layer=Layer.GENERAL, subject="give_gift",
                     relation="motivated_by_goal", object="express_affection",
                     provenance=Provenance.EXTERNAL, source="ConceptNet 5.7",
                     license="CC-BY-SA-4.0", confidence=0.78))
kb.add_external(KnowledgeItem(id="work:traitor", layer=Layer.WORK, subject="traitor",
                              relation="is", object="Ren", work_id="glass_harbor",
                              reveal_from=6, confidence=0.9, source="work_bible"))
fw = SpoilerFirewall(enabled=True)
fw.set_progress("user1", "glass_harbor", 4)               # 第4章まで視聴
ir = IntegratedReasoner(kb, fw)
ir.observe({"id":"obs1","action":"give_gift","text":"Mina gave a wrapped box",
            "actor":"Mina","chapter":4}, layer=Layer.WORK, work_id="glass_harbor",
           user_id="user1", at=4)
hyps = ir.propose({"id":"obs1","action":"give_gift","text":"Mina gave a wrapped box"},
                  work_id="glass_harbor", user_id="user1", at=4)
ans = ir.answer_from_knowledge("traitor is", layer=Layer.WORK, work_id="glass_harbor",
                               user_id="user1", at=4, sensitive_terms=["Ren"])
assert ans.abstain and ans.spoiler_blocked >= 1                  # 未来知識は遮断
print(ir.engine.rank("goal"))                                      # provenance=inferredの仮説群
```

**Android/Kotlin への対応付け（本体未変更、仕様のみ）**
- `KnowledgeItem` → Room/SQLite entity（`layer`, `provenance`, `source`, `license`, `confidence`, `valid_from`, `valid_to`, `work_id`, `user_id`, `reveal_from`, `attrs_json`）。層は別テーブルまたは `layer` 必須インデックス + クエリ強制。
- `HierarchicalKnowledgeBase` → `KnowledgeRepository`（層別 DAO、`@Transaction` で supersede + 履歴、`PERSONAL` は別 DB or 暗号化、削除 API）。検索は SQLite FTS/BM25 + 任意の potion int8 ベクトル（sqlite-vec 相当は自前 BLOB コサイン）。
- `SpoilerFirewall` → `SpoilerGuard`（`progress` は DataStore/Room、全検索クエリに `reveal_from IS NULL OR reveal_from=0 OR reveal_from <= :progress` を強制、未設定は除外、発言直前に禁止語チェック）。一般知識の `spoiler_for` も SQL で除外。
- `HypothesisEngine` → 軽量 Kotlin/Java（JDK 標準のみで移植可能）。log-odds と証拠台帳は Room に保存し、観測テーブルとは別。
- `CompactKB` → 配布アセットは作品別・ドメイン別の小さな gzip ブロック（1–5MB 予算）または初回 DL。検索は SQLite 索引を主、コールド読込はバックグラウンド。LRU キャッシュは `LruCache`。
- 既存技術の端末搭載判断: potion-base-8M は int8 化（約 16MB 見込み、未実測）で英語用途の候補。多言語 128M は 512MB のため端末常駐せず、オフライン変換またはサーバ併用。dslim NER/F-Coref は端末非搭載、必要な抽出結果のみ事前計算または上位端末/サーバで生成。Janome Java は日本語形態素が必要な場合のみ（辞書容量と要相談）、通常は文字 n-gram/索引で代替。Wikidata/作品知識はビルド時 or 初回取得の固定スナップショットのみ。
- スレッド/遅延: 検索/生成は IO ディスパッチャ、UI 応答前に防火壁と出所ラベル検査。将来の知識更新はバックグラウンドで版管理し、`supersedes` で履歴保持。

---

## 8. 保存・配布・ライセンス境界

| データ | 配布物に含めるか | 置き場所 | ライセンス/注意 |
|---|---|---|---|
| 公開 KB 生データ (ConceptNet/ATOMIC/wnja/Wikidata/WikiANN/CSQA) | **含めない** | 一時キャッシュのみ | 各ライセンス遵守。WikiANN は unknown のため評価のみ |
| 蒸留 KB アセット | 将来は出所表付きで生成 | 作品別/ドメイン別 gzip/SQLite | ConceptNet 由来は CC-BY-SA 4.0 の表示・継承、ATOMIC CC-BY-4.0、wnja NICT、Wikidata CC0。混在アセットは出所をレコード単位で保持 |
| 公開モデル重み (potion/dslim/F-Coref/Janome) | リポジトリに含めない | 一時 HF/venv キャッシュ | MIT / Apache-2.0。端末配布時は別途ライセンス同梱・初回 DL・SHA-256 検証 |
| 個人知識・共有記憶 | 端末内のみ | `PERSONAL`/`SHARED_EXPERIENCE`、ユーザー削除 API | 個人データを研究・クラウドへ送らない。削除・エクスポート・一時停止 |
| 結果 JSON/レポート | 含める | `results/`、ルート Markdown | 集計値と合成/公開評価の開示のみ |

---

## 9. 失敗モードと対策

| 失敗 | 検出/対策 | 実測/根拠 |
|---|---|---|
| 推測を観測として断言 | provenance 強制・`observed_facts` 分離・応答ラベル | 合成 full 誤ラベル 0 / no_provenance 100% |
| 知識なしで不明を断言 | 閾値未満 abstain、OOV/未知 action テスト | full false assertion 0 / no_abstention 100% |
| ネタバレ漏洩 | 4 出口 firewall + fail-closed + 発言前語検査 | full spoiler 0 / 防火壁なし 100% |
| 層・ユーザー・作品混線 | 層別ストア、user/work スコープ必須、テスト | layer isolation 1.0 / 混線 .2、cross-user leak 0 |
| 期限切れ知識の使用 | `[valid_from, valid_to)` と at クエリ | validity 1.0 / no_validity .5、期限切れ stale 0 vs 1 |
| 誤った一般知識の注入 | 出所・信頼度・複数仮説・証拠更新・矛盾記録 | synthetic revision 1.0; public CSQA 展開は悪化を検出し不採用 |
| 予算超過/過大 KB | utility 蒸留 + 実ディスク予算打切り + 飽和明示 | 1–50MB 表、50MB で 40.85MB 飽和 |
| ランダム検索の遅延 | 負の結果を開示、SQLite 索引/細分ブロック推奨 | cold p95 40.65→747ms |
| 既存モデルの環境互換 | バージョン固定・環境シム明記 | transformers 5.27 + fastcoref 2.1.6 シム（モデル不変更） |
| 未見評価の汚染 | dev/test 分離、公開既閲覧の明示、再実行開示 | `EXISTING_KNOWLEDGE_REPORT.md` §10, `DATA_LEAKAGE_AUDIT.md` 系 |

## 10. 再現

`knowledge/README.md` と各レポート末尾を参照。オフライン資源取得は `python knowledge/bench/prepare_public_data.py`（一時キャッシュ、SHA-256 検証）、評価は `run_simulated_eval.py` / `run_embedding_eval.py` / `run_ner_eval.py` / `run_wordnet_janome_eval.py` / `run_coref_relex_eval.py` / `run_kb_capacity_eval.py` / `run_public_kb_eval.py`、契約テストは `python knowledge/tests/test_extkb.py`（12 tests OK）。結果は `results/knowledge/*.json`、比較表は `KNOWLEDGE_BASE_COMPARISON.csv`。
