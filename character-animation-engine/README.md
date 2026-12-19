# Engawa キャラクター表現エンジン Phase 2 (`feature/character-animation-engine-v2`)

**Continuous Embodiment & Expressive Behavior** — 既存の 27 表情・54 動作定義（53 レガシー ID + `sad_extra`）・8 チャンネルを維持したまま、感情の時間変化・層別合成・非言語ユーモア・4 本の実エンジン描画デモ・性能計測・Phase 14 統合ハンドオフを追加した研究実装。

- ブランチ: `feature/character-animation-engine-v2`
- 土台: `integration/phase14-unified-companion` (`9b9745e96f0a9539ba8987e569b0092eb11f888f`) + Phase 1 `feature/character-animation-engine` (`6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e`) を merge (`e81ea0e`)
- 製品既定レンダラーは **不変**（新エンジンはデバッグ限定フラグ + 独立アダプタのみ）。Phase 14 ブランチは未変更。

## 成果物（16 ドキュメント）

| 資料 | 内容 |
| --- | --- |
| [FINAL_ANIMATION_REPORT.md](FINAL_ANIMATION_REPORT.md) | 最終報告（実装・合否・性能・APK 差分・残課題・デモ・コミット） |
| [EXISTING_ANIMATION_AUDIT.md](EXISTING_ANIMATION_AUDIT.md) | 開始時点の既存アニメーション監査 |
| [OSS_ANIMATION_COMPARISON.md](OSS_ANIMATION_COMPARISON.md) | Live2D/Spine/Rive/Godot/Inochi2D/VRM 比較・不採用理由 |
| [ANIMATION_ADOPTION_MATRIX.csv](ANIMATION_ADOPTION_MATRIX.csv) | 項目別の採用・不採用マトリクス |
| [ANIMATION_ARCHITECTURE.md](ANIMATION_ARCHITECTURE.md) | JS/Java 構成、更新パイプライン、優先度合成、ライフサイクル |
| [CHARACTER_MOTION_CATALOG.md](CHARACTER_MOTION_CATALOG.md) | 27 スタイル・54 動作・20 感情・10 ルーティン・4 シナリオ |
| [EMOTION_TO_MOTION_REPORT.md](EMOTION_TO_MOTION_REPORT.md) | 感情の 6 フェーズ・OCC 数値写像・残差・検証 |
| [NONVERBAL_HUMOR_REPORT.md](NONVERBAL_HUMOR_REPORT.md) | 非言語ユーモア/ツッコミ 10 ルーティンと限界 |
| [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md) | JVM 仮想負荷・ヘッドレス Edge 実行性能・メモリ・APK 差分 |
| [PHASE14_INTEGRATION_HANDOFF.md](PHASE14_INTEGRATION_HANDOFF.md) | 独立アダプタ、段階フラグ、ロールバック、実配線手順 |
| [VIDEO_DEMO_GUIDE.md](VIDEO_DEMO_GUIDE.md) | 4 デモの内容・ファイル一覧・生成方法・イベント JSON |
| [FAILURE_CASES.json](FAILURE_CASES.json) | 検証済み拒否/失敗ケース・既知限界・未実施項目 |
| [LICENSE_AUDIT.md](LICENSE_AUDIT.md) | 素材・OSS・ツールの権利確認記録 |
| [REPRODUCE.md](REPRODUCE.md) | 再現手順（ビルド・テスト・デモ・性能・APK） |
| [PROGRESS.md](PROGRESS.md) | 作業ログと検証結果 |
| [RESEARCH_STATE.json](RESEARCH_STATE.json) | 機械可読な状態サマリ |

## 実エンジン描画のデモ（4 本・各 34〜40 秒）

