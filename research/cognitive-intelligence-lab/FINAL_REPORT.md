# FINAL_REPORT.md — Engawa Cognitive Intelligence Laboratory（統合最終報告）

- ブランチ: `research/cognitive-intelligence-lab`（新規 worktree `Engawa-cognitive-intelligence-lab`）
- 起点: `785f42f` (`research/episodic-memory-stage2`)
- スコープ: `research/cognitive-intelligence-lab/` のみ。`main`・既存研究ブランチ・Android 本体 (`engawa/`) は未変更。
- 制約: 有料 API 0、GPU 学習なし、Colab 未使用、Astra 封印データ・Stage 5 凍結蒸留モデル不使用、個人情報なし。
- 評価: すべて CPU 上の machine evaluation。人間評価は未実施。**合成評価と公開実データ評価を分離**して記載。

## 1. Executive Summary

長期記憶 Stage 3 を最優先で完成させ、その後 Dynamic World Model、個人適応、人格・自発的思考、学習支援、
統合認知アーキテクチャの順に実装・評価し、段階ごとに commit した。

### 達成したこと

1. **長期記憶 Stage 3 の容量・速度目標を達成**
   - 100k 記憶: file store **15.78 MB / p95 6.86 ms / reopen p95 6.98 ms**、
     SQLite blob store **23.70 MB（vacuum 後 15.66 MB）/ p95 7.87 ms**（目標 ≤50MB, ≤50ms）。
   - 削除復活 **0**（live/reopen/vacuum 後、file/sqlite、10k/100k）。更新 stale 0、important recall 1.0、abstain 1.0、scope 1.0。
   - Stage 2 回帰テスト 24/24、Stage 3 テスト 27/27。
2. **新規独立合成 LongMemEval 相当スイート（dev 200 / test 200）で目標を達成**
   - 凍結設定・answerable 135 問: session hit@10 **1.000**, evidence hit@10 **1.000**, reject recall **0.800**,
     over-abstention **0.000**, KU latest 1.0 / stale 0（test; 日付パーサ修正後の再実行値）。
   - dev 200（answerable 145）: session .9655 / evidence .9655 / reject .800 / over .0345。
   - ただし **合成 suite の飽和バイアス**と **test 再実行**を開示（下記・DATA_LEAKAGE_AUDIT）。
3. **公開 LongMemEval S cleaned（既閲覧; 未見ではない）では目標未達を正確に報告**
   - session hit@10 **.844**, evidence **.780**, reject **.300**, over-abstention **.130**, KU latest **.9744** / stale .0128,
     p95 **7.63 ms**（Stage 2: .830 / .788 / .600 / .121 / 37.8ms）。非棄権 retrieval は強いが verifier が過剰棄権。
4. **Dynamic World Model**: 既存 structured エンジンを維持しつつ、raw multimodal extractor（自然文・字幕・OCR・ASR、
   代名詞解決、因果/伏線/予測 cues）を追加。raw synthetic dev/test は抽出 F1 1.000・pronoun 1.000・
   相関トラップ偽因果 0・oracle QA = raw QA = 1.000。公開 Aozora 注釈文 raw recall .346/.231、long-video raw .333 と
   **実テキスト抽出は低性能**であることを開示。structured reference は synthetic 1620/1620, Stage7 1.0, Aozora 60/60,
   long-video visibility 0・causal asserted 0。Java world 44/44、Python 7 tests。
5. **個人適応**: 8 手法比較（rule / Bayesian / confidence-weighted / EMA / time-decay / ADWIN 風 / LinUCB / DLTS）。
   静的 6 ドメイン accuracy 0.995–1.000、365 日ドリフトは EMA late 1.000・回復 8 日、ADWIN 風 1.000・60 日、
   文脈嗜好 (humor) は LinUCB/DLTS 1.000 vs 文脈無視 .250。明示設定遵守 1.000、nonresponse 40 回全無視、
   inspect/correct/delete/pause・AI 人格分離を 96 tests で確認。
6. **人格・自発的思考**: 証拠付き意見台帳と変更履歴、迎合抑制、記憶言及ゲーティング、質問予算、タイミングゲート、
   予測答え合わせ。合成 24 シナリオで full は opinion hold 1.0 / sycophancy 0 / evidence update 1.0 /
   memory P/R 1.0/1.0 / focus violation 0 / Q per session 3 / prediction Brier .2233。28 tests、9 variant ablation。
7. **学習支援**: BKT / IRT / SM-2 / FSRS 風 / 概念グラフ / 誤解記憶 / 段階ヒント / 復習プランナ。
   合成では IRT Brier .1886 > MA .2287 > BKT .2742、概念グラフ順序 mastery .8942 vs random .5871、
   直接回答要求 69/69 遵守・拒否 0。FSRS 風は固定 3 日に敗北（合成条件依存; 失敗分析に記載）。29 tests。
