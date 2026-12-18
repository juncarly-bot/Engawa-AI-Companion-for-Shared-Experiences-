# Android Handoff：Phase 9 への移植計画と実装候補

- **移植先（参照）:** Android Phase 9 `fcdd2f5`（`feature/phase9-cognition`）。本ラボのベースは `4ce1af3` であり、**Android 本体は一切変更していません**。
- **移植候補コード:** [android_candidate/](android_candidate/)（純 Java 17、`dev.muse.plus`、外部依存なし）
- **研究実装:** [SIMULATOR/](SIMULATOR/)、[PROMPT_LIBRARY/](PROMPT_LIBRARY/)、[PERSONALITY_STATE_SCHEMA.json](PERSONALITY_STATE_SCHEMA.json)
- **有料 API:** 本ラボ・移植候補とも 0 回。実機・実 API 検証は次工程。

---

## 1. 移植の基本方針

1. **既存の強い部品を置き換えず、接続を足す。** `PredictionJudge` の端末判定、`CoViewingDirector` の割り込み・反復、`AutonomyActions` の安全ゲート、`AutonomyEmotion`、`ApiCostGate` / `UsageBudget` / `CloudConsent`、53 アニメーションは維持します。
2. **機能フラグ＋シャドー評価から始める。** フラグ OFF では既存の 1,676 tick パリティと全既存テストが完全に不変。ON で新方式の文脈・保留・予算・台帳接続を有効化します。
3. **Durable な変更は 1 つずつ。** ①プロンプト分離とコンパクト文脈 → ②チャットへの台帳・来歴接続 → ③来歴付き記憶と訂正 → ④保留キュー → ⑤予算・反復・長沈黙 → ⑥評価・実機検証。
4. **オフライン・端末優先。** すべての会話判断は端末で完結可能。モデル呼び出しは既存の同意・予算・コストゲート経由のみ。
5. **プライバシー・保持ポリシー維持。** 生画面テキスト・秘密・認証情報を新ストアに保存しない。`Retention` と作品削除連鎖に新ストアも従わせる。

### 1.1 機能フラグ案

| フラグ | 既定 | 効果 |
|---|---|---|
| `personalityLabPrompts` | OFF | 新プロンプトライブラリ（base＋mode、コンパクト文脈）を v3 think / chat に使用。OFF は既存プロンプト |
| `personalityLabLedgerContext` | OFF | アクティブ評価・根拠・来歴付き記憶・予測・疑問をチャット返答と think の文脈に含める |
| `personalityLabScopedMemory` | OFF | 来歴 `scope`、`ref_phrases`、訂正 `supersede`、自発言及クールダウンを有効化 |
| `personalityLabPendingQueue` | OFF | 自発候補を `PendingSpeechQueue` で保留・期限管理（旧 topic buffer の自発再浮上を停止） |
| `personalityLabBudgets` | OFF | `ConversationGuard.Budgets` の質問・称賛・反復・汎用称賛抑止を有効化 |
| `personalityLabSilence` | OFF | 長い沈黙の低圧再交流（55/140/260 秒、否定的文脈・distress・未応答 2 で停止） |
| `personalityLabChatGuard` | OFF | 返答の stance メタ／依存表現／スコープを端末側で検査し、不一致時に再生成または修飾 |

- 既定 OFF のまま CI で全既存テスト＋パリティを実行し、ON 用の新規テストを別スイートで追加。
- フラグ ON の組み合わせは `personalityLabPrompts` → `...LedgerContext` → `...PendingQueue` → `...Budgets` → `...ScopedMemory` → `...ChatGuard` → `...Silence` の順に段階展開。

---

## 2. 既存クラスと新方式の対応表（Phase 9 `fcdd2f5`）

