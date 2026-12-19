# Phase 11 Android 統合レポート：研究成果の段階的統合と実機検証準備

- **ブランチ:** `feature/phase11-research-integration`（Phase 10 最終 `feature/phase10-integrated-companion` 起点）
- **Phase 10 基準:** `c04b6fd`（Phase 10 最終。JVM 471 テスト、Android 15 端末 49 成功 / 7 スキップ / 失敗 0、61 分 CI soak 成功、CI run `50459194868` 全ジョブ成功）
- **Phase 11 最終コードコミット:** `25355ec`（実装 `9683b5d` + カウンタ整合修正 `1a71565` / `25355ec`）（本レポート等の文書コミットはその後。固定コミットは §8）
- **環境:** Windows 11 / JDK 17 / Gradle 8.10.2（オフライン）/ Android SDK API 35 / build-tools 35.0.0 / Android 15 x86_64 エミュレーター（MuseCI10、320×640、WHPX + SwiftShader）/ GitHub Actions `ubuntu-latest`（Android 15 エミュレーター）
- **コスト:** 有料 API 呼び出し **0 回・$0**（すべてオフライン計数モデル / モック / 端末内モデル）。実 DeepSeek API は未使用（別途承認が必要）。
- **制約遵守:** `main` へ直接変更なし。研究ブランチは参照・読取のみで未変更。PC Companion Bridge・VOICEVOX・端末内汎用 LLM は未導入。研究試作と製品採用済み機能を `PHASE11_RESEARCH_ADOPTION.md` で区別。実機（Motorola edge 40）は未検証であり、エミュレーター/JVM の数値を実機性能として主張しない。

---

## 1. 実施内容の要約

| 領域 | 実装 | 判定 |
|---|---|---|
| A. 長期記憶 | Stage 2 エピソード記憶エンジン（34 クラス）を移植。意味検索＋語彙検索（stemming / 日本語形態素 / 同義語 / 質問分解 / hashed embedding / RRF / frozen reranker）、GroundingVerifier による根拠不足時の保留、コンパクト chunk postings + int8 重心ベクトルを `AndroidSqliteStore`（DB v2）へ実装。Phase 10 DB からの昇格時再索引。`CompanionMemory` に保留理由・shadow 集計を追加。 | **オプトイン検索モードとして採用**（既定は legacy のまま） |
| B. 世界モデル | `dynamic-world-belief-lab` の Java コア 9 クラスを `dev.engawa.world` へ移植。`WorldModelSession` で画面/対話/音声/人物/ゲーム結果を正規化イベント化し、`NarrativeMemory` の `world:v1` に永続化。信念・事実/推測分離・矛盾・複数仮説・因果・未回収伏線・予測台帳・自発考察（デリベレーション）を v3 プロンプト文脈と端末内発話へ接続。 | **本番接続** |
| C. 人格・自発的行動 | 反迎合ガード（内容のない絶対同意・追従の検出/除去/書換え）、`ReflectionTiming`（発話中・対話中・緊張・省電力・クールダウン・同一話題・レート制限）、`PersonalAdaptationPort`（将来の個人適応モジュール用インターフェース、既定 NEUTRAL）、非言語アニメーション対応（既存 ID のみ）。東北イタコのプロンプト・口調を維持。 | **採用** |
| D. 知覚モデル受け入れ | `PerceptionModelAcceptance` を追加（fail-closed）。既存検証済み経路（ML Kit OCR / ScreenChangeAnalyzer / Silero VAD / SenseVoice / YAMNet / UncertaintyPolicy）のみ既定 ON。Stage 8 研究モデルはライセンス・精度・実機未検証に基づき不採用/保留。禁止重み・Stage 8 重みがアセットにないことをテストで強制。 | **新規既定モデルなし** |
| E. 実機性能・長時間 | 既存 Phase 10 最適化（AdaptiveTurbo / OCR 再利用 / 音声バッファ再利用 / RuntimeBudget / 描画制御）を維持。新規コンポーネントの有界性（WorldModelSession 600 イベント + バッチ剪定、ReflectionTiming ローリング窓）を実装し、仮想 30/60/120 分の統合試験を追加。 | **維持＋有界性強化** |

