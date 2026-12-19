# Phase 10 Stage 7 統合レポート（JudgementV4 / HGB7 shadow / 長編動画イベントタイムライン）

対象研究: `Engawa-research-stage7`（`research/multimodal-stage7`、参照 SHA
`3c7b11402918d754f870baec31c1290b8d9d4330`）および長編動画イベントモデル研究のイベント契約。
統合 commit: `aa70e5e`（初期統合）、`c86d4e2`（E2E 配線修正）。

## 1. 統合方針

- Stage 7 の判断モデルは **Java 移植**（画像/音声のデコード以外）で取り込み、`JudgementV4Gate` を通じて
  **既定 legacy / shadow / v4** を切替可能にした。研究の重みファイルは必要な 1 件（HGB7 JSON）のみ同梱し、
  ライセンス制限・品質不足・破損重みは同梱しない（`Stage7ModelPolicy` とテストで強制）。
- 長編動画向けの共通イベント契約・イベントタイムラインを実装し、画面観察・OCR・ASR・音響推定・
  人物・結果を `MuseOverlay` から取り込む。推測・因果・伏線・予測は強制的に `inferred`（仮説）扱い。
- 既定の判断経路は Phase 9 のまま（`legacy`）。v4 と HGB7 は未知データでの精度検証が済むまで
  既定 OFF（shadow/切替可能）。

## 2. 構成要素

### 2.1 `JudgementV4`（Java 移植）と `JudgementV4Gate`

- 移植内容: 質問意図分類、BM25 検索、スキーマ状態（observed/inferred/uncertain/retracted）、有効期限、
  上書き（supersedes）、未来情報・推測・予測証拠の拒否、エンティティ/類似イベントの曖昧性ゲート、
  矛盾解決、順序質問・質問タイプのゲート。PNG/WAV デコード等の研究入出力以外を移植。
- `JudgementV4Gate`（設定キー `judgementV4Mode`）:
  - `legacy`（**既定**）: v4 を実行せず従来回答を返す。
  - `shadow`: v4 を比較のためだけに実行し、数値カウンタ（calls / v4Answered / legacyAnswered / agree /
    lastReason、テキストなし）を記録して legacy 回答を返す。
  - `v4`: v4 の回答または棄権を返す（未検証のため既定にしない）。
- 実行時接続: `MuseOverlay` の共通イベントタイムラインとデバッグレポート、`ChatPanel`・`AutonomyHost` の
  文脈/質問応答、`EventTimeline.judgementVisible()`（撤回・上書き・期限切れを含む判断用ビュー）。

### 2.2 `HgbScreenChangeModel` と `Hgb7Shadow`

- 研究の HistGradientBoosting 画面変化モデル（220 木・80 特徴・閾値 0.28、`frame_hgb_stage7_features_80.json`、
  1,246,802 bytes）を Java で推論する `HgbScreenChangeModel` を実装。
- 40 件の Stage 7 フィクスチャ（`src/test/resources/stage7_hgb7_fixture.json`）に対し期待確率と最大絶対誤差
  5e-4 未満で一致（`Stage7JudgementHgbTest.hgb7TreeInferenceMatchesStage7Fixture`）。
- `Hgb7Shadow`: `ScreenAccess` の同一フレームキャプチャ上で、設定 `hgb7Shadow`（**既定 false**）が ON のときだけ
  影評価し、`ScreenChangeAnalyzer` の判定と比較した数値（比較数・一致数・legacy 陽性・モデル陽性）のみを記録。
  判断には一切使わない（`ScreenChangeAnalyzer` が権威）。

### 2.3 共通イベント・タイムライン（長編動画）

| クラス | 役割 |
|---|---|
| `CommonEvent` | Common Event v1 の厳格なエンベロープ。必須キー・イベント種別・出所・状態・確率範囲・未来時刻などを検証し、不正は fail-closed。JSON ラウンドトリップ。 |
| `NarrativeEventProfile` | 長編動画の 10 種の物語イベントを Common Event 種別へクロスウォーク。`causal_link` / `foreshadow_hint` / `prediction` は上流が `observed` と主張しても `inferred` に強制し、理由を付与。 |
| `EventTimeline` | イベントの永続タイムライン。gzip 圧縮 JSONL を Base64 で保存。未来情報（available_ms/media_ms が現在/キャップ超過）を拒否、重複検出、訂正（supersedes）・撤回（retraction）、作品単位削除、全消去。`visible()` / `judgementVisible()` / `search()` / `promptContext()` を提供。プロンプト文脈は低信頼の音響タグ（confidence < 0.45）を除外し、OCR/字幕/ASR の重複テキストを正規化して除き、行数・長さを上限化し、仮説をラベル付けする。 |
| `MuseOverlay.trackEvent()` / 知覚連携 | `rememberFrame()` が画面テキスト（OCR/ヒューリスティック）・場面転換・ゲーム結果・人物観測を `CommonEvent` にして投入。`words()` が ASR/音声イベントを、`acoustic()`/`sound()` が音響推定を投入する。 |

- 実行時配線: `MuseOverlay`（`rememberFrame`, `words`, `acoustic`, `sound`, `trackEvent`、`debugReport` の
  「共通イベント」行、`TimelineStats`）、`ChatPanel` と `AutonomyHost` のプロンプト文脈、`MainActivity` の
  デバッグ表示。`EventTimeline.get(context)` は `NarrativeMemory.Persistence` 上に永続化する。
