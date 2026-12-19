# Phase 11 研究成果 採用・保留・不採用一覧

- ブランチ: `feature/phase11-research-integration`（起点は Phase 10 最終 `feature/phase10-integrated-companion`）
- 方針: 研究ブランチは参照のみで変更せず、成果物を手動で移植・検証した。研究試作と製品採用済み機能を明確に区別する。
- すべての検証はオフライン / 端末内 / エミュレーター / JVM。有料 API 呼び出しは 0 回・$0（実 DeepSeek 課金試験は別途承認）。
- 実機（Motorola edge 40 / Android 14+）は未接続・未検証。エミュレーターと JVM の数値は実機性能ではない。

## 0. 参照研究ブランチ（参照時点 SHA）

| 研究 | ブランチ | 参照 SHA | 本 Phase での扱い |
|---|---|---|---|
| Phase 10 基盤 | `feature/phase10-integrated-companion` | `c04b6fd`（後続の文書調整を含む最終） | 本ブランチの起点。Phase 10 の修正・統合・回帰を維持。 |
| エピソード記憶 Stage 2 | `research/episodic-memory-stage2` | `785f42f`（コードは `e8631af`/`22e88cc`） | 検索・grounding・compact chunk index の Java 実装を移植。既定検索は legacy のまま。 |
| 動的世界モデル | `research/dynamic-world-belief-lab` | `9d1a17d` | Java コア 9 クラスを移植し、実行時ブリッジと永続化を追加。 |
| 人格・会話ラボ | `research/personality-conversation-lab` | `251edd1` | Phase 10 接続済み機能を維持し、反迎合・タイミング・適応ポートを追加。 |
| Android 実行時効率 | `research/android-runtime-efficiency` | `73e3a1c` | Phase 10 統合済み機能を維持し、新規コンポーネントのリーク・長時間対策を追加。 |
| Stage 7 マルチモーダル | `research/multimodal-stage7` | `3c7b114` | Phase 10 の採用方針を維持。新規既定モデルなし。 |
| 長編動画ティーチャー | `research/long-video-teacher-lab` | `669436f` | CommonEvent / NarrativeEventProfile / EventTimeline は Phase 10 から継続。教師モデルは未採用。 |
| Stage 8 能動的知覚（研究途中） | `research/active-perception-stage8` | 参照時点の Stage 8 成果物（ローカル WIP、コミット `Stage-8 WIP`） | レポート・ライセンス監査のみ参照。モデル・重み・方針は不採用/保留。 |
| 独立品質評価ラボ | `research/independent-quality-lab` | `a355cb5` | Phase 10 の再実行結果と指摘一覧を参照。 |
| 独立 E2E 評価ラボ | `research/end-to-end-experience-lab` | `aab28ba` | Phase 10 最終コードで独立ランナーを再実行して未修正項目を再確認（§6）。 |

## 1. A. 長期記憶（episodic-memory-stage2）