詳細な採用・保留・不採用一覧は [`PHASE11_RESEARCH_ADOPTION.md`](PHASE11_RESEARCH_ADOPTION.md)。

---

## 2. A. 長期記憶（Stage 2）の統合

### 2.1 移植と変更点

- `research/episodic-memory-stage2`（参照 `785f42f`、コード `e8631af`/`22e88cc`）の `java/src/dev/engawa/episodic/` 34 クラスからデスクトップ専用 `JdbcSqliteStore` を除いて移植。`LightweightReranker` の `Files.readString` を Android API 34 で使える `Files.readAllBytes` に置換。
- `MemoryStore` に Phase 10 の `inTransaction()` と `MemoryStore` 終了処理を保持し、`EpisodicMemoryEngine.beginTx()` が外部トランザクション（`LegacyMemoryMigrator`）へ参加できるよう維持。
- `InMemoryStore` に Phase 10 の実トランザクション（スナップショット/ロールバック）を Stage 2 の chunk postings / vector マップ込みで復元。
- `AndroidSqliteStore` を **DB v2** に拡張:
  - `cold_chunks.vec`（int8 重心ベクトル、`PostingCodec` でエンコード）
  - `cold_postings(token PRIMARY KEY, df, cf, payload)` WITHOUT ROWID（chunk 単位の圧縮ポスティング）
  - `putChunkPostingsBatch` / `flushPostings`（重み差分・DF 更新・トランザクション）/ `coldTokenStats` / `searchColdChunks` / chunk vector API
  - `writeChunk` は既存ベクトルを保持するよう更新（`CONFLICT_REPLACE` を廃止）
  - `onUpgrade(1→2)`: 追加 DDL と `ALTER TABLE cold_chunks ADD COLUMN vec BLOB`。Phase 10 DB の cold chunk は `EpisodicMemoryEngine.loadState()` の `reindexColdIfNeeded()` が初回に postings/ベクトルを再構築するため、既存記憶も冷たい層のまま検索可能。
- 凍結 reranker 重み `stage2_reranker_weights.json`（1,368 bytes）を `assets/` に同梱し、初回に filesDir へコピーして `EngineConfig.rerankerWeightsFile` に渡す。アセット欠損時はコード内既定重みにフォールバック。
- `CompanionMemory`: `search()` / `promptContext()` が `RecallResult.abstained` と理由コードを記録（`lastAbstainReason()`、数値のみの `shadowMetricsJson()` に `abstained` / `groundingAbstained` を追加）。プロンプトでは保留時に「関連する記憶は見つからなかった（推測で補わない）」と明示し、推測で補わない。検索モードは従来どおり `legacy`（既定）/ `episodic` / `shadow`。
- 既存の `MemoryArchive` / `Store.related` は削除せず維持。

### 2.2 検証

- JVM: `Stage2EpisodicJVMTest` 11 件（研究 contract suite を InMemoryStore で実行）、`Stage2FeaturesJVMTest` 8 件（grounding の AI 推測拒否・根拠不足保留、日本語の形態素/好み検索、人物スコープ、助数詞・時系列、訂正・削除の再起動後非再出現、compact chunk postings/vector による cold recall、凍結 reranker 読み込み、QueryAnalysis）。既存 `EpisodicEngineJVMTest` / `MemoryMigrationTest` / `Phase10LongHorizonTest` も成功。
- 端末（Android 15 エミュレーター）: `Phase11MemoryStage2DeviceTest` **4/4 成功**。
  - `compactChunkIndexVectorsColdRecallReopenAndDeletion`: 60 件中 48 件超を cold 化、compact postings / ベクトル生成、cold recall、再オープン後の postings/ベクトル保持、削除記憶の非再出現、VACUUM。
  - `phase10Stage1DatabaseUpgradeRebuildsCompactIndex`: 手動構築した Phase 10 DB（v1、`vec` なし・`cold_postings` なし）を開き、onUpgrade + 再索引で旧 cold 記憶が想起可能。
  - `companionMemoryGroundingAbstentionAndShadowMetrics`: `CompanionMemory` の episodic 検索・保留理由・プロンプト文言・shadow 集計。
  - `worldModelSessionPersistsInNarrativeAndFailsClosedAfterClearAll`: §3 と併せて検証。
