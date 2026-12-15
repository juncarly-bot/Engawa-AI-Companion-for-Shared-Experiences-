# Android 本体への段階的統合計画（Engawa Autonomous Engine）

本計画は、`research/autonomous-engine/` で検証した 10 モジュール自律人格・共同体験エンジンを、**既存 Engawa の機能・UI・プライバシー保護・53 動作・Kiro 並行開発基盤（`LifeHost` / `CompanionData` / `Predictions` / `StoryGraph`）を一切壊さずに** Android（Java / `dev.muse.plus`）へ移植するための設計書です。

> **前提ゲート**: 本統合は「① Google Colab 上での実 DeepSeek API 検証」および「② ブラインド人間評価（`human_eval_blinded_pack.csv`）での勝率・安全性確認」で改善が確定し、ユーザーの明示承認を得てから着手します。

---

## 1. 既存 Java クラスと 10 モジュールの対応マッピング

大規模なフレームワーク移行や Kotlin 全面書き換えは行わず、既存の純 Java（メインスレッド・単一モノトニッククロック）設計にそのまま適合させます。

| 研究モジュール | 既存 Engawa Java クラス（再利用・拡張） | 新規追加する最小 Java クラス | 状態永続化先 | 備考（競合回避） |
| --- | --- | --- | --- | --- |
| **M1 知覚と注意** | `Cognition.java`, `ContextEngine.java`, `EventDetector.java`, `MiruAttentionSignals.java` | —（`Cognition.Window` にタンブリング発火フラグのみ追加） | 揮発（メモリのみ） | 既存 `Rules.permittedPackage` の保護画面拒否を最前段で維持。 |
| **M2 思考と発話の分離** | `CompanionPolicy.java` (`gate` / `decide`) | `ThoughtScorer.java`（8 軸スコア＋未発話思考リングバッファ） | 揮発（最新 50 件のみメモリ） | 未発話思考はログや UI に自動露出しない（デバッグビルド限定）。 |
| **M3 感情・気分・欲求** | `MiruEmotionDynamics.java`, `Appraisal.java` | `DriveState.java`（6 欲求圧＋部分解放＋ユーザー VA 1 ターン遅延保持） | `Store`（SharedPreferences / JSON） | 既存 `MiruEmotionDynamics` の VA 慣性・減衰は保持し、上に遅いトーン気分と 6 欲求を追加。`drivesoid` は一切不使用。 |
| **M4 独立意見と改訂履歴** | `Predictions.java`（不変 `REVISED` 履歴パターン）, `Bond.java` | `Opinions.java`（`stance`, `confidence`, `basis`, `evidenceIds`, 不変履歴, 反同調・反逆張りゲート） | `Store` / `CompanionData`（既存バックアップ対象に含める） | `Predictions.java` 自体は変更せず、ユーザー発言由来（`user_claim_only`）での符号反転禁止ルールを独立クラスで実装。 |
| **M5 自律的な関心・目的** | `CharacterProfile.java`（`ITAKO.interests`）, `Bond.java` | `Interests.java`（セッション跨ぎ減衰抑制＋軽量 `AutonomousGoal`） | `Store` / `CompanionData` | 人物タブ「最近興味を持ったこと」に、架空データではなく実観測済みの関心のみを表示可能にする。 |
| **M6 話題生成・連想** | `Prompts.java`, `Commentary.java` | `TopicAssociator.java`（記憶・意見・関心からの grounded 候補生成） | 揮発 | 既存 `Prompts.SCHEMA` に任意フィールド（`inner_thought`, `opinion`）を後方互換で追加。 |
| **M7 話題一時保存・寿命** | — | `TopicBuffer.java`（`STAGED/SURFACED/EXPIRED/DROPPED`、TTL、共鳴再浮上、`defer`/`ack`） | `Store`（セッション跨ぎ許可分のみ、最大 12 件） | `privacy_blocked` / `external_transmission_allowed=false` からの投入を構造的に拒否。 |
| **M8 会話の勢い・収束** | `ContextEngine.java`, `SpeechTiming.java` | `ConversationFlow.java`（勢い減衰、連続未応答指数バックオフ、収束検出、3 キー帰属検査） | 揮発（`banned_keywords` のみ永続） | `speechId` / `roundId` / `lastUserEngagementMs` で `Ai.run` 非同期応答中の割り込み競合を防止。 |
| **M9 行動選択・53 動作** | `CompanionPolicy.java`, `Rules.java`, `BodyMotion.java`, `Expansion.java` | `AntiRepeatCorpus.java`（前景窓 TTL 付き CJK バイグラム BM25） | 揮発（再起動でリセット） | ユーザー禁令（`PASS_USER_DIRECTIVE`）をコーパス書き込み前に必ず評価。 |
| **M10 記憶と内省** | `MemoryRank.java`, `MemoryIndex.java`, `StoryGraph.java`, `Diary.java` | `ReflectionTrigger.java`（累積重要度トリガ＋根拠 ID 検証） | 既存記憶 DB / `CompanionData` | `StoryGraph` の閲覧位置キャップ（ネタバレ防止）と既存記憶の削除・訂正 UI をそのまま継承。 |
| **LLM 通信・キャッシュ** | `Ai.java`, `DeepSeekProtocol.java`, `UsageBudget.java` | —（`STATIC_SYSTEM_PREFIX` 先頭固定によるプレフィックスキャッシュ最適化＋`prompt_cache_hit_tokens` 記録追加） | `UsageBudget`（既存） | 生画像は引き続き DeepSeek へ送らず、既存 `localVisionForDeepSeek` / OCR テキスト経由を維持。 |

