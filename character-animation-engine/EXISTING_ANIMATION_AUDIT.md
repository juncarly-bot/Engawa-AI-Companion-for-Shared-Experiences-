# 既存アニメーション監査 (Phase 2 開始時点)

対象: Phase 14 統合ブランチ `integration/phase14-unified-companion` (`9b9745e96f0a9539ba8987e569b0092eb11f888f`) と
Phase 1 キャラクター表現エンジン `feature/character-animation-engine` (`6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e`) を
本ブランチ `feature/character-animation-engine-v2` に統合した直後 (`e81ea0e`) の状態を監査した。追加の有料 API・GPU・エミュレータ・実機・新規素材は使用していない。

## 1. 監査サマリ

| 領域 | 監査時の実体 | 連続性/時間モデル | 統合状況 | 主な不足 |
| --- | --- | --- | --- | --- |
| 製品キャラクター表示 (`CharacterPack`, `WebpMascot`, `MascotTrack`) | 512px WebP 素材 159 点（基本 103 + 拡張 56）、ポーズ/表情/効果の離散レイヤー | 離散切替。スプリングや感情の時間変化なし | 製品の既定経路 | ポーズ間の補間なし。Phase 1 調査の既知不具合（発話時 mouth の全身パス採用、存在しない `blink_overlay` 参照、二重虹彩、半透明重ね描画）は未適用のまま |
| 身体動作 (`EmbodiedBody`, `Action53Bridge`) | 53 アニメーション ID（54 定義: `sad` + 内部 `sad_extra`）。`Mode OFF/B/HYBRID`、`MAX_QUEUE 4`、`MIN_PROTECT_MS 380` | キュー・優先度・証拠 ID によるクリップ調停 | 製品で稼働 | ポーズ画像のパススルーが中心。連続リグ・感情の時間変化・ユーモア層なし |
| 身体証拠・スケジューラ (`BodyEvidenceGate`, `EmbodiedReactionScheduler`, `SpontaneousEmbodiedBridge`) | DISTILLED / SILENT_EMBODIED の証拠ゲートとスケジュール | 重複防止・試行/確定 | 製品で稼働 | アニメーション側の意味層とは未接続 |
| 感情評価 (`OccAppraisal`) | 数値 `Reading`（intensity, valence, arousal, expectationGap, foreshadowPayoff, predictionHit, predictionMiss, correction） | 単発の評価値 | 製品で稼働 | 数値から表情・姿勢・余韻への時間的写像なし |
| 音声・口パク (`Voice`, `ItakoVoice`) | `mouth` アセット `talk_small` / `talk_large` / 空 | 離散アセット切替 | 製品で稼働 | 発話中の口開き保護、感情変化との衝突解決なし |
| ランタイム予算 (`RuntimeBudget`) | `Tier FULL/LIGHT/MODERATE/SEVERE`、熱/節電/バッテリー/対話/同意 | 出力フラグ | 製品で稼働 | アニメーションリグの低電力・一時停止・停止への写像なし |
| Phase 1 JS エンジン (`character-animation-engine/engine.js`) | 27 表情スタイル（13 値ベクトル）、54 動作定義（53 レガシー ID + `sad_extra`）、8 独立チャンネル、36 秒レガシーデモ | スプリングによる表情・視線・身体の平滑化。単一アクション | スタンドアロン HTML のみ | 層別優先度なし、感情の onset/peak/sustain/release/afterglow なし、ユーモアルーティンなし、口パク保護なし、舞台配置なし、4 本のシナリオなし |
| Phase 1 Java 移植 (`engawa/app/src/main/java/dev/engawa/anim/`) | JS エンジンの移植。`CanvasAdapter` 経由の `EngawaCharacterRenderer` | JS と同等のスプリング | 単体 JVM 検証のみ。`MuseOverlay`/`WebpMascot` から未呼び出し | 製品描画・ライフサイクル・Phase 14 ブリッジへの接続なし |
| Phase 1 確認用 GIF (`demo_coviewing_36s.gif`, `render_demo_gif.py`) | Pillow/NumPy による近似的な静止画合成 360 フレーム @10fps | フレーム列 | ドキュメント用 | **実エンジン描画でも Android 実機でもない**。Phase 2 のデモは実ブラウザエンジンから取得する |
| 研究記録 (`research/character-visual-consistency-lab/stage2, stage3`) | Stage 2 静的校正、Stage 3 原画質感メッシュ検証 | 静止校正 | 製品未適用（保留） | 連続動画・実機切替・口/視線/身体の同時制御は未検証（研究記録に明記） |

## 2. 監査で確認した既存仕様（不変条件）