- `Phase10MemoryDeviceTest` **3/3 成功**（Stage 2 エンジン上でも移行ロールバック/再開、ホット/コールド再水和、CompanionMemory ミラーが回帰なし）。
- 既知の限界: Stage 2 研究の公開実データ（LoCoMo held-out exact evidence .474 / over-abstention .328、LongMemEval S cleaned session .830）と 100k 検索 p95（frozen default 252ms / capacity profile 81ms、デスクトップ JVM）は目標未達または Android 未実測。**既定検索は legacy のまま**とし、`episodic` はオプトイン。Android 実機での 100k データ実測は未実施。

---

## 3. B. 世界モデル（Dynamic World Model）の統合

### 3.1 構成

- `dev.engawa.world`（研究 Java コア 9 クラス: `WorldModel`, `Ev`, `EvidenceGraph`, `BeliefEngine`, `CausalEngine`, `PredictionEngine`, `ForesightEngine`, `TextUtil`, `Json`）を移植。
- `dev.muse.plus.WorldModelSession`（新規）:
  - `NarrativeMemory.Persistence` の `world:v1` にイベントログ（JSON）を保存。再起動時に `ingestAll` で再生（重複 eventId は無視）。最大 600 イベント、超過時は 75% へバッチ剪定して再構築（O(1) 償却）。
  - 画面観測 `observeScreen`: 許可・同意済みテキスト（200 文字 clip）から `observation` / `dialogue` / 音響 `observation` を生成。同一画面の連続フレームは 15 秒重複抑止、同一台詞 30 秒、同一音響 20 秒。人物在場は変更または 10 分間隔のみ（同一フレーム連打で `confirmed_fact` に誤昇格しない）。ゲーム結果（勝利/敗北）は変化時のみ `topic:game:result`。
  - 明示 API: `recordFact` / `recordStatement` / `recordState`（location/possession/emotion/relation/member_of）/ `recordForeshadow` / `resolveForeshadow` / `recordIssue` / `resolveIssue` / `recordPrediction` / `resolvePrediction`。
  - `promptContext`: 事実と推測を `[確定事実]` / `[観測]` / `[推測]` / `[予測]` / `[未解決]` / `[撤回]` で区別し、未回収の伏線・未解決の問い・因果候補（断定しない）・未確定予測（確率付き）を最大 1,200 文字で返す。`available_ms <= now` かつ `media_ms <= cap` のみ参照（未来情報・ネタバレ防止）。
  - `deliberation`: 世界モデルの候補（`earlier_prediction_wrong` / `statement_action_contradiction` / `possible_concealment` / `related_to_previous_event` / `cannot_judge_yet`）を東北イタコ口調の短い発話へ変換し、非言語ヒントを既存アニメーション ID（`curious_lean` / `look_around` / `emotional_silence` / `nod` / `head_bob`）へ対応付け。
  - プライバシー削除: `forgetWork(work)` / `forgetText(deletedText)` / `clear()`、`clearEpoch` ガード（全削除後に古いセッションの遅延 flush が `world:v1` を再作成しない）。`MainActivity` の作品削除で `WorldModelSession.forgetStored` を呼ぶ。
- 実行時接続（`MuseOverlay.rememberFrame`, v3 経路）:
  - `narrative != null && !conflict && obs.permitted() && store.flag("narrativeMemory") && !Rules.confidential(frame.text())` のときだけ `worldModel()`（既定 ON、`worldModel` prefs で OFF 可）を生成・観測。`viewingStatus()` / `work` / `storyFrame.people()` / 音響カテゴリ / 対話ヒントを渡す。
  - 既存の `storyNote`（物語想起 + 予測）へ `world.promptContext` を追記して `autonomy.observe` に渡す。既存の予測・イベントタイムライン・物語記憶の経路は維持。
  - 自発考察: `ReflectionTiming` を通った候補のみ、`worldModelReflect`（既定 ON）かつ v3 自律・非発話中・非対話中・非緊張・非省電力・バブルなしのとき、`gesture(nonverbalAnim)` + `sayFromMemory(spokenText)`（端末内・API 呼び出しなし）を実行し、判断トレースへ記録。

### 3.2 検証