---

## 2. 段階的ロールアウト（4 フェーズ）

### Phase A：ゼロリスク・コスト削減＆割り込み防止（LLM 呼び出し構造の最適化）
1. `Prompts.java` のシステムプロンプトを完全固定プレフィックス化し、`DeepSeekProtocol.java` / `UsageBudget.java` で `prompt_cache_hit_tokens` を計測。
2. `AntiRepeatCorpus.java`（FG-TTL BM25）と `ConversationFlow.java`（連続未応答バックオフ・3 キー帰属検査・収束検出）を `CompanionPolicy` に追加。
3. **受け入れ基準**: 既存 JVM テスト全合格、プライバシー保護テスト 0 違反、保護画面・台詞中・収束後の誤発話 0 件、API コスト増なし。

### Phase B：思考と発話の分離＆話題バッファ（M2 + M7）
1. `ThoughtScorer.java`（`think_threshold` / `speak_threshold` 二段階化）と `TopicBuffer.java`（`defer` / `ack` / TTL / 共鳴再浮上）を導入。
2. 割り込み禁止場面（緊迫・台詞中）では発話を抑えて無言の身体動作（`tense`, `emotional_silence`, `curious_lean` 等）を出し、場面が落ち着いた瞬間に `TopicBuffer` から自然に再提起。
3. **受け入れ基準**: `effective_miss_rate` 低下かつ `interruption_rate` 悪化なし。メモリ増加 < 1 MB。

### Phase C：独立意見と改訂履歴＆自律関心（M4 + M5）
1. `Opinions.java` と `Interests.java` を `CompanionData` へ追加（既存の「記憶の削除・訂正・バックアップ」に自動連動）。
2. **設定項目の増加ゼロ**: 通常設定画面（4 セクション 17 項目）には新しい技術スイッチを増やさず、既存の反応プリセット（静かに / ほどよく / にぎやかに）へ内部閾値を自動マッピング。
3. 人物タブ・思い出タブへの表示は、実観測済みの関心・意見履歴のみに限定し、数値スコアは出さない。

### Phase D：根拠付き内省＆実機 A/B 検証（M10 + 実機確認）
1. `ReflectionTrigger.java` を追加（重要度累積時のみ・充電中またはセッション終了後の低負荷タイミングで `deepseek-flash` を呼び出し、1 日あたりの最大内省回数を `UsageBudget` で制限）。
2. Motorola edge 40（Android 15）で以下を実機計測：
   - 上書きインストール後の既存記憶・日記・設定・同意状態の維持
   - PSS メモリ・電池消費・発熱（非表示時・画面消灯時の停止確認）
   - 実際の 1〜2 週間の共同体験（動画・ゲーム・読書・勉強）での人間評価

---

## 3. プライバシー・安全性・性能のハード制約
- **設定移行の安全側倒し**: 旧版で「観察オフ」「クラウド送信オフ」の利用者はアップグレード後も必ずオフのまま維持。
- **オフライン完全動作**: ローカル LLM / モック利用時は `ReflectionTrigger` や外部送信を無効化し、M1〜M9 のローカル判定・身体動作のみで完結。
- **端末内メモリ上限**: `TopicBuffer <= 12 件`、`Opinions <= 200 件`、`Interests <= 100 件`、`AntiRepeatCorpus <= 80 件`、`ThoughtScorer` 私的ログ `<= 50 件`（合計メモリ < 200 KB）。
- **Kiro 並行開発との分離**: すべての新規ロジックは `dev.muse.plus` 内の小規模・単一責務・純 Java クラスとして追加し、`LifeHost` / `CompanionData` / `StoryGraph` / `Predictions` の既存公開 API シグネチャを変更しない。
