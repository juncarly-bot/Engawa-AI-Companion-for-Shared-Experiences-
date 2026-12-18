# 感情の連続性と非言語リアクション（Phase 9 items 5–6）

## 1. 既存実装の監査

- `MiruEmotionDynamics`: valence/arousal の慣性と時間減衰（30 日半減）を移植済み。`Mood` は 10 次元の長期気分（joy/curiosity/calmness/energy/concern/concentration/affection/boredom/sleepiness/relaxation）と、単発イベントの `emotion` と保持時間（1.8〜6 秒）を持つ。
- `Appraisal`: 物語の行動・関係・裏切り・回復から Engawa の feeling（win/relief/angry/disappointed/worry/sad/surprise）を算出し、`StoryGraph` の人物印象と `NarrativeMemory` に結び付ける。ユーザーの感情は断定しない。
- `Mood.expression()` は単一イベントの保持時間が切れると気分値のフォールバックへ戻るため、勝利の余韻や「苦戦の末の勝利」と「簡単な勝利」の差が数秒で消えていた。
- 身体: `BodyReflex`（Phase 8 の即時反応）、`ViewingPosture`（画面/利用者への向き・覗き込み）、`MascotTrack`（最小滞在 160 ms・クロスフェード 140 ms）、`WebpMascot`（斜め向きポーズ）、出荷済み 16 base + 37 expansion（`sad` 重複で一意 52、マニフェスト 53 エントリ）の既存素材を利用。`BodyPresence` は無い状態だった。

## 2. 感情の連続性（`EmotionContinuity`）

- 10 次元: joy / sadness / surprise / tense / relief / curiosity / anticipation / confusion / empathy / excitement。各次元は独立に減衰（半減期: surprise 3.5 s、confusion 6 s、anticipation 10 s、tense 12 s、excitement 12 s、curiosity 14 s、relief 16 s、empathy 16 s、joy 18 s、sadness 24 s）。
- 複数感情の共存: イベントは加算的・抑制的に働き、既存感情を即座に消さない。例: 緊張→不安→勝利で joy と relief が同時に残る。
- 文脈依存の強さ: 勝利の prior tension（tense/confusion の残存と直近 30 秒の緊張履歴）が joy/relief/excitement の量と 45 秒の余韻を決める。苦戦後の勝利は簡単な勝利より joy/relief が大きい。
- 表情: 連続状態から既存の表情名（happy/laugh/relaxed/sad/tear/worry/surprise/think/idle）へ写像し、`Mood.expression()` の単一イベント保持終了後に参照する。`Mood.event(..., intensity)` を追加し、`MuseOverlay.feel()` は `Appraisal.Feeling.intensity` を渡す。
- ユーザー感情の断定禁止: 入力は観測されたイベント/物語の感情のみ。ユーザーの発言から機械的に感情を断定しない。
- `Mood.continuitySummary()` / `debugReport()` に連続感情の内訳を数値で表示（画面テキストなし）。

## 3. 非言語リアクション（`BodyPresence`）

- 3 層:
  - **MAJOR（高強度）**: 勝敗・強い感情（win/happy, surprise, moved/sad, angry/frustrated, scared/worry/tense）や顕著な音響。読書/勉強では `book_react`/`book_sad`/`tense` に縮小。台詞中・緊迫中は outcome 以外で大きな反応を出さない。4.5 秒ガード。
  - **OBSERVE（中強度）**: 数値変化（`nod`/`book_react`）、字幕・画面変化（`curious_lean`/`book_react`/`nod`）、非読書の音響（`look_around`）。1.8 秒ガード。
  - **IDLE（低強度）**: 待機中の小さな動き。`look_around` / `nod` / `curious_lean` / `head_bob` を 7〜11.5 秒の可変間隔で選ぶ。静止画では別パターン、読書では小さい動き、勝利後 30 秒は余韻の小さな仕草。
- 反復防止: 直近 3 動作を記憶し同じ動作を連続させない。同一動作は 4.2 秒以上空ける。すべての出力を `AutonomyPersona.ALL_ANIMATIONS` で検証し、新規素材を追加しない。
- 向き・覗き込み・遷移: `BodyReflex` の `peek` と `BodyPresence` の中強度 `curious_lean` が `ViewingPosture.peek`（最大 26°）を呼ぶ。`MascotTrack` の最小滞在と `WebpMascot` クロスフェードは Phase 8 から維持。
- `MuseOverlay` 統合: `rememberFrame` で `BodyPresence.tick` を実行し、`express` でネイティブ `MascotTrack.perform` または `BodyMotion` へ渡す。判断トレースに「非言語的な間」として記録。`debugReport()` に `presence.summary()`。
- 6 つの共同体験シーン（アニメ、ゲーム逆転勝利/ゲームオーバー、読書、講義動画、複数人会話、音楽、静止画、急な場面転換）は `BodyPresenceTest` と `Phase9LongRunTest` で仮想時間検証。`Phase9DeviceTest` は Android 15 上で 2400 フレーム（120 分相当）のロジックを実行し、1 フレーム平均・最大レイテンシと PSS を記録する（実時間 60fps の実機測定ではない。実機のフレーム落ち・CPU・電池・発熱は未検証）。

## 4. テスト

- `EmotionContinuityTest`: 苦戦後勝利 vs 簡単な勝利の joy/relief/余韻差、寸法ごとの減衰、共存、表情写像、履歴・リセット。
- `BodyPresenceTest`: 3 層、読書縮小、台詞/緊迫時抑制、待機の可変間隔、直近反復禁止、余韻、全アニメーション ID の出荷済み集合内。
- 既存 `BodyPerformanceTest` / `BodyMotionTest` / `MascotTrackTest` / `ExpansionTest` / `SharedLifeTest` / `TogetherTest` を回帰として維持。
