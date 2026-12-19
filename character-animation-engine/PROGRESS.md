# PROGRESS — Phase 2 Continuous Embodiment & Expressive Behavior

作業ブランチ: `feature/character-animation-engine-v2`（独立クローン `%TEMP%\opencode\character-animation-v2`）
期間: 2026-12-19〜2026-12-20 (JST)

## 1. ブランチ準備・境界確認

- `integration/phase14-unified-companion` (`9b9745e96f0a9539ba8987e569b0092eb11f888f`) から独立クローンで `feature/character-animation-engine-v2` を作成。
- `feature/character-animation-engine` (`6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e`) を merge (`e81ea0e`)。変更パスの重複がなくコンフリクトなし。
- `main`、Phase 14 ブランチ、他の研究ブランチ・タグ・他セッションの作業ツリーは未変更。force push なし。共有エミュレータ・実機・有料 API・GPU・新規素材は未使用。

## 2. 監査・調査（Phase A）

- 既存 Phase 1 JS エンジン (`6cfc0c4` の `engine.js`) と Java 移植、製品の `WebpMascot`/`CharacterPack`/`MascotTrack`/`EmbodiedBody`/`BodyEvidenceGate`/`EmbodiedReactionScheduler`/`SpontaneousEmbodiedBridge`/`RuntimeBudget`/`OccAppraisal`/`Voice`/`ItakoVoice`/`MuseOverlay` を監査 → `EXISTING_ANIMATION_AUDIT.md`。
- Phase 1 の `demo_coviewing_36s.gif` が Python/Pillow 近似であり実エンジン描画でないことを確認。Phase 1 Java 層は JVM 単体検証のみで製品未接続であることを確認。
- OSS 比較: Live2D / Spine / Rive / Godot / Inochi2D / VRM SpringBone の公開ライセンスを確認（2026-12-20 取得）。すべて不採用（設計参考のみ）→ `OSS_ANIMATION_COMPARISON.md`, `ANIMATION_ADOPTION_MATRIX.csv`。

## 3. 実装（Phase B/C/D/G）

- **JS エンジン** `character-animation-engine/engine.js` を拡張（95,595 bytes）: 既存 27 `STYLES` / 54 `ACTIONS_53` / 36 秒 `COVIEWING_DEMO` を維持し、20 `EMOTION_SPECS`、10 `HUMOR_ROUTINES`、4 `DEMO_SCENARIOS`、`EmotionDynamics`、`CharacterAnimationEngine` の層別合成（EMERGENCY 100 > ROUTINE 55 > EMOTION 50 > ACTION 40 > AMBIENT 10）、髪/リボンばね、シード付き瞬き、口パク保護、舞台配置、`lowPower`/`paused`/`stopped`、`setTalkLevel` を追加。
- **Java エンジン移設・拡張**: `character-animation-engine/android/{Action53Bridge,CanvasAdapter,CharacterRigState,EngawaCharacterRenderer}.java` を `engawa/app/src/main/java/dev/engawa/anim/` へ移動（正規コピーを一本化）。`EmotionDynamics.java`, `HumorRoutines.java`, `MotionHash.java` を追加。`EngineTest.java` は `character-animation-engine/android/` に残し移設後ソースで PASS を確認。
- **Phase 14 アダプタ**: `CharacterAnimationFlags.java`, `CharacterAnimationPhase14Adapter.java` を `dev.muse.plus` に追加（既定 LEGACY、デバッグ限定 4 フラグ、独立アダプタ）。製品描画・Phase 14 モジュールは未変更。
- **テスト 41 件追加**: `CharacterRigStateTest`(14), `EmotionDynamicsTest`(6), `HumorRoutinesTest`(6), `EngawaCharacterRendererTest`(5), `CharacterAnimationPhase14AdapterTest`(10)。
- **テンプレート更新**: `template.html`（Phase 2 UI・4 シナリオボタン・10 ルーティン選択）→ `python build.py` で `Engawa-Animation-Engine.html` 1,607,847 bytes を再生成。

## 4. テスト調整（初回 41 件中 7 件失敗 → 全件成功）

- JS/Java の `EmotionDynamics.evaluate(now)` が開始前 (`now < start`) に `onset` を返していた → 非アクティブ baseline を返しエピソードを消費しないよう修正。
- JS/Java の OCC 分岐順を同一に揃え、`expectationGap` 系の `surprise` 判定が先に来るよう修正（`EmotionDynamics.java` / `engine.js`）。
- テスト側の誤りを修正: リグの上限値（アクション/感情 posture 込みで ±30 許容）、口パク終了後に 2 秒ステップしてから閉口を検証、アクション台帳は 54 定義（一意 ID 54、`sad_extra` を除くレガシー 53）、レンダラーのステージ拡大は浮動小数許容で比較、アダプタの時間前進は dt クランプ 0.05 に合わせて `>= 0.049`、シナリオは末尾でシームレスにループすることを検証。
- 性能ハーネスの口パク競合の定義を「保護不変条件違反」に修正（スプリング立ち上がり中の誤検出を除去）→ 全走行 0 件。
- 結果: 対象 41 テストすべて成功。

## 5. デモ生成（Phase E）

