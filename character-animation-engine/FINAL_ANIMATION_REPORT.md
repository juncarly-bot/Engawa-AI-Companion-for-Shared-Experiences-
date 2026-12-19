# 最終報告 — Engawa Character Animation Engine Phase 2（Continuous Embodiment & Expressive Behavior）

- ブランチ: `feature/character-animation-engine-v2`
- 実装コミット: `a4b33345bb8e263e05a59de922586097d1a6e72b`（本節のコミット表記は後続のメタデータ更新コミットで確定。最新の履歴は `git log --oneline -3` を参照）
- プッシュ先: `origin/feature/character-animation-engine-v2`（force push なし）
- 土台: `integration/phase14-unified-companion` (`9b9745e96f0a9539ba8987e569b0092eb11f888f`) + Phase 1 (`6cfc0c42fe89d6d7e3efa8c6038bbd023006fd2e`, merge `e81ea0e`)
- 実施日: 2026-12-19〜2026-12-20

## 1. 実装した機能

1. **連続リグの時間拡張（JS + Java）**: 既存 27 表情スタイル（13 値ベクトル）・54 動作定義（53 レガシー ID + `sad_extra`）・8 独立チャンネルを維持し、以下を追加。
   - **層別合成**: `EMERGENCY 100 > ROUTINE 55 > EMOTION 50 > ACTION 40 > AMBIENT 10`。緊急はルーティン・アクションをキャンセルし回復後に戻る。ルーティン中はアクション身体オフセットを抑制。
   - **アクション・エンベロープ**: attack/hold/release + アフターグロー（二乗減衰）、FNV-1a による決定的 variation（振幅・時間スケール・左右/傾きバイアス）、アクション開始時の感情ブレンド。
   - **感情の時間モデル (`EmotionDynamics`)**: 20 シナリオ、6 フェーズ（onset/peak/sustain/release/afterglow/baseline）、強度・時間スケールとクランプ、5 系統の残差減衰、次アクション振幅 `reactionScale [0.65, 1.25]`、数値 OCC 写像（`OccAppraisal.Reading` の数値を変更せず利用）。
   - **非言語ユーモア / ツッコミ**: 10 ルーティン（pre/during/post の 3 区間、計 1.0〜2.1 秒、振幅 0.4〜1.15 想定、variation、優先度・緊急キャンセル）。新規原画が必要な要素は `needsNewArt` に明記。
   - **自然な微細運動**: シード付き不等間隔瞬き + 二重瞬き + 緊急時抑制、視線サッケード、視線先行、髪・リボンのスプリング二次運動（速度結合 + 微風）、舞台配置チャンネル（`stageX/Y/Scale`, ±64px, 0.8..1.25）。
   - **口パク保護**: 発話中は `mouthOpenEffective = max(rawH, speech*9.5)` を維持し、感情変化・緊急でも口が閉じない。終話後は通常表情へ復帰。
   - **ライフサイクル**: `ACTIVE / LOW_POWER / PAUSED / STOPPED`。低電力は二次運動・サッケードを 0.55 倍に減衰しつつ口パク保護を維持。一時停止・停止は時間を凍結。