| 領域 | 既存 Phase 9 | 制約・課題 | 新方式／候補 | 統合方針 |
|---|---|---|---|---|
| システムプロンプト（think） | `Ai.java:146-148` + `AutonomyPersona.prefix` + `THOUGHT_SCHEMA` | 全活動共通・長い・興味固定 | `PROMPT_LIBRARY` `base_persona` + モード（共同鑑賞/ゲーム/読書/勉強/雑談等）＋短い出力契約 | `PersonalityPromptAssembler.java`（候補アセンブラの移植）を `Ai.online` から呼ぶ。`base_persona` をバイト 0 に固定しキャッシュ維持。モードは `request.purpose` または activity から決定 |
| 反省プロンプト | `REFLECTION_SCHEMA` | 768 tokens、汎用 | `memory_update`（ops・scope・最大 4 件） | reflect 呼び出しをフラグ ON で `memory_update` に差し替え。出力 ops を検証してから適用 |
| 予測プロンプト | `Prompts.PREDICT` を think に追記（`NarrativeLink.prompt`） | 専用モジュールなし、改訂 basis が任意 | `prediction_revision` モジュール | think と別呼び出しにするか、activity が物語・ゲームで予測機会がある時だけ専門モジュールを呼ぶ。cost gate と相談 |
| 旧観察プロンプト | `Prompts.LIVELY/CALM/SCHEMA` + `MuseOverlay` viewing | v3 と二重系統 | `co_viewing` 等 | legacy companion 経路のみ存続。標準 v3 経路は新モジュールへ。二重化しない |
| チャット返答 | `Ai.system("chat")`（`Ai.java:310-313`） | 台帳・来歴・予測が届かない | `chat` モジュール＋コンパクト文脈（`op[]`, `mem[]`, `pred[]`, `q`） | `MuseOverlay` の chat リクエスト構築時に `PersonalityContextBuilder` で JSON 文脈を渡す。既存の `external_screen_data` / `context_data` を置き換えるか併記 |
| 意見台帳 | `AutonomyOpinion`（M4、topic_key ベース） | 台帳は強いがチャット非接続 | `StanceLedger`（7 カテゴリ、改訂連鎖、圧力非証拠） | **二重台帳を避ける。** まず `AutonomyOpinion` を拡張し、`topic_key` に `category:subject` 規約を導入して既存台帳をそのままチャット文脈へ公開。新規カテゴリが必要な場合のみ `StanceLedger` を併用し、`AutonomyState` の保存対象を一本化 |
| 記憶（エンジン） | `AutonomyMemory`（M10、1200 上限、反省、想起） | `scope`・`ref_phrases`・自発言及クールダウン・自動訂正なし | `MemoryRecord` / `MemoryStore`（scope、supersede、mention cooldown） | `AutonomyTypes.MemoryNode` に `scope`・`refPhrases`・`lastMentionKind` を追加（`AutonomyState.VERSION` を 2 に上げ、v1 から移行）。または別ストア `RelationshipMemoryStore` を新設し、既存想起と重複しないよう ID 空間を分ける。**推奨: 既存 `MemoryNode` 拡張＋`scope` 既定値 `shared_session` の移行** |
| 記憶（物語・事実） | `NarrativeMemory` / `StoryGraph` / `Predictions` | 作品事実・予測は強い。ユーザー現実・伝聞と分離 | `fictional_world` / `open_questions` / `prediction_result` 記憶 | `StoryGraph` は作品スコープのまま維持。予測結果と疑問解決を `AutonomyMemory` / 新ストアにも `prediction_result` / 解決済みとして記録し、後日の想起に使う |
| 記憶アーカイブ・UI 削除 | `MemoryArchive.correct/invalidate`、Store 記憶 UI | チャット訂正と未接続 | `memories.correct()` の supersede 連鎖 | `MemoryArchive.correct` と `AutonomyMemory.supersede` を共通の `MemoryCorrectionService` で呼ぶ。作品削除は `forgetWork` と `MemoryArchive` 削除に新ストアを追加 |
| 会話弧 | `AutonomyConversation` | 基本は良好 | closure/momentum/unanswered/afterglow | **既存を維持。** user turn で `PendingSpeechQueue.clearOnUserTurn()` を呼ぶだけ |
| 話題バッファ | `AutonomyTopicBuffer` | 固定接頭辞、一律 TTL、ユーザーターン非クリア | `PendingSpeechQueue`（意図別 TTL、scene/tone/work/activity 無効化、接頭辞なし） | フラグ ON では自発候補のみ `PendingSpeechQueue` を使用し、`AutonomyTopicBuffer` の自発再浮上を停止。M10 記憶用の保持とは混同しない |
| 行動選択 | `AutonomyActions.select` / `AntiRepeat` | 反復抑止は強い。質問・称賛予算なし | `ConversationGuard.Budgets` | `select` の cooldown/閾値の前後で `Budgets` を参照。generic praise 候補・質問予算違反は `SILENCE`/`DEFER`。既存 `CoViewingDirector` は維持 |
| タイミング遮断 | `CoViewingDirector.review`、`AutonomyActions` | 強い（`tense` で outcome のみ通す等の細差） | 新ゲート（tense は outcome も保留） | フラグ ON では `tense` 中の自発音声を critical 含め保留。既存パリティは OFF で維持 |
| 長い沈黙 | `AutonomyActions.expressions` の `BORED_SHIFT`（身体のみ） | 低圧な音声再交流なし | 新 `silence_draft` 相当の候補生成＋ゲート | `AutonomyHost` の tick / idle 経路で、フラグ ON 時のみ低圧候補を 1 回生成。API を増やさない端末内テンプレートまたは既存 think の予算内。55/140/260 秒は設定可能に |
| 予測・疑問 | `Predictions`, `PredictionJudge`, `NarrativeLink` | 改訂 basis 明示・解決疑問の参照が弱い | `prediction_revision` モジュール | 既存判定は不変。compact ctx に `open_questions`, `last_settled_prediction`, `last_resolved_question` を追加。改訂発話に basis 必須の後検査 |
| 感情 | `AutonomyEmotion`, `Mood`, `EmotionContinuity` | 強い | L6/L7/L8 の機能値 | 既存を維持。affect/mood はプロンプトの口調・意欲に使い、事実・評価を変えない原則を守る |
| コスト・同意 | `ApiCostGate`, `UsageBudget`, `CallBudget`, `CloudConsent`, `ApiUsage` | 強い | モード別 `max_tokens`、短い文脈 | 既存予算ゲートを必ず通す。新プロンプトは入力・出力上限を下げるが、実測ログで検証するまで費用削減を主張しない |
| アニメーション | 53 エントリ、`MascotTrack` | 新規素材不要 | `animation_hint` は既存 ID のみ許可 | 候補出力の `anim` は既存 `ALL_ANIMATIONS` で検証。身体のみフォールバックは既存 `CoViewingDirector.bodyAnimation` |

