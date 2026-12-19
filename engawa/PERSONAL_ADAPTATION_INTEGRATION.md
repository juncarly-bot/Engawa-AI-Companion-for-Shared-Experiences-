# Phase 12 個人適応システム統合レポート

- **対象ブランチ:** `feature/phase12-personal-companion`（基点 `1c91ef1b55f419402c7b66565f73e26776ba2bbd` = Phase 11 最終）
- **研究参照:** `origin/research/cognitive-intelligence-lab` = `6b18f76188d28f4b48adbb2d1f74da5944669165` の `PERSONAL_ADAPTATION_REPORT.md` および `java/src/dev/engawa/cognitive/adapt/PersonalAdaptation.java`
- **関連研究確認:** `origin/research/continuous-independent-audit` = `b8cc166039ad47b6fe6458f94884865e051bd12f`、`origin/research/active-perception-stage8` = `89138cc20f46084bb87378edcc73862773f64f8c` を 2026-12-19 に再確認。Stage 9 の研究成果物・ブランチは現時点で存在しない。
- **状態:** オプトイン実装・永続化・削除整合性・UI・JVM テスト・Android 15 エミュレーター実 SQLite テストまで完了。実機（Motorola edge 40）および実 DeepSeek API での個人適応品質は未検証。

## 1. 採用方針と根拠

`cognitive-intelligence-lab` の 8 戦略比較のうち、**`PersonalAdaptation.EmaStrategy(0.25, 0.20)` + `Controller`** を採用した。研究結果（合成ユーザー・合成インタラクション）では、EMA は静的信号で coverage .9856・answered accuracy 1.000、365 日ドリフト（day 90 / 240 に嗜好変化、明示訂正なし）で **遅延精度 1.000・平均回復 8.0 日** と最速だった。忘却機構のない多数決・Bayesian・bandit 系は旧嗜好に固定されるか回復が 60〜81 日だった。

採用したのは統計ライブラリ本体と `Controller` の安全契約のみで、研究全体の置換は行っていない。

- `PersonalAdaptation.java`（44,419 bytes）をそのまま `engawa/app/src/main/java/dev/engawa/cognitive/adapt/PersonalAdaptation.java` へコピー。
- `PersonalAdaptationPort` に `allowDuringFocus(String intent, double focus)` を追加し、既存の `timingScale` / `priorityWeight` / `allowSpontaneous` / `toneHint` / `version` / `NEUTRAL` と合わせて `AdaptiveProfile` が実装。
- `Controller` が保証する契約をアプリ側でも維持:
  - **明示設定が常に優先**（`setExplicit` / 訂正 / `clearExplicit` で自動学習へ復帰）
  - **沈黙・無反応は証拠にしない**（パーサと `observeSignal` の双方で `silence` / `nonresponse` / `ignore` / `no_response` を無視）
  - **未知の好みは断定しない**（EMA の最小スコア .20 未満は棄権し、UI でも未設定として表示）
  - pause 中は観測を無視、削除した値は hidden として再学習・再出現を防止
  - 観測履歴は最大 300 件で有界、状態は `Retention` に従い端末内へ保存

研究レポートの未課題（実ユーザー評価、ハイパーパラメータ自動選択、戦略状態の再起動永続化）のうち、再起動永続化は本 Phase で `AdaptiveProfile` の JSON 永続化として実装した。実ユーザー評価はプライバシー方針により実施せず、合成・仮想・エミュレーター評価のみである。

## 2. アプリ側アーキテクチャ

### 2.1 `AdaptiveProfile`（新規）

`engawa/app/src/main/java/dev/muse/plus/AdaptiveProfile.java`。`PersonalAdaptationPort` を実装するオプトインの個人適応プロファイル。