2. **4 本のデモシナリオ**（`DEMO_SCENARIOS`）: `game_coplay` 38s / `anime_coview` 40s / `study_focus` 38s / `humor_inside_joke` 34s。各 7 シーン前後・18〜21 イベント・7 字幕行、シームレスループ。`template.html` を Phase 2 UI に更新し `Engawa-Animation-Engine.html` を再生成（1,607,847 bytes、27 WebP 埋込、シナリオ 4 ボタン + ルーティン 10 選択 + 拡張テレメトリ）。
3. **Java エンジンの製品モジュール移設と拡張**: Phase 1 の `Action53Bridge` / `CanvasAdapter` / `CharacterRigState` / `EngawaCharacterRenderer` を `character-animation-engine/android/` から `engawa/app/src/main/java/dev/engawa/anim/` へ移動（正規コピー一本化）し、`EmotionDynamics.java`, `HumorRoutines.java`, `MotionHash.java` を追加。`EngineTest.java` は同所に残して移設後ソースで PASS。
4. **Phase 14 統合アダプタ（独立・既定 OFF）**: `CharacterAnimationFlags`（`characterAnimationV2` マスター + `LayeredMotion` / `EmotionDynamics` / `Humor` の 3 サブフラグ、release は常に LEGACY）と `CharacterAnimationPhase14Adapter`（`EmbodiedBody` 同期、`EmbodiedReactionScheduler` + `BodyEvidenceGate` の DISTILLED 反応、`OccAppraisal.Reading` 数値 OCC、`Voice` の `talk_small`/`talk_large` 口パク、`RuntimeBudget` による低電力/一時停止/停止/同意撤回、`stop`/`resetSession`、`Stats`）。
5. **製品描画経路・Phase 14 ブランチは未変更**: `MuseOverlay`, `WebpMascot`, `CharacterPack`, `MascotTrack`, `Voice`, `ItakoVoice`, `EmbodiedBody`, `RuntimeBudget`, `OccAppraisal` 等は変更なし。Phase 14 ブランチ `integration/phase14-unified-companion` は `9b9745e` のまま。
6. **実エンジン描画のデモ 4 本 + 旧比較**: ヘッドレス Edge (CDP) 上で実 JS エンジンをフレームステップ描画してキャプチャ。MP4/GIF、旧 Phase 1 写像版、並置比較 MP4/PNG、コンタクトシート、透過 PNG（RGBA 640×640、約 62% 透明）、イベント JSON を生成。
7. **性能・負荷・メモリ計測**: JVM 仮想時間ハーネス（30 分/2 時間 × 30/60fps + 低電力、モック Canvas）とヘッドレス Edge 実 JS 計測（仮想固定 dt・rAF・ヒープ・ライフサイクル）。
8. **41 件の新規 JVM 回帰テスト**、JS 回帰テスト 12 件、UI スモーク、性能ハーネス。
9. **16 必須ドキュメント**と README 更新（デモリンク・確認方法・完全性・未検証事項を明記）、ルート README のドキュメント表にリンク追加。

## 2. 合否サマリ（pass / fail / not-run）

| 検証 | Pass | Fail | Not run | 備考 |
| --- | --- | --- | --- | --- |
| JVM ユニットテスト (`:app:testDebugUnitTest`) | **664** | 0 | 0 | 既存 623 + 新規 41、124 クラス、失敗・エラー・スキップ 0 |
| うち新規テスト | **41** | 0 | 0 | Rig 14 / Emotion 6 / Humor 6 / Renderer 5 / Adapter 10 |
| JS 回帰テスト (`tests/engine_v2.test.mjs`) | **12** | 0 | 0 | 全 pass |
| UI スモーク (`tests/ui_smoke.mjs`) | **1** | 0 | 0 | 例外 0、シナリオ 4、ルーティン 10 |
| スタンドアロン `EngineTest` | **1** | 0 | 0 | 5396 draw ops |
| `:app:lintDebug` | **1** | 0 | 0 | 0 errors / 40 warnings |
| `:app:assembleDebug` | **1** | 0 | 0 | APK 108,936,069 bytes |
| デモ生成（4 シナリオ × 新旧） | **4/4** | 0 | 0 | 4 本分の MP4/GIF/比較/コンタクト/透過/JSON |
| JVM 性能ハーネス走行 | **5/5** | 0 | 0 | 無効 ID 0、口パク競合 0、全出力有限 |
| Edge 性能走行（仮想 7 + rAF 3 + ライフサイクル） | **11/11** | 0 | 0 | 例外なし |
| Edge メモリ計測 | **1** | 0 | 0 | v2/v1 とも計測完了 |
| Android 実機テスト（描画/FPS/熱/電池/タッチ） | 0 | 0 | **未実施** | 端末なし。共有エミュレータは未許可のため未使用 |
| Android instrumented (`androidTest`) | 0 | 0 | **未実施** | JVM テスト・lint・assembleDebug のみ実行 |
| Release ビルド・署名付き APK | 0 | 0 | **未実施** | debug のみ |
| 人間評価（自然さ/感情/ユーモア） | 0 | 0 | **未実施** | 被験者 0 名 |
| JS-Java 全フレーム一致 | 0 | 0 | **未実施** | 同一カタログ・式を別々にテスト |