---

## 3. 状態・永続化・スキーマ

### 3.1 保存先案

- 既存 `Store.narrative().write("autonomy:v3", ...)` と別に、`personality:v1` 行を追加、または `AutonomyState` を VERSION 2 に拡張。
- **推奨（段階移行）:** 最初は別行 `personality:v1` に新規状態（スキーマ準拠）を保存し、既存 `autonomy:v3` のパリティを汚さない。統合後半で `AutonomyState` に取り込む。
- `PERSONALITY_STATE_SCHEMA.json` の必須トップレベル: `schema_version, character, constitution, mood, affect, impulse, relationship, evaluations, memories, predictions, open_questions, pending_speech, conversation, limits, privacy, diagnostics, provenance`。
- 既存ストアとの対応:
  - `character` / `constitution` は `CharacterProfile` と憲法定数から生成。
  - `mood` / `affect` / `impulse` は `AutonomyEmotion` / `Mood` / 新規は短命。
  - `relationship` は `Bond` の共有セッション数・初回日数から集計（依存スコアは持たない）。
  - `evaluations` は `AutonomyOpinion` のレコード（履歴含む）を変換、または `StanceLedger`。
  - `memories` は `AutonomyMemory.MemoryNode`（scope 追加後）＋ `NarrativeMemory` の共有エピソード参照 ID。
  - `predictions` / `open_questions` は `Predictions` と `NarrativeMemory` から射影。
  - `pending_speech` は `PendingSpeechQueue` の永続化（作成・保留・解放・破棄理由）。
  - `conversation` は `AutonomyConversation` の関連フィールド＋予算履歴。
  - `limits` / `privacy` は固定設定。`diagnostics` は `DecisionTrace` と統合（秘密・生画面なし）。

