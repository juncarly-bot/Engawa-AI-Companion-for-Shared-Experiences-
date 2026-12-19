# 既存 Engawa 徹底監査（EXISTING_SYSTEM_AUDIT）

- 監査日: 2026-12-20
- 対象: 統合ベース `origin/integration/phase13-embodied-speech-gate-2` = `eb378c5`（および関連する `feature/phase13-cognitive-companion` `7058105`、`feature/phase12-personal-companion` `b7cb0f6`、`feature/spontaneous-speech-policy-distillation` `5f7cd87`、`research/active-perception-stage8` `7b54684`）と、参照研究リポジトリの各成果物・レポート。
- 原則: 既存成果を再実装する前に、再利用可能性と不足を分類する。**研究レポートの数値を実機・実データの証明として扱わない**。本ラボで新たに検証したものと、参照のみのものを分ける。

## 1. 既存実装・研究の分類サマリ

| 機構 / 成果 | 状態 | 根拠・所在 | 本ラボでの扱い |
|---|---|---|---|
| `CompanionMemory`（統合ファサード、`dev.engawa.episodic`、`AndroidSqliteStore`） | **製品実装済み**（オプトイン検索切替あり） | `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java`（25KB）、`dev/engawa/episodic/` 34 クラス。Phase 10/11/12 レポート | 記憶ストアの土台として参照。新規の巨大グラフは追加しない |
| `NarrativeMemory` / `NarrativeRecall` | **製品実装済み** | `NarrativeMemory.java` 49KB、`NarrativeRecall.java` 12KB | 長編作品記憶・想起の既存契約を維持 |
| `EventTimeline` / `CommonEvent` / `PerceptionPacket` / `PerceptionIntegration` | **製品実装済み** | 共通イベント v1、矛盾棄権（`abstainDueToConflict`） | 新機能のイベント化は既存スキーマへ投影。二重発行しない |
| `WorldModelSession` / `TruthMaintenanceLayer` / `NarrativeUnderstanding` / `OccAppraisal` | **製品実装済み（オプトイン `cognitiveCompanion` 既定 OFF）** | Phase 13 レポート `PHASE13_ANDROID_REPORT.md`、`TruthMaintenanceLayer.java` 25KB、`NarrativeUnderstanding.java` 16KB、`OccAppraisal.java` 14KB | OCC・根拠維持・物語理解の既存設計を再利用。本研究で再実装しない |
| `ReflectionTiming` / `PendingSpeechQueue` / `ConversationGuard` / `StanceLedger` | **製品候補またはオプトイン接続済み** | `ReflectionTiming.java` 3.8KB、`PendingSpeechQueue.java` 11.5KB、`ConversationGuard.java` 11.5KB、`StanceLedger.java` 10.7KB | 発話タイミング・保留・反復/依存ガードとして参照。研究の `psm` 出力はこの境界に接続する |
| `PersonalAdaptationPort` / `AdaptiveProfile` | **製品実装済み（`adaptationEnabled` オプトイン既定 OFF）** | `AdaptiveProfile.java` 35KB、`PersonalAdaptationPort.java` 1.8KB | 明示設定優先・EMA 等の既存資産を維持。大規模な方策置換はしない |
| `SpontaneousSpeechGate`（627 params、22 特徴） / `SpontaneousSpeechIntegration` | **統合済み・LEGACY 既定 / SHADOW はデバッグ限定 / DISTILLED 製品非選択** | `engawa/app/src/main/java/dev/engawa/policy/SpontaneousSpeechGate.java`、`dev/muse/plus/SpontaneousSpeechIntegration.java`（12.9KB）、`engawa/PHASE13_SPEECH_GATE_INTEGRATION_REPORT.md` | 本研究の軽量モデル・特徴量の出力先として再利用。既存特徴写像は暫定近似（§5） |
| `EmbodiedBody` / `BodyEvidenceGate` / `SpontaneousEmbodiedBridge` | **製品実装済み（身体性はオプトイン）** | `EmbodiedBody.java` 35KB、`BodyEvidenceGate.java` 3.6KB | 無言身体反応の既存アニメーション ID のみ利用。新規素材なし |
| `RuntimeBudget` | **製品実装済み** | `RuntimeBudget.java` 4.1KB（FULL/LIGHT/MODERATE/SEVERE、60s 回復、YAMNet/ASR/描画上限） | 本研究の評価・Android 引き渡し時の負荷制御に利用 |
| Stage 3 長期記憶エンジン（Java、`Stage3Engine`/`Stage3Store`） | **研究試作（製品未統合）** | `research/cognitive-intelligence-lab/java/` | 100k 速度・容量の参照値として監査。Python 近似より高速であり、Android では既存 Java 実装が本命 |
| Graph Memory（entity-passage PPR/SQLite graph） | **未採用（研究試作）** | 100k で 150MB / p95 146ms（Phase 13 資料） | 採用しない。軽量な `source_ids`/関係ラベルのみ検討 |
| raw world extraction（Aozora/long-video） | **目標未達** | 実データ recall .346/.231、long-video .333、原因は比喩・文語・照応 | 本研究の教師生成・構造化観測は raw 抽出器を過信せず、根拠 ID とスコープを必須にする |
| Personality Conversation Lab の 425 シナリオ・365 日縦断・プロンプト 8 種 | **研究試作（評価は決定論的モック）** | `research/personality-conversation-lab/`（`FINAL_REPORT.md`, `FAILURE_ANALYSIS.md`） | 設計・指標・失敗分析を再利用可能。数値は自然さ・面白さの証明に使わない |
| 個人適応 8 手法、BKT/IRT/FSRS、意見台帳 | **研究試作（合成評価）** | `research/cognitive-intelligence-lab/` | OCC/EMA/明示優先の考え方のみ再利用。実データ・実機未検証 |
| 自発発話ゲート研究評価（5 種の評価レポート、shadow spec） | **研究評価・統合済み（LEGACY/SHADOW）** | `spontaneous-speech-gate/evaluation/`, `feature/spontaneous-speech-policy-distillation` `5f7cd87` | 教師が合成セッションのドメイン教師オラクルであることを明記して再利用 |
| Stage 8 知覚モデル（S8-CNN 等） | **研究候補・Android 実機未検証** | `research/active-perception-stage8` `7b54684`、仕様 `feature/stage8-android-integration-spec` `71f58df` | 本研究では知覚特徴を必須入力にしない（欠落時フォールバック） |
| Stage 9 統合知覚（進行中） | **進行中・参照のみ** | `Engawa-stage9-integrated-perception` worktree（ローカル `4a61653`、未 push） | 干渉しない。GPU セッション `engawa-s9-lead`（L4）も停止・変更しない |
| Phase 14 統合 | **ローカル進行中・参照のみ** | `Temp/opencode/phase14` worktree（`cfbde7e`） | 干渉しない。将来の接続先候補として設計のみ参照 |