- `character-animation-engine/legacy/engine_v1.js`: `git show 6cfc0c4:character-animation-engine/engine.js` から `EngawaEngineV1` として保存。
- `demo_runner_template.html` + `build_demo_runner.py` → `demos/phase2/runner.html`（1,631,615 bytes、27 WebP + 新旧エンジン）。
- `tools/cdp_client.mjs`（Node グローバル WebSocket/fetch のみ）、`tools/capture_demos.mjs`、`tools/encode_demos.py` を作成。
- ヘッドレス Edge 159 で 4 シナリオを実エンジン描画キャプチャ:
  - v2 24fps: 911 / 959 / 911 / 815 フレーム（各 15〜20 秒のキャプチャ時間）
  - legacy 12fps: 455 / 479 / 455 / 407 フレーム
- Pillow のフルフレーム GIF は約 12MB/本と大きかったため、ffmpeg の `palettegen`/`paletteuse` に切替えて約 6〜7MB/本に削減。
- 生成物: 4 本分の `_v2.mp4`, `_v2.gif`, `_v2_contact.png`, `_legacy.mp4`, `_compare.mp4`, `_compare.png`, `_transparent.png`, `_events.json` + `runner.html`, `catalog.json`, `capture_manifest.json`, `demo_assets_manifest.json`。合計 47,941,601 bytes。
- 目視確認: `game_coplay`/`anime_coview`/`study_focus` のコンタクトシート、`game_coplay`/`humor_inside_joke` の比較 PNG、`game_coplay` の透過 PNG を確認。透過 PNG は RGBA 640×640、アルファ 0〜255、約 62% が完全透明。MP4 実時間 37.96 / 39.96 / 37.96 / 33.96 秒（v2）、比較 38 / 40 / 38 / 34 秒。

## 6. 性能・メモリ・UI 検証（Phase F）

- `tools/bench_runtime.mjs` → `measurements/edge_perf.json`: v2 平均 1.19〜1.44 ms/frame、p99 1.9〜3.6 ms（640×640、ヘッドレス Edge ソフトウェア Canvas）。rAF 3 走行とも 60fps、25ms 超フレーム 0。ライフサイクル検査（低電力・一時停止・再開・停止）正常。
- `tools/bench_memory.mjs` → `measurements/edge_memory.json`: GC 後ヒープ v2 3.65→4.06 MB (+0.41 MB / 2,400f)、v1 3.89→4.04 MB (+0.15 MB)。
- `perf/CharacterAnimationPerf.java` → `measurements/java_perf.json`: 5 走行（30/60fps × 30 分/2 時間 + 低電力）すべて例外・無効 ID・競合 0、出力有限。平均 0.00072〜0.00391 ms/frame（モック Canvas）、割当 448.26 B/frame、アクション開始レイテンシ p50 0.0065ms。
- `tests/ui_smoke.mjs`: 例外 0、シナリオ 4、ルーティン 10。
- `tests/engine_v2.test.mjs`: 12/12 pass。

## 7. 最終ビルド・検証（Phase H）

- `python build.py` → 27 assets, 1,607,847 bytes。
- `python build_demo_runner.py` → 27 assets, 1,631,615 bytes。
- `.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain` → **BUILD SUCCESSFUL in 3m 11s**。
  - JVM テスト: **664 / 0 failures / 0 errors / 0 skipped**（124 クラス）。
  - lint: **0 errors / 40 warnings**。
  - APK: **108,936,069 bytes**（Phase 14 108,870,533 bytes 比 +65,536 bytes / +0.0602%）、SHA-256 `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5`。
- スタンドアロン `EngineTest`: PASS（5396 draw ops）。

## 8. ドキュメント整備（Phase I）

- 必須 16 ドキュメントを作成: `FINAL_ANIMATION_REPORT.md`, `EXISTING_ANIMATION_AUDIT.md`, `OSS_ANIMATION_COMPARISON.md`, `ANIMATION_ADOPTION_MATRIX.csv`, `ANIMATION_ARCHITECTURE.md`, `CHARACTER_MOTION_CATALOG.md`, `EMOTION_TO_MOTION_REPORT.md`, `NONVERBAL_HUMOR_REPORT.md`, `PERFORMANCE_REPORT.md`, `PHASE14_INTEGRATION_HANDOFF.md`, `VIDEO_DEMO_GUIDE.md`, `FAILURE_CASES.json`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`。
- `character-animation-engine/README.md` と `TEST_RESULTS.md` を更新、ルート `README.md` のドキュメント表にリンク追加。
- 16 文書の完全性・リンク・JSON/CSV 妥当性を検証。

## 9. コミット・プッシュ

コミットハッシュとプッシュ先は `FINAL_ANIMATION_REPORT.md` の「コミット・プッシュ」節、および `git log` を参照。プッシュ先は `origin` の `feature/character-animation-engine-v2`（force push なし）。

## 10. 未実施・未検証（明示）

- 実 Android 端末での描画・FPS・発熱・電池・タッチ・起動時間。
- 共有エミュレータ（未許可のため未使用）、`androidTest` 実行。
- release ビルド・署名付き APK・リリースサイズ検証。
- 人間による自然さ・感情認識・ユーモアの評価（0 名）。
- JS と Java の全フレーム数値一致テスト。
- 数時間規模のブラウザ連続稼働のヒープ安定性。
- 製品描画経路（`MuseOverlay`/`WebpMascot`/`CharacterPack`）への実配線。
- 手・腕・小道具・漫画記号の非言語ジェスチャー（新規原画が必要）。