### 3.2 マイグレーションと保持

- 既存 `autonomy:v3` の `MemoryNode` には `scope` がないため、読み込み時に安全な既定値を設定: 画面・作品由来は `fictional_world` または `shared_session`（作品スコープが明確なエピソードのみ）、`chat` 由来は `user_told`、`ai` 由来の `thought/insight` は `ai_inference`。**既存の共有体験を誤って伝聞に変えない**よう、`sessionId` と `work` の有無で判定し、不明は自動昇格せず `user_told` として控えめに移行。
- `PERSONALITY_STATE_SCHEMA.json` の `schema_version` でバージョン管理。未知フィールドは将来拡張のためトップレベルは閉じているが、`diagnostics` 等は自由。
- 作品削除: `AutonomyHost.forgetWork` / `Store` 削除 / `MemoryArchive.invalidate` に加え、新ストアの `memories`（work 一致）、`pending_speech`（work 一致）、`evaluations`（work 一致または根拠が全削除）、`predictions` / `open_questions` を削除。他作品の洞察が混ざった記憶は削除対象作品に紐付けず、`work=""` として残すか削除するか方針を決める（Phase 9 の grounded 原則に合わせ、他作品混在 insight は作品スコープ想起から除外）。
- サイズ: `diagnostics` は直近 N 件に制限。`evaluations` は件数上限・重要度で剪定、`memories` は既存 1200 上限・アーカイブと統合。

### 3.3 永続化のテスト（移植時に必須）

1. 保存→復元後の決定一致（`AutonomyStateTest` 相当）。
2. VERSION 1→2 マイグレーション（scope 既定値、resurrection 防止）。
3. 破損 JSON・部分欠損からの安全な新規開始（fail-closed）。
4. 作品削除連鎖（記憶・評価・保留・予測・疑問・日記・アーカイブ tombstone）。
5. 記憶容量・アーカイブ再水和後の scope 保持と訂正済み除外。

---

## 4. 週別・段階的な統合手順（提案）

### Phase 0：ベースライン固定と候補クラス追加（Android 本体へ小さな追加のみ）

1. `android_candidate/src/dev/muse/plus/` の 3 クラスを Android のソースセットに追加（または研究用モジュールとして別ソースセット）。既存クラスは未変更。
2. 自己テストを JUnit に移植（質問判定・依存表現・予算・保留 TTL・台帳改訂）。`./gradlew --offline :app:testDebugUnitTest` に追加。
3. 既存 `AutonomyParityTest`（1,676 tick）と全 JVM テストが不変で合格することを確認。
4. 新規 CI ジョブで本ラボ Python テスト・シミュレーター・プロンプト検証を実行（Android ジョブとは分離）。

### Phase 1：プロンプト分離とコンパクト文脈（フラグ `personalityLabPrompts`）

1. `PROMPT_LIBRARY/modules/*.json` を `engawa/app/src/main/assets/personality/prompts/` に同梱するか、Java 定数へ変換。`assemble_prompt.py` のロジックを `PersonalityPromptAssembler` に移植（プレースホルダ・バイト 0 base・モード決定・コンパクト JSON）。
2. `Ai.online` の autonomy 分岐で、フラグ ON 時は `PersonalityPromptAssembler.system(mode)` を使用。`max_tokens` はモード設定（co_viewing 200 等）を `DeepSeekProtocol.request` 後に上書き。既存プレフィックスキャッシュのため base は毎回同一バイト列。
3. `AutonomyPersona.prefix` の `SEED_INTERESTS` 固定を、`CharacterProfile.configured(store).interests()` を反映するよう修正（フラグ ON 時）。
4. `PersonalityContextBuilder` を追加: `AutonomyEngine` の ctx からコンパクトなキー（`act`, `obs`, `cue`, `mem`, `op`, `pred`, `q`, `last` 等）へ変換。既存 ctx はフラグ OFF 用に残す。
5. receive 側で JSON パース失敗・未知 `ch`・空テキストを安全にフォールバック。
6. テスト: プロンプト組み立ての単体テスト（並列・キャッシュ安定・カスタム人格・絵文字なし）、既存パリティ OFF 維持、モード別 max_tokens。実機なしで JVM 検証可能。
7. 実 API 検証は承認済み予算で別途。本ラボは 0 回。

