# Phase 10 人格・会話ガード統合レポート

対象研究: `Engawa-personality-lab`（参照 SHA `251edd1a928942f6fff548b300bd763f3b97bfb3`、全体マージせず
候補モジュールとプロンプト資産を手動移植）。統合 commit: `f83b8e0`（初期統合）、`c86d4e2` / `8363880` /
`10dacab`（E2E・CI 修正）。

## 1. 統合方針

- 研究の会話ガード候補（3 クラス）とプロンプト資産（8 モジュール + 7 スキーマ）を Android 本体へ移植し、
  **実行時の v3 自律エンジンに接続**した（既定 ON）。ただし `AutonomyEngine` を直接生成するパリティ試験
  （`AutonomyParityTest` 等）では `personalityLayer` が未設定のままなので、v3 研究パリティ（1,676 ティック
  フィクスチャ）はビット単位で不変。
- 予算・保留キュー・プロンプトの各機能は個別設定で無効化可能:
  `personalityLabBudgets`（既定 true）、`personalityLabPendingQueue`（既定 true）、
  `personalityLabSilence`（既定 true、上記 2 つを無効化した場合も身体表現フォールバックを有効にする）、
  `personalityLabPrompts`（既定 true）、`personalityLabChatGuard`（既定 true）。
- 研究のプロンプトとスキーマはアセットへ同梱し、ネットワーク経由の取得は行わない。

## 2. 構成要素

### 2.1 移植クラス（3 候補）

| クラス | 役割 |
|---|---|
| `ConversationGuard` | 定型称賛（`GENERIC_PRAISE`）、依存・執着表現（`DEPENDENCY_HARD`/`SOFT`）、反復（8 文字 opening・正規化 Jaccard）、質問・称賛の予算（`Budgets`: 質問間隔 240 秒・600 秒窓、称賛間隔 300 秒、未回答上限、ユーザーターン後 1 回）を判定。 |
| `PendingSpeechQueue` | 保留発話（意図別 TTL、同一シーン条件、優先度、称賛は保留しない、ユーザーターン・シーン変化・作品削除・禁止語・感情条件で失効/破棄、発話済み管理）。 |
| `StanceLedger` | 根拠に基づく立場・意見の台帳。圧力で安易に変えない改訂履歴と確信度、意見の再改訂を管理（既存 `AutonomyOpinion` と重複させない）。 |

### 2.2 `PersonalityLayer`（実行時ガード層）

- `AutonomyEngine` に `personalityLayer(PersonalityLayer)` で任意接続。`null` のとき従来の v3 経路と同一。
- 各ティックで `onTick()`: 作品・活動・結果・シーンカット変化で `sceneVersion` を進め、ユーザーターンで
  質問予算と保留キューを更新、保留発話の TTL/禁止語/シーン失効を剪定。
- 発話候補に対し `suppressionReason()` を評価:
  依存表現 → `PERSONALITY_DEPENDENCY`、定型接頭辞「さっき気になっていたのですが、」→
  `PERSONALITY_TEMPLATE_PREFIX`、質問予算 → `PERSONALITY_QUESTION_BUDGET`、定型称賛 →
  `PERSONALITY_EMPTY_PRAISE`、反復 → `PERSONALITY_REPEAT`。
- 発話を抑制しても身体・表情は維持: `suppressSelection()` が `AutonomyActions.silentGesture()` で
  身体アニメーションを選び、`BODY_GESTURE` または `SILENCE`（salience ≥ 0.25 なら `curious_lean`）を返す。
- 保留発話: `holdDeferred()` / `nextPending()` / `markPendingSpoken()`。ユーザーターン・シーン変化・
  作品削除（`forgetWork`）・削除テキスト関連（`pending.purgeRelated`）で破棄。
- チャットガード `guardChatAnswer()`: 定型接頭辞を除去し、強い依存表現を健全な友人関係の返答へ置換。

### 2.3 プロンプト・ライブラリ（アセット同梱）

- `assets/personality/prompts/`: `base_persona.json`, `chat.json`, `co_viewing.json`, `game.json`,
  `memory_update.json`, `prediction_revision.json`, `reading.json`, `study.json`（8 モジュール）。
