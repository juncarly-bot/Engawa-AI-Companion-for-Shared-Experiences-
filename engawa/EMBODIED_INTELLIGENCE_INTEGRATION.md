# 身体性・非言語知能研究の統合レポート（Phase 12 追加受け入れ）

- **対象研究:** `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-` の `research/embodied-intelligence-lab`、固定コミット **`d186021`**（`Offer single-file preview verified via loopback in Chromium`、親 `67e1322` / `13c70dc`）。研究ブランチ・`main` は変更していない。
- **適用先:** `feature/phase12-personal-companion`（既存 Phase 12 の個人適応・世界モデル・削除整合性・Stage 9 準備を保持したまま追加）。
- **前提検証:** ローカル JVM **109 スイート / 553 テスト成功**（失敗 0・エラー 0・スキップ 0）、`lintDebug` 成功（0 errors / 40 warnings）。
- **Android 15 エミュレーター:** 実 WebP 素材・実 `WebpMascot.draw`・実 `MuseOverlay` サービス経路・実時間 **30 分**トライアルを実施（数値は §6）。**Motorola edge 40 実機は未接続のため未実施**。
- **有料 API:** 0 回・$0。新規ネットワーク送信・権限・課金なし。
- **標準有効化:** **保留**。新方式は既定 OFF（デバッグビルドの開発者設定からのみオプトイン）。既存表現は既定 ON のまま維持。

---

## 1. 研究監査（既存 Android コードとの差分）