### Phase 2：チャットへの台帳・来歴・予測文脈の接続（フラグ `personalityLabLedgerContext`）

1. `MuseOverlay` の chat リクエスト構築箇所（`context_data` を作る付近）に `PersonalityContextBuilder.chatContext(store, engine, userText, activity, work)` を追加。
   - `op[]`: `AutonomyOpinion.activeList()` から関連上位 3 件（subject/stance/confidence/basis）。
   - `mem[]`: 来歴付き記憶上位 3 件（ID/scope/短縮本文/古さ/重要度）。`scope` 未導入の間は `chat` 由来を `user_told`、画面由来を `shared` として暫定ラベルを付与しない（**推測ラベルを付けるより scope 導入を先に**）。
   - `pred[]` / `q`: `Predictions` の未決と `NarrativeMemory` の未解決疑問（短縮）。
2. `Ai.system("chat")` をフラグ ON 時 `base_persona + chat` モジュールに置換（もしくは既存 chat 規則に同等の反迎合・訂正・境界文を追記）。**実装順序としては Phase 2 の前に Phase 3 の scope を入れる方が安全**（来歴のない記憶をチャットに出すと混同リスクが残るため、推奨順: Phase 1 → Phase 3 → Phase 2）。
3. `chat` 出力は既存のストリーム平文を維持する場合、stance メタ検査はできない。代替として:
   - (a) フラグ ON の意見関連ターンだけ JSON レスポンス（`chat_response`）を要求し、端末でテキスト抽出＋stance/refs/禁止表現を検査。
   - (b) 平文のままなら、簡易ヒューリスティック（依存表現・スコープ明白な誤り・「一緒に見た」主張に該当記憶 ID がない場合）で再生成/抑止。
   - 推奨は (a) の意見・対立・訂正・境界ターン限定。UX 遅延と JSON 失敗率を実測してから全ターン化。
4. シャドー評価: フラグ ON でも実際の返答は旧のまま、ログに新方式の検査結果だけ記録するモードで、端末上・保存済みログ・実 API 承認後に比較。
5. 受け入れ基準: 既存テスト全合格、JSON 失敗時フォールバック、レイテンシ増が許容内、同意・予算ログ不変、返答からの個人情報漏洩なし。

### Phase 3：来歴付き記憶と訂正（フラグ `personalityLabScopedMemory`）

1. `AutonomyTypes.MemoryNode` に `scope`（default `user_told` 等の移行規則は §3.2）、`refPhrases`、`mentionCooldown` 関連フィールドを追加。`AutonomyState.VERSION=2`、読み込み時移行、保存テスト。
2. `AutonomyMemory.add/retrieve` を scope 対応にし、想起 ctx に `src`（来歴ラベル）を含める。`MemoryStore` の `can_proactive_mention` と同等のクールダウン（7 日）を追加。
3. 想起の表現はプロンプト側でスコープ別テンプレートを与え、返答・自発の両方で「一緒に見た時は」「前に話してくれた時は」「あなたが話していたのは」「作品の中では」「推測では」を誘導。端末検査は返答の `refs` とスコープの整合を確認。
4. 訂正:
   - チャット入力から明示的訂正シグナル＋対象候補を端末で検出（最初はユーザー確認 UI を挟む: 「『ミナ』を『ユイ』に覚え直しますか？」）。自動適用はフラグで段階化。
   - 呼び出し先は `MemoryArchive.correct`（既存 UI 記憶）と `AutonomyMemory.supersede`（エンジン記憶）、`NarrativeMemory` の対象（作品事実）を共通サービスで同期。
   - 旧レコードは `superseded` / tombstone、反省・要約・再水和から復活しないテストを追加。
   - 誤訂正対策として、明示訂正でも確信度・確認・撤回・再訂正を記録できるようにする。