- JVM: `WorldModelJVMTest` 9 件（研究 TestSuite: 時系列/遅延 available、認識状態、系譜重複排除、撤回の時刻考慮、複数仮説タイ、因果ガード/反証、予測の校正・台帳、伏線/ネタバレ防止、デリベレーション 3 チャネル）。`WorldModelSessionTest` 7 件（画面観測 → 連続信念、2 独立根による確定事実、再起動再生、伏線回収・予測ヒット/ミスと Brier、自己矛盾・保留の口調と既存アニメ ID、削除/epoch ガード、600 イベント上限と長期プロンプト有界性、同一フレーム人物在場の非確証）。
- 端末: `Phase11MemoryStage2DeviceTest.worldModelSessionPersistsInNarrativeAndFailsClosedAfterClearAll` で Android の `Store.narrative()` 永続化、再起動再生、`clearAll` 後の stale flush 拒否、`forgetStored` による作品削除を確認（成功）。
- 未検証: 実機でのイベント抽出精度・体感遅延・長時間での世界モデル文脈の有用性、複雑な実映像での信念変動の品質。自然言語イベント抽出・確率校正は未実装（保留）。

---

## 4. C. 人格と自発的行動

- **反迎合:** `ConversationGuard.isSycophantic` / `stripSycophancy` を追加。「おっしゃる通りです。」「仰る通りですわ！」「何でも言うことを聞きます」等の内容のない絶対同意・追従を `PersonalityLayer.suppressionReason` が `PERSONALITY_SYCOPHANCY` で抑止し、チャット返答 `guardChatAnswer` は定型追従を除去して実質が空なら「そう言っていただけるのは嬉しいけれど、わたくしは思ったことをそのままお伝えしますわ。」へ置換。意見を含む返答（「おっしゃる通りです。ただ、わたくしは…」）は追従部分のみ除き立場を保持。
- **人格の長期的一貫性:** 既存 `base_persona` 先頭固定（`PersonalityPromptAssembler`）、東北イタコ設定（一人称「わたくし」、ですわ/かしら、落ち着きと茶目っ気）、`PersonalityLayer` の予算・保留キュー・身体フォールバックを維持。プロンプト資産（`assets/personality/prompts/*.json`）の反迎合・根拠ある立場・共有体験/推測の区別・未視聴ネタバレ防止・空疎称賛回避を JVM テストで確認。
- **共同体験に由来する自然な発言:** v3 `v3StoryNote`（物語想起・再登場・長期不在再開）に加え、世界モデルの事実/推測/伏線/予測文脈と共有記憶（`CompanionMemory`）を統合。発言は共有体験・観測・推測を混同しない。
- **自発的な考察と予想:** `WorldModelSession.deliberation` + 予測台帳。`ReflectionTiming` を新設し、BUSY / USER_SPEAKING / MEDIA_DIALOGUE / TENSE / POWER_SAVE を抑止、90 秒最小間隔、同一対象 300 秒、10 分あたり 2 回のローリング上限（`PersonalAdaptationPort.timingScale` で 0.5〜2.0 倍可能）。仮想 120 分で 20 回許可 / 1,693 回抑止（テスト環境値）。
- **非言語アニメーション:** 抑止時も `PersonalityLayer.suppressSelection` が既存の身体反応を維持。世界モデル候補も `curious_lean` / `look_around` / `emotional_silence` / `nod` / `head_bob` の既存 ID のみ使用（新規素材なし）。
- **個人適応インターフェース:** `PersonalAdaptationPort`（`timingScale`, `priorityWeight`, `allowSpontaneous`, `toneHint`, `version`, `NEUTRAL`）を追加。`PersonalityLayer.adaptation(port)` と `MuseOverlay.adaptation(port)` で接続可能。既定 `NEUTRAL` は Phase 10 の挙動・予算・パリティを変えない。実装モジュールは未接続。
- **テスト:** `PersonalityPhase11Test` 4 件、`PersonalityGuardTest` 7 件（既存）を含め全 JVM テスト成功。実 LLM での会話品質・過剰抑制・依存回避は未検証（実 API 0 回）。

---

## 5. D. 知覚モデルの受け入れ