- **保存先:** `Store.adaptation()` が `NarrativeMemory.Persistence` のキー `adaptation:v1` に JSON 保存。有効化フラグは `SharedPreferences` の `adaptationEnabled`（既定 `false`）。
- **ドメイン:** `conversation_frequency`（話す頻度）、`explanation_detail`（説明の詳しさ）、`focus_interaction`（集中時の接し方）、`topic:<話題>`（好き・苦手）。未知ドメインは `items()` から省略。
- **値:** 頻度 `low/normal/high`、詳しさ `brief/normal/detailed`、集中時 `quiet/brief/normal`、話題 `like/dislike`。
- **根拠（basis）:** 観測時の短いクリップ済みメモ（最大 48 字）と明示/学習の区別を保持。元メッセージ全文は保存しない。
- **ポリシー出力:**
  - `timingScale()`: 低頻度 1.35 / 高頻度 0.85 / それ以外 1.0（既存 `ReflectionTiming` の間隔スケール）
  - `priorityWeight()`: 低頻度 0.95 / 高頻度の観察 1.10
  - `allowSpontaneous()`: 低頻度でも確信度 0.72 以上は許可
  - `allowDuringFocus()`: `quiet` は集中時に常に抑制、`brief` は質問・意見以外を抑制
  - `toneHint()`: 明示設定と信頼できる学習値から短い日本語の接し方ヒントを生成（最大 360 字）
- **無効時:** すべてのポートメソッドが中立値（1.0 / true / ""）を返し、観測・永続化を行わない。
- **ライフサイクル:** `pause` / `resume` / `eraseAll` / `delete(domain, value)` / `clearExplicit` / `forgetText` / `forgetWork` / `onStoreCleared`（`Store.clearEpoch` による古い書き込み拒否）。

### 2.2 `AdaptationSignalParser`（新規）

明示的好み・スタイル指示だけを保守的に抽出する端末内パーサ。正規化（NFKC）後、文単位で判定する。

- 抽出対象: 「〜が好き / 嫌い / 苦手 / 興味がある」「もっと詳しく / 短く / 簡潔に」「静かに見守って / 集中中は声をかけないで」「短く声をかけて」「もっと話して / 控えめに」等の明確な表現。
- 除外対象: 質問（`?` / `？` / 疑問形）、沈黙・相槌（「うん」「なるほど」等）、代名詞・停止語のみの話題、曖昧・推量表現、500 字超、自分自身への追従要求。
- 検出結果は `domain` / `value` / `type`（`correction` または `direct`/`興味`）/ `confidence` / 短い `note` のみ。

### 2.3 実行時接続

| 接続点 | 内容 |
|---|---|
| `Store.adaptation()` | 単一インスタンスを遅延生成。`adaptation:v1` と `adaptationEnabled`、`clearEpoch()`、現在作品名（`workTitle`）を `Env` として提供。 |
| `Store.delete(id)` | 削除行の本文で `adaptation.forgetText(...)` を呼び、その本文に紐づく観測・明示設定・学習値を再計算。加えて `NarrativeMemory.forgetStoredText`（予測の根拠削除）、`WorldModelSession.forgetStoredText`、`AutonomyHost.forgetStoredText`（意見台帳・ledger・興味・goal の削除）を実行。 |
| `Store.deleteWorkEntries(title, workKey)` | `adaptation.forgetWork(title)` で作品名を含む話題・観測・明示設定を削除。加えて世界モデルと保存済み `autonomy:v3` を同期削除。 |
| `Store.clearAll()` | 全 narrative 行・prefs を消去し、`adaptation.onStoreCleared()` で epoch を更新。古いインスタンスからの遅延書き戻しを防止。 |
| `ChatPanel` | ユーザー送信時に `store.adaptation().observeUserMessage(message, now)` を呼ぶ。チャット文脈に `toneHint()` を `[接し方の好み（ユーザー設定・端末内学習）]` として注入。 |
| `AutonomyHost` | `PersonalityLayer.adaptation(store.adaptation())` を接続。思考・反射の判断に既存の `PersonalAdaptationPort` が使われる。 |
| `PersonalityLayer` | `suppressionReason` で `PERSONALITY_FOCUS_QUIET`（集中時の静けさ）を適用。 |
| `MuseOverlay` | `adaptationPort()` を公開し、読書・勉強の集中フォーカス時は `allowDuringFocus(intent, focus)` を尊重して自発反射を抑制。 |
| `MainActivity` 人物タブ | 「あなたに合わせた接し方」カードと `adaptationSettings()` サブ画面。既存タブ構成・設定項目数は増やさない。 |

