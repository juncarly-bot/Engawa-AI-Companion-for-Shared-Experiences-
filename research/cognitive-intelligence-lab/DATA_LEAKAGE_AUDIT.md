# DATA_LEAKAGE_AUDIT.md — データ漏洩・未見性監査

## 1. データ分類と利用

| データ | 種別 | コミット | 用途 / 閲覧履歴 |
|---|---|---|---|
| `data/stage3/independent_{dev,test}.jsonl` | **合成**（独自生成 200 問ずつ、seed 41001/41002、語彙 disjoint） | あり | dev: 閾値・検索方式選択。test: 凍結後評価。初回評価後に汎用 date parser バグ修正（"o'clock"等）を行い、同一凍結閾値のまま test を**再実行**した。したがって test は現在「一度見たデータ」であり新規未見 hold-out ではない。 |
| `world_model/data/raw_suite/{dev,test}.jsonl` | **合成**（34/26 シナリオ、seed 7001/7002、語彙 disjoint） | あり | dev/test 分離。ルール抽出器は template 実装時に dev で調整、test は実装後評価。 100% はテンプレート難易度による。 |
| `world_model/data/synth/`, `stage7/`, `long_video/`, `aozora/` | 既存研究からの派生データ（合成・注釈・弱教師ラベル） | あり（既存ラボ由来） | 既存研究で既閲覧。本ラボでは structured reference の再実行と raw probe に使用。新規未見評価ではない。 |
| `LongMemEval-cleaned` (`longmemeval_s_cleaned.jsonl`) | **公開実データ** (MIT) | **なし**（一時領域のみ; `scripts/prepare_longmemeval.py` が SHA-256 検証付き取得） | Stage 2 で既に全 500 問が評価・公開済み（per-question JSON も Stage 2 ブランチに存在）。Stage 3 では既閲覧ベンチとして再実行。さらに設計段階で dev split (qid hash 50%) の verifier 特徴を探索 (`probe_lme_*_dev.json`) しており、テスト split も最終的には全問再実行した。**新規未見・独立 hold-out としては扱わない**。 |
| `LoCoMo` (`locomo10.jsonl`) | 公開 (CC-BY-NC-4.0) | なし（一時領域のみ） | Stage 2 で dev/held-out 既閲覧。Stage 3 では未再評価。新規評価として主張しない。 |
| `LongMemEval oracle` | 公開 (MIT) | なし | Stage 2 参照値のみ。Stage 3 未実行。 |
| SQLite JDBC / SLF4J jars | OSS | なし | 実行時依存のみ。 |
| Aozora 原文 HTML | パブリックドメイン | なし（既存 lab の注釈 JSON のみ） | raw probe は注釈文を使用。原文 HTML はコミットせず。 |

## 2. チューニングと評価の分離

- **Stage 3 検索方式**: `LmeFastEval` の探索は LongMemEval dev split (qid hash 50%) で行った（既閲覧公開データの開発利用）。
  tokenizer 比較 (p9/stem/s2/hybrid) と session aggregation の知見はここから得た。
- **Stage 3 検証閾値**: `Stage3Verifier` の 4 閾値は独立合成 dev (200 問) のみで選択・凍結。LongMemEval のラベルでは
  閾値を最適化していない。ただし LongMemEval dev 特徴を設計初期に分析した事実は開示する。
- **独立合成 test**: 凍結後に 1 回評価（answerable session 1.0 / evidence 1.0 / reject .938 / over 0）。
  その後に汎用 date parser の不具合（"four o'clock" を時刻と認識しない）を修正し、同一閾値で test を再評価した
  （answerable 1.0/1.0 / reject **.800** / over 0）。この再評価により test は未見ではなくなった。
- **World model**: raw 抽出ルールは unit test と synthetic dev で開発、raw test で評価。閾値・パターンの test への
  直接最適化は行っていない。ただし raw test はテンプレート同一分布であり独立汎化テストではない。
  Aozora/Long-video raw probe は既存注釈文への事後評価で、抽出器調整に使っていない。
- **Adaptation / Personality / Learning**: すべて合成データ。test/private split はなく、同じ合成生成器で
  パラメータを設定・評価している（探索的ベンチマーク）。独立 hold-out 性能としては主張しない。
- **Architecture**: 合成 12 シナリオ + 730 日仮想タイムライン。設定は事前に固定し test 分割なし。
- **公開データの独立評価**: 本ラボで新規に未見公開データを獲得したわけではない。LongMemEval S cleaned は既閲覧、
  Aozora/long-video は既存研究の既知データ。新規の未見評価は「独立合成 test」のみだが上記の通り再実行済み。
  この制約を最終報告でも明記する。

## 3. 漏洩防止策

- 未来情報を含む評価（World Model の visibility/leak）は `available_ms <= now` と `media_ms <= cap` でフィルタ。
  統合アーキテクチャでも observation の `now` 以前のみ ingest/回答。
- Raw 評価で oracle（structured gold events）と raw pipeline（抽出結果）を別エンジンで実行し、混同しない。
- Persona/Adaptation は沈黙・無反応を正負の報酬として扱わない（コードで nonresponse を observe 前に除外）。
- 個人情報・実ユーザーデータは一切使用せず、外部 API への送信も 0。
- テストデータの正解ラベルがプロンプト/特徴量に混入しないよう、gold は評価側のみで保持。
- 生の公開データ（LongMemEval/LoCoMo）はリポジトリにコミットせず、取得スクリプトは revision と SHA-256 を検証。

## 4. 既知の残存リスク

1. 独立合成 test の再実行により完全未見性が失われた。
2. LongMemEval は既閲覧であり、Stage 3 の verifier 設計にその特徴分析が影響した可能性を排除できない。
3. raw synthetic world suite は dev/test 語彙 disjoint だがテンプレート同一で、過剰に容易。
4. 合成 adaptation/personality/learning は生成器設計に依存し、実データ分布への外部妥当性は未検証。
5. `world_model/data/aozora` の注釈文には原文の短い文が含まれる（パブリックドメイン）。個人情報は含まない。
6. Long-video evidence quotes には公開動画の字幕/OCR 断片が含まれる（既存ラボ由来）。PII は確認していないが、
   元動画の権利は各権利者に帰属し、研究用の短い引用として保持している。