5. 予測結果・疑問解決の保存もこの層で行う（`prediction_result` 記憶、`resolvedQuestion`）。
6. テスト: 本ラボ `UC-*` 相当の JVM シナリオ、縦断相当の再起動込みテスト、作品削除連鎖、tombstone 復活防止。

### Phase 4：保留キュー（フラグ `personalityLabPendingQueue`）

1. `AutonomyHost` / `AutonomyEngine` の自発候補について、フラグ ON 時は `AutonomyTopicBuffer` の代わりに `PendingSpeechQueue` を使用。
2. 候補生成時に意図・優先度・TTL・`requiresSameScene`・`invalidIfSad` を付与。意図は `co_viewing` 出力の `intent` をマップ（`question`, `impression`, `empathy`, `prediction`, `revision` 等）。未知 intent は 55 秒既定。
3. ゲートで defer になった候補を `offer`。tick で `prune` → `eligible` → 既存ゲート再評価 → 発話なら `markSpoken`。ユーザーターンでは即 `clearOnUserTurn`。
4. `sceneVersion` は `frameHash` / `storyPos` / `StoryGraph` の場面境界から更新。作業・活動・tone（`PerceptionPacket` / `Appraisal`）を `prune` に渡す。
5. 固定接頭辞 `さっき気になっていたのですが、` は新方式経路では使わない。既存 `CoViewingDirector` の反復検査は継続。
6. フラグ OFF では既存 topic buffer がそのまま動く（パリティ不変）。ON/OFF の比較ログをシャドー収集。
7. テスト: TTL、ユーザーターン破棄、scene/work/activity/tone/avoid/quiet/closed、最大 12 件、置換、`markSpoken`、状態保存・復元。

### Phase 5：予算・反復・長い沈黙（フラグ `personalityLabBudgets` / `personalityLabSilence` / `personalityLabChatGuard`）

1. `ConversationGuard.Budgets` を `AutonomyEngine` に組み込み、`autonomy interaction` の user turn / emit で更新。`AutonomyActions.select` で質問予算不可なら `SILENCE`/`DEFER`、generic praise は候補段階で除外、称賛クールダウン。
2. `isQuestion` は「ですの。」「かしら。」を疑問形と誤認しない実装を使用。プロンプトの `intent=="question"` とテキスト判定の両方を検査。
3. 反復は既存 `AntiRepeat` ＋ `CoViewingDirector` を維持しつつ、`choose` 相当の言い換えをプロンプトで誘導（同じ書き出し禁止）。
4. 長い沈黙:
   - 既存の observe/tick に新規スレッドを追加せず、フラグ ON 時のみ idle 経過（前回発話/ユーザー発言から 55/140/260 秒）で `silenceCandidate` を 1 件生成。
   - 既存 API コストを増やさないため、端末内の低圧テンプレートまたは既存 think の予算内。`user_distress` は `AutonomyEmotion.state.userDistress` を利用（既に別枠である設計を活用）。
   - 否定的 cue（loss/tense/sad/moved/angry/scared）・未応答 ≥2・読書/勉強/high focus・quiet/closed では候補を出さない。
   - 2 回目のみ質問予算内で本物の質問を許可。3 回目以降は未応答/間隔に応じ抑制。
   - 実機では「邪魔さ」を計測するため、ON/OFF の trial とユーザー設定（沈黙選好）を用意。
5. チャットガード:
   - 返答の `stance` メタが台帳符号と不一致、依存禁止表現、スコープ違反、空疎称賛のみ、質問禁止予算違反を検出したら、再生成（1 回まで）または安全テンプレートに差し替え。
   - 失敗ログは本文を保存せず、理由コード・件数のみ（既存 `DecisionTrace` / `ApiUsage` と同様のプライバシー配慮）。