| 研究成果 | 判定 | 根拠・備考 |
|---|---|---|
| Stage 2 エンジン本体（`EpisodicMemoryEngine` 拡張、QueryAnalysis / Stage2Text / PorterStemmer / SynonymLexicon / PostingCodec / LightweightReranker / GroundingVerifier など 34 クラス） | **採用（オプトイン検索モード）** | `dev.engawa.episodic` に移植。`memorySearchMode=episodic` または `shadow` で利用。**既定は legacy のまま**（独立評価と実機 100k 性能が未確認のため全面置換しない）。 |
| 意味検索＋語彙検索（BM25 + hashed embedding + RRF/凸融合） | **採用** | Stage 2 の既定 RRF・stemming・日本語形態素・同義語・質問分解を有効化。JVM 517 テストと端末テストで動作確認。 |
| GroundingVerifier による保留（根拠不足時の abstain） | **採用（オプトイン経路）** | 根拠不足・AI 推測のみ・数値/人物スコープ不一致で `abstained=true` と理由コードを返す。推測を確定記憶にしない。`CompanionMemory` は保留理由を数値メトリクス `lastAbstainReason` / shadow 集計に記録し、プロンプトでは「見つからなかった（推測で補わない）」と明示。実会話の過剰保留（LoCoMo で 26–33%）が既知のため、既定検索の全面切替はしない。 |
| コンパクト SQLite 索引（chunk-level postings + int8 chunk centroid vector、`cold_chunks.vec` / `cold_postings`） | **採用** | `AndroidSqliteStore` を Stage 2 schema（DB v2）へ拡張。Phase 10 DB は additive migration 後、`loadState()` が cold chunk から compact postings とベクトルを再構築（端末テスト `phase10Stage1DatabaseUpgradeRebuildsCompactIndex`）。 |
| hot/cold 階層・gzip コールドチャンク再水和 | **採用（継続）** | Phase 10 から継続。Stage 2 では chunk を work/person scope で分割するため小チャンクの gzip ヘッダ分増加あり（365 日仮想試験: 41 cold → 29 chunks、14,845 bytes vs raw 8,529 bytes）。上限は chunk 数比例で有界。 |
| 数値・人物・時系列検索 | **採用** | 助数詞・数値・人物スコープ・日付トークン・時系列のテストを JVM と端末で確認。 |
| 記憶訂正・消去・tombstone・VACUUM | **採用** | スロット訂正・削除・再起動後の非再出現・VACUUM を確認。Phase 10 の削除整合性（E2E-010 / E2E-003）を維持。 |
| 共同体験記憶（SHARED_EXPERIENCE / shared） | **採用（継続）** | 既存の共同体験記憶層・`observeTurn`・`CompanionMemory.remember` を Stage 2 エンジン上で維持。 |
| frozen reranker weights（`stage2_reranker_weights.json`、1,368 bytes） | **採用** | `assets/stage2_reranker_weights.json` に同梱し、初回に filesDir へコピーして読み込む。JVM アセット読込テスト済み。 |
| 公開実会話データ（LoCoMo / LongMemEval）での検索品質 | **保留（研究評価のみ）** | Stage 2 レポートの通り公開実データでは既存 B0 より弱く、過剰保留が残る（LoCoMo held-out exact evidence .474、over-abstention .328）。既定検索の置換には不採用。 |
| 100k レコード検索 p95 ≤ 50ms | **保留（未達・未検証）** | 研究 JVM で frozen default 252ms / capacity profile 81ms（100k）。Android 実機・エミュレーターでの 100k 実測は未実施。既定採用しない。 |
| 外部静的埋め込みモデル（potion-128M 等） | **不採用** | 12MB 級の追加依存、ライセンス再確認、明確な改善不足。純 Java hashed embedding を継続。 |
| デスクトップ用 `JdbcSqliteStore` | **不採用** | Android では `AndroidSqliteStore` を使用。 |
| Stage 1 → Stage 2 の本格データ移行スクリプト | **採用（最小限）** | cold chunk からの postings/vector 再構築を実装。新 DB への再取込は不要。 |

## 2. B. 世界モデル（dynamic-world-belief-lab）

