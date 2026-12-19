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