### Phase 6：検証・リリース判断

1. JVM: 全既存テスト＋新規単体・シナリオ・状態移行・パリティ OFF。`AutonomyParityTest` はフラグ OFF で完全不変。
2. Android エミュレーター（API 35）: 30 分共同鑑賞 trial を旧 ON/OFF で比較（発話回数、割り込み 0、質問・称賛・反復、クラッシュ、FPS、メモリ、API 0 のオフライン計数モデル）。
3. 承認済み予算での実 DeepSeek 小規模 A/B（まず 30〜60 シナリオ、旧 vs 新プロンプト、実トークン・キャッシュ・JSON 失敗・応答の人手ブラインド評価）。有料 API は本ラボでは 0 のまま。
4. 人間評価 [HUMAN_EVALUATION_PROTOCOL.md](HUMAN_EVALUATION_PROTOCOL.md): モックでなく実モデル出力に対して実施。
5. 実機（Motorola edge 40 等）: 電池・発熱・通知・バックグラウンド・マイク/AEC との整合。特に長沈黙候補のタイミングとユーザー迷惑度。
6. リリース基準（提案）: タイミング安全・集中尊重・ハード依存 0 が旧と同等以上、人間評価で自然さ・邪魔さが悪化しない、訂正・スコープの改善が確認できる、クラッシュ・回帰なし、コストが予算内。未達ならフラグを戻せる状態を維持。

---

## 5. ファイル別の移植マップ（候補）

| 本ラボの成果物 | Android 側の受け皿（提案） | 備考 |
|---|---|---|
| `PERSONALITY_STATE_SCHEMA.json` | `PersonalityState.java`（新規）＋ `assets/personality/personality_state.schema.json` | まず別行 `personality:v1`。`AutonomyState` との変換テスト必須 |
| `PROMPT_LIBRARY/modules/*.json` | `assets/personality/prompts/*.json` ＋ `PersonalityPromptAssembler.java` | テンプレートは assets から読み込み、リリースごとにハッシュ記録 |
| `PROMPT_LIBRARY/schemas/*.json` | `PersonalityOutputSchema`（検証コード） | パースは `AutonomyBridge.parse` 相当を再利用可 |
| `android_candidate/src/.../ConversationGuard.java` | そのまま `dev.muse.plus` へ追加、またはユーティリティ統合 | パッケージ名は Android に合わせ済み |
| `android_candidate/src/.../PendingSpeechQueue.java` | `AutonomyEngine` / `AutonomyActions` から利用 | 状態永続化は `AutonomyState` に追加 |
| `android_candidate/src/.../StanceLedger.java` | `AutonomyOpinion` 拡張と役割分担を決めてから採用 | 二重台帳禁止。既存のベイズ実装・パリティとの整合を優先 |
| `SIMULATOR/baseline_prompts.py` の旧プロンプト | 既存 `AutonomyPersona.java` / `Prompts.java` | 比較用。Android へは持ち込まない |
| `SIMULATOR/scenarios` の考え方 | `engawa/tools/eval` の新シナリオスイート（JSONL） | 既存 `tools/eval/phase8*` は変更しない。新規研究スイートとして追加 |
| `SIMULATOR/longitudinal.py` | JVM 縦断テスト／端末シナリオ | 合成 365 日テストとして移植可能 |
| `PROMPT_LIBRARY/assemble_prompt.py` | 移植元リファレンス | Java 実装と単体テストで同等性を確認 |

---

## 6. 既存のパリティ・テストへの影響と保護

