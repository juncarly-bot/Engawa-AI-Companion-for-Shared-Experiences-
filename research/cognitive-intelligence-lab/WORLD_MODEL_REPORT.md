# WORLD_MODEL_REPORT.md — 動的世界モデル Stage 2

対象: `world_model/dwb/`（既存 Dynamic World lab のコピー + 新規 `raw_extract.py`）、
`world_model/bench/evaluate_world_stage2.py`, `synth_raw.py`, `world_model/data/raw_suite/`,
`java/src/dev/engawa/world/`, `java/src/dev/engawa/cognitive/extract/EventExtractorLite.java`,
`results/world/world_stage2_eval.json`.

## 1. 既存研究との統合方針

既存 `research/dynamic-world-belief-lab` は structured イベントに対する信念更新（ルール/ベイズ/時間減衰/複数仮説/
証拠グラフ/矛盾解消/校正）、因果候補、予測、伏線、熟考を実装し、合成 3,780 問, Stage7 840 問, Aozora 60 問,
long-video 215 イベントで評価済みだった。本ラボではこれを再実装せず、以下を追加した:

- **生入力 (自然文・字幕・OCR・ASR) からのイベント抽出** (`dwb/raw_extract.py`, Java `EventExtractorLite`)
- **代名詞・話者解決**（一人称→speaker、二人称→interlocutor、三人称→最近の人物、曖昧時は候補と confidence 低下）
- **モダリティ別 cleaning**（字幕 timestamp/speaker prefix、ASR filler/繰り返し、OCR artifact/改行結合）と
  claimed confidence のモダリティ補正
- **構造化正解イベントを直接与えた oracle 性能と、生入力から認識した raw 性能の厳密分離評価**
- 公開データ（Aozora 注釈文・long-video teacher evidence_quote）からの raw 抽出 probe
- Java 軽量抽出器による統合パイプライン接続

## 2. 評価設計（分離）

| 評価 | 入力 | 正解 | 種別 |
|---|---|---|---|
| Raw synthetic dev/test (`data/raw_suite/{dev,test}.jsonl`, 34/26 scenarios) | 生 observation (subtitle/asr/ocr/text) | gold structured events + gold extraction atoms + QA | **合成**（dev/test は名前/場所/物の語彙が完全 disjoint; seed 7001/7002） |
| Structured oracle on raw suite | gold_events を直接 WorldModelEngine("full") へ | 同 QA | 合成・oracle |
| Raw pipeline on raw suite | raw observations → RawEventExtractor → WorldModelEngine("full") | 同 QA | 合成・raw |
| Aozora raw probe | 4 作品の注釈イベント text (単一注釈者) | structured attrs | **公開** 文芸（注釈は機械可読だが単一注釈） |
| Long-video raw probe | 12 fixture 215 events の evidence_quote (字幕/OCR/ASR quote) | teacher labels (弱い proxy) | **公開動画由来**（教師モデルラベル、人 GT なし） |
| Structured reference | 既存データを既存エンジンに構造化入力 | 既存 gold | 合成 / 公開（Stage7, Aozora, long-video） |

注意: 既存研究の数値はそのまま再実行して `results/world/world_stage2_eval.json` の `structured_reference` に保存。
raw synthetic suite はテンプレート生成のため難易度が低く、100% は汎化性能ではない。

## 3. 結果

### 3.1 Raw multimodal suite（合成、dev/test 分離）

| 指標 | dev (34 scen) | test (26 scen) |
|---|---:|---:|
| extraction precision / recall / F1 (8 event types) | 1.000 / 1.000 / 1.000 (tp=442) | 1.000 / 1.000 / 1.000 |
| by modality F1 (text/subtitle/ocr/asr) | all 1.000 | all 1.000 |
| pronoun resolution accuracy | 1.000 (34/34) | 1.000 |
| correlation trap false causal events | 0 / 34 traps | 0 / 26 traps |
| oracle structured QA accuracy | 1.000 | 1.000 |
| raw pipeline QA accuracy | 1.000 | 1.000 |
| oracle vs raw gap | 0.000 | 0.000 |
| abstention (missing location) recall | 1.000 | 1.000 |
| CPU time (dev/test total) | 0.4 s | 0.4 s |

- テストした event types: location, possession, emotion, relation, causal_claim, prediction, foreshadow_hint, payoff。
- 誤認識耐性: 低信頼 ASR の誤場所 → 後続の高信頼テキスト/字幕で最終状態が正しくなることを QA で確認。
- 因果と相関の分離: "Because/led to/caused" 等の明示的因果接続だけ causal_claim 化。"and then / while / after" の
  時系列・相関文では causal を生成しない（false causal 0）。
- 伏線・予測・回収: cues (`strange clue`, `will`, `revealed that` etc) でイベント化し engine に登録。

### 3.2 公開・準公開データの raw 抽出 probe（率直な低性能）