| 研究成果 | 判定 | 根拠・備考 |
|---|---|---|
| Java コア 9 クラス（WorldModel / Ev / EvidenceGraph / BeliefEngine / CausalEngine / PredictionEngine / ForesightEngine / TextUtil / Json） | **採用（本番接続）** | `dev.engawa.world` にそのまま移植（JDK 標準のみ）。研究 TestSuite 9 系統を JVM テスト化。 |
| `WorldModelSession`（Android ブリッジ、`dev.muse.plus`） | **新規実装・本番接続** | 画面/対話/音声/人物/ゲーム結果を正規化 `Ev` に変換。`NarrativeMemory.Persistence` の `world:v1` にイベントログを保存し再起動時に再生。件数上限 600（75% へバッチ剪定 + 再構築）。 |
| 人物・物体・場所・状態の継続管理 | **採用** | `location` / `possession` / `emotion` / `relation` / `presence` / `game:result` など belief 変数として追跡。画面からの人物在場は変化または 10 分間隔のみ記録し、同一フレームの連打で偽の確証（confirmed_fact）にならないよう抑制。 |
| 事実と推測の分離 | **採用** | プロンプト文脈で `[確定事実]` / `[観測]` / `[推測]` / `[予測]` / `[未解決]` / `[撤回]` を明示。AI 推測・因果候補・伏線は断定しない。 |
| 信念更新・矛盾検知・複数仮説 | **採用** | 独立証拠の系譜重複排除、複数仮説タイ（未解決保持）、矛盾・撤回の時刻考慮をテストで確認。 |
| 因果関係 | **採用（慎重表示）** | `CausalEngine` の交絡ガード・反証・時間先行のみの非因果扱いを維持。プロンプトでは「因果の可能性（断定しない）」「因果候補（未確定）」とし `confirmed_fact` にはしない。 |
| 未回収の伏線・未解決の問い | **採用** | `foreshadow_hint` / `issue` / `payoff` / `resolution` をタイムラインとして保持し、現在時刻までに利用可能なものだけをプロンプトへ出す（ネタバレ防止）。 |
| 予測と答え合わせ | **採用** | `recordPrediction` / `resolvePrediction` で予測台帳・Brier・error memory を記録し、外れた予測を自発考察の材料にする。 |
| 自発的考察のデリベレーション | **採用（端末内・頻度制限付き）** | 最大 12 候補のうち上位を `ReflectionTiming`（90 秒間隔・同一対象 300 秒・10 分 2 回・発話中/対話中/緊張中/省電力中は抑止）で選び、東北イタコ口調の短い発話と非言語アニメーションに変換。API 呼び出しなし。 |
| 画面 OCR/ASR からの本格イベント抽出（Python `dwb/extract.py`・自然言語クエリ） | **保留（研究試作）** | Android では構造化イベントは既存知覚・ゲーム結果・明示 API から投入し、汎用自然言語イベント抽出は行わない。Java コアは構造化イベント前提。 |
| 校正器（Platt/isotonic）の本番適用 | **保留** | 研究の校正パラメータは Android 予測台帳に未適用。確率は較正前として表示・利用。 |

## 3. C. 人格と自発的行動（personality-conversation-lab + Phase 10 継続）

| 研究成果 | 判定 | 根拠・備考 |
|---|---|---|
| 反迎合ガード（`ConversationGuard.isSycophantic` / `stripSycophancy`） | **新規採用** | 内容のない絶対同意・追従（「おっしゃる通りです。」等）を抑止・書き換え。実質的な意見を含む返答は保持。 |
| 既存の会話ガード（依存表現・定型称賛・反復・質問/称賛予算・保留キュー） | **維持（本番接続済み）** | Phase 10 から継続。JVM テストで回帰なし。 |
| 人格の長期的一貫性（`base_persona` 先頭固定 + プロンプトライブラリ + キャラクター設定） | **維持** | 東北イタコ（一人称「わたくし」・ですわ/かしら・落ち着きと茶目っ気）のプロンプト資産を維持。JVM でアセット内容を検証。 |
| 共同体験に由来する自然な発言（`v3StoryNote` + Stage 2 記憶 + 世界モデル文脈） | **採用** | 物語想起・再登場・長期不在再開・世界的信念/伏線を v3 プロンプト文脈へ統合（回答は事実と推測を区別）。 |
| 自発的な考察と予想 | **採用** | `WorldModelSession.deliberation` + 予測台帳 + `ReflectionTiming`。発話は端末内テンプレートで API 費用なし。 |
| 邪魔にならない会話タイミング（`ReflectionTiming`） | **新規採用** | BUSY / USER_SPEAKING / MEDIA_DIALOGUE / TENSE / POWER_SAVE / COOLDOWN / REPEAT / RATE_LIMIT をテストで検証。仮想 120 分で 20 回（レート上限内）・1,693 回抑止。 |
| 非言語アニメーションによる積極的な感情表現 | **採用（既存 ID のみ）** | 世界モデルの非言語ヒントを既存の `curious_lean` / `look_around` / `emotional_silence` / `nod` / `head_bob` へ対応付け。発話抑止時も `PersonalityLayer` が身体反応を維持。 |
| 個人適応モジュール接続インターフェース（`PersonalAdaptationPort`） | **新規採用（インターフェースのみ）** | タイミング倍率・優先度重み・自発可否・口調ヒント・バージョンを持つ default メソッド付き interface。既定は `NEUTRAL` で Phase 10 の挙動・パリティを変えない。実装モジュールは未接続（将来接続用）。 |
| 実 LLM での会話品質・過剰抑制・依存回避 | **未検証** | 実 DeepSeek API は 0 回・$0。オフライン計数モデル / 単体 / 仮想時間のみ。 |

## 4. D. 知覚モデル受け入れ（Stage 7 / Long-video / Stage 8 研究）