## 2. Cognitive Intelligence Lab（既存研究）監査結果

### 2.1 再利用可能な資産
- **Stage 3 長期記憶エンジン**: compact segment store、hot 800 件、gzip chunk + delta-varint postings、`Stage3Text`（Porter stem・日本語形態素・かな正規化・Synonym概念）、`Stage3Verifier`。100k 評価で **file store: 15.78MB / p95 6.86ms / reopen 6.98ms、SQLite blob: 23.70MB（VACUUM 後 15.66MB）/ p95 7.87ms / reopen 7.66ms**、削除復活 0（live/reopen/vacuum 後）。**容量・速度目標 ≤50MB, ≤50ms は desktop JVM で達成**。
- **Grounding/abstention 設計**: retrieval と verifier 分離、focus coverage / OOV / answer-type support、独立合成 dev/test 分離。
- **失敗の記録**: 合成 test の高得点はテンプレート語彙の重なりによる飽和、正式な公開データでは未達。個人適応・人格・学習支援は合成のみ。

### 2.2 既知の不足・未達（本ラボの出発点）
- **公開 LongMemEval S cleaned（既閲覧）**: session hit@10 **.844**、evidence hit@10 **.780**、reject recall **.300**（目標 .80）、over-abstention **.130**（目標 ≤.08）、KU latest .9744 / stale .0128、p50/p95 **4.17 / 7.63ms**。**検索は強いが verifier が過剰棄権**し、言い換え・推薦・複数セッション質問で OOV 判定が誤作動。
- **LoCoMo Stage 3 再評価は未実施**、LongMemEval oracle も未実行。semantic embedding は Stage 3 既定から外れ、lexical のみ。
- **100k heap 使用量 284–465MB**（desktop JVM）。Android では過大リスク。cold postings の構造体配列化・mmap 等が必要。
- **永続化範囲が限定**: memory snapshot と明示設定/pause/hidden のみ。学習済み個人適応重み、WorldModel イベント列、意見台帳、FSRS/BKT 状態は再起動で失われる。
- **Dynamic World Model raw 抽出**: Aozora 注釈文 recall .346/.231、long-video .333。因果・伏線・予測の raw 抽出は弱く、WorldModel の asserted は 0 に保守。
- **Graph Memory 不採用**: 100k で 150MB / p95 146ms（Phase 13 資料）。本研究でも採用しない。
- **データ・評価の性質**: 合成 suite は author 作テンプレート、公開 LME は既閲覧で未見 hold-out ではない。人間評価 0。実 DeepSeek API 0。