| データ | 対象イベント | 結果 |
|---|---|---:|
| Aozora Bunko 4 作品（注釈文に入力制限; single annotator） | state events (location/possession/emotion/relation) | event-type recall **0.346** (9/26), slot-match recall **0.231** (6/26) |
| Long-video teacher evidence_quote 12 fixtures (215 events) | state/prediction/foreshadow teacher events | event-type recall **0.333** (2/6) |
| Long-video structured reference (`world_model` 既存) | 215 events | visibility violations 0, teacher causal coverage 2/4, causal asserted 0 (保留), hints 1/1, predictions 1/1, deliberation 1, CPU 2.47 ms/event, snapshot gzip 71.6 KB |

- Aozora の生文は比喩・長文・文語・主語省略が多く、単純パターンでは抽出できない（低 recall を明記）。
  既存 structured 評価では 60/60 正解だが、それは「人手注釈済みイベント入力」に対する性能であり、
  生テキストからの認識性能ではない。
- Long-video の evidence_quote はホストの会話・雑談が大半で、state 関連教師イベント自体が 6 件のみ。
  weak teacher labels のため参考値。既存 structured 評価の teacher causal coverage 2/4 は依然弱点。

### 3.3 Structured reference（既存エンジン再実行）

| ベンチマーク | 結果 |
|---|---|
| Synthetic test 30 scenarios / 1,620 Q (5 genres, unseen historical) | QA accuracy **1.000** (1,620/1,620), abstain recall **1.000**, paraphrase 1.000, future leak 0 |
| Stage 7 840 Q (dev 600 / test 240) | accuracy **1.000 / 1.000**, paraphrase 1.000, guard audit failures 0/240, future leak 0 |
| Aozora 4 works 60 Q | accuracy **60/60**, abstain recall 1.000 |
| Long-video 12 fixtures 215 events | 上記の通り（因果 candidate は保留、asserted 0、visibility 0） |

- これらは structured 入力に対する性能で、raw 抽出性能（低い）と混同してはならない。

## 4. 新規能力の検証

- **代名詞・人物同定**: recency ベース resolver（性別推定なし）。候補が複数の場合は `ambiguous` フラグと
  confidence 0.82 倍。テスト `test_pronoun_resolution_and_ambiguity` で単一候補/曖昧を検証。
- **状態遷移**: location/possession/emotion/relation を `WorldModelEngine`/Java `WorldModel` の belief に流し、
  最新 transition と矛盾・撤回・期限を管理。Raw suite で最終状態 QA 1.000。
- **観測誤り・矛盾への耐性**: modality confidence (subtitle .94 / OCR .82 / ASR .78 / text .96) と低信頼 ASR
  訂正テスト。既存 structured エンジンでは矛盾検出 1.0・回復率 1.0（Stage2 lab レポートの参照値;
  本ラボの structured reference 再実行では合成 test QA 1.0）。
- **時刻・有効期限・情報源**: `media_ms`, `available_ms`, `expires_at`, `source`, `source_type`, `confidence` を
  全 ObservationEvent に転送（`test_ocr_cleanup_and_forwarded_metadata`）。未来情報の可視性制約は既存エンジンで leak 0。
- **複数仮説**: 既存 BeliefEngine の multi_hypothesis/evidence_graph/contradiction/calibration をそのまま利用。
- **因果と相関の分離**: raw/structured 両方で temporal-only cue を causal にしないことを確認（trap false causal 0）。
- **伏線登録・回収**: 既存 ForesightStore が `foreshadow_hint`/`payoff`/`prediction` を処理。raw extractor は
  cue からイベント化。既存 structured 評価で hints 1/1, predictions 1/1, retrieval R@10 = 1.0（lab 参照）。
  ただし raw Aozora/long-video では payoff/issue の raw 抽出は未検証・弱い。
- **予想・信念更新・答え合わせ**: 既存 PredictionEngine/Calibration は structured 評価で Brier 0.1443 (事前 0.2663),
  ECE .0652。raw suite でも `will` prediction イベント抽出を確認。

## 5. テスト

- Python `world_model/tests/test_raw_extract.py`: 7 tests pass（subtitle speaker/first-person, pronoun/ambiguity,
  modality confidence/ASR cleaning, OCR cleanup/metadata forwarding, Japanese patterns, causal vs temporal &
  prediction/foreshadow/payoff cues, engine integration update/abstain）。
- Java `dev.engawa.world.TestSuite`: **44 passed / 0 failed**（既存コピー; Python/Java parity 含む）。

## 6. 制限と次の課題

1. raw 抽出はパターンベースで、Aozora の複雑な日本語散文や long-video の雑談字幕では recall が 0.23–0.35 と低い。
   100% の raw suite は単純テンプレートの産物であり、実世界汎化を示さない。
2. Python raw_extract と Java EventExtractorLite は完全パリティではない（Java は統合用のサブセット）。
3. 代名詞解決は性別・談話構造・視覚情報を使わない recency のみ。曖昧フラグは立てるが誤解決リスクが残る。
4. long-video 教師ラベルは弱い proxy で、人 GT ではない。因果リンク被覆 2/4 は未解決。
5. Aozora 注釈は単一注釈者で人手検証なし。
6. raw 入力からの伏線回収・予測答え合わせ（raw payoff と hint の対応付け）は未評価。