### 2.4 人物タブ UI

既存の「人物」タブ内にカードを追加し、設定タブには新しい項目を追加しない。

- 初期状態: 「あなたに合わせた接し方」＋「個人適応をオンにする」（オフの間は学習も個別調整も行わない旨を明記）。
- サブ画面（「学習内容を確認・訂正」）:
  - 現在の状態（学習中 / 一時停止中）、「学習を一時停止する / 再開する」、「個人適応をオフにする」、「学習内容をすべて消す」（確認ダイアログ付き）
  - 話す頻度・説明の詳しさ・集中時の接し方の各チップ。タップで明示訂正し、「いま: 簡潔（明示）」のように現在値と出所を表示。明示設定には「明示設定を解除して自動学習に戻す」を表示。
  - 「好き・苦手（根拠つき）」: 学習/明示した話題を最大 8 件表示し、根拠（`basis`）と出所を併記。タップで「好き・興味に訂正 / 苦手・嫌いに訂正 / この好みを忘れる / 閉じる」。
  - 「話題の好みを明示的に追加」: 入力ダイアログから「好き」「苦手」を明示登録。

## 3. プライバシー・削除整合性

- **オプトイン既定 OFF:** 無効時は `observeUserMessage` / `observeSignal` が記録せず、`toneHint()` は空、`timingScale()` は 1.0、`allowSpontaneous` は true、`allowDuringFocus` は true。narrative への書き込みも行わない。
- **沈黙の非学習:** パーサは空・相槌・質問・短文を無視し、`observeSignal` は nonresponse 種別を保存前に拒否する。`AdaptiveProfile` のテストで、無反応のみのドメインが未設定のままであることを確認。
- **明示優先:** いったん学習された値よりも `setExplicit` / 訂正 / UI チップが常に優先。`clearExplicit` 後は自動学習値に戻る。
- **削除:**
  - 単一の学習値削除は hidden に記録され、同じ証拠が再観測されても再出現しない。再起動後も維持される。
  - 作品削除は作品名に紐づく話題・観測・明示設定を削除して再計算する。
  - 単一記憶行の削除は、その本文を根拠・メモに含む観測を削除して再計算する。作品名を含まない一般的な好みは過剰削除しない。
  - 全削除（`clearAll`）は narrative 行と prefs を消去し、`adaptationEnabled` も既定 OFF に戻る。`clearEpoch` ガードで古いインスタンスからの書き戻しを防ぐ。
- **他記憶との関係:** 意見台帳（`AutonomyState` の opinions / active / ledger / interests / goals）と予測（`NarrativeMemory` の `predictions`、`WorldModelSession` の予測・伏線・信念）にも同じ削除フックを接続し、再起動後に削除済み内容が再出現しないことを JVM と Android 実 SQLite の双方で確認した。
- **外部送信なし:** 個人適応の学習・保存・適用はすべて端末内で完結し、モデル API を呼ばない。実 DeepSeek 評価も別プロトコル（`API_EVALUATION_PROTOCOL.md`）で承認前は 0 回。

## 4. 検証結果

### 4.1 JVM

- `PersonalAdaptationPhase12Test` **7 件成功**（オプトイン既定 OFF、明示優先、未知棄権、沈黙除外、EMA 学習、再起動永続化、訂正・hidden・削除・再計算、作品/本文削除、pause/resume、clearAll epoch、観測 300 件上限）。
- `Phase12PersistenceDeletionTest` **4 件成功**（意見台帳の再起動永続化と作品/本文削除、共有記憶・過去予測・未解決疑問の再起動永続化と作品削除、世界モデルの予測・伏線・根拠の永続化と作品削除、`NarrativeMemory.forgetStoredText` による予測根拠削除）。
- `CoViewingQualityPhase12Test`（2 件）、`Phase12CoViewingLongRunTest`（30/60/120 分の 3 件）は `CO_VIEWING_QUALITY_REPORT.md` を参照。
- 既存の `AutonomyParityTest` / `AutonomyStateTest` を含む全 JVM テストの結果は `PHASE12_ANDROID_REPORT.md` に記載。