- `PerceptionModelAcceptance`（カテゴリ: screen_change / vad / asr / acoustic / abstention / tracking）を追加:
  - **既定 ON（既存検証済み経路のみ）:** `mlkit_ocr`, `screen_change_analyzer`, `silero_vad_v5`, `sensevoice_asr_int8`, `yamnet_tflite`, `uncertainty_policy_v3`。
  - **オプトイン/ shadow:** `hgb7_screen_change`（shadow、既定 OFF）、`judgement_v4`（legacy 既定、shadow/v4 切替）。
  - **不採用/保留（既定 OFF・非同梱）:** Stage 8 の HGB8 検出器（低 recall）、CNN 変化検出器（シミュレーションのみ・実機成果物/速度未検証）、ActiveGaze（目標未達・ROI 精度 .43）、固定 6 フレーム方策（実機未検証）、Conformer-lite MTL（ESC-50 CC BY-NC 4.0）、AST/CLAP ヘッド（研究条件）、YOLO11s+MOT17（AGPL-3.0 + 研究限定）、ReID MobileNetV3（MOT17 研究限定・INT8 で約 11 倍遅い）、Whisper-small（244M で電池/発熱予算に不適）、Temporal Scene Graph（追跡モデル未採用のため保留）。
- 破綻した量子化（Stage 7 static INT8 F1=0 等）は `Stage7ModelPolicy` の `BANNED_WEIGHT` を維持。`Stage8AdoptionPolicyTest` 3 件で fail-closed（未知 ID は不許可、既定 ON は既存検証済み経路のみ、研究/保留モデルは非同梱・非既定、`assets/models` と `assets/` 直下に禁止重みなし、Stage 2 reranker は 4KB 未満のみ許可、全モデルの `deviceMeasured=false`）。
- 精度・容量・速度・電池・発熱のトレードオフ評価は `PHASE11_RESEARCH_ADOPTION.md` §4 に整理。実機未測定の数値を実測として扱っていない。

---

## 6. E. 実機性能・長時間

- 既存 Phase 10 最適化をそのまま維持: AdaptiveTurbo（preview/next、先端デバウンス）、OCR 静的再利用（面積平均 32×18 署名、最大 4 回・60 秒）、音声ブロックプール・VAD 無音ゲート・YAMNet/PlaybackWords バッファ再利用、描画 cadence/dirty/caps、通知重複排除、RuntimeBudget（FULL/LIGHT/MODERATE/SEVERE、60 秒回復ホールド、YAMNet 間隔・ASR 制限・描画上限）、3 秒 poll + kick、エンジン 300 秒保持。
- Phase 11 追加の有界性: `WorldModelSession` 600 イベント上限 + 75% バッチ剪定、`ReflectionTiming` ローリング窓、`DecisionTrace` 60 件・`EventTimeline` 20,000 件・`recentSuggestions` 8 件・`CognitionEventBus` 上限は維持。新規スレッド・常駐サービス・権限・ネットワーク経路は追加していない。
- **仮想長時間（JVM）:** `Phase11LongRunTest` 30/60/120 分（3 秒フレーム相当、世界モデル観測・伏線/予測・デリベレーション・人格予算・Stage 2 エピソード記憶を統合）。結果（`EngawaPhase11` ログ）は §7.3。
- **実時間長時間（エミュレーター）:** §7.4 に結果を記載（30 分、オフライン計数モデル、API 0 回）。
- **未検証:** Motorola edge 40 での電池・発熱・フレーム時間・実マイク/AEC・DRM アプリの再生音キャプチャ可否・実 SQLite 100k 性能。研究の「43% 削減」は処理/描画負荷の削減率であり電池削減ではない。Stage 8 の固定 6 フレーム方策等は実機トライアルまで保留。

---

## 7. 検証結果

### 7.1 JVM テスト・Lint・ビルド（ローカル）

- **JVM: 100 スイート / 517 テスト / 失敗 0 / エラー 0 / スキップ 0**（Phase 10 の 471 件 + Phase 11 追加 46 件）。
- Phase 11 追加: `Stage2EpisodicJVMTest`(11), `Stage2FeaturesJVMTest`(9), `WorldModelJVMTest`(9), `WorldModelSessionTest`(7), `PersonalityPhase11Test`(4), `Stage8AdoptionPolicyTest`(3), `Phase11LongRunTest`(3)。
- `:app:lintDebug` 成功（**0 errors / 40 warnings**。警告は既存 UI 系 + 移植した世界モデルコアの `toLowerCase()` 既定ロケール警告 12 件等）。
- `:app:assembleDebug` / `:app:assembleDebugAndroidTest` 成功。