- `AutonomyParityTest`（1,676 tick）: フラグ OFF の既存経路を**1 バイトも変えない**。`AutonomyConfig` に新フィールドを追加する場合も JSON パースの既存キー処理・既知キー拒否に注意（[AutonomyConfig.java:68-93] は未知キーを拒否するため、新設定は別ファイル／別ロードに分離）。
- `AutonomyDeviceParityTest`、`AutonomyBridgeTest`、`CoViewingDirectorTest`、`NarrativeScenarioTest`、`Phase8*`、`Phase9*`: フラグ OFF で不変。ON 用の追加期待値は別テストクラスに分ける。
- 既存 `v3_optimized_config.json` は変更しない。新パラメータ（質問 240 秒・称賛 300 秒・保留 TTL 等）は `assets/personality/lab_config.json` に分離し、`AutonomyConfig` の既存パースを汚さない。
- `ApiCostGate` / `UsageBudget` / `CloudConsent`: 新プロンプトの呼び出しは必ず既存 `Ai.Request` 経由にし、同意・予算・利用ログを迂回しない。`max_tokens` のモード別上書きは `ApiUsage` の記録と整合させる。
- 画像同意: `deepseekImages` / `observeVision` の既存条件を維持。新方式のコンパクト文脈に画像データを独自に含めない。

---

## 7. 未解決の統合課題

1. **チャット返答の JSON 化 vs 平文ストリーム:** UX を保ちつつ stance/refs を検査する方法。意見関連ターン限定 JSON が現実的だが、ストリーミング表示・遅延・失敗率の実測が必要。
2. **`AutonomyOpinion` と `StanceLedger` の一本化:** 既存の topic_key 規約・パリティと 7 カテゴリ・改訂 UI の整合。二重台帳は禁止。
3. **`StoryGraph` の印象と L3 評価の整合:** 同じ人物に対する「物語内の印象（LIKE/TRUST 等）」と「Engawa の暫定評価」をどう同期・分離するか。物語内の人物評価は Engawa 自身の評価と結びつくが、同一データとしない。
4. **訂正の自動検出と誤訂正防御:** 端末検出の精度、確認 UI の負担、悪意・冗談・音声認識誤りへの耐性。
5. **端末内コスト:** 新規クラスは軽量だが、`PendingSpeechQueue`・`StanceLedger` の永続化と `PersonalityPromptAssembler` の JSON 処理をメインスレッドで行わない。既存の `AutonomyHost` ワーカー／`Store` に合わせる。
6. **長沈黙の実機タイミング:** 既存の `BodyPresence`・通知・画面静止バックオフとの相互作用。55 秒は仮値であり、実機 trial で調整。
7. **カスタム人格・多言語:** 新プロンプトの出力例・語尾は既定キャラクター寄り。カスタム人格での検証、英語等の未検証。
8. **プライバシー:** `diagnostics` に残すゲート理由・参照 ID の保存期間と、ユーザーによる削除・エクスポートの整合。

---

## 8. 受け入れチェックリスト（移植担当者向け）

- [ ] フラグ OFF で既存 JVM テスト・`AutonomyParityTest` が全合格。
- [ ] 候補 3 クラスの JUnit テストと自己テストが合格。
- [ ] 新プロンプトのシステムプレフィックスがモード・文脈で不変（ハッシュ一致）、base がバイト 0。
- [ ] `personalityLabPrompts` ON で JSON 失敗・タイムアウト・予算超過時に安全にフォールバック。
- [ ] チャット文脈に秘密・生画面・無関係記憶が混ざらない。`Retention` と同意を尊重。
- [ ] 来歴 `scope` の移行・想起・表現・訂正・削除連鎖・再起動テスト。
- [ ] 保留キューがユーザーターン・場面・tone・TTL で破棄され、固定接頭辞を出さない。
- [ ] 質問・称賛・反復予算が端末側で強制され、テキスト質問判定が「ですの。」を誤認しない。
- [ ] 長沈黙候補が否定的場面・distress・高集中・未応答 2 で停止する。
- [ ] `ApiCostGate` / `UsageBudget` / `CloudConsent` を迂回しない。API 0 のオフラインモードで全機能がクラッシュしない。
- [ ] 30 分エミュレーター trial と実機検証で、割り込み 0・クラッシュ 0・許容できる電池/FPS。
- [ ] 承認済み予算の実 DeepSeek A/B と人手ブラインド評価を実施し、自然さ・邪魔さが悪化していない。
- [ ] ロールバック手順（フラグ OFF、`personality:v1` 行の無視、既存 `autonomy:v3` 無傷）を確認。
