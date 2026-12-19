# 最終報告 — Engawa Dynamic World Model & Belief Revision Lab

- ブランチ: `research/dynamic-world-belief-lab`（独立 worktree `Engawa-dynamic-world-lab`）
- 起点: Phase 9 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（`feature/phase9-cognition`）
- 保存先: `research/dynamic-world-belief-lab/` のみ（Android 本体 `engawa/`・`main`・既存研究ブランチは未変更）
- 検証区分: **実測**（合成 3,780 問、Stage 7 840 問、青空文庫 60 問、長編動画 215 イベント、Java 44 テスト + パリティ、CPU/RAM/容量）／**未検証**（Android 実機、実画面・実音声、実ユーザー会話、電池・発熱）／**未実施**（有料 API、Colab、封印データ、実映像の人手意味 GT、介入的因果推論）
- 制約遵守: 有料 API 0 回、Colab 未使用、Astra 封印データ未使用、生メディア・個人情報・認証情報なし。Python 標準ライブラリ + JDK 17 標準ライブラリのみ。

## 0. エグゼクティブサマリー

| 目的 | 実装 | 実測（特記なきは test） | 判定 |
|---|---|---|---|
| 1. 動的シーングラフ | 人物/物体/場所/組織/イベント/概念ノード、17 関係種（所有・位置・移動・会話・協力・対立・所属・状態変化・主体/対象・時間的先行・因果候補・交絡・間接・必要/十分）、有効期間・信頼度・観測元・根拠 ID | 合成: 状態関係を信念エピソードから生成し 100%（full）。青空文庫 4 作品で関係・状態を再現。長編動画: 613 関係（agent/before/talks_to） | 達成（研究試作） |
| 2. 信念更新の比較 | ルール / ベイズ / 時間減衰 / 複数仮説 / 証拠グラフ / 矛盾解消 / 校正 を段階的バリアントとして実装 | 状態 Acc: .8889→.9074→.9074→.9444→.9630→**1.000**→1.000→1.000。重複誤信念膨張 **0.4423→-0.0013**。矛盾検出率 0→**1.000**（誤検出 0/210）。回復率 0→.50→**1.00**。状態 ECE **.0100**（校正前 .1686）。7 状態を厳密に分離 | 達成（合成内） |
| 3. 因果推論 | 時間的先行と因果の分離、ゴール（stated_goal）、複数原因、間接、共通原因、反証、必要/十分条件、暗黙候補（英語手がかり抽出）、保留、共通原因ガード（logit −1.4） | 因果 Precision/Recall **1.000/1.000**、保留・デコイ棄権 1.000、反証正答 1.000、因果 ECE .0100。ガード無効アブレーションは Precision .909・保留正答 .500 に低下。長編動画は 4 候補すべて保留（断言 0） | 達成（合成内、介入は未実装） |
| 4. 伏線と予測 | 質問登録、未解決保持、伏線回収検索、複数予測、改訂履歴、答え合わせ、誤り記憶、時相安全な可視性 | 伏線 R@10 **1.000**（語彙ベースライン .233、entity_link 0.000）。予測 Brier **.1443**（事前基準 .2663、Skill .458）、ECE .0652。予測誤り記憶→考察候補。未来リーク **0** | 達成（合成内） |
| 5. 自発的考察 | 5 種別（予測誤り・発言と行動の矛盾・隠蔽可能性・前回との関連・判断保留）を会話文・非言語反応・長期記憶候補の 3 チャネルで出力 | 合成 test: Recall **1.000**（ルール .667、ベイズ系 .833、校正済み .833、full 1.000）、Precision lenient **1.000** / strict .857、チャネル完全性 1.000、spoiler unsafe 0、平均 7.0 候補。青空文庫「藪の中」で保留・隠蔽候補を生成 | 達成（合成・注釈内） |
| 6. 評価・汎化 | 合成 **3,780 問**（dev 2,160 / test 1,620、5 ジャンル、未見 `historical` 含む）、Stage 7 **840 問**、長編動画 **12 fixture 215 イベント**、青空文庫 **4 作品 60 問**。言い換え・誤認識・矛盾・未来欠落を内包 | Stage 7 全 840 問 + 言い換え 100%、ガード監査 240/240・リーク 0。青空文庫: bm25/rule .85→bayes .90→複数仮説 .933→evidence_graph 以降 **1.00**。長編動画: 教師因果リンク被覆 2/4、断言 0、可視性違反 0。全ベンチマーク・全バリアントで未来リーク **0** | 達成（汎化は限定的） |
| 7. 移植性 | Python 標準ライブラリ実装 + JDK 標準ライブラリのみの Java コア（8 クラス）+ Android 統合仕様 | Java `TestSuite` **44 passed / 0 failed**、Python/Java パリティ全項目一致（信念 30・因果 13・予測 5・台帳 5・伏線・考察 7・検索）。**Android 実機未検証** | 部分達成（実機未検証） |

