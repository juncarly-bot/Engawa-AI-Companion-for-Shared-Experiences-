# Engawa Dynamic World Model & Belief Revision Lab

Engawa が共同体験（映画・ゲーム・読書・会話）で観測した情報から、**人物・物体・場所・組織・イベントの動的世界モデル**を構築し、**新たな証拠に応じて自分の推測を考え直す**能力を、独立ライブラリ・スキーマ・可視化・比較実験として実装・検証した研究ラボです。

- **ブランチ**: `research/dynamic-world-belief-lab`（独立 worktree `Engawa-dynamic-world-lab`）
- **起点**: Phase 9 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（`feature/phase9-cognition`）
- **参照**: Stage 7 `3c7b114` / Long-Video Teacher Lab `669436f` / Episodic Memory `49727d0` / Personality Lab `251edd1`
- **変更範囲**: `research/dynamic-world-belief-lab/` のみ。Android 本体 `engawa/`・`main`・既存研究ブランチ/worktree は未変更。
- **制約遵守**: 有料 API 0 回、Colab 未使用、封印データ未使用、生メディア・個人情報なし。Python 標準ライブラリ + JDK 17 標準ライブラリのみ。

## 主要結果（ローカル CPU 実測）

| ベンチマーク | 結果（`full` バリアント） |
|---|---|
| **合成世界モデル** dev 40 シナリオ 2,160 問 / test 30 シナリオ 1,620 問（5 ジャンル、未見 `historical` 含む。言い換え・誤認識・矛盾・未来欠落を内包） | test 状態 Acc **1.0000**、言い換え **1.0000**、棄権 Precision/Recall **1.0/1.0**、状態 ECE **0.0100**、予測 Brier **0.1443**（事前基準 0.2663、Skill 0.458）・ECE **0.0652**、因果 P/R **1.000/1.000**・ECE 0.0100、矛盾検出 **1.000**（誤検出 0/210）、回復率 **1.00**（平均 3.0 step / 38,000 ms）、重複による誤信念膨張 **-0.0013**、伏線 R@10 **1.000**、考察 Recall **1.000**、未来リーク **0**、CPU **17.56 ms/query**、RSS ピーク 67.2 MB |
| **Stage 7 840 問**（dev 600 / test 240） | 全 840 問正答、テンプレート言い換え 100%、全件先取り ingest ガード監査 **240/240 成功**、未来リーク **0**、ECE 0.1293→**0.0180** |
| **青空文庫 4 作品**（蜘蛛の糸・藪の中・走れメロス・注文の多い料理店。構造化イベント 125・QA 60、単一注釈者） | **60/60 (100%)**、棄権 1.0/1.0、言い換え 100%、リーク 0（bm25/rule 85% → bayes 90% → 複数仮説 93.3% → evidence_graph 以降 100%） |
| **長編動画構造化イベント**（12 fixture・215 イベント、教師ラベルは弱い代理） | 教師因果リンク被覆 **2/4**、因果候補 4 辺すべて保留（断言 0）、伏線登録 1/1、予測登録 1/1、関係 613、可視性違反 **0** |
| **Java コア**（JDK 標準ライブラリのみ） | テスト **44/44 pass**、Python/Java パリティ全項目一致（信念 30・因果 13・予測 5・台帳 5・伏線・考察 7・検索） |

### 段階的バリアントの効き方（合成 test 1,620 問）

| variant | 状態 Acc | 状態 ECE | 予測 Brier | 因果 P/R | 矛盾検出 | 回復率 | 重複膨張 | 伏線 R@10 | 考察 Recall | リーク |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| bm25（表層 + 語彙検索） | .8889 | .0498 | .2454 | .909/1.000 | .000 | — | .0000 | .233 | .500 | 0 |
| rule_graph | .8889 | .0498 | .2454 | .909/1.000 | .000 | — | .0000 | 1.000 | .667 | 0 |
| bayes | .9074 | .1663 | .3530 | 1.000/1.000 | .000 | .00 | .4423 | 1.000 | .833 | 0 |
| bayes_decay | .9074 | .1802 | .3218 | 1.000/1.000 | .000 | .00 | .4375 | 1.000 | .833 | 0 |
| multi_hypothesis | .9444 | .1588 | .3218 | 1.000/1.000 | .000 | .00 | .4375 | 1.000 | .833 | 0 |
| evidence_graph | .9630 | .1456 | .1484 | 1.000/1.000 | .000 | .50 | -.0013 | 1.000 | .833 | 0 |
| contradiction | 1.0000 | .1686 | .1484 | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | .833 | 0 |
| calibrated | 1.0000 | **.0100** | **.1443** | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | .833 | 0 |
| **full** | **1.0000** | **.0100** | **.1443** | 1.000/1.000 | 1.000 | 1.00 | -.0013 | 1.000 | **1.000** | **0** |

