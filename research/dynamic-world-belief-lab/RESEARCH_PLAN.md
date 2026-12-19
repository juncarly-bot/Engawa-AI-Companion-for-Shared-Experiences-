# 研究計画 — Engawa Dynamic World Model & Belief Revision Lab

## 0. 位置づけ

| 項目 | 内容 |
|---|---|
| ブランチ | `research/dynamic-world-belief-lab`（独立 worktree `Engawa-dynamic-world-lab`） |
| 起点 | Phase 9 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（`feature/phase9-cognition`） |
| 参照研究 | Stage 7 `3c7b11402918d754f870baec31c1290b8d9d4330` / Long-Video Teacher Lab `669436f50eaf28488fe5e989f98cbc404ee7902d` / Episodic Memory `49727d063c391e9380001a82e5bafce1df8152a2` / Personality Lab `251edd1a928942f6fff548b300bd763f3b97bfb3` |
| 変更範囲 | 本ディレクトリ `research/dynamic-world-belief-lab/` のみ。Android 本体 (`engawa/`)・`main`・既存研究ブランチ/worktree は未変更。 |
| 制約 | 有料 API 0 回、Colab 未使用、封印データ未使用、生メディア/個人情報なし。Python 標準ライブラリ + JDK 17 のみ。 |

### 参照研究との差分（重複しないこと）

- **Stage 7 (`stage7/scripts/world_model_stage7.py`)**: 1 シナリオ約 27 イベント・20 質問型・840 問（dev 600 / test 240）のテンプレート生成ベンチマーク。構造化ルールが 1.0 を達成済みで、対象は「現在/初期/遅延/予測/未解決/回顧」の状態検索。本研究は (a) 同 840 問を**外部固定ベンチとして回帰確認**しつつ、(b) ルールでは測れない **信念更新の比較（ベイズ・時間減衰・複数仮説・証拠グラフ・矛盾解消・校正）**、**因果候補（共通原因・反証・必要/十分条件・保留）**、**予測 Brier/ECE**、**重複証拠の非加算**、**誤信念からの回復**、**自発的考察**、**未来情報リーク監査**を新規に設計・実装・評価する。
- **Long-Video Teacher Lab (`event_fixtures/*.narrative.jsonl`)**: 教師 VLM が長編動画から抽出した 12 fixture・215 イベント。ラベルは教師由来で人手 GT ではないため、**弱い代理ラベル**として扱い、因果リンク被覆 (2/4)・保留挙動・伏線/予測登録・可視性監査のみを報告する。
- **Episodic Memory (`49727d0`)**: 検索・記憶階層・SQLite tiering が対象。本研究は「観測から動的世界モデルを組み立て、証拠に応じて信念を改訂する」推論層が対象で、記憶検索ライブラリを置き換えない。証拠グラフの根 (lineage root) 概念は同研究の来歴管理と整合させた。
- **Personality Lab (`251edd1`)**: 人格状態・発話タイミング・プロンプトライブラリが対象。本研究はその下流に渡す **会話候補 / 非言語反応候補 / 長期記憶候補** を、ヘッジ付き・来歴付き・ネタバレ安全な構造化候補として生成する。人格そのものの評価は行わない。

## 1. 研究課題

1. **RQ1 動的シーングラフ**: 人物・物体・場所・組織・イベントと、所有/位置/移動/会話/協力/対立/所属/状態変化/主体・対象/時間的関係/因果候補を、有効期間・信頼度・観測元・根拠イベント ID 付きで時系列に構築できるか。
2. **RQ2 信念更新の比較**: ルールベース、ベイズ更新、時間減衰、複数仮説管理、証拠グラフ（来歴による重複排除）、矛盾解消、校正済み信頼度を段階的に追加し、どの能力がどの指標を改善するかを分離できるか。同一情報源から派生した証拠を重複加算しないか。確定事実/観測/推測/予測/誤認/未解決/撤回を厳密に区別できるか。
3. **RQ3 因果推論**: 時間的前後と因果を区別し、複数原因・間接原因・共通原因・反証・必要条件/十分条件・目的と結果・暗黙の因果候補を扱い、不明時は保留できるか。共通原因がある場合に直接因果の主張を抑制できるか。
4. **RQ4 伏線と予測**: 疑問登録、未解決保持、複数予測、根拠付き確率、改訂履歴、答え合わせ、誤り記憶、回収時の関連イベント検索を、**現在までに観測可能な情報のみ**で実行できるか。未来情報リークは 0 か。
5. **RQ5 自発的考察**: 発言と行動の矛盾、隠蔽の可能性、前回出来事との関連、予測の誤り、判断保留を、会話候補・非言語反応候補・長期記憶候補として出力できるか。
6. **RQ6 汎化と移植性**: 合成世界（1000 問以上）・Stage 7 840 問・長編動画構造化イベント・青空文庫 4 作品（寓話/推理/歴史冒険/風刺ファンタジー）で評価し、JDK 標準ライブラリのみの Java 実装へ移植でき、Python と数値一致するか。