8. **統合認知アーキテクチャ**: 13 variant のアブレーション、basic vs advanced、30/90/365/730 日仮想時間、
   誤認識・矛盾・欠落、再起動・削除、トークン削減 (33 vs RAG 146, **77.5% 削減**、平均 ~1 ms/turn)。
   full_advanced は grounded answer 1.0、misrecognition recovery 1.0、honest missing-info 1.0、memory mention P 1.0、
   unverified trap spoken 0（verification off で 1.0）、focus violation 0、style adaptation 1.0、study direct answer 1.0、
   730 日チェックポイント全通過、削除復活 0。25 tests。13 variant の全 ablation 結果は CSV / JSON に保存。

### 達成しなかったこと（重要）

- **公開 LongMemEval S cleaned** の session/evidence/reject/over-abstention 目標は未達（上記）。
- **LoCoMo** の Stage 3 再評価、LongMemEval oracle の Stage 3 評価は未実施。
- **raw world extraction** の実データ性能は低い（Aozora .346/.231、long-video .333）。structured 性能と混同不可。
- **個人適応・人格・学習支援は合成評価のみ**で、公開・実データ検証や人間評価はない。
- **Android 実機検証なし**。100k heap 使用量は 284–465 MB (desktop) で端末リスク大。
- **統合パイプライン全体の公開データ評価なし**（コンポーネント単位のみ）。
- **完全永続化未実装**: 学習済み適応重み・WorldModel イベント列・意見台帳・FSRS/BKT状態は再起動で失われる
  （memory snapshot と明示設定/pause/hidden のみ永続化検証）。
- 独立合成 test は日付パーサ修正後に再実行したため未見ではなくなった。

## 2. 目標スコアカード

| 目標 | 判定 | 実測値 | 備考 |
|---|---|---|---|
| 100k 検索 p95 ≤ 50 ms | **達成** | file 6.86 ms / sqlite 7.87 ms | reopen 6.98 / 7.66 ms |
| 100k DB 容量 ≤ 50 MB | **達成** | file 15.78 MB / sqlite 23.70 MB (vacuum 15.66) | MiB 基準 |
| 独立評価 session hit@10 ≥ .95 | **合成 test 達成 / 公開 LME 未達** | 合成 test answerable **1.000** / LME 全体 **.844** | LME は既閲覧・実会話 |
| 独立評価 evidence hit@10 ≥ .88 | **合成 test 達成 / 公開 LME 未達** | 合成 test **1.000** / LME **.780** | 同上 |
| reject recall ≥ .80 | **合成 test 境界達成 / 公開 LME 未達** | 合成 dev .800 / test **.800** / LME **.300** | 合成は OOV/near-miss テンプレート |
| over-abstention ≤ .08 | **合成 test 達成 / 公開 LME 未達** | 合成 dev .0345 / test **.000** / LME **.130** | |
| 削除済み記憶の復活 0 | **達成** | 全評価・reopen・vacuum 後 0 | file/sqlite |
| 全モジュール無効化アブレーション | **実施** | `ABLATION_RESULTS.csv` 282 行, architecture 13 variants, persona 9, stage3 9 | 合成 |
| basic vs advanced | **実施** | full vs basic の全指標、上記 | 合成 |
| 仮想時間 30/90/365/730日 | **実施** | 全チェックポイント location 正解・削除復活なし・style維持 | 合成 730d |
| 記憶 10k/100k 容量・速度 | **実施** | 10k 1.55MB/2.89ms、100k 15.78MB/6.86ms 他 | 合成 |
| 誤認識・矛盾・欠落耐性 | **一部達成** | 誤認識回復 1.0、honest abstain 1.0、矛盾は WorldModel/検証で処理 | 合成 |
| 再起動・削除検証 | **一部達成** | memory+明示設定は永続化、全状態は未実装 | ファイル store |
| CPU負荷・APIトークン削減 | **実施** | ~1ms/turn、33 vs 146 tokens (77.5% 削減) | トークンは文字数近似 |
| 公開データ独立評価 | **コンポーネントのみ** | LME 公開、Aozora/longvideo 公開、Stage7 公開 | end-to-end 公開評価なし |

## 3. 成果物マップ