`d186021` の以下の必読・設計文書とソースを確認した: `FINAL_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `PERFORMANCE_REPORT.md`, `FAILURE_ANALYSIS.md`, `MODEL_COMPARISON.csv`, `REPRODUCE.md`, `patches/evidence.patch`, `MOTION_SCHEDULER_SPEC.md`, `EMBODIED_BEHAVIOR_MODEL.md`, `EMOTION_MOTION_MAPPING.md`, `SCENARIO_EVALUATION_REPORT.md`, `Scheduler.java`, `Lab.java`, `Replay.java`, `Checks.java`, `scenarios.tsv`, `probes.csv`, `ANIMATION_CATALOG.json`。

- `patches/evidence.patch` は **`BodyPresence.tick` / `BodyReflex.choose` の追加オーバーロードと `BodyEvidenceGate`（30 秒・64 件）だけ**であり、B の競合調停・C/D の系列・注意/余韻/アイドル・RuntimeBudget 統合・発話口形排他・Android 描画配線は含まない（ハンドオフも同旨を明記）。本 Phase では研究の設計を製品向けに独立実装し、パッチの重複防止部品（オーバーロードとゲート）を取り込んだ。
- `BodyMotion` は研究同様に変更せず再利用。新規アニメーション素材・新規 ID は追加せず、研究カタログの 53 一意 ID（`ANIMATION_CATALOG.json` は `sad` 重複を含む 54 行、後勝ちで 53 ID）が `AutonomyPersona.ALL_ANIMATIONS`・`manifest-light.json`・`manifest-expansion.json` と一致することをテストで固定した。
- Phase 12 の既存変更（個人適応 `AdaptiveProfile`、意見台帳削除、世界モデルハイライト、Stage 9 契約、DeepSeek 評価ハーネス）は上書きしていない。研究データ（`scenarios.tsv` / `probes.csv`、合成データ・実ユーザー情報なし）は出典コメント付きでテストリソースへ複製した。

### 研究参考値（`MODEL_COMPARISON.csv` / `SCENARIO_EVALUATION_REPORT.md`）

| 方式 | 一致/56 | 開始 | 同一根拠再開 | 連続再使用 | 口形競合 tick | 逆転 | 500ms 以内 |
|---|---:|---:|---:|---:|---:|---:|---:|
| A 既存部品 | 49 | 71 | 6 | 8 | 156 | 0 | 30/35 |
| B 調停 | 54 | 63 | 0 | 0 | 0 | 0 | 33/35 |
| C 系列 | 54 | 83 | 0 | 0 | 0 | 0 | 30/35 |
| D 統合 | 56 | 93 | 0 | 0 | 0 | 0 | 31/35 |

研究の失敗分析: D は伏線の納得（`realization`）が 4,883ms、警報後の敗北が 2,050ms 遅れ、B は警報後の敗北と連続勝利の 2 件を取りこぼした。ハンドオフは「勝敗を取り違えない・同一イベントを再生しない・口形を守る・停止/削除後に遅延発火しない・重要イベントの初動を B より悪化させない・表現の豊かさと負荷を記録・実機/人間評価まで標準有効化を保留」を求めている。本実装はこの採用条件を製品テストで固定した。

---

## 2. フラグと標準動作

| SharedPreferences キー | 既定 | 意味 |
|---|---|---|
| `bodyLegacyExpression` | **true** | 既存の身体表現（`fastBody` / `presenceTick` / `gesture` / `express`）。ON のままなら従来経路を維持。OFF にすると従来の即時反応・気配を停止（発話・口形・生活動作は維持） |
| `bodyArbitration` | **false** | B 方式（共通イベント ID 重複防止＋優先度/最短保護/割込可否による競合調停）。単一系列は追加しない |
| `bodyHybrid` | **false** | B+D ハイブリッド（B の即時ヘッド＋D の余韻・複合動作・注意/視線・活動別アイドル）。`bodyArbitration` より優先 |

- 3 フラグはデバッグビルド限定の「設定 → 開発者向け設定・デバッグ情報」にだけ表示。通常の設定タブ・設定項目は増やしていない。
- 両新フラグ OFF では `EmbodiedBody` を生成せず、既存コードと同一の動作。新フラグ ON の間は `fastBody` / `presenceTick` / 予測・世界モデル・記憶・決定の身体反応を新エンジンへ集約し、同一イベントの二重再生を防ぐ。
- 実機・人間評価前のため既定有効化はしない。実機 A/B 手順とロールバック基準は `PHASE12_DEVICE_TEST_PROCEDURE.md` §13。

---

## 3. 実装

### 3.1 新規

- `app/src/main/java/dev/muse/plus/EmbodiedBody.java` — 研究設計の純 Java 実装。
  - **カタログ:** 53 ID の `durationMs / interruptible / cooldownMs / emotion` を固定。未知 ID は `invalidId` に数え、描画を要求しない。
  - **イベント:** `Event(atMs, evidenceId, kind, activity, semantic, emotion, side, vertical, thermal, userSpeaking, speaking, powerSave, observed)`。単調時計 `ms`。過去時刻の遅着は現在時刻に丸め、遅延再生しない。`evidenceId` は不透明ハッシュ/予測 ID 等（生テキスト・画面は保持しない）。空 ID は重複ゲート対象外。
  - **B 調停:** 優先度（安全停止・訂正 > 勝敗 90 > 警報/突発 85 > 意味 65 > 系列後続 40 > 台詞 30 > アイドル 10）、カタログの `interruptible`、最短保護 380ms、連続同一 ID のクールダウン（`victory*`/`win` は 9 秒等）、作品活動に応じた読書・勉強の振幅 1/2。
  - **B+D ハイブリッド:** B の即時ヘッドをイベント時刻に開始し、その後に D の後続列を予約する（複合開始待ちで初動を遅らせない）。
    | 入力 | 即時ヘッド（B） | 後続（D の余韻・複合） |
    |---|---|---|
    | 勝利（通常） | `win` | `nod` |
    | 勝利（直前の緊張 > .28） | `win` | `victory_comeback` → `clap` → `nod`（強度 1.32 倍、末尾 0.60 倍） |
    | 伏線・信念更新・予測的中 | `realization` / `nod` | `nod` / `clap` |
    | 予想違い | `surprise` | `head_shake` → `curious_lean` |
    | 悲しみ・敗北・訂正 | `sad` / `lose` | `emotional_silence` |
    | 再会・人物再登場 | `moved` | `nod` |
    | 突発音・緊急（非発話時） | `startled`（または文脈に応じた既存反射） | `scared_watch` |
    - 連勝・連敗のクールダウン中は `victory` → `victory_double_jump` → `clap` → `nod`（敗北は `sad` → `emotional_silence` → `head_shake`）の順に未クールダウンの既存 ID を選び、3 連勝以上でも無反応・逆転表示にしない（研究の 2 連勝プローブ `victory` は維持）。
    - **割込み:** `urgent` / `win` / `loss` / `correct` は最短保護経過後、実行中の系列・非割込みクリップも中断して即時開始できる。`stop` / `correct` は保護時間に関係なく無条件に全解除。中断時は旧キューを破棄し、残像・遅延再生を残さない。表示受理に失敗したヘッドの後続テールは孤立再生しない。
    - **余韻:** 系列終了後 `glowUntil` を最大 9〜11 秒保持し `residual` 0〜0.38 に減衰。`WebpMascot` の加算ゆらぎ（スプライト/口形を変えない）と `MuseOverlay` の表情・判断トレースに反映。
    - **注意・視線チャネル:** `prepare` で 650ms、伏線・予測的中で系列後 1.2 秒、緊迫・フラッシュで 900ms の注意/覗き込み状態（`lookUntil` / `attentionUntil`）を並行保持。`MuseOverlay` が既存 `ViewingPosture.peek` と組合わせる。
    - **発話優先:** `speaking` / `userSpeaking` / 電力抑制中は全身クリップを開始せず、進行中クリップとキューを破棄（`lipProtected` 計数）。発話中の `urgent` は注意/視線のみで口形を置換しない。`tick` は実端末の発話状態・RuntimeBudget と毎フレーム同期する。
    - **RuntimeBudget:** 既存 `RuntimeBudget` をそのまま使用。省電力/低電池 `conserveBattery` または MODERATE 以上で `hot`、SEVERE/画面消灯で `paused`、60 秒回復ホールドを守る。`hot/paused` 中はアイドルも停止。
    - **アイドル:** 確認済み `frequency`（`gestureRate`）で間隔を変化。読書・勉強は `nod`/`book_react`、音楽は `nod`/`head_bob`、悲しみ余韻中は静かに。同一 ID の短期連続を避け、履歴 4 件で有界。
    - **未確認推測:** `observed=false` のイベントは `win/loss/correct/reunion/reveal/right/wrong/checked/sad/urgent/sound` を拒否（`blockedInferred`）。非確証の好奇心（`flash` + `curious_lean` 等）のみ許可。
    - **有界性:** キュー最大 4、クリップ記録最大 4,096、ゲート 64 件/30 秒。
  - **その他 API:** `clearPending()`（記憶削除・プライバシー変更で予約/実行中を破棄）、`resetAll()`（停止・同意撤回・全削除・Epoch 変更）、`snapshot()` / `summary()`（監査文字列。本文なし）。
- `app/src/main/java/dev/muse/plus/BodyEvidenceGate.java` — 研究パッチのゲートを拡張。`markAttempt`（仲裁試行時）と `commit`（**実際の表示受理後**）を分離し、`contains` は両方を 30 秒窓で判定、`acceptedContains` は受理済みのみ。64 件上限、`reset`、`remove`（訂正）、空 ID 対象外。
- テスト: `EmbodiedBodyScenarioTest`（研究 30 場面・56 プローブの B/ハイブリッド比較、追加の即時性/余韻テスト）、`EmbodiedBodySafetyTest`（ゲート、表示拒否、重複、発話/口形、RuntimeBudget、停止/再開/削除/訂正、推論棄却、追加未使用シーン、並行チャネル、緊急割込み、研究パッチ重複防止オーバーロード）、`EmbodiedBodyPerformanceTest`（仮想 24 時間・B/HYBRID 負荷と豊かさ、停止/再開プローブ、アイドル頻度設定）。

### 3.2 変更

- `BodyReflex.java` / `BodyPresence.java` — 研究パッチと同一の `choose(now, in, gate, key)` / `tick(in, result, gate, key)` オーバーロードを追加。既存呼出しは不変。
- `WebpMascot.java` — `setAfterglow(0..1)` を追加し、`draw` で角度・ズームに微小な加算ゆらぎだけを適用（スプライト選択・口形 `talk_small/talk_large` を変更しない）。テスト観測用の最終要求/描画アセットキー・描画回数 getter を追加（描画ロジックは不変）。`update` のコンテンツキーに afterglow を追加。
- `MuseOverlay.java`
  - フラグ評価、`EmbodiedBody` 生成、`Presenter` を実描画へ接続。ネイティブ（WebP）は `MascotTrack.perform`＋`invalidateSelf`、インポート PNG パックは既存 `CharacterPack.animation`＋`GestureAnimation` 経路。`presentEmbodied` は発話中・非表示・操作中・非対話中・非対応 ID を fail-closed で拒否。`cancel` は実トラックを解除。
  - 画面フレーム: `PerceptionRules.Outcome` の **明示的な WIN/LOSS のみ** を使用（気分から勝敗を推測しない）。直前が WIN で LOSS に変わった同一文脈は `correct` として旧表示・感情・クールダウン・ゲートを除去してから敗北を即時表示。シーン/数値変化は `flash`（読書・勉強は `book_react`）。音響カテゴリ・VAD・発話開始は既存 `fastBody` 入力から変換。
  - 世界モデル: `foreshadow_payoff` → `reveal`/`realization`、`issue_resolved`・`belief_revised` → `checked`/`realization`、`contradiction` → `flash`/`debate`。`key_person_reappeared` は `v3StoryNote` の再登場で `reunion`/`moved` を 1 回だけ発行（世界ハイライト側はスキップ）。`prediction_hit/miss` は `reactToPredictions` の端末確定 `Predictions.Result` から `right`/`wrong` を 1 回だけ発行（二重発火なし）。
  - 長期記憶: `maybeSpontaneousMemory` の想起成功で `reunion`/`moved`（証拠は記憶 ID またはハッシュ）。想起文 `sayFromMemory` は `prepare` 注意のみ。
  - 個人適応: `AdaptiveProfile.allowSpontaneous("body", .6)` が偽（明示的な低頻度好み）のときアイドル頻度を 0.35 倍に抑える。イベント反応・余韻・複合動作は減らさない。振幅・表現量は既存 `gestureAmplitude` / `expressionStrength` 設定に従う。
  - 推論の扱い: 世界モデル `deliberation` の非言語ヒントは `observed=false` の `embodiedInferredSemantic` で送り、確定的な勝敗・再会・伏線回収として扱わない。
  - 停止・プライバシー: `resetScene` / `refreshSettings` / `removeSurface` / `render(open)` / `clearAudio` / `memoryDeleted` / `onDestroy`、`store.clearEpoch()` 変更でエンジンとゲート・キューを破棄。`observe` 同意 OFF 中はイベントを受理せず保留を消去。発話開始コールバックと毎ティックで口形優先を同期。`debugReport` に `embodied mode=... active=... starts=...` を追記（本文なし）。
- `MainActivity.java` — 開発者向け設定に 3 フラグを追加（`addToggleDefaultTo` で既定 ON/OFF を正しく表示）。変更時は `refreshObservation` で既存オーバーレイ設定を再読込。
- 既存テスト（隠れた回帰確認）: `BodyPerformanceTest`、`BodyPresenceTest`、`MascotTrackTest`、`ExpansionTest`、`BodyMotionTest`、`Phase12PersonalCompanionDeviceTest`、`OverlayTest` 等を含め全 JVM・端末回帰を再実行。

---

## 4. 研究 30 シナリオ回帰（`EmbodiedBodyScenarioTest`）

研究の `scenarios.tsv` 30 場面（24 秒 × 60Hz、56 期待プローブ）を研究 `Lab.java` と同じ証拠 ID 規則で製品エンジンへ再生した。数値はテスト実行時の出力。

| 方式 | 一致/56 | 開始総数 | 後続複合ビート | 同一証拠再生 | 逆転 | 口形競合 tick | 発話中リーク | 無効 ID | 連続クールダウン反復 | 早期切断 | 最大キュー | 最大ゲート |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 製品 B | **54/56** | 63 | 0 | 0 | **0** | **0** | 0 | 0 | 0 | 2 | 1 | 3 |
| 製品 HYBRID | **56/56** | **91** | **21** | 0 | **0** | **0** | 0 | 0 | 0 | 2 | 4 | 3 |
| （研究参考 B） | 54/56 | 63 | 0 | 0 | 0 | 0 | - | 0 | 0 | 2 | - | - |
| （研究参考 D） | 56/56 | 93 | - | 0 | 0 | 0 | - | 0 | 0 | 2 | - | - |

- B の取りこぼし 2 件は研究 B と同一（警報直後の敗北、連続して別の勝利）。HYBRID は両方を含む 56 件すべてに一致した。
- **重要イベントの初動:** B が一致した重要イベント 15 件すべてで HYBRID の初動遅延 ≤ B（全件 0ms または同値）。研究 D の遅延だった「伏線回収の `realization` 4,883ms」「苦戦後の逆転の勝利ヘッド/`victory_comeback` 633ms」「再会の `moved` 633ms」「警報後の敗北 2,050ms」は、HYBRID では即時ヘッド（`realization` / `win` / `moved` / `lose`）が **0ms** で表示され、その後 D の余韻・複合ビートが続くことを確認した。
- **豊かさ:** HYBRID の開始数 91 は B の 63 より **+44%**、後続複合ビート 21 件（研究 D 93 とほぼ同等の豊かさ）。勝敗逆転・口形消失・重複再生・連続反復・無効 ID はいずれも 0。

### 追加の未使用シーン（`EmbodiedBodySafetyTest` 他）

| シーン | 検証結果 |
|---|---|
| 小さな勝利 | `win` 0ms 即時＋`nod` 余韻。逆転なし。B より豊か |
| 逆転勝利（直前緊張） | `win` 0ms ヘッド＋`victory_comeback`→`clap`→`nod`。初動は B 以下。`victory_comeback`/`clap` を確認 |
| 3 連勝 | 3 回とも勝利系（`win`→`victory`→`victory_double_jump`）で敗北表示 0。3 回目も 0ms。 |
| 敗北・悲しい結末 | `lose`/`sad` 0ms＋`emotional_silence`、勝利系なし、残響 > 0 |
| 再会・伏線回収 | `moved`/`realization` 0ms＋`nod`、注意/視線チャネル有効 |
| 読書・勉強（集中） | 反応強度が通常の約 1/2、アイドルは `nod`/`book_react` のみ。大きな踊りなし |
| 静止・通常会話待機 | 穏やかな既存 ID のみでアイドル生成。確認済み頻度 0 は 0 回、0.45 < 1.0 < 1.45 で増加（6 時間仮想: 977 / 1,908 / 2,370） |
| 並行チャネル | 予測的中時に `body` + `gaze` + `residual` の 3 チャネル同時、発話中は `lip` + `gaze` + `residual` で `body` なし |
| 発話中の警報・ユーザー発話 | 全身クリップ開始 0、進行中は即時解除、口形チャネル維持、注意のみ |
| 停止・再開・記憶削除・同意撤回・訂正 | 停止中の発火 0、`clearPending` 後の後続テール 0、訂正後の勝利列 0、`resetAll` 後の発火 0 |
| 表示拒否（perform false） | 受理として commit せず、後続テールを孤立再生しない。同一 ID 再送は重複として拒否 |
| 未確認推測 | 観測フラグ false の 11 種（勝敗・訂正・再会・伏線・予測・悲しみ・警報等）は 0 件、非確証の好奇心のみ許可 |
| RuntimeBudget | 省電力・中度熱で hot、重度熱で paused、60 秒回復後に再開。hot/paused 中の開始 0 |

### 副作用のない安全性テスト

- 同一証拠 ID の 30 秒重複防止、30 秒経過後の再許可、64 件上限、空 ID の対象外、`commit` は表示受理後のみ、`reset` で消去。
- 研究パッチの `BodyReflex.choose` / `BodyPresence.tick` ゲート付きオーバーロードがゲート済みキーで null を返し、新規キーでは従来動作すること。

---

## 5. 仮想時間 24 時間の負荷・豊かさ（`EmbodiedBodyPerformanceTest`、JVM）

研究と同様に 60Hz 論理時計を待機なしで 24 時間（5,184,000 tick）進め、24 種のイベント列（3〜5.8 秒間隔、重複イベントを意図的に混入）を投入した。**実機・実時間の性能ではない**（実行順・JIT・GC に依存）。

| 方式 | イベント数 | event p50 | event p95 | event p99 | 開始 | 後続複合 | アイドル | 重複抑止 | 競合割込み | 早期切断 | 最大キュー | 最大ゲート | 仮想実行 wall |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| B | 19,637 | 7.8 µs | 29.9 µs | 75.2 µs | 17,100 | 0 | 244 | 1,636 | 656 | 82 | 1 | 8 | 861 ms |
| HYBRID | 19,637 | 6.0 µs | 12.9 µs | 49.7 µs | **24,220** | **9,000** | 164 | 1,636 | 1,311 | 0 | **4** | 8 | 415 ms |

- HYBRID は B より開始数 +42%、後続複合ビート 9,000 件、キュー/ゲートは上限内（≤4 / ≤64）、無効 ID 0。
- 毎時 `stop` → 10 秒停止 → `resume` を挟む 24 時間試験でも停止中の表示呼出 0、遅延発火 0、キュー ≤4、ゲート ≤64。アイドル頻度は確認済み設定で単調増加（0 → 0 回、0.45 → 977、1.0 → 1,908、1.45 → 2,370 / 6 時間）。
- 数値は同一テストランナー内の参考値。Android 上の端末性能は §6 の実時間トライアルと、未実施の実機測定で別途評価する。

---

## 6. Android 15 エミュレーター検証（実素材・実描画経路・実時間 30 分）

環境: Windows 11 / Android 15（API 35）/ x86_64 エミュレーター `emulator-5556`（320×640）/ デバッグ APK・テスト APK。**実機（Motorola edge 40）ではない**。

### 6.1 `EmbodiedBodyDeviceTest`（実描画・実サービス・実時間）

- `realWebpAssetsRenderEmbodiedClipsAndPreserveLipSync`: **成功**
  - `EmbodiedBody.catalog()` 53 ID = `AutonomyPersona.ALL_ANIMATIONS` 53 ID。実 `WebpMascot` 構築（マニフェスト＋全 WebP アセット存在検証）後、全 53 ID を `MascotTrack.perform` が受理。
  - 代表 13 クリップ（`win`, `victory_comeback`, `realization`, `clap`, `emotional_silence`, `moved`, `startled`, `scared_watch`, `nod`, `curious_lean`, `book_react`, `head_bob`, `look_around`）を 512×512 `Bitmap`/`Canvas` へ実 `WebpMascot.draw` し、要求アセットキーと描画キー一致・非透過ピクセル > 0 を確認。afterglow 付き描画も成功。
  - `EmbodiedBody` の勝敗→`speak` イベントで `Presenter.cancel` が `MascotTrack` を解除し、実描画が `expressions/talk_small`（口形）を選択することを確認。**模式プレビューではなく同梱 WebP と Android Canvas 描画経路**。
- `developerSettingsExposeLegacyPreserveAndOptInEmbodiedFlags`: **成功** — デバッグ設定画面に 3 フラグがあり、既定値（従来 ON / B OFF / ハイブリッド OFF）と永続化を確認。
- `overlayHybridFlagDrivesRealWebpPathAndDebugSummary`: **成功** — 実 `MuseOverlay` サービスをハイブリッド ON・`observe` ON で起動し、`previewExpression("win")` が実エンジン→実 `WebpMascot.track.perform` を経由すること、`debugReport` に `embodied mode=HYBRID` とカウンタが出ることを確認。
- 既存回帰（`Phase12PersonalCompanionDeviceTest`, `Phase11MemoryStage2DeviceTest`, `Phase10PersonalityDeviceTest`, `Phase10MemoryDeviceTest`, `Phase10LongHorizonDeviceTest`, `ActivityTest`, `StoreTest`, `OverlayTest` + 上記 3 件）: **22/22 成功**（`OK (22 tests)`、`Time: 22.647`）。既定 OFF の既存動作・Phase 12 の個人適応・削除整合性・UI が回帰なし。
- 1 分スモーク（`engawaEmbodiedTrial=true`, `engawaEmbodiedMinutes=1`）: 成功。`events=14 starts=18 seqClips=7 draws=516 renderLoopFps=8.599 drawMeanMs=6.937 drawMaxMs=21.435 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 attemptsAfterStop=0 invalidId=0 maxQueue=3 maxGate=7 actualApiCalls=0`。

### 6.2 実時間 30 分トライアル（`thirtyMinuteEmbodiedRealtimeTrial`）

実時間で 30 分、ハイブリッドエンジン＋実 `WebpMascot.draw`（512 Canvas、10 Hz 駆動ドライバ）＋実 `RuntimeBudget`/端末熱状態を動かし、3〜5.8 秒ごとの 24 種イベント、同一イベント重複の混入、周期的な 3.5 秒発話窓、毎分 PSS/Java/native 記録、5 分ごとの `right` 予約→250ms 後 `clearPending`（削除相当）プローブと `stop`→500ms→`resume` プローブを実行した。**ループバック・オフライン・API 0 回・$0**。

```text
embodied_final device=Android SDK built for x86_64 sdk=35 minutes=30 elapsedMs=1800023 events=405 starts=461 seqClips=177 idle=8 duplicates=24 detectedDupes=32 conflicts=27 blocked=25 earlyCuts=4 deferred=1 invalidId=0 maxQueue=4 maxGate=8 residualPeak=0.380 attemptsAfterStop=0 stopViolations=0 forbiddenViolations=0 probes=5 draws=15159 renderLoopFps=8.422 drawMeanMs=6.994 drawMaxMs=129.002 maxDrawIntervalMs=16324 lipBodyCallsWhileSpeaking=0 lipDrawMisses=0 lipFramesWhileSpeaking=1259 eventP50Ms=1.1119 eventP95Ms=15.5229 eventMaxMs=291 warmPssKb=84445 finalPssKb=94496 warmJavaKb=2416 finalJavaKb=4028 warmNativeKb=54964 finalNativeKb=63214 actualApiCalls=0 actualCostUsd=0.0
```

- 結果: **`OK (1 test)`**（実行全体 `Time: 2,564.265` はセットアップ/ティアダウン込み）。実時間 **1,800.023 秒（30 分）**。
- 身体反応: イベント 405（3〜5.8 秒間隔、平均 13.5 件/分）、表示受理 `starts=461`、後続複合 `seqClips=177`、アイドル 8、同一イベント重複抑止 24（検出 32）、競合割込み 27、ブロック 25、早期切断 4、保留 1、無効 ID 0、最大キュー 4・最大ゲート 8、残響ピーク 0.380。
- 発話口形: 発話中の描画フレーム **1,259** をサンプルし **`lipDrawMisses=0`**、発話中の全身クリップ提示 `lipBodyCallsWhileSpeaking=0`。
- 停止・削除（`clearPending` 相当）プローブ 5 回（5/10/15/20/25 分）: **`attemptsAfterStop=0`・`stopViolations=0`・`forbiddenViolations=0`**。
- 描画: `draws=15,159`、描画ループ FPS **8.422**（100 ms 周期駆動、1 分あたり 377〜542 回）、draw 平均 **6.994 ms**・最大 `drawMaxMs=129.002`。分 3 で単発の描画間隔 `maxDrawIntervalMs=16,324`（約 16.3 秒）を記録した（エミュレーター/ホスト側の一時停止とみられるが原因は未特定。実機性能として扱わない）。
- イベント投入（`runOnMainSync` 往復・メインスレッド実行込み）: p50 **1.1119 ms** / p95 **15.5229 ms** / 最大 `291 ms`（JVM の純関数計測 µs とは異なる指標）。
- メモリ（テストプロセス）: PSS **75,178〜103,256 kB**（分 2 warm `84,445` → final `94,496` kB、ピークは分 10 の `103,256` kB でその後分 11 に `84,129` kB へ低下）、Java 2,328〜4,292 kB、native 45,689〜72,465 kB。単調増加ではなくテスト閾値（PSS +96 MB / Java +48 MB / native +64 MB）内の変動。
- 熱・電池: `thermal=0`・`charge=100` のまま（エミュレーターの固定値であり実機の電池・発熱を代表しない）。`actualApiCalls=0`・`actualCostUsd=0.0`。
- **ハーネス修正注記:** 初回 30 分実行は製品不具合ではなくテスト側の 2 点（イベント本数の下限式 `minutes*20-30` が実カデンスに対し過大、`speaking` をフレーム途中で読む口形判定の競合で `lipDrawMisses=2`）で AssertionError となった。テストのみ修正（`speaking` をフレーム先頭で 1 回取得し、口形サンプル数 `lipFramesWhileSpeaking` を追加、イベント下限を設計カデンス 3.0〜5.8 秒に対する `minutes*10` に修正、commit `8285aed`）し、修正版テスト APK の 1 分スモーク（`OK (1 test)`、`lipFramesWhileSpeaking=32`・`lipDrawMisses=0`）を確認してから上記 30 分を再実行した。製品コード（`app/src/main`）の変更はない。

- **注意:** 描画ループ FPS はテストが 100ms 間隔で明示的に `WebpMascot.draw` を呼んだ実測値（1 分あたり約 500 回、draw 平均約 7 ms）であり、端末のディスプレイリフレッシュ率や実 GPU 合成 FPS ではない。PSS はテストプロセス（インストルメンテーション）の値。**実機の電池・発熱・温度・GPU・タッチ体感は未測定**。

---

## 7. 採用条件の判定

| 採用条件 | 結果 | 根拠 |
|---|---|---|
| 勝敗取り違えゼロ | **達成（実機を除く自動試験）** | 研究 30 場面で逆転 0（B/HYBRID とも）。`MuseOverlay` は明示 `PerceptionRules.Outcome` のみ使用し、訂正は `correct`。保護画面・未知・競合は処理しない |
| 同一イベントによる不要な重複動作ゼロ | **達成** | 証拠ゲート 30 秒・64 件、表示受理後のみ commit、研究場面で同一証拠再生 0、24h 重複抑止 1,636 件、端末トライアル重複検出、同一イベントのテールは系列内の異なる既存 ID のみ |
| 発話の口形消失ゼロ | **達成（エミュレーター・自動）** | 研究場面で口形競合 tick 0・発話中開始 0、発話イベントで全身即時解除、実 WebP 描写で `talk_small` 経路確認。30 分トライアルで発話中描画フレーム 1,259・`lipDrawMisses=0`・`lipBodyCallsWhileSpeaking=0` |
| 停止・観察同意撤回後の遅延動作ゼロ | **達成（自動）** | stop/reset/clearPending/resetAll/clearEpoch/observe OFF でキュー・ゲート・アクティブを破棄。停止中発火 0。30 分トライアルの 5 分ごとの削除・停止プローブ 5 回で `attemptsAfterStop=0`・`stopViolations=0`・`forbiddenViolations=0` |
| B 方式より重要イベントの初動性能を悪化させない | **達成** | B が一致した重要 15 件で HYBRID の初動 ≤ B。研究 D の遅延 4 件は 0ms に改善。24h 仮想で event p95 12.9µs（参考値） |
| 既存のプライバシー・削除整合性を維持 | **達成（JVM/エミュレーター）** | 新規永続化・送信・権限なし。証拠 ID は不透明ハッシュのみ。`memoryDeleted` で保留消去、Phase 12 永続化/削除/UI/Stage 9/既存回帰すべて成功 |
| 表現の豊かさと負荷を双方記録 | **達成** | 研究 30 場面で開始 63→91（+44%）・後続 21 件、24h 仮想で 17,100→24,220・後続 9,000、p95 12.9µs、30 分トライアルで開始 461・後続複合 177・描画 15,159 回・ループ FPS 8.422・draw 平均 6.994 ms・PSS 75,178〜103,256 kB を記録 |
| 人間の自然さを自動評価から断定しない | **順守** | 本文・レポートとも自然さを数値のみで断定せず、実機・人間評価待ちと明記 |
| 既存表現フラグと新方式フラグ、実機・人間評価前の標準有効化保留 | **達成** | `bodyLegacyExpression` 既定 ON、`bodyArbitration`/`bodyHybrid` 既定 OFF、デバッグ開発者設定のみ |
| 実機（Motorola edge 40）・人間評価 | **未実施** | 端末未接続。電池・発熱・実 GPU FPS・実マイク/AEC・実動画/ゲーム・自然さの主観評価は `PHASE12_DEVICE_TEST_PROCEDURE.md` §13 で実施する |

---

## 8. 既知の制約・未達・今後の評価

- **実機未検証:** Motorola edge 40 は未接続。実機の電池消費、温度上昇、Perfetto フレーム時間、GPU 合成、実タッチ/発話タイミング、実素材表示、AEC/再生音は未測定。エミュレーターの PSS/描画ループ FPS を実機性能として扱わない。
- **人間評価なし:** 研究と同じ合成場面と機械判定のみ。自然さ・うるささ・好感度の主観評価は未実施で、既定有効化は保留。
- **研究素材との差:** 研究は独自の模式モデル＋プレビュー。本実装は同梱の既存 WebP マニフェスト・53 ID を使用し、研究の数値（starts 93 等）そのものではなく製品エンジンの再測定値（91）を記録した。研究の C/D 全機能（個別の学習モデル・将来の学生モデル等）の置換ではなく、B/D の設計を製品向けに再実装したもの。
- **未確認推測の境界:** 世界モデルの device-observed 遷移（信念更新・伏線・予測確定）は観測済みとして身体化するが、`deliberation` の推論ヒントは `observed=false` の非確証ジェスチャに限定。世界モデル自体の推論精度は Phase 11 の範囲。
- **口形の定義:** 実 TTS 音声・リップシンク波形の意味的整合は既存 `Voice`/`WebpMascot` の仕組みに依存し、本追加では口形スプライトを全身クリップで置換しないことを保証する。音素同期の新規改善は行っていない。
- **負荷測定:** 仮想 24 時間は JVM の単一スレッド計測で端末電力・発熱を含まない。端末トライアルは 10Hz 駆動のループバック描画で、実ディスプレイのリフレッシュや GPU プロファイルではない。
- **有料 API / PC Bridge / VOICEVOX:** 対象外・未使用（0 回・$0）。

---

## 9. 変更ファイル・再現コマンド

新規: `EmbodiedBody.java`, `BodyEvidenceGate.java`, `EmbodiedBodyScenarioTest.java`, `EmbodiedBodySafetyTest.java`, `EmbodiedBodyPerformanceTest.java`, `EmbodiedBodyDeviceTest.java`, `app/src/test/resources/embodied/{scenarios.tsv,probes.csv}`, 本レポート。
変更: `BodyReflex.java`, `BodyPresence.java`, `WebpMascot.java`, `MuseOverlay.java`, `MainActivity.java`, `PHASE12_DEVICE_TEST_PROCEDURE.md`, `DEVICE_TEST_REPORT.md`, `RESEARCH_ADOPTION_MATRIX.md`, `PROGRESS.md`, `PHASE12_ANDROID_REPORT.md`。

```powershell
cd engawa
.\gradlew.bat --offline :app:testDebugUnitTest --tests "dev.muse.plus.EmbodiedBody*" --console=plain --no-daemon
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug --console=plain --no-daemon
.\gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest --console=plain --no-daemon
adb -s emulator-5556 shell am instrument -w -r `
  -e class "dev.muse.plus.EmbodiedBodyDeviceTest#realWebpAssetsRenderEmbodiedClipsAndPreserveLipSync,dev.muse.plus.EmbodiedBodyDeviceTest#developerSettingsExposeLegacyPreserveAndOptInEmbodiedFlags,dev.muse.plus.EmbodiedBodyDeviceTest#overlayHybridFlagDrivesRealWebpPathAndDebugSummary" `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5556 shell am instrument -w -r `
  -e class dev.muse.plus.EmbodiedBodyDeviceTest#thirtyMinuteEmbodiedRealtimeTrial `
  -e engawaEmbodiedTrial true -e engawaEmbodiedMinutes 30 `
  dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

## 10. 固定コミット・CI・APK（Phase 12 追加分）

- **実装コミット:** `8cf33d52262b7c12e3f8c720ada961b223e544ce`（研究統合本体: 製品コード・JVM/端末テスト・研究データ）と、その子 `8285aedf8157750e102fafe701a4ac5056b545fc`（`EmbodiedBodyDeviceTest` のトライアルハーネス修正のみ。`app/src/main` は `8cf33d5` から不変）。いずれも `feature/phase12-personal-companion`。`research/embodied-intelligence-lab`（`d186021`）と `main` は未変更。
- **GitHub Actions run `50487361007`（`8cf33d5`、2026-12-19T12:28:09Z 作成〜12:44:15Z 完了）: 全 4 ジョブ成功**
  - `debug-apk`: JVM **109 スイート / 553 テスト成功**（失敗 0・エラー 0・スキップ 0、artifact `Engawa-unit-test-results` id 17309388197）、`lintDebug` 0 errors / 40 warnings、`assembleDebug` 成功。
  - `android-tests`: Android 15 エミュレーターで **59 passed / 0 failed / 8 skipped**（画面フィクスチャ合格、周期字幕合格）。新規 `EmbodiedBodyDeviceTest` の非トライアル 3 件は成功。`thirtyMinuteEmbodiedRealtimeTrial` は `-e engawaEmbodiedTrial true` 必須のため CI ではスキップされ、本レポート §6.2 の手動 30 分トライアルで実施した。
  - `upgrade-from-051`: 0.5.1-preview → 0.6.0-dev 同一鍵更新合格（データ・設定・権限・予算・端末のみ設定・退職モデル質問）、別鍵更新は `INSTALL_FAILED_UPDATE_INCOMPATIBLE` で拒否。
  - `release-signed-apk`: secrets 未登録のため `signed=false`（リリース署名 APK なし）。
  - 初回実行では `android-tests` が Maven Central の一時的な HTTP 429 による依存解決失敗で失敗し、`gh run rerun --failed` で再実行して成功した（コード起因の失敗ではない）。
- **GitHub Actions run `50494659321`（`8285aed`、2026-12-19T13:44:34Z 作成〜13:54:12Z 完了）: 全 4 ジョブ成功（最終検証）**
  - `debug-apk`: JVM **109 スイート / 553 テスト成功**（失敗 0・エラー 0・スキップ 0、artifact `Engawa-unit-test-results` id 17312194124）、`lintDebug` 0 errors / 40 warnings、`assembleDebug` 成功。
  - `android-tests`: Android 15 エミュレーターで **59 passed / 0 failed / 8 skipped**（画面フィクスチャ合格、周期字幕合格）。
  - `upgrade-from-051`: 合格。`release-signed-apk`: `signed=false`。
  - 初回実行では Maven Central の一時的な HTTP 429 で `debug-apk` が依存解決に失敗し `release-signed-apk` がスキップされたため、`gh run rerun --failed` で再実行して全 4 ジョブ成功（コード起因の失敗ではない）。
- **検証済み APK（最終: `8285aed`、artifact `Engawa-0.6.0-dev-8285aed-debug` id 17312373938、zip 47,920,216 bytes、2026-12-19T13:53:38Z 作成）:**
  - ファイル `Engawa-0.6.0-dev-8285aed-debug.apk`、**108,720,745 bytes**（差分が androidTest のみのため `8cf33d5` の APK と同一サイズ）
  - SHA-256 **`71eff5e725898cc80662cff5db011076000aea9d0e3f70f6d6ff7b2442d96520`**（同梱 `.sha256` と一致）
  - `apksigner verify --verbose --print-certs`: **APK Signature Scheme v2 検証成功**（v1/v3/v3.1/v4 は false、署名者 1、DN `C=US, O=Android, CN=Android Debug`、証明書 SHA-256 `01f9bd5934cef0558812e4d4608a64fa2b7923229aad368414a726cf77f8a17f`、RSA 2048、実行ごとの一時デバッグ鍵。継続署名の本番鍵ではない）。
  - 参考: `8cf33d5` の APK `Engawa-0.6.0-dev-8cf33d5-debug.apk` も 108,720,745 bytes・SHA-256 `fa67464c799d9deae60ece133d4c4ed9a8fce2294f407d787916e0f8c7c02e92`（artifact id 17309597281、v2 検証成功、証明書 SHA-256 `c2341f0f0569a6b35e7047343b47b2a5418d5ae61e4d34bd5287851ab19b33c0`）。
  - 手元ビルド（`8cf33d5` と同一 `app/src/main`）: `app-debug.apk` 110,329,578 bytes / SHA-256 `ba8f64ee1d6a1b165aad4311d3c8a3ff2fa178b8888f542c77f3558773e558d1`。§6 の端末インストールと 30 分トライアルは、この手元 app APK と修正版テスト APK（`8285aed` の androidTest）で実施した。
- 本レポート等の文書コミットは `8285aed` の子（Markdown のみ差分）で、固定タグ **`phase12-embodied-eval-20261219`** を付与する。既存タグ `phase12-eval-20261219`（`7389280`）は移動しない。