### 7.2 端末テスト（ローカル Android 15 エミュレーター MuseCI10 320×640 API 35 x86_64）

- `Phase11MemoryStage2DeviceTest`: **4/4 成功**（§2.2 / §3.2）。
- `Phase10MemoryDeviceTest`: **3/3 成功**（Stage 2 エンジン上での回帰確認）。
- 全端末テストの結果は CI `android-tests`（下表）に記録。

### 7.3 仮想 30/60/120 分（`Phase11LongRunTest`, JVM 仮想時間）

```
minutes=30  frames=600  reflections=5  blocked=401  memories=10 recallHits=1 worldEvents=573 worldLogBytes=176616 worldPromptLen=153 hot=10 cold=0 hotLimit=48 anchorFound=true
minutes=60  frames=1200 reflections=10 blocked=817  memories=20 recallHits=3 worldEvents=541 worldLogBytes=166857 worldPromptLen=124 hot=20 cold=0 hotLimit=48 anchorFound=true
minutes=120 frames=2400 reflections=20 blocked=1693 memories=40 recallHits=7 worldEvents=475 worldLogBytes=146702 worldPromptLen=124 hot=40 cold=0 hotLimit=48 anchorFound=true
```
（`worldEvents` は 600 上限内でバッチ剪定されるため実行ごとに変動。reflections はレート上限内。記憶は 1 分 1 件のため hot 上限内。実時間・実機の性能値ではない。）

### 7.4 実時間トライアル（Android 15 エミュレーター、オフライン計数モデル、API 0 回）

- **Phase 11 ローカル 30 分実時間トライアル（Android 15 エミュレーター）:** `**成功（OK 1 test、Time 1,801.429 s、オフライン計数モデル、API 0 回・$0）**。
  コードは `25355ec` 相当のローカルビルド APK を Android 15 エミュレーター（MuseCI10）で実行。
  `trial_final`: `minutes=30 elapsedMs=1800015 frames=600 engineSteps=600 decisions=600 spoken=0
  memoryWrites=30 memoryFailures=0 recallRuns=29 recallHits=29 timelineEvents=600 timelineRejected=0
  adaptiveBurst=48 adaptiveNormal=132 adaptiveStatic=420 adaptiveSlow=0 budgetUpdates=29 modelRequests=65
  actualApiCalls=0 actualCostUsd=0.0 engineMeanMs=2.1059 engineMaxMs=21.822 memoryMeanMs=23.690 memoryMaxMs=78.352
  recallMeanMs=11.440 recallMaxMs=32.740 engineBytes=51883 warmPssKb=40893 finalPssKb=43022 warmJavaKb=4034
  finalJavaKb=5394 warmNativeKb=7042 finalNativeKb=7231 memoryReady=true relationshipChars=16
  timelinePersistedBytes=10000 timelineReloaded=600`。
  PSS は warm 40,893 KB → final 43,022 KB（+2,129 KB、+5.2%）、エンジン平均 2.11 ms / 最大 21.82 ms、
  想起 29 回すべてヒット（Stage 2 grounding 経路）。`recallHits=0` になった初回実行の原因は
  Stage 2 の空白付き助数詞（"0 分目"）不一致で、`Tokens.salient` 修正 + 回帰テスト（`25355ec`）後に再実行して解消。
  これはエミュレーターの実時間値であり実機性能ではない。`
- Phase 10 の CI 61 分実時間トライアル（run `50449448376`、`Phase10EndToEndTrialDeviceTest`、`TRIAL_MINUTES=61`）は
  Phase 10 コード（`7eb2ffc`）で成功済み（`END_TO_END_TEST_REPORT.md` §1.4）。Phase 11 では Stage 2 エンジンを
  オプトインで組み込んだ状態の 15/31/61 分 CI soak workflow は Phase 10 のものを引き継いでいるが、Phase 11 用の
  実時間 soak 再実行は未実施（別途 `engawa-phase10-soak.yml` を workflow_dispatch で実行可能）。

### 7.5 GitHub Actions（Phase 11 ブランチ）