**率直な結論**: 合成・注釈付き構造化データの範囲では、動的世界モデルの中核（証拠来歴に基づくベイズ更新、複数仮説、矛盾解消、因果候補の保留、確率予測と校正、時相安全な伏線、自発的考察）が設計どおり機能し、各コンポーネントがどの指標を改善するかを分離して示せた。特に「同一 root の派生証拠を重複加算しない」「共通原因があるとき直接因果を保留する」「未来イベントを先取り ingest しても過去時刻の推論に漏れない」は定量的に検証できた。一方で、**合成は著者設計の生成世界に対する上限性能（full 100%）であり、実世界の曖昧な言語・実映像・実会話での有効性を示さない**。長編動画教師イベントは因果リンク被覆 2/4・状態関係 0 と抽出面が弱く、青空文庫注釈は単一注釈者（AI 研究者）で人手検証がない。

## 1. 何を作ったか（成果物マップ）

| 成果物 | パス | 内容 |
|---|---|---|
| 独立ライブラリ（Python） | `dwb/`（14 モジュール） | 事象スキーマ、証拠グラフ、シーングラフ、信念ストア、因果、予測、伏線、自発的考察、質問応答、校正、英語手がかり抽出、可視化、統合エンジン。標準ライブラリのみ。 |
| 独立ライブラリ（Java） | `java/src/dev/engawa/world/`（9 クラス） | `WorldModel`, `BeliefEngine`, `EvidenceGraph`, `CausalEngine`, `PredictionEngine`, `ForesightEngine`, `Ev`, `TextUtil`, `Json`。JDK 標準ライブラリのみ。 |
| イベントスキーマ | `data/schemas/*.json`（5 スキーマ）, `EVENT_SCHEMA.md` | 観測イベント、シーングラフ、信念・矛盾・改訂、因果候補、予測・質問・考察候補の契約。 |
| 可視化ツール | `dwb/viz.py`, `tools/visualize.py`, `docs/demo_synth.html`, `docs/demo_longvideo.html`, `docs/demo_aozora.html`, `VISUALIZATION.md` | 依存なしの単一 HTML + SVG。タイムライン、シーングラフ（関係種切替）、信念、矛盾・改訂、因果候補、予測、伏線、考察 3 チャネル、校正曲線、バリアント比較。 |
| 比較実験 | `scripts/run_all.py`, `scripts/run_experiments.py`, `bench/*.py`, `results/*`, `BENCHMARK_RESULTS.md`, `results/REPORT_TABLES.md` | 10 バリアント（段階連鎖 8 + bm25 + 因果ガード無効）、4 ベンチ、校正 CV、資源計測。 |
| データ | `data/synth/`（dev/test 3,780 問）, `data/stage7/`, `data/long_video/`, `data/aozora/`, `data/parity_case.json`, `data/PUBLIC_DATASETS_MANIFEST.json` | 生成器 `bench/synth_world.py`（seed 固定）、外部固定ベンチ複製、青空文庫注釈。 |
| 失敗分析 | `FAILURE_ANALYSIS.md` | 実装中に発見・修正した 8 件の失敗、ベンチ別限界、循環評価リスク、改善候補。 |
| Android 統合仕様 | `ANDROID_INTEGRATION_SPEC.md` | Java コア API 対応、イベントアダプタ、統合手順、予算、未移植項目・未検証事項。 |
| 再現手順 | `REPRODUCE.md`, `scripts/update_checksums.py`, `scripts/verify_deliverables.py`, `tools/validate_schema.py` | 一括実行、個別実行、検証、チェックサム。 |
| 監査 | `LICENSE_AUDIT.md`, `DATA_LEAKAGE_AUDIT.md`, `results/schema_validation.json`, `results/verification_report.json` | ライセンス、データ分離、リーク・循環評価の監査。 |
| 状態・メタ | `PROGRESS.md`, `RESEARCH_STATE.json`, `COMMIT_METADATA.json`, `SHA256SUMS.txt`, `results/SHA256SUMS.txt` | 進捗、再開用状態、コミット記録、SHA-256。 |