- 因果ガード無効アブレーション（`full_without_causal_guard`）: 因果 Precision **.909**、保留/棄権正答 **.500**、状態 Acc .9815 — 共通原因の交絡を放置すると誤った直接因果を断言する。
- **率直な限界**: 合成 world は著者設計の生成世界であり、full 100% はその範囲の上限性能。長編動画は因果被覆 2/4・状態関係 0、青空文庫注釈は単一注釈者で人手未検証、Android 実機は未検証。詳細は [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md)。

## 何ができるか

1. **動的シーングラフ**: 人物・物体・場所・組織・イベント・概念ノードと、所有・位置・移動・会話・協力・対立・所属・状態変化・行動主体/対象・時間的先行・因果候補・交絡・間接因果・必要/十分条件の関係を、有効期間・観測時刻・利用可能時刻・信頼度・観測元・根拠イベント ID 付きで管理。
2. **信念更新の比較**: ルール / ベイズ / 時間減衰 / 複数仮説 / 証拠グラフ（同一 root の派生・転載・同一証言者の繰り返しを重複加算しない） / 矛盾解消（撤回・誤認・上書き・期限切れ） / 校正（dev のみで CV 選択 fit）を段階的に比較。確定事実・観測・推測・予測・誤認・未解決・撤回の 7 状態を厳密に区別し、未解決は `value=null` で棄権。
3. **因果推論**: 時間的先行を因果にしない。仕組み・証言・共変・共起・反例・欠如・ゴールを log-odds で統合し、`supported / candidate / refuted / unknown / stated_goal` のみ（**確定事実は存在しない**）。共通原因があれば直接辺を割引し保留。間接経路・必要/十分条件・暗黙候補（英語手がかり）を扱い、不明時は「判断できない」。
4. **伏線と予測**: 伏線・未解決問題の登録、回収・解決の対応付け、確率予測（独立手がかりの log-odds 融合・改訂記録・校正）、人物予測台帳（改訂・当たり/外れ・Brier・誤り記憶）、回収時の関連イベント検索。`available_ms <= now_ms` を全モジュールで強制し、未来イベントを先取り ingest しても過去時刻の推論に混入しない。
5. **自発的考察**: 予測の誤り / 発言と行動の矛盾 / 隠蔽の可能性 / 前回の伏線・出来事との関連 / 現段階では判断できない、を検出し、**会話候補（ヘッジ付き）・非言語反応候補・長期記憶候補**の 3 チャネルで出力。
6. **可視化**: 依存なしの単一 HTML + SVG（タイムライン、関係種を切り替えられるシーングラフ、信念カード、因果候補、予測、伏線、考察、校正曲線、バリアント比較）。デモは [`docs/demo_synth.html`](docs/demo_synth.html), [`docs/demo_longvideo.html`](docs/demo_longvideo.html), [`docs/demo_aozora.html`](docs/demo_aozora.html)。
7. **Java コア**: 同じアルゴリズムの JDK 標準ライブラリ実装（`java/src/dev/engawa/world/`）。Android への移植手順は [ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md)。

## ドキュメント