- デバッグレポートはイベント件数・拒否数・重複数などの数値のみで、画面テキストや音声内容を含まない。

### 2.4 モデル採用ポリシー（`Stage7ModelPolicy`）

| ID | 状態 | 同梱 | 既定 | 理由 |
|---|---|---|---|---|
| `hgb7_screen_change` | SHADOW_OPT_IN | する | OFF | `hgb7Shadow` で影比較のみ。未知データ検証まで `ScreenChangeAnalyzer` が権威 |
| `judgement_v4` | SWITCHABLE_TEXT | する | OFF (legacy) | `judgementV4Mode` で legacy/shadow/v4。未知データ精度未検証 |
| `sensevoice_asr` | EXISTING_VERIFIED_PATH | する | 既存経路 | Phase 9 から継続。区間・確信度をイベントへ |
| `frame_mlp80_fp32` / `dynamic_int8` | RESEARCH_PROTOTYPE_NOT_BUNDLED | しない | OFF | 蒸留モデル。端末実測・実画面検証前 |
| `frame_mlp80_static_int8` | BANNED_WEIGHT | しない | OFF | 研究で F1=0.0。端末禁止 |
| `conformer_lite_audio` | NOT_BUNDLED_LICENSE | しない | OFF | ESC-50 CC BY-NC 4.0。再配布不可・混合 F1 .47 |
| `reid_mobilenetv3` | NOT_BUNDLED_LICENSE | しない | OFF | MOT17 研究用。動的 INT8 は CPU で約 11 倍遅い |
| `game_hud_gru_transformer` | NOT_ADOPTED_LOW_QUALITY | しない | OFF | 未知タイトル AUROC .40–.63、OCR 代理ラベル。HUD OCR+規則を継続 |
| `game_hud_yolo_ft` | NOT_BUNDLED_LICENSE | しない | OFF | ライセンス・データ制約。Phase 10 実行経路に不要 |

- `Stage7AdoptionPolicyTest` 2 件が、禁止重み・ライセンス制限重みの非同梱/非既定、HGB7 shadow の opt-in、
  v4 の非既定、`assets/models/stage7` に許可ファイル（`frame_hgb_stage7_features_80.json`, `README.md`）以外が
  入っていないことを検証。

## 3. テストと検証結果

- `Stage7JudgementHgbTest` 6 件:
  - HGB7 40 件フィクスチャ一致（最大誤差 < 5e-4）
  - 事実検索の根拠付き短答
  - 推測・未来質問は予測証拠なしで棄権
  - スキーマ状態（撤回・期限切れ・低確信度）の尊重
  - 矛盾解決と曖昧性ゲート
  - 順序質問・質問タイプゲート
- `TimelineProfileTest` 6 件: 共通イベント fixture の検証・ラウンドトリップと不正エンベロープ拒否、
  物語プロファイルのクロスウォーク（因果・伏線・予測の強制 inferred）、タイムラインの未来拒否・訂正・撤回・
  期限切れ・gzip JSONL 永続化・再読込・作品削除・全消去、プロンプト文脈の重複除去・低信頼音響除外・仮説ラベル。
- `Stage7AdoptionPolicyTest` 2 件（上記）。
- `Phase10LongHorizonTest`（30 日）: 30 日分のイベント + 訂正 + 撤回を gzip JSONL で永続化・再読込し、
  可視集合から期限切れ/撤回/上書きを除外、プロンプト文脈へ訂正後字幕を含め撤回・上書き前テキストを除外。
- `Phase10EndToEndTrialDeviceTest`（実時間）: シーン変化ごとに `CommonEvent` を `EventTimeline` へ投入し、
  実行中の `timelineEvents` と gzip 永続化・再読込件数の一致を端末で確認。
- `Phase10AutonomousDeviceTest`: 実行中 MuseOverlay の共通イベントタイムラインがランタイムイベントを受信し、
  デバッグレポートに「共通イベント」「判断v4」行が出ることを確認。
- 全 JVM テスト 471 件成功。端末テスト失敗 0。

## 4. 未検証・残課題

- **JudgementV4 の未知データ精度は未検証。** 既定は legacy のまま。実データでの正答率・棄権率・誤答率、
  日本語クエリでの BM25/意図分類の精度は未測定であり、`v4` を既定にすることは現時点で不採用。
- **HGB7 画面変化モデルの実画面精度は未検証。** 学習は CC-BY Blender 映画＋合成イベント、検証は固定
  フィクスチャのみ。実機・実動画での F1、SwiftShader エミュレーターでの推論コスト、電池影響は未測定。
  shadow 記録も既定 OFF のため、実運用での比較データはまだ収集していない。
- **長編動画イベント:** スキーマ・タイムライン・クロスウォークは単体・仮想時間・端末試験で検証したが、
  実際の 61 分動画でのイベント抽出精度（物語イベント分類、因果・伏線の推測品質）は研究側モデルに依存し、
  Phase 10 では研究試作として非採用（イベント契約とタイムラインのみ本番接続）。
- **実機未検証:** 実機での永続化 I/O・電池・長時間タイムラインのメモリは未測定。