`PerceptionModelAcceptance` に fail-closed の受け入れ台帳を追加（`Stage8AdoptionPolicyTest` で強制）。

| モデル | 判定 | ライセンス・根拠 |
|---|---|---|
| ML Kit OCR（日本語/中国語） | **既存検証済み経路（既定 ON）** | 既存 Gradle 依存。実機精度は未測定。 |
| ScreenChangeAnalyzer（dHash + 32×18 輝度グリッド + 面積平均 OCR 署名） | **既存検証済み経路（既定 ON）** | 自前純 Java。エミュレーター端末テスト済み。 |
| Silero VAD v5 | **既存検証済み経路（既定 ON）** | MIT。端末初回ダウンロード。再生音専用。エミュレーターで動作確認。 |
| SenseVoice int8 ASR（sherpa-onnx） | **既存検証済み経路（既定 ON）** | 既存 Phase 9 経路。ModelScope 配布条件の再確認は未完了項目として明記。Whisper-small は不採用。 |
| YAMNet TFLite | **既存検証済み経路（既定 ON）** | Apache-2.0。x86_64 エミュレーターでは XNNPACK 無効。実機速度は未測定。 |
| UncertaintyPolicy v3（保留判断） | **既存検証済み経路（既定 ON）** | 自前純 Java。Stage 2 grounding はオプトイン検索経路。 |
| HGB7 画面変化モデル | **維持（shadow opt-in・既定 OFF）** | Phase 10 から変更なし。 |
| JudgementV4 | **維持（legacy 既定・shadow/v4 切替）** | Phase 10 から変更なし。 |
| Stage 8 HGB8 検出器 | **不採用（低品質）** | 研究で recall ~.375（毎フレーム観察でも）。ポリシー性能が検出器に強く依存。 |
| Stage 8 CNN 変化検出器 | **保留（研究試作・非同梱）** | シミュレーション最良（hr .81）だが、実機向け TFLite/ONNX 成果物・端末実測・電池/発熱が未検証。ライセンスは Blender CC-BY + 合成イベントで問題ないが、精度未検証のため既定無効。 |
| Stage 8 ActiveGaze 方策 | **不採用** | 選択率 ≤15% と recall ≥.85 を同時達成できず、領域クロップ/OCR 精度 .43。研究シミュレーションのみ。 |
| Stage 8 固定 6 フレーム + 変化バースト | **保留（実機未検証）** | シミュレーションで観察回数削減の可能性。既存 AdaptiveTurbo を維持し、実機トライアルまで採用しない。 |
| Stage 8 Conformer-lite 音響 MTL | **不採用（ライセンス）** | ESC-50 (CC BY-NC 4.0) 混合学習で非商用研究限定。混合 macro-F1 .47。配布不可。 |
| Stage 8 AST/CLAP ヘッド | **不採用（ライセンス/未検証）** | バックボーン非同梱、CLAP 研究条件、再配布・端末実測未確認。 |
| Stage 8 YOLO11s + MOT17 追跡 | **不採用（ライセンス）** | AGPL-3.0 + MOT17 研究限定。配布 APK に非同梱。 |
| Stage 8 ReID MobileNetV3 | **不採用（ライセンス/速度）** | MOT17 研究限定、動的 INT8 で CPU 約 11 倍遅い。 |
| Stage 8 Whisper-small ASR | **保留（不採用・容量/電池）** | MIT だが ~244M パラメータで常時端末用途の電池・発熱予算に不適。SenseVoice int8 を維持。 |
| Stage 8 Temporal Scene Graph | **保留** | イベントレベルの継続は WorldModelSession で実現。追跡モデル採用後に拡張。 |
| 破綻した量子化重み（Stage 7 static INT8 F1=0 等） | **不採用（禁止）** | `Stage7ModelPolicy` の `BANNED_WEIGHT` を維持。アセット検査で非同梱を強制。 |

## 5. E. 実機性能・実行時効率（android-runtime-efficiency + Phase 11 追加）