### 4.2 Android 15 エミュレーター（実 SQLite・実 UI）

`Phase12PersonalCompanionDeviceTest` **3/3 成功**（`emulator-5556`、Android 15 / API 35 / x86_64、`OK (3 tests)`）。

1. `adaptationPersistsAcrossRealRestartAndSupportsCorrectionDeletePauseAndClear`
   - 専用 SQLite DB と `SharedPreferences` を使用。オプトイン OFF の無書き込み、チャット由来の話題学習と根拠、brief 指示、沈黙・質問・nonresponse の非学習、低頻度・集中時明示の併用を確認。
   - Store を閉じて再接続する再起動を 7 回繰り返し、学習値・明示設定・pause・hidden 削除・作品削除・本文削除・eraseAll・clearAll の各状態が再起動後も維持されることを確認。
   - `clearAll` 後は opt-in も既定 OFF に戻り、新 epoch で再び有効化・学習できることを確認。
2. `opinionLedgerWorldModelPredictionsAndNarrativePersistThenPurgeThroughStoreDeletion`
   - 実 SQLite で `autonomy:v3` の意見台帳・ledger、`NarrativeMemory` の予測・共有記憶・未解決疑問/伏線、`world:v1` の予測・伏線を保存し、Store 再起動後も継続することを確認。
   - 作品削除（`NarrativeMemory.deleteWork` + `Store.deleteWorkEntries`）で、削除作品の意見・ledger・予測・世界モデルイベント・想起が消え、別作品（時計台の物語 / トウマ）は残ることを再起動後に確認。
   - 単一記憶行削除（`Store.delete`）で、本文を引用する意見・予測根拠・世界モデル予測が消えることを再起動後に確認。`clearAll` で `autonomy:v3` / `world:v1` / `predictions` / `work:*` が全て消えることを確認。
3. `profileTabAdaptationUiInspectsCorrectsPausesAndTurnsOffWithoutNewSettings`
   - MainActivity を起動し、「人物」タブに既存セクションと「あなたに合わせた接し方」カードが表示されることを確認。
   - 「個人適応をオンにする」→「学習内容を確認・訂正」→ サブ画面の各項目表示 →「簡潔」タップで「いま: 簡潔（明示）」と「明示設定を解除して自動学習に戻す」表示 → 一時停止/再開 → オフで中立表示へ戻ることを確認。
   - 新しい設定タブや設定項目は追加していない。

- 併せて既存の Android 回帰サブセット 7 クラス（`Phase12PersonalCompanionDeviceTest`, `Phase11MemoryStage2DeviceTest`, `Phase10PersonalityDeviceTest`, `Phase10MemoryDeviceTest`, `Phase10LongHorizonDeviceTest`, `ActivityTest`, `StoreTest`）を実行し **18/18 成功**（`Time: 15.046`、`OK (18 tests)`）。

## 5. 制約・未検証

- **実機未検証:** Motorola edge 40 は未接続。実機 SQLite の長期性能、電池・発熱、実マイク/AEC、実再生音、実時間 30/60/120 分は未実施。手順は `PHASE12_DEVICE_TEST_PROCEDURE.md`。
- **実 DeepSeek API 未実行:** 承認前のため有料 API 呼び出しは 0 回・$0。ハーネスはモックで全指標を検証済み（`API_EVALUATION_PROTOCOL.md`）。
- **実ユーザー評価なし:** 研究と同じく合成・仮想データのみ。パーサは保守的で、明示されない暗黙の好みは学習しない。
- **対象ドメイン:** 研究の 8 ドメインすべてではなく、Phase 12 要件の「話す頻度・説明の詳しさ・集中時の接し方・話題の好み」のみ。ユーモア・感情表現などは未接続。
- **Stage 9:** 研究成果物が存在しないため、モデル契約と feature flag（既定 false、fail-closed、既存フォールバック維持）の準備のみ。個人適応や世界モデルの全面置換はしない。