初回の新規テスト実行では 41 件中 7 件が失敗したが、エンジン不具合（開始前 evaluate、OCC 分岐順）とテスト期待値の誤りを修正し、最終的に全件成功。詳細は `PROGRESS.md` §4 と `FAILURE_CASES.json` の `resolvedDuringPhase2`。

## 3. レンダリング性能（実測と注意）

- **実機性能は未検証**。以下はデスクトップ CPU 上での代替計測。
- **ヘッドレス Edge 159・実 JS エンジン・640×640・ソフトウェア Canvas 2D** (`measurements/edge_perf.json`):
  - v2 仮想固定 dt 1/60: 平均 **1.1887〜1.4395 ms/frame**（シナリオ別）、p50 1.2〜1.3ms、p95 1.4〜2.2ms、p99 1.9〜3.6ms、最大 14.9〜28.9ms（単発スパイク）。
  - 低電力時: 平均 1.2053〜1.2070ms、p99 2.2〜2.3ms。
  - Phase 1 legacy: 平均 1.0344ms（v2 は +15〜+39% だが 60fps 予算 16.67ms の 10% 未満）。
  - 描画のみ（更新抜き）: 平均 0.8668ms、p99 1.5ms。
  - rAF 実時間ループ 8 秒: v2・legacy とも有効 60.0fps、フレーム間隔平均 16.666ms、update+render 平均 1.335〜1.447ms（v2）、25ms 超フレーム 0。
  - ライフサイクル実測: 一時停止・停止で時間増分 0.0000s、再開・低電力切替で正常進行。
- **JS ヒープ**（GC 後、`measurements/edge_memory.json`）: v2 3.65→4.06 MB（+0.41 MB / 2,400 フレーム）、v1 3.89→4.04 MB（+0.15 MB）。埋め込み素材を含むランページ全体・ヘッドレス Edge の値で、Android ART ではない。
- **JVM 仮想時間ハーネス**（OpenJDK 17.0.20.1、モック CanvasAdapter、`measurements/java_perf.json`）:
  - 5 走行（30/60fps × 30 分/2 時間 + 低電力）すべて例外・無効アクション 0、口パク競合 0、全出力有限。
  - 平均 0.00072〜0.00391 ms/frame（モック Canvas のため画素コストなし）、最大 1.0064〜3.3845ms。
  - 割当 **448.26 B/frame**、アクション開始レイテンシ p50 0.0065ms / p95 0.0165ms / p99 0.0486ms、キュー最大 0（固定スロット構成）。
- 詳細と全表は `PERFORMANCE_REPORT.md`。

## 4. APK サイズ影響

| 項目 | 値 |
| --- | --- |
| Phase 14 時点 debug APK | 108,870,533 bytes |
| Phase 2 後 debug APK | **108,936,069 bytes** |
| 差分 | **+65,536 bytes (+0.0602%)** |
| SHA-256 | `c788a530af4cea3df1df2febdc633548fe8ee4f82c7a97b94bf2e988b9d582c5` |
| 追加依存・ネイティブ・新規素材 | 0 |

release APK のサイズ・署名は未検証。

## 5. デモの場所

すべて `character-animation-engine/demos/phase2/`:

| デモ | 長さ | ファイル（接頭辞） |
| --- | --- | --- |
| A. ゲーム共同プレイ | 38s | `game_coplay_{v2.mp4, v2.gif, v2_contact.png, legacy.mp4, compare.mp4, compare.png, transparent.png, events.json}` |
| B. アニメ共同鑑賞 | 40s | `anime_coview_{v2.mp4, v2.gif, v2_contact.png, legacy.mp4, compare.mp4, compare.png, transparent.png, events.json}` |
| C. 勉強共同体験 | 38s | `study_focus_{v2.mp4, v2.gif, v2_contact.png, legacy.mp4, compare.mp4, compare.png, transparent.png, events.json}` |
| D. ユーモア・内輪ネタ | 34s | `humor_inside_joke_{v2.mp4, v2.gif, v2_contact.png, legacy.mp4, compare.mp4, compare.png, transparent.png, events.json}` |