1. **53 動作 ID の維持**: `AutonomyPersona.ALL_ANIMATIONS` / `EmbodiedBody` は 53 ID を持つ。`Action53Bridge.ACTIONS` は 54 定義（`sad` と `sad_extra` を区別）を持ち、`LEGACY_53_IDS` は `sad_extra` を除く 53 ID を返す。Phase 2 はこの 54 定義と 53 レガシー ID を一切削っていない。
2. **27 表情スタイル**: `idle, curious, angry, confused, pout, smug, blink, blush, cry, excited, focus, happy, laugh, laugh_big, relaxed, sad, serious, shy, sleep, sleepy, surprise, surprise_mild, talk_large, talk_small, tear, think, worry`。Stage 2 の 27 WebP（`Engawa-Stage2.html` 埋め込み）をそのまま使う。
3. **8 独立チャンネル**: 表情、瞬き、口パク、視線、眉、耳、髪、身体（+ リボン、頭の向き/うなずき、舞台配置は Phase 2 で追加）。マニュアル操作と感情保持を両立する。
4. **製品描画経路は不変**: `MuseOverlay`, `WebpMascot`, `CharacterPack`, `Voice`, `ItakoVoice`, `EmbodiedBody`, `RuntimeBudget`, `OccAppraisal` は本ブランチで変更していない。新エンジンは独立アダプタとデバッグ限定フラグの背後にのみ存在する。
5. **素材条件**: 東北イタコ素材は © 株式会社 SSS LLC、非公式・非商用・無料。`ASSET_LICENSE.md` の条件を維持し、新規素材・有料素材・第三者素材を追加していない。

## 3. Phase 1 からの具体的な不足（Phase 2 で対応したもの）

| # | 不足 | 監査時の根拠 | Phase 2 の対応 |
| --- | --- | --- | --- |
| A1 | 感情が時刻に対して静的で、立ち上がり・ピーク・維持・解放・余韻がない | `legacy/engine_v1.js` は `emotionPower` を直接スプリング目標へ適用 | `EmotionDynamics` 20 シナリオ・6 フェーズ・残差減衰を JS/Java に追加 |
| A2 | 動作・感情・ルーティン・緊急の優先度合成がない | 単一 `actionState` のみ | 優先度 `EMERGENCY 100 > ROUTINE 55 > EMOTION 50 > ACTION 40 > AMBIENT 10` の層別合成 |
| A3 | 非言語ユーモア/ツッコミの時間構造がない | v1 に routine 概念なし | `HUMOR_ROUTINES` 10 種（pre/during/post、必要新規原画を明示） |
| A4 | 発話中の口パク保護がない | v1 は `talkLevel` を直接口へ反映。表情が口を閉じ得る | `mouthOpenEffective` 保護と `lipsyncProtected` テレメトリ |
| A5 | 自然な瞬き（不等間隔・二重瞬き・緊急時抑制）がない | v1 は固定 `blinkProgress` タイマー | シード付き不等間隔 + 二重瞬き + 緊急時抑制 |
| A6 | 髪・リボンの二次運動、舞台配置、低電力/一時停止/停止がない | v1 に該当なし | 髪/リボンばね、`stageX/Y/Scale`、`lowPower`/`paused`/`stopped` |
| A7 | 実エンジン描画のデモがない | `demo_coviewing_36s.gif` は Python 近似 | ヘッドレス Edge で実 JS エンジンを描画し MP4/GIF/比較を生成 |
| A8 | 製品への接続点・段階ロールバックがない | Android 層は未接続 | `CharacterAnimationFlags` + `CharacterAnimationPhase14Adapter` + 41 テスト |

## 4. 監査時の制約と未検証事項

- 実 Android 端末なし。共有エミュレータは使用許可がないため未使用。Android 実描画・実機フレーム時間・熱/電池は未検証。
- Phase 1 研究記録の `renderer.patch` は採用保留のまま。本ブランチでも適用していない。
- 実エンジンの描画検証はデスクトップのヘッドレス Edge（ソフトウェア Canvas 2D）で行った。これは Android 実機の代替ではない。
- Phase 1 `demo_coviewing_36s.gif` は履歴として残すが、Phase 2 の成果物としては扱わない。

## 5. 参照

- `legacy/engine_v1.js`（`6cfc0c4` の `engine.js` を改名前に保存）
- `research/character-visual-consistency-lab/stage2/{README.md,ANDROID.md,EVALUATION.md}`
- `research/character-visual-consistency-lab/stage3/{README.md,ANDROID.md,EVALUATION.md}`
- `ASSET_LICENSE.md`, `RIGHTS_AND_DISTRIBUTION.md`