- `assets/personality/schemas/`: `chat_response.schema.json`, `co_viewing_response.schema.json`,
  `game_response.schema.json`, `memory_update_response.schema.json`,
  `prediction_revision_response.schema.json`, `reading_response.schema.json`, `study_response.schema.json`（7 スキーマ）。
- `PersonalityPromptAssembler`: 基本人格 `base_persona` を常に先頭（バイト 0）に置き、モード別ルールを後段に
  連結してプロバイダーのプレフィックスキャッシュを安定させる。`chatSystem()`（チャット用プレーンテキスト出力）、
  `thinkSystem()`（v3 の think 用）、`system()`、`maxTokens()`、`modeForTask()` を提供。
- 接続:
  - `Ai.java`: 自律 `think`/`reflect` のシステムプロンプトを `PersonalityPromptAssembler.thinkSystem()` 経由に
    （`personalityLabPrompts=false` なら従来 `AutonomyPersona.prefix`）。非自律の `chat` は
    `chatSystem()` + 端末操作/画面参照の可否注記 + `maxTokens("chat")`。チャットはプレーンテキストのまま。
  - `AutonomyHost`: 実行時エンジン生成後に `new PersonalityLayer(budgets, pending)` を接続
    （両方 false でも `personalityLabSilence` 既定 true なら `PersonalityLayer(false,false)` を付け、身体フォールバックだけを有効化）。
  - `ChatPanel`: 応答に `guardChatAnswer()`（`personalityLabChatGuard` 既定 true）、会話文脈に
    `CompanionMemory.relationshipSummary()` を追加。

## 3. テストと検証結果

- `PersonalityGuardTest` 7 件:
  - 質問・称賛・依存・類似度の判定、予算（質問/称賛/反復）、保留キュー（TTL・ユーザーターン・シーン・禁止語）、
    `StanceLedger` の圧力耐性と改訂履歴、抑制時の身体反応維持、チャットガード、
    v3 エンジンに `PersonalityLayer` を接続したときの発話抑制＋身体維持。
- `Phase10PersonalityDeviceTest`（Android 15 エミュレーター）: プロンプトライブラリが
  `base_persona` を先頭にモード別モジュールを組み立てること、アセットとスキーマの読み込み・最大トークン等を確認（成功）。
- `Phase10LongHorizonTest.virtual30DaysMemoryTimelineAndPersonalityStayBounded`（仮想 30 日）:
  - 30 日 × 1 分ごと（43,200 回）の発話候補で、質問は 4,320 回だけ許可（600 秒間隔・窓制約どおり）、
    称賛は 8,640 回だけ許可（300 秒間隔どおり）。許可された質問同士の間隔はすべて ≥ 600 秒、
    称賛はすべて ≥ 300 秒。
  - 依存表現・定型接頭辞は常時抑止、予算内の定型称賛は `PERSONALITY_EMPTY_PRAISE`、チャットガードは
    定型接頭辞を除去。
- `Phase10E2ETest`（E2E-012）: lively 時も利用者発話中はバブルを保留することを確認。
- 全 JVM テスト 471 件成功（失敗 0）。`AutonomyParityTest` を含むパリティ試験はすべて成功（層未接続時に不変）。
- `Phase10EndToEndTrialDeviceTest`（実時間 15/31/61 分）では実行時と同じ `PersonalityLayer(true, true)` を
  エンジンへ接続して連続運転（結果は `END_TO_END_TEST_REPORT.md`）。

## 4. 未検証・残課題

- **実 LLM での発話品質・抑止効果は未検証。** 実 DeepSeek API は費用 $0 のため呼び出しておりません。
  プロンプトライブラリの効果（口調・反復抑制・依存回避・質問予算）は、オフライン計数モデル＋
  スタブ／単体テスト／仮想時間試験の範囲での確認に留まる。研究ラボの固定候補による代理評価は品質ラボ側の
  結果を参照。
- **実機未検証:** 実機での長時間会話、ユーザーごとの発話頻度への体感、保留発話のタイミング、
  プロンプトキャッシュの実際のヒット率（プロバイダー側）は未測定。
- **パリティ:** `AutonomyEngine` 直接利用のパリティは不変だが、実行時（`AutonomyHost`）は層が接続されるため
  研究 v3 の生の出力とは意図的に異なる。研究の数値（発話頻度・予算）は参考値であり、実機での
  会話満足度・過剰抑制は独立評価が必要。