## 2. 既存研究との関係

- **Stage 7 (`3c7b114`)**: 840 問を無改変で再現し、全バリアント正答・パラフレーズ正答・リーク 0 を確認。Stage 7 の構造化ルールは既に 1.0 のため、本研究の新規性はその先（信念更新の比較・因果・予測 Brier/ECE・重複排除・回復・考察・リーク監査）にある。Stage 7 の固定データは `data/stage7/` に SHA-256 を保って複製。
- **Long-Video Teacher Lab (`669436f`)**: 12 fixture 215 イベントを取り込み、シーングラフ・質問登録・暗黙因果候補・可視性監査を実施。教師ラベルは弱い代理であり、被覆 2/4・断言 0 を正直に報告。
- **Episodic Memory (`49727d0`)**: 記憶検索層は再利用せず、その来歴管理の考え方（root / 派生 / 削除・撤回）を証拠グラフに取り込んだ。将来は `episodic-memory` の SQLite 層へ正規化イベントと候補を保存する統合が自然。
- **Personality Lab (`251edd1`)**: 本研究の `deliberation` 候補（会話文・非言語・長期記憶候補）は、人格ラボの意見台帳・予測改訂・非言語反応 ID に接続できる形で出力する。人格の自然さ・人間評価は対象外。

## 3. 主要結果（抜粋）

詳細は `BENCHMARK_RESULTS.md`。数値はすべてローカル CPU 実測。

### 3.1 段階的バリアント（合成 test 30 シナリオ / 1,620 問）

| variant | 状態 Acc | 状態 ECE | 予測 Brier | 因果 P/R | 矛盾検出 | 回復率 | 重複膨張 | 伏線 R@10 | 考察 Recall | リーク | CPU ms/query |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| rule_graph | .8889 | .0498 | .2454 | .909/1.000 | .000 | — | .0000 | 1.000 | .667 | 0 | 15.3 |
| bayes | .9074 | .1663 | .3530 | 1.000/1.000 | .000 | .00 | .4423 | 1.000 | .833 | 0 | 15.8 |
| bayes_decay | .9074 | .1802 | .3218 | 1.000/1.000 | .000 | .00 | .4375 | 1.000 | .833 | 0 | 18.6 |
| multi_hypothesis | .9444 | .1588 | .3218 | 1.000/1.000 | .000 | .00 | .4375 | 1.000 | .833 | 0 | 16.5 |
| evidence_graph | .9630 | .1456 | .1484 | 1.000/1.000 | .000 | .50 | -.0013 | 1.000 | .833 | 0 | 16.3 |
| contradiction | 1.0000 | .1686 | .1484 | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | .833 | 0 | 16.0 |
| calibrated | 1.0000 | **.0100** | **.1443** | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | .833 | 0 | 18.1 |
| **full** | **1.0000** | **.0100** | **.1443** | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | **1.000** | **0** | 17.6 |