## 3. Personality Conversation Lab（既存研究）監査結果

- **425 シナリオ**（17 カテゴリ × 5 バリエーション × 5 ホライズン 1/7/30/90/365 日）、**3,800 イベント**、365 日縦断 44 イベント、Java 候補（`ConversationGuard`, `PendingSpeechQueue`, `StanceLedger`）とプロンプト 8 用途。
- **自動評価の成果（決定論的モック）**: タイミング安全 1.0、集中尊重 1.0、訂正更新・意見一貫性・スコープ帰属・自然参照 1.0、空疎称賛 0、依存ハード/ソフト 0、予測 hit/miss・改訂 1.0、プロンプト予算（解析的推定）–31.7%、依存・重複ガードの設計。
- **重大な不足**:
  1. **数値はすべてモック/固定応答**。自然さ proxy は両者 1.0 に飽和し、著者作テンプレートには説明的反復・不自然な接続が残る。
  2. **人間評価 0**、実 DeepSeek API 0、実 LLM のプロンプト遵守・迎合・幻覚・費用は未測定。雑談入力トークンは旧 732→新 845（+15.4%）で、実 API の削減率は不明。
  3. **ユーモア・多言語・人間評価の不足**: 425 シナリオは既定キャラクター・日本語のみ。ユーモアの質・文化的ニュアンス・日本語の笑い・中国語等の多言語は未検証。
  4. **記憶忘却・容量・永続化未検証**: シミュレーター `MemoryStore` に容量 eviction がなく、忘却・アーカイブ・再水和・再起動永続化・破損復旧は未検証。実機の雑な OCR/ASR 入力も未検証。
  5. **訂正の無条件信頼・知覚ノイズ**: ユーザー明示訂正を conf 1.0 で上書きしており、誤訂正・冗談・誤情報で正しい記憶を失うリスク。知覚ノイズや音響欠落はイベント化されていない。
  6. **依存防止は regex ベース**で巧妙な罪悪感表現を網羅しない。長沈黙の固定タイマー・質問パターン均一性も課題。
  7. **忘却・内輪ネタ成熟・自発考察の深さ**: 本研究の最重要テーマ（内輪ネタ形成・成熟・忘却、長期の仮想共同生活、構造化仮説）は未カバー。

