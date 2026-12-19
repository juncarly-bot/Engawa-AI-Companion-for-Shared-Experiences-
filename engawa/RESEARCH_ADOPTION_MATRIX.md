# Phase 10 研究成果 採用分類マトリクス

分類の定義:
- **本番接続済み**: 実行時経路に接続され、既定で有効（または既定の動作を担う）。JVM/端末テストで検証済み。
- **shadow mode**: 実行時経路で並行評価・数値記録のみ行い、判断には使わない（既定 OFF のオプトインを含む）。
- **研究試作**: コード・資産は同梱または実装済みだが、実行時の判断・既定動作には未接続。
- **未採用**: ライセンス・品質・方針理由で同梱または既定採用しない。
- **未検証**: 実機・実 API・実データでの検証が未実施（エミュレーター/JVM の結果は含まない）。

参照した研究ブランチ（すべて参照 SHA 一致を確認済み）:
phase9 `19bef46…`, stage7 `3c7b114…`, episodic `49727d0…`, personality `251edd1…`,
runtime `73e3a1c…`, quality `a355cb5…`, long-video `669436f…`（フル SHA は `PHASE10_ANDROID_REPORT.md`）。
研究ブランチ全体のマージ・PC 連携 (#20) の統合・公開リリースは行っていない。

## 1. 記憶（Episodic Memory 研究）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| エピソード記憶エンジン 23 クラス（`dev.engawa.episodic`） | 本番接続済み | コード移植。`CompanionMemory` 経由で実行時初期化・ミラー・書込み・自発想起・関係サマリに接続。 |
| `AndroidSqliteStore`（別 DB `episodic-memory.db`、gzip コールドチャンク） | 本番接続済み | 実行時 `CompanionMemory.get()` が使用。端末テスト・仮想 365 日試験で検証。 |
| 旧 `Store` 記憶の移行（`LegacyMemoryMigrator`、ロールバック・再開） | 本番接続済み | 実行時初期化で実行。JVM 4 件・端末 1 件で検証。 |
| `CompanionMemory` 統一ファサード（ミラー、`observeTurn`/`remember`/`search`/関係サマリ/自発想起） | 本番接続済み | `MuseOverlay`・`ChatPanel`・`MainActivity`・`AutonomyHost` に配線。 |
| エピソード検索を**既定**の検索バックエンドにすること | 未採用（切替可・shadow 計測あり） | 既定は `legacy`。`memorySearchMode=episodic/shadow` で切替・比較可能。実データでの独立評価前。 |
| 関係プロファイルの高度表示（好み履歴・約束・作品進捗） | 本番接続済み（要約のみ） / 研究試作（詳細 UI なし） | `relationshipSummary()` を人物タブ・チャット・プロンプトへ。全履歴の可視化 UI は未接続。 |
| デスクトップ用 `JdbcSqliteStore` | 未採用 | Android ではフレームワーク SQLite を使用。 |
| 実機 SQLite での長期性能・電池 | 未検証 | エミュレーター・JVM のみ。 |

## 2. 人格・会話（Personality / Conversation Lab 研究）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| `ConversationGuard`（質問/称賛/反復/依存/定型称賛） | 本番接続済み | `PersonalityLayer` 経由で実行時 v3 に接続。既定 `personalityLabBudgets=true`。 |
| `PendingSpeechQueue`（保留発話 TTL・シーン/ユーザーターン/削除失効） | 本番接続済み | `PersonalityLayer` 経由。既定 `personalityLabPendingQueue=true`。 |
| `PersonalityLayer`（発話抑制＋身体反応維持フォールバック） | 本番接続済み | `AutonomyHost` が既定で接続。`AutonomyEngine` 直接生成のパリティは不変。 |
| `PersonalityPromptAssembler`（`base_persona` 先頭 + モード別ルール） | 本番接続済み（chat / think 経路） | `Ai.java` の自律 think/reflect と非自律 chat のシステムプロンプト、chat の `max_tokens`。 |
| プロンプト 8 モジュール・スキーマ 7 件のアセット | 本番接続済み（base/chat/think 相当）/ 研究試作（co_viewing/game/reading/study/memory_update/prediction_revision 個別モードの実行時配線なし） | アセット同梱・読み込みテスト済み。`system(mode)` 経由の個別モード利用は現行実行時経路では未使用。 |
| `StanceLedger`（根拠に基づく立場台帳） | 研究試作 | 移植・単体テスト済み。`PersonalityLayer.ledger` に保持されるが、実行時の判断には未接続（既存 `AutonomyOpinion` が担当）。 |
| チャットガード `guardChatAnswer` | 本番接続済み | `ChatPanel` で既定 ON（`personalityLabChatGuard`）。 |
| 実 LLM での会話品質・過剰抑制・依存回避の実効性 | 未検証 | 実 DeepSeek API は 0 回・$0。オフライン計数モデルと単体・仮想時間のみ。 |

## 3. Stage 7・長編動画（Stage 7 / Long-video 研究）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| `JudgementV4`（Java 移植）＋ `JudgementV4Gate` | 本番接続済み（ゲート・タイムライン配線） / shadow・切替可能（v4 判断そのもの） | 既定 `legacy`。`judgementV4Mode=shadow` で比較数値のみ、`v4` で v4 回答。未知データ検証前のため既定は legacy。 |
| `HgbScreenChangeModel`（HGB7 画面変化モデル）＋ `Hgb7Shadow` | shadow mode（オプトイン・既定 OFF） | 40 件フィクスチャ一致（誤差 < 5e-4）。`hgb7Shadow=true` のとき同一フレームで並行評価し数値のみ記録。`ScreenChangeAnalyzer` が権威。 |
| `CommonEvent` v1（厳格エンベロープ検証） | 本番接続済み | `MuseOverlay.trackEvent` と `EventTimeline` で使用。 |
| `NarrativeEventProfile`（10 種クロスウォーク、因果・伏線・予測を inferred 強制） | 本番接続済み | 長編動画イベントの正規化に使用。 |
| `EventTimeline`（gzip JSONL、未来拒否、訂正・撤回、プロンプト重複除去・低信頼音響除外） | 本番接続済み | `MuseOverlay`・`ChatPanel`・`AutonomyHost`・`JudgementV4Gate` に配線。 |
| 物語イベント抽出モデル（teacher model による長編動画イベント生成） | 研究試作 | Phase 10 ではイベント契約・タイムライン・クロスウォークのみ採用。モデル自体は未統合。 |
| 蒸留 frame MLP fp32 / dynamic INT8 | 未採用（非同梱・研究試作） | 端末実測・実画面検証前。`Stage7ModelPolicy` で非同梱を強制。 |
| 蒸留 frame MLP static INT8 | 未採用（禁止） | 研究で F1=0.0。`BANNED_WEIGHT`。 |
| Conformer-lite 音響モデル | 未採用 | ESC-50 CC BY-NC 4.0（再配布不可）、混合マクロ F1 .47。非同梱。 |
| ReID MobileNetV3-small | 未採用 | MOT17 研究用ライセンス、動的 INT8 で約 11 倍遅い。非同梱。 |
| ゲーム HUD GRU / Transformer | 未採用 | 未知タイトル AUROC .40–.63・OCR 代理ラベル。HUD OCR + 規則を継続。 |
| YOLO11s 微調整 HUD/トラッカー | 未採用 | ライセンス・データ制約、実行経路に不要。 |
| 既存 SenseVoice int8 ASR 経路 | 本番接続済み（既存検証済み経路） | Phase 9 から継続。区間・確信度を `CommonEvent` へ。 |
| HGB7 の実画面精度・shadow 比較データ | 未検証 | 既定 OFF のため実運用データなし。実機・実動画でも未測定。 |
| JudgementV4 の未知データ精度 | 未検証 | 既定 legacy。合成フィクスチャ・単体のみ。 |

## 4. 実行時最適化（Android Runtime Efficiency 研究）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| `AdaptiveTurbo.preview/next` 分離、再スケジュールでの状態不変、撮影後 preview 更新 | 本番接続済み | `optTurboPreview` 既定 ON。端末 `AdaptiveTurboDeviceTest`・`Phase10AutonomousDeviceTest` 成功。 |
| 先端デバウンス（`schedule`） | 本番接続済み | `optLeadEdgeDebounce` 既定 ON。 |
| アクセシビリティ 250 ms 合流（異なるパッケージを順序保持で転送） | 本番接続済み | `optA11yCoalescing` 既定 ON。研究パッチの last-event-wins を修正。 |
| `RuntimeBudget`（FULL/LIGHT/MODERATE/SEVERE、60 秒回復、描画上限、YAMNet 間隔、ASR priority/off） | 本番接続済み | `optThermalBudget` 既定 ON。JVM テスト・仮想 8 時間で検証。実機の熱遷移は未検証。 |
| `WebpMascot` dirty/cadence 描画上限、通知重複排除 | 本番接続済み | `optRenderCadence` / `optNotificationDedupe` 既定 ON。 |
| OCR 静的再利用（面積平均 32×18 シグネチャ、最大 4 回・60 秒、キャッシュ無効化） | 本番接続済み | `optOcrReuse` + `ocrStaticReuse` 既定 ON。研究パッチの粗い判定を修正。端末テスト（字幕 ALPHA→BETA）成功。 |
| `playbackSafe` 1 秒キャッシュ | 本番接続済み | `optPlaybackSafeCache` 既定 ON。権限・アプリ切替で無効化。 |
| `AudioBlockPool`（PCM 配列再利用） | 本番接続済み | `optAudioBlockPool` 既定 ON。 |
| `VadSilenceGate`（2 ブロック無音で Silero VAD スキップ） | 本番接続済み | `optVadSilenceGate` 既定 ON。 |
| YAMNet/PlaybackWords バッファ再利用、`SileroVadGate.State.quiet` | 本番接続済み | 同梱・テスト済み。YAMNet はエミュレーターで XNNPACK 無効フォールバック。 |
| 音声エンジン 300 秒保持 TTL | 本番接続済み | `optAudioRetention` 既定 ON。 |
| 3 秒ポーリング + `kick()`、画面 ON 即時再開、`recover` 20 秒 | 本番接続済み | `optPollKick` / `optScreenOnImmediate` 既定 ON。 |
| 画面バッファ再利用（`optScreenBufferReuse`） | 研究試作（実装済み・既定 OFF） | dHash 画素一致の校正と実機検証が未完了のため未採用扱い。 |
| 「43% 削減」の電池削減効果 | 未検証・未主張 | 描画/処理負荷の削減率。電池持続時間は未測定であり、電池削減として報告しない。 |
| 実機での電池・発熱・フレーム時間・XNNPACK 有効時の YAMNet 速度 | 未検証 | エミュレーター（SwiftShader/WHPX）の数値のみ。 |

## 5. 品質評価・E2E ラボの指摘

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| F-001 / F-002 / F-007 / Runtime F1 の重大 4 件 | 本番接続済み（修正済み） | `31b7473`、回帰テスト・端末テストで検証。 |
| F-003〜F-018 の品質ラボ指摘 | 本番接続済み（修正済み） | `31b7473` と各回帰テスト。詳細 `CRITICAL_BUG_FIXES.md`。 |
| E2E ラボ指摘（E2E-001〜E2E-012: 削除整合性、v3 物語想起、身体反応、結果判定、字幕矛盾、1 漢字検索、lively バブル抑止、マイク/エコー区別、デモ説明） | 本番接続済み（修正済み） | `c86d4e2` / `71587ab` / `28a58ee` / `8363880` / `10dacab`、`Phase10E2ETest` 11 件。再実行結果は `END_TO_END_TEST_REPORT.md`。 |
| 品質ラボの LLM 代理評価・実 LLM 品質 | 未検証（実 LLM なし） | ラボの固定候補ルーブリックは代理評価。実 DeepSeek API は費用 $0 で未実行。 |

## 6. 対象外・保留・未検証（全体）

| 項目 | 分類 | 備考 |
|---|---|---|
| PC 連携（Issue #20） | 保留・未採用 | 指示により統合しない。 |
| VOICEVOX / 端末内汎用 LLM / 有料 API 必須機能 | 未採用（方針） | VOICEVOX は既存オプトイン経路のみで未使用。端末内 LLM は 0.6 で廃止済み。有料 API は既存のオプトイン経路のみで全検証 0 回・$0。 |
| 公開リリース | 未実施 | ブランチのみ。`main` へのマージなし。 |
| 実機（Motorola edge 40 / Android 14+）検証 | 未検証 | 全項目（実機 OCR/ASR/VAD/AEC、再生音キャプチャ可否、60 fps、電池・発熱、実時間 30/60 分、実 SQLite 長期性能）。 |
| 実 DeepSeek API の費用・品質・キャッシュ | 未検証 | 承認済み予算でのみ実施。 |
| 長期（8 時間 / 30 日 / 365 日）の**仮想時間**検証 | 検証済み（JVM・Android 15 エミュレーター） | 実時間ではない。実時間は 15/31/61 分をエミュレーターで実施（`END_TO_END_TEST_REPORT.md`）。 |

---

## 7. Phase 12 追記（2026-12-19 時点）

参照研究: `research/cognitive-intelligence-lab` = `6b18f76188d28f4b48adbb2d1f74da5944669165`、`research/continuous-independent-audit` = `b8cc166039ad47b6fe6458f94884865e051bd12f`、`research/active-perception-stage8` = `89138cc20f46084bb87378edcc73862773f64f8c`。Stage 9 の研究成果物・ブランチは存在しない。

### 7.1 個人適応（Cognitive Intelligence Lab）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| `PersonalAdaptation.Controller` + `EmaStrategy(0.25, 0.20)` | **本番接続済み（オプトイン・既定 OFF）** | 研究の drift 回復 8 日・遅延精度 1.000 を根拠に採用。`AdaptiveProfile` が `PersonalAdaptationPort` を実装し、`adaptationEnabled` で有効化した場合のみ動作。JVM 7 件・端末 3 件で検証。 |
| 明示設定優先・沈黙/無反応の非学習・未知の棄権・pause・delete/hidden | 本番接続済み（オプトイン内） | 研究の安全契約をそのまま維持。`AdaptationSignalParser` は明示的好み・スタイル指示のみ抽出。UI から確認・訂正・削除・停止・全消去が可能。 |
| 個人適応の状態永続化（研究では未実装） | 本番接続済み（オプトイン内） | `adaptation:v1` として端末内 SQLite（narrative 行）へ JSON 保存。再起動後も明示設定・学習値・根拠・hidden・pause を継続。`clearEpoch` ガード。 |
| ポートの実行時適用（`timingScale` / `priorityWeight` / `allowSpontaneous` / `allowDuringFocus` / `toneHint`） | 本番接続済み（オプトイン内） | `PersonalityLayer`・`MuseOverlay` の反射抑制、`ChatPanel` の文脈注入、`AutonomyHost` の `PersonalityLayer` 接続。OFF 時は中立値で既存挙動不変。 |
| 8 戦略すべて（Bayesian / contextual bandit / DLTS 等）の採用 | 未採用 | EMA の単一戦略のみ採用。研究全体の置換はしない。 |
| ユーモア・感情表現など他ドメイン | 未接続 | Phase 12 要件の話す頻度・説明の詳しさ・集中時の接し方・話題の好みのみ。 |
| 実ユーザーでの個人適応評価 | 未検証 | 研究も合成のみ。実ユーザー評価はプライバシー方針により実施しない。 |
| 実 DeepSeek API を通した個人適応の会話品質 | 未検証 | モック検証のみ。実 API は承認前 0 回・$0（`API_EVALUATION_PROTOCOL.md`）。 |

### 7.2 世界モデル・共同体験の品質改善（Phase 11 成果の拡張）

| 研究成果・機能 | 分類 | 根拠・備考 |
|---|---|---|
| `WorldModelSession` の注目遷移ハイライト（信念更新・矛盾・予測的中/失敗・伏線回収・問い解決・重要人物再登場） | 本番接続済み（実行時表示） | 既存アニメーション ID（`realization` / `debate` / `nod` / `emotional_silence` / `curious_lean`）のみへ対応付け。`MuseOverlay` が画面観察後に drain し、発話抑止時も身体反応を実行。JVM 2 件で検証。 |
| `Predictions` の HIT/MISS 結果を世界モデル予測台帳へブリッジ | 本番接続済み | `MuseOverlay` の `recordPredictionOutcome` 経由。予測外れは `emotional_silence`、的中は `nod`。 |
| 重要人物再登場の身体反応 | 本番接続済み | `v3StoryNote` の再登場検出から `WorldModelSession.noteKeyPersonReappearance` → `curious_lean`。 |
| `spoken=0` 原因分離（Phase 11 30 分試験） | 検証済み（JVM 診断） | オフライン計数モデルは発話テキストを返さず、端末内フォールバック 1 件が `PersonalityLayer` の `PERSONALITY_TEMPLATE_PREFIX` で抑制されていた。`CoViewingDirector` の調整は 0。詳細 `CO_VIEWING_QUALITY_REPORT.md`。 |
| 30/60/120 分 仮想時間試験（世界モデル＋反射抑制＋個人適応） | 検証済み（JVM 仮想時間） | 実時間・実機ではない。`Phase12CoViewingLongRunTest`。 |
| 実機での反応品質・没入感・実動画/ゲーム | 未検証 | 手順 `PHASE12_DEVICE_TEST_PROCEDURE.md`。 |

### 7.3 Stage 9 モデル契約・feature flag

| 項目 | 分類 | 根拠・備考 |
|---|---|---|
| `Stage9ModelContract`（capability 別モデル契約・fail-closed ゲート） | 準備済み（実行時は既存フォールバックのみ） | `stage9Models` 既定 false。flag ON でも候補は非同梱・未検証のため必ず既存経路へフォールバック。SHA-256・ライセンス・端末検証・バージョン必須。`Ai` のチャットモデル選択にゲートを接続。 |
| Stage 9 モデル本体・重み | 未受領・未同梱 | リモートに Stage 9 成果物なし。`Stage9ModelContractTest` で assets に stage9 ファイルがないことを確認。 |
| 実機・実 API での Stage 9 品質 | 未検証 | モデルが存在しないため評価対象なし。 |

### 7.4 実 DeepSeek API 評価ハーネス

| 項目 | 分類 | 根拠・備考 |
|---|---|---|
| 評価ハーネス（10 ターン・自然さ/人格/物語/記憶/迎合/個人適応/トークン/キャッシュ/費用/頻度/遅延） | 検証済み（モック・ループバック） | `DeepSeekApiEvaluationPhase12Test`。モック 2 件成功、実 API ゲートは `SKIPPED (NO_API_KEY)`・0 回・$0。 |
| 実 DeepSeek API 評価 | 未検証（承認待ち） | `ENGAWA_DEEPSEEK_EVAL_APPROVED=1` と API キーが必要。費用上限既定 $0.25。手順 `API_EVALUATION_PROTOCOL.md`。 |

## 8. Phase 13 追記（2026-12-19、研究参照 7f4e7ff）

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| 根拠維持型世界モデル（JTMS/ATMS-lite / Event Calculus / prediction ledger） | **オプトイン（既定 OFF、cognitiveCompanion）** | TruthMaintenanceLayer。既存 WorldModel を置換せず同じ Ev/event_id を根拠 ID に使用。撤回・派生再評価・bi-temporal holdsAt・不変予測台帳。合成 JVM 6 tests、端末回帰で検証。実データ有効性は未検証のため既定 OFF |
| 物語理解（伏線・謎・目的・対立・緊張・予測修正） | **オプトイン** | NarrativeUnderstanding。既存 StoryGraph/WorldModel.foresight と並行参照。未来 availableMs > now は非表示。合成シナリオのみ |
| OCC/Appraisal 感情 | **オプトイン（shadow 的参照）** | OccAppraisal → 既存 Appraisal.Feeling/Mood/BodyMotion のみ。既存の身体反応 ID・素材・抑制ゲートは不変。人間評定なし |
| Event-sourced 可逆個人適応 | **オプトイン（既存 adaptationEnabled 配下）** | AdaptiveProfile journal + rollback + pause 永続化。既存 adaptation:v1 互換。Phase 12 適応テスト・端末テスト成功 |
| 既存知識（5 層・出所・有効期間・防火壁・SQLite 軽量索引） | **オプトイン・試作（既定 OFF）** | KnowledgeCore/KnowledgeGateway。既存 Store DB に遅延テーブル。全量 KB 非同梱・無差別参照なし・未来/未設定 reveal は fail-closed。端末 SQLite テスト 2/2 |
| Graph Memory（entity-passage PPR/SQLite graph） | **不採用（既定検索）** | 研究 100k で 150MB/p95 146ms と目標未達のため。既定検索は既存 CompanionMemory/NarrativeMemory を維持 |
| 大規模事前学習モデル・LLM GraphRAG・有料 API | **不採用/未検証** | 有料 API 0 回。モデル重み・外部 KB 非同梱。研究ラボの Opt-in/Handoff 方針を維持 |
| キャラクター・アニメーション素材の変更 | **なし** | assets/ 未変更。既存 ID のみ。Astra 研究は待機 |

### 7.5 身体性・非言語知能（Embodied Intelligence Lab）

参照: `research/embodied-intelligence-lab` 固定 `d186021`。`patches/evidence.patch` は重複防止のオーバーロードと `BodyEvidenceGate` のみで B〜D は未実装であることを監査確認。研究ブランチは未変更。

| 研究成果 | 分類 | 根拠・備考 |
|---|---|---|
| 共通イベント ID 重複防止（`BodyEvidenceGate`、30 秒・64 件、表示受理後 commit） | **本番接続済み（オプトイン・既定 OFF）** | `BodyReflex.choose` / `BodyPresence.tick` の研究パッチ互換オーバーロード＋製品ゲート。同一証拠再生 0 を JVM/端末で確認。 |
| B 方式の競合調停 | **本番接続済み（`bodyArbitration` オプトイン・既定 OFF）** | 優先度・最短 380ms・割込可否・クールダウン・連続同 ID 防止。研究 30 場面で 54/56 一致（研究 B と同一）、逆転 0、口形競合 0、重複 0。 |
| B+D ハイブリッド（即時ヘッド＋余韻・複合系列・注意/視線・活動別アイドル） | **本番接続済み（`bodyHybrid` オプトイン・既定 OFF）** | 研究 30 場面 56/56 一致、開始 91（B 63、研究 D 93）、後続複合 21。重要 15 件で B より初動悪化なし、研究 D の遅延 4 件を 0ms に改善。24h 仮想で p95 12.9µs・キュー≤4。 |
| 既存表現維持フラグ（`bodyLegacyExpression` 既定 ON） | 本番接続済み（安全側既定） | 両新フラグ OFF で既存経路と同一。デバッグビルドの開発者設定のみに表示。標準有効化は実機・人間評価まで保留。 |
| 発話口形優先・RuntimeBudget・停止/削除後の遅延なし | 本番接続済み（オプトイン内） | 発話・ユーザー発話・省電力/熱で全身停止、注意/残響のみ並行。停止/訂正/削除/同意撤回/全削除でキュー・ゲート消去。 |
| `WebpMascot` 実描画・既存 53 アセット | 本番接続済み | 53 ID を実マニフェスト/WebP で `MascotTrack.perform` 検証、代表 13 を実 `Canvas` 描画、`talk_small` 口形経路、`MuseOverlay` サービス経由を Android 15 エミュレーターで確認。 |
| 実機（Motorola edge 40）での電池・発熱・GPU FPS・自然さ | **未検証** | エミュレーターの実時間 30 分トライアルと JVM のみ。人間評価なし。手順 `PHASE12_DEVICE_TEST_PROCEDURE.md` §13。 |
| 研究 C/D の全機能・学習モデル・模式プレビュー | 未採用（置換なし） | 製品向けに B/D 設計を再実装。研究全体の置換はしない。素材・台詞・有料 API・新規送信なし。 |