| 項目 | 判定 | 根拠・備考 |
|---|---|---|
| 適応フレームレート（AdaptiveTurbo preview/next、先端デバウンス） | **維持（既存）** | Phase 10 統合済み。Stage 8 の固定 6 フレーム方策は実機未検証のため保留。 |
| OCR 再利用（面積平均シグネチャ、最大 4 回/60 秒） | **維持（既存）** | 字幕変化の誤判定を Phase 10 で修正済み。 |
| 音声バッファ再利用（AudioBlockPool、YAMNet/PlaybackWords バッファ、VadSilenceGate） | **維持（既存）** | Phase 10 統合済み。 |
| 描画最適化（cadence/dirty/caps、通知重複排除） | **維持（既存）** | Phase 10 統合済み。 |
| 発熱・電力の段階的負荷制御（RuntimeBudget FULL/LIGHT/MODERATE/SEVERE） | **維持（既存）** | 実機の熱遷移・電池は未測定。エミュレーター/JVM のみ。 |
| メモリリーク・有界性（Phase 11 追加分） | **採用** | WorldModelSession 600 イベント上限 + バッチ剪定、ReflectionTiming のローリング窓、DecisionTrace 60 件・EventTimeline 20,000 件・CognitionEventBus 等の既存上限を維持。仮想 30/60/120 分試験で worldEvents ≤ 600、プロンプト ≤ 1,200 文字、記憶 hot tier 上限維持を確認。 |
| 実機での電池・発熱・フレーム時間・YAMNet XNNPACK 速度 | **未検証** | Motorola edge 40 手順書（`PHASE11_DEVICE_TEST_PROCEDURE.md`）で測定する。研究の「43% 削減」は処理・描画負荷の削減率であり電池削減とは主張しない。 |
| 100k 記憶アーカイブの端末実測 | **未検証** | Stage 2 研究のデスクトップ JVM 数値のみ。端末では小〜中規模 DB の再水和・再起動・移行のみ確認。 |

## 6. 独立 E2E 評価ラボ（参照 `aab28ba`）の再確認

Phase 10 最終コード（当時 `828cc70`）に対して独立ランナー（`RUNNER/run_e2e_lab.py --phase10-ref HEAD`）を一時コピーで再実行した（研究ブランチは未変更）。

- E2E ハードチェック: **41/43**、重要イベント捕捉率 **1.0**（6/6）、不要反応ウィンドウ違反 **0/6**、想起 **20/20**、事実・保留 **4/4**、削除 **4/4**、プライバシー違反 **0**。
- 旧所見 15 件すべて behavior_ok（F-001〜F-008, F-010, F-011, F-015〜F-018）。
- 重大回帰 4 件: CR-01 (F-001) / CR-02 (F-002) / CR-03 (F-007) / CR-04 (E2E-003) すべて **behavior_ok**。
- ラボの静的分析・S2 シナリオは旧 Phase 10 構造（v3 物語想起の呼び出し位置、E2E-003 の close 保存）を前提にしているため E2E-001 / E2E-003 を「reproduced」と表示するが、実コードでは `v3StoryNote` 接続と `AutonomyHost.discard()` / `clearEpoch` ガードが入り、CR-04 プローブおよび E2E 削除 4/4 は behavior_ok。ラボ側のプローブ更新は独立評価担当の領域として残す（製品コードは変更しない）。
- E2E-004（既定 mock）・E2E-006（extract/screenCandidates/workTitle UI）・E2E-013（停止時の observe/audioContext 解除）等は Phase 10 で修正済みとラボが判定。Phase 11 では新たに世界モデル永続化の全削除時 fail-closed（epoch ガード）を端末テストで追加。

## 7. 全体の保留・対象外

| 項目 | 分類 | 備考 |
|---|---|---|
| PC Companion Bridge（Issue #20） | 保留 | 指示により未統合。 |
| VOICEVOX | 保留 | 既存オプトイン経路のみ。検証未使用。 |
| 端末内汎用 LLM | 不採用（方針） | 0.6 で廃止済み。 |
| 実 DeepSeek API 課金試験 | 保留（別途承認） | 0 回・$0。実 API の費用・品質・キャッシュは未測定。 |
| 実機（Motorola edge 40 / Android 14+） | 未検証 | 手順書 `PHASE11_DEVICE_TEST_PROCEDURE.md` を用意。 |
| 既定検索の Stage 2 全面切替 | 保留 | 研究の公開実データ弱点・100k 性能・実機未検証のため。 |
| 公開リリース / main マージ | 未実施 | ブランチのみ。 |