共通: `runner.html`（実行ランナー）, `catalog.json`, `capture_manifest.json`, `demo_assets_manifest.json`。全 47,941,601 bytes。案内は `VIDEO_DEMO_GUIDE.md`。旧 `demo_coviewing_36s.gif` は Python/Pillow 近似の歴史的成果物で Phase 2 の証拠ではない。

## 6. 残存する不具合・限界・未検証

1. **実機未検証**: Android 実機での描画、FPS、フレーム時間、発熱、電池、ART メモリ、タッチ、起動時間はすべて未計測。共有エミュレータは未使用。
2. **製品未接続**: アダプタはテストからのみ呼ばれる。`MuseOverlay`/`WebpMascot` への配線、`CanvasAdapter` の実 Android Canvas 実装、段階リリースは Phase 15 の作業。既定レンダラーは従来のまま。
3. **新規原画が必要な非言語表現**: 手・腕・小道具・漫画記号（手刀ツッコミ、腰に手、電球、吹き出し等）は未実装。既存 27 表情と身体・視線・眉・耳・髪の近似に留まる。
4. **描画の見た目**: Java レンダラーは口形状等をプロシージャルに近似しており、Stage 2 の顔合成と完全一致しない。JS プレビューと Java 描画の見た目一致は未確認。既存 Phase 1 研究の `renderer.patch` は未適用。
5. **感情モデルの妥当性**: 20 シナリオ・OCC 閾値・posture は著者設計のヒューリスティックであり、人間評価・実データ検証なし。JS と Java の全フレーム一致テストなし。
6. **release / 署名 / `androidTest`**: 未実行。
7. **長時間安定性**: ブラウザ連続数時間のヒープ安定性は未検証（2,400 フレームの GC 後増分 +0.41MB のみ確認）。
8. **音声同期**: ルーティン・感情はシナリオ時刻駆動で、実際の音声の間や韻律とは未同期。
9. **デモの性質**: デスクトップのヘッドレス Edge による事前レンダリング（ソフトウェア Canvas）であり、Android 実機の録画・リアルタイム性能の証拠ではない。v2 フレーム数は `floor(duration*24)-1` のため MP4 は 0.04 秒短い（37.96 秒等）。

## 7. ドキュメント一覧（すべて `character-animation-engine/`）

`FINAL_ANIMATION_REPORT.md`（本ファイル）, `EXISTING_ANIMATION_AUDIT.md`, `OSS_ANIMATION_COMPARISON.md`, `ANIMATION_ADOPTION_MATRIX.csv`, `ANIMATION_ARCHITECTURE.md`, `CHARACTER_MOTION_CATALOG.md`, `EMOTION_TO_MOTION_REPORT.md`, `NONVERBAL_HUMOR_REPORT.md`, `PERFORMANCE_REPORT.md`, `PHASE14_INTEGRATION_HANDOFF.md`, `VIDEO_DEMO_GUIDE.md`, `FAILURE_CASES.json`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`。加えて `README.md`（デモ・確認方法・完全性・未検証をリンク）, `TEST_RESULTS.md`（更新）, ルート `README.md`（リンク追加）。

## 8. コミット・プッシュ

- 実装コミット: `a4b33345bb8e263e05a59de922586097d1a6e72b`（コード・デモ・計測・ドキュメント一式）
- メタデータ更新コミット: 本ファイルと `RESEARCH_STATE.json` に実装コミットを記録した小コミット（ブランチ先頭、`git log -1` で確認可能）
- プッシュ先: `origin` の `feature/character-animation-engine-v2`（通常 push、force push なし）
- 変更していないもの: `main`、`integration/phase14-unified-companion`（`9b9745e`）、他の研究ブランチ、既存タグ、製品既定レンダラー、Phase 14 ブランチのファイル。

## 9. 制約遵守の確認

- 有料 API 呼び出し: 0 / GPU: 未使用 / 新規素材・有料素材: 0 / 個人データ: なし / エミュレータ: 未使用 / 実機: なし
- 既存 53 動作 ID 維持（`Action53Bridge.LEGACY_53_IDS` と新規テストで確認）
- 東北イタコ © 株式会社 SSS LLC、非公式・非商用。`ASSET_LICENSE.md` 条件を維持（`LICENSE_AUDIT.md`）。