| 成果物 | 内容 |
|---|---|
| `MEMORY_REPORT.md` | Stage 3 設計・比較・LME/合成/100k 結果・限界 |
| `WORLD_MODEL_REPORT.md` | raw 抽出・oracle/raw 分離・公開 probe・structured reference |
| `PERSONAL_ADAPTATION_REPORT.md` | 8 手法・ドリフト・文脈・安全契約 |
| `PERSONALITY_REPORT.md` | 意見台帳・自発性・タイミング・ablation |
| `ADAPTIVE_LEARNING_REPORT.md` | BKT/IRT/FSRS/SM2/グラフ/ヒント/直接回答 |
| `COGNITIVE_ARCHITECTURE.md` | パイプライン・ablation・仮想時間・再起動・トークン |
| `ANDROID_INTEGRATION_SPEC.md` | 移植仕様・API・未実施チェックリスト |
| `FAILURE_ANALYSIS.md` | 全未達・失敗・限界 |
| `DATA_LEAKAGE_AUDIT.md` | データ種別・既閲覧/未見・再実行開示 |
| `LICENSE_AUDIT.md` | 出典・ライセンス・制約遵守 |
| `REPRODUCE.md` | 依存・コンパイル・全評価実行手順 |
| `MODEL_COMPARISON.csv` (429 行) / `ABLATION_RESULTS.csv` (282 行) | 全モデル比較・ablation 表 |
| `RESEARCH_STATE.json` | 状態・数値・commit・成果物の機械可読サマリ |
| `SHA256SUMS.txt` | 全成果物の SHA-256 |
| `java/`, `world_model/`, `scripts/`, `data/stage3/`, `results/` | コード・テスト・評価データ・ログ |

## 4. 実装一覧（主要ファイル）

- `java/src/dev/engawa/cognitive/memory/`: `Stage3Engine`, `Stage3Verifier`, `Stage3Config`, `Stage3Text`, `Stage3Store` (Memory/File/Sqlite)
- `java/src/dev/engawa/cognitive/extract/EventExtractorLite.java`
- `java/src/dev/engawa/cognitive/adapt/PersonalAdaptation.java`
- `java/src/dev/engawa/cognitive/persona/PersonaEngine.java`
- `java/src/dev/engawa/cognitive/learn/AdaptiveLearning.java`
- `java/src/dev/engawa/cognitive/CognitiveArchitecture.java`
- `world_model/dwb/raw_extract.py`, `world_model/bench/{synth_raw,evaluate_world_stage2}.py`
- `scripts/{generate_stage3_suite,analyze_verifier,build_tables,update_checksums}.py`
- 再利用コピー: `java/src/dev/engawa/{episodic,world}/`, `world_model/{dwb,bench,data}/`（出典 LICENSE_AUDIT）

## 5. テスト結果

| テスト | 結果 |
|---|---:|
| Stage3MemoryTest | 27 / 27 |
| Stage1TestSuite (Stage 2 回帰) | 24 / 24 |
| AdaptationTest | 96 / 96 |
| PersonaTest | 28 / 28 |
| AdaptiveLearningTest | 29 / 29 |
| CognitiveArchitectureTest | 25 / 25 |
| Java world TestSuite | 44 / 44 |
| Python world test_raw_extract | 7 / 7 |

## 6. コミット履歴（このレポート作成まで）

- `d91009e` Add Stage 3 long-term memory engine, compact segment stores, benchmarks and tests
- `c302f75` Integrate and extend dynamic world model lab with raw multimodal extraction evaluation
- `3c5596a` Add personal adaptation library with Bayesian/EMA/decay/ADWIN/bandit strategies and contract tests
- `0e0b1de` Add personality and spontaneous-thought engine with stance ledger, timing and memory gating
- `15c73af` Add adaptive learning companion module: BKT, IRT, SM-2, FSRS-style scheduler, concept graph, misconceptions and staged hints
- 統合・ドキュメント・監査コミットは `git log` / `RESEARCH_STATE.json` / `COMMIT_METADATA.json` 参照。

## 7. 次の研究課題（優先順）

1. **公開実会話への verifier 汎化**: LME/LoCoMo の言い換え・推薦・複数セッション質問で過剰棄権を減らす。
   英語/日本語の公開会話データでの校正、分布外検出、semantic support（小型埋め込み・軽量NLI）の評価。
   LoCoMo/LongMemEval oracle の Stage 3 再評価。
2. **Android 実機検証とメモリ最適化**: 100k で heap 284–465MB は過大。cold postings の構造体配列化・snapshot の mmap 読み・
   hot limit 調整、SQLite アダプタ、端末 p95/容量/コールドスタート実測。
3. **World raw extraction の改善**: Aozora/long-video の低 recall を上げる（日本語文節・照応・視覚/ASRノイズ）。
   raw payoff/hint 対応、教師ラベルの人手検証。
4. **個人適応の実運用**: 戦略状態・意見台帳・学習状態の永続化、UI での inspect/correct/delete/pause、
   戦略自動選択、実ユーザーではなく公開対話コーパスでの評価。
5. **統合パイプラインの公開データ評価**: LME 形式や Aozora を Observation ストリームとして流し、
   end-to-end の grounding/タイミング/トークン削減を実測。
6. **学習支援**: 公式 FSRS 重み・実データ検証・項目パラメータ推定・ヒント生成の内容連携。