## 4. SpontaneousSpeechGate / Stage 8 / Stage 9 の監査

- **`SpontaneousSpeechGate`**: 627 float パラメータ（22→24→3 Gated MLP、温度 0.5）、Java/Python parity 32/32。統合ベース `eb378c5` の `SpontaneousSpeechIntegration` は `LEGACY` 既定、`SHADOW` はデバッグビルド + pref `spontaneousSpeechGateMode=shadow` のみ、`DISTILLED` は製品設定から到達不可。SHADOW は数値カウンタのみで判断・身体に使わない。
- **研究評価の限界**: 教師は `CompanionPolicy`・Phase 12/13・Stage 8 仕様から構成した合成ドメイン教師オラクル。実機/実会話の精度・無駄 API 削減・自然さは未検証。既存特徴写像（`SpontaneousSpeechIntegration.features`）は `visual=importance/100`、`scene=novelty/100`（新しい scene/text/app event で 1.0）、`audio_cue=max(audio event confidence)/100`、`audio_available=audio event or sensor available`、`media_dialogue=boolean`、`recency=sinceUtterance/90s`、`evidence_duplicate=no fresh meaningful event ? 1 : 0` の暫定近似。Stage 8 モデル出力や YAMNet 校正値への置換は別作業。
- **Stage 8 最終成果**: 視覚 S8-CNN 79.6k（合成制御ベンチ recall .9889/precision .9036）、HGB8 映画 proxy F1 .7108、音響生徒不採用、ASR SenseVoice 既存継続。Android 実機未検証。本研究では知覚特徴を必須にせず、欠落時フォールバック（`audio_available=0` 等）を前提にする。
- **Stage 9**: `engawa-s9-lead`（L4 GPU）が稼働中。本研究は**干渉せず**、A100 新規割当は precondition failed（active assignment 1）で拒否されたため CPU 研究と CPU Colab 小モデルで代替した（`CU_USAGE.md`）。

## 5. 再利用方針（本研究の設計に直結）

1. **記憶検索**: 既存 Java `Stage3Engine` の lexical compact store が速度・容量で本 Python 実装より優位（desktop JVM 7.87ms vs Python FTS5 203ms @100k）。Android 本命は既存 Java 実装、本研究の検索改善は (a) 小型 reranker の追加、(b) verifier の分布汎化、(c) 既存 Java に取り込める軽量特徴の探索に限定する。
2. **巨大埋め込み・グラフ DB は同梱しない**: model2vec 128M は 512MB（int8 130MB）で APK 目標 5–30MB を超過。LoCoMo でも lexical を上回らなかった。
3. **忘却・階層化**: 既存 Stage 3/NarrativeMemory の上に `source_ids` ベースの依存要約・適応忘却ポリシーを追加する設計が低リスク。削除伝播 0 復活を必須テストにする。
4. **ユーモア・内輪ネタ・考察**: 既存 `OccAppraisal`・`ReflectionTiming`・`SpontaneousSpeechGate`・`EmbodiedBody` の境界に、軽量な選択/判定モデル（各 1KB 未満〜数KB）と明示的安全ガードを接続する。大型 LLM は端末常駐させず、必要な時のみ DeepSeek に限定委譲（本ラボ API 0）。
5. **永続化・削除整合性**: 新規提案する記憶・冗談・意見・仮説状態は、既存 `Store` の削除フック（作品/個別記憶/全消去/同意撤回）へ必ず登録し、再起動・破損時の fail-closed を設計する。
6. **実機未検証の明示**: Android 実機（Motorola edge 40）での電池・発熱・速度・RAM、人間評価、実 LLM API は本研究でも未実施。検証手順と引き渡し条件を `ANDROID_INTEGRATION_HANDOFF.md` に記す。