| デモ | 長さ | MP4 (新エンジン) | GIF | 旧 vs 新 比較 | コンタクトシート | 透過 PNG | イベント |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A. ゲーム共同プレイ (`game_coplay`) | 38s | [v2 mp4](demos/phase2/game_coplay_v2.mp4) | [gif](demos/phase2/game_coplay_v2.gif) | [mp4](demos/phase2/game_coplay_compare.mp4) / [png](demos/phase2/game_coplay_compare.png) | [png](demos/phase2/game_coplay_v2_contact.png) | [png](demos/phase2/game_coplay_transparent.png) | [json](demos/phase2/game_coplay_events.json) |
| B. アニメ共同鑑賞 (`anime_coview`) | 40s | [v2 mp4](demos/phase2/anime_coview_v2.mp4) | [gif](demos/phase2/anime_coview_v2.gif) | [mp4](demos/phase2/anime_coview_compare.mp4) / [png](demos/phase2/anime_coview_compare.png) | [png](demos/phase2/anime_coview_v2_contact.png) | [png](demos/phase2/anime_coview_transparent.png) | [json](demos/phase2/anime_coview_events.json) |
| C. 勉強共同体験 (`study_focus`) | 38s | [v2 mp4](demos/phase2/study_focus_v2.mp4) | [gif](demos/phase2/study_focus_v2.gif) | [mp4](demos/phase2/study_focus_compare.mp4) / [png](demos/phase2/study_focus_compare.png) | [png](demos/phase2/study_focus_v2_contact.png) | [png](demos/phase2/study_focus_transparent.png) | [json](demos/phase2/study_focus_events.json) |
| D. ユーモア・内輪ネタ (`humor_inside_joke`) | 34s | [v2 mp4](demos/phase2/humor_inside_joke_v2.mp4) | [gif](demos/phase2/humor_inside_joke_v2.gif) | [mp4](demos/phase2/humor_inside_joke_compare.mp4) / [png](demos/phase2/humor_inside_joke_compare.png) | [png](demos/phase2/humor_inside_joke_v2_contact.png) | [png](demos/phase2/humor_inside_joke_transparent.png) | [json](demos/phase2/humor_inside_joke_events.json) |

- **取得方法**: ヘッドレス Edge (CDP) 上で実際の JS エンジン (`engine.js`) の `update()` + `render(ctx, 640, 640)` を実行し、その Canvas 出力を 24fps でキャプチャ（旧エンジン比較は `6cfc0c4` のエンジンを 12fps で同条件キャプチャ）。背景・字幕バーは公開用に外側で合成。詳細は [VIDEO_DEMO_GUIDE.md](VIDEO_DEMO_GUIDE.md)。
- 実行ランナー: [demos/phase2/runner.html](demos/phase2/runner.html)（27 WebP + 新旧エンジン埋込）。単体プレビュー: [Engawa-Animation-Engine.html](Engawa-Animation-Engine.html)（`python build.py` で生成、Phase 2 UI に更新済み）。
- 注意: 旧 `demo_coviewing_36s.gif` (`render_demo_gif.py`) は **Python/Pillow による近似静止画合成** であり実エンジン描画ではない。履歴として残しているが Phase 2 の証拠には使わない。

## 実装ハイライト

- **JS** (`engine.js`): 27 `STYLES` / 54 `ACTIONS_53` / 36s `COVIEWING_DEMO` を維持し、20 `EMOTION_SPECS`、10 `HUMOR_ROUTINES`、4 `DEMO_SCENARIOS`、`EmotionDynamics`（6 フェーズ・残差・OCC 数値写像）、層別 `CharacterAnimationEngine`（緊急 100 > ルーティン 55 > 感情 50 > アクション 40 > 環境 10）、髪/リボンばね、シード付き自然瞬き、口パク保護、舞台配置、`lowPower/paused/stopped`、テレメトリを追加。
- **Java** (`engawa/app/src/main/java/dev/engawa/anim/`): Phase 1 のポータブル描画層を製品 `app` モジュールへ移設（`character-animation-engine/android/` から移動、`EngineTest.java` は同所に残置）。`CharacterRigState` を拡張し `EmotionDynamics.java`, `HumorRoutines.java`, `MotionHash.java` を追加。`CanvasAdapter` 経由の描画で JVM テスト可能。
- **Phase 14 アダプタ** (`engawa/app/src/main/java/dev/muse/plus/`): `CharacterAnimationFlags`（`characterAnimationV2` マスター + `LayeredMotion` / `EmotionDynamics` / `Humor`、既定 LEGACY、release は常に LEGACY）と `CharacterAnimationPhase14Adapter`（`EmbodiedBody` 同期、`EmbodiedReactionScheduler` + `BodyEvidenceGate` 経由の DISTILLED 反応、`OccAppraisal.Reading` の数値 OCC、`Voice` mouth 口パク、`RuntimeBudget` ライフサイクル、`stop`/`resetSession`）。**製品描画経路・Phase 14 ブランチは未変更**。
- **新規素材・追加依存・有料 API・GPU・エミュレータ・実機: すべて 0**。

## 検証結果（サマリ）