- **run `50467956328`（commit `25355ec`、2026-12-19T08:57:27Z〜09:03:07Z）: 全 4 ジョブ成功**
  - `debug-apk`: JVM **517 テスト成功**（100 スイート、失敗 0・エラー 0・スキップ 0）、`lintDebug` 成功
    （ローカル実行の lint レポート: 0 errors / 40 warnings）、`assembleDebug` 成功。
  - `android-tests`: Android 15 x86_64 エミュレーターで **60 テスト中 53 成功 / 0 失敗 / 7 スキップ**
    （スキップ: `AsrRealDecodeDeviceTest.realSenseVoiceDecodeLatencyAndDrops`、
    `CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial`、`ContinuousSoakTest.continuousPerceptionSoak`、
    `Phase10EndToEndTrialDeviceTest.integratedRealTimeTrial`、`PlaybackTest.japanesePcmWithoutMicrophone`、
    `SileroVadDeviceTest.realModelLoadsInfersAndSeparatesSpeechFromSilence`、`WalkTest.tenMinutes`。
    過去 2 回の CI 失敗原因だった `Phase10LongHorizonDeviceTest` の cold recall は、
    `1a71565`（月/週カウンタ）と `25355ec`（空白付き助数詞の文書側整合 + 回帰テスト）で解消し、今回成功）。
    `Phase11MemoryStage2DeviceTest` 4 件も CI で成功。画面フィクスチャ通過、周期字幕テスト通過。
  - `upgrade-from-051`: 0.5.1-preview からの更新・移行 成功。
  - `release-signed-apk`: `signed=false`（secrets 未登録、リリース署名 artifact なし）。
- 失敗履歴（参考）: run `50465957694`（commit `9683b5d`）は `android-tests` のみ失敗
  （`Phase10LongHorizonDeviceTest` の cold recall 1 件。Stage 2 の `QueryAnalysis` と `Tokens.salient` の
  助数詞仕様差による grounding 過剰保留が原因）。修正 `1a71565` / `25355ec` 後の run `50466781781`
  （commit `1a71565`）と run `50467956328`（commit `25355ec`）は全 4 ジョブ成功。
- artifacts: `Engawa-0.6.0-dev-25355ec-debug`（id 17301673121、zip 47,848,373 bytes、作成 2026-12-19T09:00:24Z）、
  `Engawa-unit-test-results`（id 17301568502）、`Engawa-Android-test-results`（id 17301459972）。
- 文書コミット（本レポート等）は `25355ec` の子で Markdown のみの差分。同じ `Engawa APK` workflow を再実行して
  全ジョブ成功を確認する（結果は最終報告で記録。タグ `phase11-eval-20261219` を参照）。

---

## 8. 成果物・固定コミット・実機手順

- 実装コミット: `9683b5d`（Stage 2 / 世界モデル / 人格 / 知覚モデル受け入れ / テスト）、`1a71565`（月/週カウンタ整合）、`25355ec`（空白付き助数詞の文書側整合 + 回帰テスト）。最終コードコミットは `25355ec`。
- 文書コミット（本レポート、採用一覧、実機手順、再現手順、PROGRESS 追記）: 本コミット（`PHASE11_ANDROID_REPORT.md` を含むブランチ先頭）
- **独立評価用の固定コミット:** タグ `phase11-eval-20261219`（`feature/phase11-research-integration` の文書コミット先頭）。
  - アプリ・テストコードの検証対象は `25355ec`（CI run `50467956328` が全ジョブ成功）。文書コミットは Markdown のみの差分で、アプリコード・テストコード・アセットは `25355ec` と同一。
- 主要成果物:
  - `engawa/PHASE11_ANDROID_REPORT.md`（本ファイル）
  - `engawa/PHASE11_RESEARCH_ADOPTION.md`（採用・保留・不採用一覧）
  - `engawa/PHASE11_DEVICE_TEST_PROCEDURE.md`（Motorola edge 40 実機検証手順）
  - `engawa/PHASE11_REPRODUCE.md`（再現手順）
  - `engawa/PROGRESS.md`（Phase 11 節を追記）
- 検証済み APK: §7.6 / CI の節を参照。

### 7.6 検証済み APK（run `50467956328`、commit `25355ec`）