（bm25 は rule_graph と同精度で伏線 R@10 .233、考察 Recall .500。`full_without_causal_guard` は因果 P .909・保留正答 .500・状態 Acc .9815。）

### 3.2 外部・注釈ベンチ

- **Stage 7 840 問**: 全バリアントで dev 600 / test 240 正答 100%、パラフレーズ 100%。未来イベントを先取り ingest したガード監査 240/240 成功・リーク 0。校正 ECE 0.1293→0.0180。
- **青空文庫 4 作品 60 問**: full **60/60 (100%)**、棄権 Recall/Precision 1.0/1.0、言い換え 100%、リーク 0。bm25/rule 85%、bayes 90%、複数仮説 93.3%、evidence_graph 以降 100%。
- **長編動画 12 fixture 215 イベント**: 教師因果リンク被覆 2/4、因果候補 4 辺すべて保留（断言 0）、伏線登録 1/1、予測登録 1/1、可視性違反 0（36 時点）、関係 613、可視性リーク 0。
- **Java**: 44/44 テスト、パリティ全一致。

### 3.3 資源

- 合成 test（full）: **17.56 ms/query**（1,830 query、イベント 4,530 件、CPU 32.14 s）、tracemalloc ピーク 3.46 MB、プロセス RSS ピーク 67.2 MB、スナップショット平均 426,774 B JSON / 30,464 B gzip。
- Stage 7（full）: 2.34 ms/QA。青空文庫（full）: 2.86 ms/QA。長編動画（full）: 2.69 ms/event（0.578 s / 215 イベント）、スナップショット 12 fixture 合計 769,851 B JSON / 71,563 B gzip。
- これらはデスクトップ CPU 実測であり、Android 実機性能ではない。

## 4. 限界・未達（要約）

- 合成の 100% は著者設計の生成世界に対する上限性能。実映像・実会話・実ユーザーでの検証は未実施。
- 長編動画教師イベントの因果リンク被覆は 2/4、状態関係（located_at/owns 等）は 0。教師ラベルは弱い代理で人手 GT なし。
- 青空文庫注釈は単一注釈者（AI 研究者）・60 問・クリーンな構造化イベント。人手検証なし。
- 因果は介入・反実仮想を扱わず、`supported` も確率的候補（確定事実ではない）。`cooccurrence` 単独イベントの分岐不整合は未修正（`FAILURE_ANALYSIS.md` §3.1）。
- 誤認の自動ラベルは明示入力・撤回時のみ。暗黙の同一情報源の検出は明示 root に依存。
- 予測校正は全体 Brier を改善したが stress 別では一部悪化。未来情報欠落時は 0.5 近傍の確率を返す（Brier 0.258）。
- Android 統合は仕様と Java コア・パリティまで。実機・Kotlin・SQLite 永続化・電池/発熱は未検証。英語テキスト抽出・日本語質問パーサ・校正器は Java 未移植。

## 5. 再現・検証

```powershell
cd research\dynamic-world-belief-lab
python -X utf8 scripts\run_all.py          # 約 13 分（実測 781 秒）
python -X utf8 tools\validate_schema.py
python -X utf8 scripts\build_report_tables.py
python -X utf8 scripts\verify_deliverables.py
python -X utf8 scripts\update_checksums.py
python -X utf8 scripts\update_checksums.py --check
```

- 研究コンテンツコミット: `1f5669032fcc10eff976e651900b0e05d5c132c0`（本メタデータコミットで `COMMIT_METADATA.json`・`SHA256SUMS.txt` を確定）。
- 検証結果は `COMMIT_METADATA.json`、`PROGRESS.md`、`RESEARCH_STATE.json`、`results/verification_report.json` を参照。
- 全成果物の SHA-256 は `SHA256SUMS.txt`（ルート）と `results/SHA256SUMS.txt`（results 配下）に記録。