| 検証 | 結果 |
| --- | --- |
| JVM テスト (`:app:testDebugUnitTest`) | **664 / 664 pass**（既存 623 + 新規 41）、失敗 0・エラー 0・スキップ 0、124 クラス |
| Lint (`:app:lintDebug`) | **0 errors / 40 warnings**（Phase 14 と同数） |
| Debug APK (`:app:assembleDebug`) | 成功 **108,936,069 bytes**（Phase 14 比 **+65,536 bytes / +0.0602%**）、SHA-256 `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5` |
| JS 回帰テスト (`tests/engine_v2.test.mjs`) | **12 / 12 pass** |
| 単体 HTML UI スモーク (`tests/ui_smoke.mjs`) | 例外 0、シナリオボタン 4、ルーティン 10 |
| スタンドアロン `EngineTest` | PASS（27 styles, 54 defs, 8 channels, 5396 draw ops） |
| 性能（JVM 仮想 30 分/2 時間 @30/60fps） | 全 5 走行で例外・無効 ID・口パク競合 0、出力有限、平均 0.0007〜0.0039 ms/frame（モック Canvas） |
| 性能（ヘッドレス Edge 実 JS, 640×640, ソフトウェア） | v2 平均 1.19〜1.44 ms/frame、p99 1.9〜3.6 ms、rAF 60fps 維持、予算内訳は [PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md) |
| 実機 / エミュレータ / release APK / 実機性能 | **未実施（未検証）** |

## クイック再現

```powershell
# 1) HTML とランナー生成
cd character-animation-engine
python build.py
python build_demo_runner.py

# 2) JS テスト・UI スモーク
node tests/engine_v2.test.mjs
node tests/ui_smoke.mjs

# 3) デモ再生成（約2〜4分、ヘッドレス Edge + ffmpeg）
node tools/capture_demos.mjs

# 4) 性能計測
node tools/bench_runtime.mjs
node tools/bench_memory.mjs

# 5) Android テスト・lint・APK
cd ..\engawa
$env:ANDROID_HOME = "C:\Users\junca\AppData\Local\Android\Sdk"
.\gradlew.bat --offline :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
```

詳細は [REPRODUCE.md](REPRODUCE.md)。

## ディレクトリ構成

```text
character-animation-engine/
  engine.js                     # Phase 2 JS エンジン本体
  template.html / build.py      # 単体 HTML プレビュー（Engawa-Animation-Engine.html）
  demo_runner_template.html / build_demo_runner.py  # デモランナー（demos/phase2/runner.html）
  legacy/engine_v1.js           # Phase 1 (6cfc0c4) エンジン（旧比較用）
  tools/                        # CDP クライアント、キャプチャ、エンコード、性能・メモリ計測
  tests/                        # JS 回帰テスト、UI スモーク
  perf/CharacterAnimationPerf.java  # JVM 性能ハーネス
  measurements/                 # 計測 JSON、カタログ
  demos/phase2/                 # 4 デモの MP4/GIF/比較/コンタクトシート/透過 PNG/イベント JSON
  android/EngineTest.java       # スタンドアロン JVM テスト（本体は engawa/app へ移設）
  render_demo_gif.py / demo_coviewing_36s.gif  # Phase 1 の Python 近似（歴史的成果物）
  *.md / *.csv / *.json         # 本フェーズの 16 ドキュメント
```

## 完全性と未検証事項（要約）

- **完了**: 既存 27 表情/54 定義/53 ID の維持、連続リグ拡張、感情時間モデル、非言語ユーモア 10 種、4 本の実エンジンデモ、性能/メモリ計測、Phase 14 アダプタ + 段階フラグ、41 新規テスト、全 16 ドキュメント、ビルド・lint・APK 確認。
- **未実施・未検証**: 実 Android 端末での描画/FPS/熱/電池/タッチ、共有エミュレータ（未許可のため未使用）、release ビルド・署名、`androidTest` 実行、数時間のブラウザ連続動作、人間による自然さ評価、JS-Java の全フレーム一致、製品描画経路への実配線。
- **既知の制約**: 手・腕・小道具・漫画記号のジェスチャーは新規原画が必要で未実装（`needsNewArt` に明記）。Java/JS の描画は既存 WebP とプロシージャル口形状の組み合わせ。旧 `renderer.patch` は未適用。

## 権利・ライセンス

東北イタコ © 株式会社 SSS LLC。Engawa は非公式・非商用・無料の研究実装であり、公式製品・公式素材ではない。キャラクター素材の利用条件は [ASSET_LICENSE.md](../ASSET_LICENSE.md) と [RIGHTS_AND_DISTRIBUTION.md](../RIGHTS_AND_DISTRIBUTION.md) を維持し、コードのライセンスと区別される。詳細は [LICENSE_AUDIT.md](LICENSE_AUDIT.md)。