## 2. 実装方針

- **Python 参照実装 (`dwb/`, 標準ライブラリのみ)**: `text`, `schema`, `evidence`, `belief`, `scene_graph`, `causal`, `prediction`, `foresight`, `deliberation`, `query`, `calibration`, `extract`, `viz`, `engine`。
- **Java 実装 (`java/src/dev/engawa/world/`)**: `Json`, `Ev`, `EvidenceGraph`, `BeliefEngine`, `CausalEngine`, `PredictionEngine`, `ForesightEngine`, `WorldModel`, `TextUtil`。JDK 標準ライブラリのみ。Android 統合仕様は `ANDROID_INTEGRATION_SPEC.md`。
- **比較バリアント（段階的追加）**:

| variant | 内容 |
|---|---|
| `bm25` | 表層ルールベース + 語彙検索のみ（構造化検索なし） |
| `rule_graph` | ルールベース信念（最新遷移優先） + 構造化伏線検索。ベイズ/減衰/複数仮説/重複排除/矛盾解消/校正なし |
| `bayes` | ベイズ更新（一仮説 MAP、減衰なし、重複排除なし、矛盾解消なし、未校正） |
| `bayes_decay` | + 時間減衰（半減期 10 分） |
| `multi_hypothesis` | + 複数仮説保持・低信頼/僅差での保留 |
| `evidence_graph` | + 証拠グラフ（root 重複排除・派生深さ割引・情報源信頼度） |
| `contradiction` | + 矛盾検出・撤回/誤認処理・回復 |
| `calibrated` | + 校正（dev 分割で fit した isotonic/Platt を状態・因果・予測に適用） |
| `full` | + 誤り記憶に基づく自発的考察（`earlier_prediction_wrong`）— 統合システム |
| `full_without_causal_guard` | 因果ガード（共通原因割引）のみ無効化したアブレーション（test のみ） |

## 3. 評価設計（循環評価の防止）

- **合成世界モデル**: 隠れた生成世界（真の状態系列・因果グラフ・未来命題の真の確率・伏線 setup/payoff・矛盾・隠蔽・予測誤り）をシミュレートし、観測イベント（遅延・欠落・誤り・撤回・派生重複・矛盾証言）を生成する。QA の正解は**生成器の隠れ状態と意図された証拠写像から生成**し、エンジンの出力・規則からは一切生成しない。dev 40 シナリオ（2,160 問）と test 30 シナリオ（1,620 問）は別 seed・別固有名詞プール、test のみ未見ジャンル `historical` を含む。質問文は自然文テンプレートで、別表現（パラフレーズ）を併記し両方評価する。
- **Stage 7 840 問**: 既存の固定データをそのまま再現。dev 600 / test 240。我々のエンジンは質問文のみを読み、qtype ラベルを参照しない。パラフレーズ（テンプレート言い換え）と、**未来イベントも含めて全件 ingest した engine で過去時刻に問い合わせるガード監査**を追加。
- **長編動画**: 12 fixture 215 イベント。教師ラベルは弱い代理。因果リンク被覆、保留数、伏線/予測登録、可視性監査。
- **青空文庫**: 4 作品（蜘蛛の糸・藪の中・走れメロス・注文の多い料理店）を読み、著者（AI 研究者・単一注釈者）が構造化イベント 125 件・QA 60 問を作成。ラベルは作品事実と意図された証拠から作成し、エンジン実装からは独立。人手検証なしを明記。
- **校正の分離**: 校正器は dev の生出力のみで fit（合成は `contradiction` 生出力、Stage7 は Stage7-dev）。test ラベルは fit に不使用。予測校正器は 5-fold アウトオブフォールド Brier で手法選択してから全 dev で再 fit。
- **リーク防止**: 全モジュールが `available_ms <= now_ms` と `media_ms <= cap_ms` をフィルタ。さらに「全イベント ingest 後の過去時刻クエリ」監査を合成リークプローブ・Stage7 240 問・長編動画 3 時点で実施。

## 4. 成果物

- 独立ライブラリ: `dwb/`（Python）, `java/src/dev/engawa/world/`（Java）
- イベントスキーマ: `data/schemas/*.json`, `EVENT_SCHEMA.md`
- 可視化ツール: `dwb/viz.py`, `tools/visualize.py`, `docs/demo_*.html`
- 比較実験: `scripts/run_all.py`, `results/*`
- 失敗分析: `FAILURE_ANALYSIS.md`
- Android 統合仕様: `ANDROID_INTEGRATION_SPEC.md`
- 再現手順: `REPRODUCE.md`
- チェックサム: `SHA256SUMS.txt`, `results/SHA256SUMS.txt`