- artifact `Engawa-0.6.0-dev-25355ec-debug`（id 17301673121、zip 47,848,373 bytes、2026-12-19T09:00:24Z 作成）
- ファイル: `Engawa-0.6.0-dev-25355ec-debug.apk`、**108,573,231 bytes**
- SHA-256: **`4ed38df1e05361c34b0df4e370ed3e640124e1e1c46b6890ccc22192cad79619`**（同梱 `.sha256` と一致）
- Phase 10 最終 APK（`Engawa-0.6.0-dev-c04b6fd-debug.apk`、108,261,032 bytes、SHA-256
  `2db6568000c61e1f1e5d5ab2e72aa10a4c28eecd1fd8df81139e05e9db2ebe62`）との差: **+312,199 bytes（+0.29%）**。
- `apksigner verify --verbose --print-certs`（build-tools 35.0.0）: 検証成功、**APK Signature Scheme v2: true**
  （v1/v3/v3.1/v4: false）、署名者 1、DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256
  `b81d0d30c4b9b59070f6540b4f13312c1553bce4bcb01e353c4811cbc2fe2911`、RSA 2048（CI 実行ごとの一時デバッグ鍵）。
- これはデバッグ署名であり、継続署名の本番鍵ではない（将来の継続署名 APK との上書き更新不可）。
  リリース署名 APK は secrets 未登録のため未生成（`SIGNING.md`）。

---

## 9. プライバシー・安全性の回帰防止（Phase 11 追加分）

- 世界モデルは `narrativeMemory` 同意があり、前景アプリが許可され、機密判定テキストでない場合のみイベントを保存。`world:v1` は `Store.narrative()`（既存 narrative テーブル）に保存され、`Store.clearAll()` の `narrative` 削除と `clearEpoch` ガードで全削除後に再作成されない（端末テストで確認）。
- 単一削除: `MuseOverlay.memoryDeleted` が `WorldModelSession.forgetText` を呼び、削除テキストを含む世界イベントを除去。作品削除: `MainActivity` が `WorldModelSession.forgetStored` を呼ぶ。
- 機密情報: 世界モデルの `promptContext` / `deliberation` の出力はテンプレート発話と短いクリップのみ。数値メトリクス（`statsJson`）は件数のみでテキストを含まない。`DecisionTrace` は既存の redact を通す。
- 権限・ネットワーク: 新規権限なし。新規ネットワーク送信なし。Stage 2 の外部埋め込みモデル・Stage 8 モデルは非同梱・未ダウンロード。共有する reranker アセットは約 1.4KB の JSON。
- 既存 Phase 10 の fail-closed ゲート（`Rules.permittedPackage` 常時拒否/ワイルドカード拒否、IME/保護画面、`privacyGeneration`、`PlaybackService.permitted`、`MicInput` 権限チェック、`Store.add` 機密書込み拒否、`AudioEchoGuard` 音声出力前確認）は未変更で、全 JVM テスト（`Phase10RegressionTest` 等）が成功。

---

## 10. 未検証・残課題

- **実機（Motorola edge 40 / Android 14+）:** すべて未実施。`PHASE11_DEVICE_TEST_PROCEDURE.md` に沿って、実 SQLite 移行・世界モデル永続化/全削除、実マイク/AEC、再生音キャプチャのアプリ別可否、実 OCR/ASR/VAD/YAMNet 速度、30/60/120 分実時間、電池・発熱・メモリ・描画を測定する必要がある。
- **実 DeepSeek API:** 0 回・$0。実 API での会話品質・反迎合ガードの効果・プロンプトキャッシュ・費用は未検証（別途承認）。
- **Stage 2 既定切替:** 公開実データの grounding 過剰保留、100k 検索 p95 未達、実機 100k 未実測のため既定は legacy。`episodic` はオプトイン。
- **世界モデル:** 自然言語イベント抽出・確率校正器は未移植。実映像での長期信念品質は未評価。
- **知覚研究:** Stage 8 は研究途中の成果物（シミュレーション中心、非商用/AGPL 制約）。実機で検証済みの新規軽量モデルは採用していない。
- **署名:** CI APK は実行ごとの一時デバッグ鍵。継続署名鍵は未登録のため `release-signed-apk` は `signed=false`（リリース署名 APK なし）。
- **PC Companion Bridge / VOICEVOX / 端末内 LLM / main マージ:** 指示どおり未実施。