| ファイル | 内容 |
|---|---|
| [RESEARCH_PLAN.md](RESEARCH_PLAN.md) | 参照研究との差分、研究課題、バリアント設計、循環評価防止 |
| [FINAL_REPORT.md](FINAL_REPORT.md) | 最終報告（成果物マップ、主要結果、限界、再現） |
| [METHOD.md](METHOD.md) | 信念更新の数式、因果 log-odds、予測・伏線、考察、校正 CV |
| [EVENT_SCHEMA.md](EVENT_SCHEMA.md) | イベント・シーングラフ・信念・因果・予測・考察の契約 |
| [BENCHMARK_RESULTS.md](BENCHMARK_RESULTS.md) | 全ベンチマークの結果と読み方 |
| [FAILURE_ANALYSIS.md](FAILURE_ANALYSIS.md) | 実装中に発見・修正した失敗、ベンチ別限界、循環評価リスク、改善候補 |
| [DATA_LEAKAGE_AUDIT.md](DATA_LEAKAGE_AUDIT.md) | データ分離、循環評価防止、三重の未来リーク監査 |
| [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | データ・コードのライセンス監査 |
| [ANDROID_INTEGRATION_SPEC.md](ANDROID_INTEGRATION_SPEC.md) | Java API 対応、イベントアダプタ、統合手順、予算、未移植項目 |
| [VISUALIZATION.md](VISUALIZATION.md) | 可視化ツールの画面構成と使い方 |
| [REPRODUCE.md](REPRODUCE.md) | 一括・個別の再現手順と検証コマンド |
| [PROGRESS.md](PROGRESS.md) / [RESEARCH_STATE.json](RESEARCH_STATE.json) / [COMMIT_METADATA.json](COMMIT_METADATA.json) | 進捗・再開用状態・コミット記録 |
| [SHA256SUMS.txt](SHA256SUMS.txt) / [results/SHA256SUMS.txt](results/SHA256SUMS.txt) | 全成果物の SHA-256 |

## ディレクトリ

```
research/dynamic-world-belief-lab/
  dwb/                     Python 独立ライブラリ（標準ライブラリのみ）
  java/src/dev/engawa/world/   Java コア（JDK 標準ライブラリのみ）
  java/test/dev/engawa/world/  TestSuite.java, ParityCheck.java
  bench/                   合成生成器・評価ハーネス（synth_world, evaluate_synth, evaluate_stage7, evaluate_aozora, evaluate_longvideo）
  tools/                   visualize.py, validate_schema.py
  scripts/                 run_all.py, run_experiments.py, run_java_tests.py, build_aozora_annotations.py, build_report_tables.py, update_checksums.py, verify_deliverables.py
  data/                    schemas/, synth/, stage7/, long_video/, aozora/, parity_case.json, PUBLIC_DATASETS_MANIFEST.json
  docs/                    demo_synth.html, demo_longvideo.html, demo_aozora.html
  results/                 評価結果 JSON/CSV、校正器、ログ、REPORT_TABLES.md、SHA256SUMS.txt
  README.md, RESEARCH_PLAN.md, FINAL_REPORT.md, METHOD.md, EVENT_SCHEMA.md, BENCHMARK_RESULTS.md, FAILURE_ANALYSIS.md,
  DATA_LEAKAGE_AUDIT.md, LICENSE_AUDIT.md, ANDROID_INTEGRATION_SPEC.md, VISUALIZATION.md, REPRODUCE.md, PROGRESS.md,
  RESEARCH_STATE.json, COMMIT_METADATA.json, SHA256SUMS.txt
```

## クイックスタート

```powershell
cd research\dynamic-world-belief-lab

# 1) 一括再現（合成 3,780 問 + Stage7 840 問 + 青空文庫 60 問 + 長編動画 215 イベント + Java テスト + 可視化。約 13 分）
python -X utf8 scripts\run_all.py

# 2) Java テスト + パリティだけ実行
python -X utf8 scripts\run_java_tests.py

# 3) 可視化デモ再生成
python -X utf8 tools\visualize.py demo

# 4) 検証・チェックサム
python -X utf8 tools\validate_schema.py
python -X utf8 scripts\verify_deliverables.py
python -X utf8 scripts\update_checksums.py --check
```

Python ライブラリの最小利用例:

```python
from dwb.engine import WorldModelEngine
from dwb.schema import event_from_dict
eng = WorldModelEngine("full")                     # 統合バリアント（校正器は set_calibrators で別途適用）
eng.ingest(event_from_dict({"event_id": "e1", "event_type": "confirmation", "media_ms": 1000,
                            "source": "doc:a", "confidence": 0.93, "attrs": {"topic": "橋の点検結果", "value": "異常なし"}}))
print(eng.topic("橋の点検結果", now=2000).to_dict())  # value/status/posterior/duplicate_evidence_ids ...
print(eng.deliberation_candidates(2000))              # 会話・非言語・長期記憶候補
```
