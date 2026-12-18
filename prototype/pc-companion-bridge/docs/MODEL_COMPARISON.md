# 既存研究の ONNX モデル比較（Stage6 成果物）

Stage6（`research/perception-stage6`）に保存されている ONNX ウェイトを、本試作のホスト PC 上で読み取り専用で検証しました。ウェイトは本ブランチに含めていません。生データは [results/stage6_onnx_probe.json](../results/stage6_onnx_probe.json)、実行コードは [src/Engawa.Stage6Probe/Program.cs](../src/Engawa.Stage6Probe/Program.cs) です。

```powershell
# 再実行例（weights はローカルの Stage6 worktree を指定）
src\Engawa.Stage6Probe\bin\Release\net10.0-windows\Engawa.Stage6Probe.exe `
  --weights C:\...\Engawa-research-stage6\research\real-world-cognition-lab\stage6\weights `
  --fixtures tests\fixtures\stage6_synthetic `
  --out results\stage6_onnx_probe.json
```

検証環境: Ryzen 5 8645HS / Windows 11 / .NET 10.0.11 / Microsoft.ML.OnnxRuntime 1.23.2（CPU EP、`IntraOpNumThreads=1`）。

## 1. ホストで実際に試した結果

| モデル | ファイルサイズ | ロード | 推論（ホスト CPU） | 結果・備考 |
|---|---:|---:|---:|---|
| ゲーム HUD CNN fp32 `s6_game_hud_cnn.onnx` | 325,873 B | 130.4 ms（初回・ランタイム初期化込み） | 平均 **1.09 ms** / p50 1.04 / p95 1.32（100 回、実フィクスチャ入力） | 実行成功。**モード C に採用** |
| ゲーム HUD CNN 動的 INT8 `_int8.onnx` | 96,068 B | — | — | **失敗**: `ConvInteger(10)` を ONNX Runtime 1.23.2 CPU EP が実装していない |
| 音声 CRNN v2 fp32 `s6_audio_crnn_v2.onnx` | 1,216,332 B | 17.5 ms | 平均 **11.2 ms** / p50 11.2 / p95 12.1（30 回、ゼロ入力） | ロード・実行は成功。ただし **未統合**（下記） |
| 音声 CRNN v2 動的 INT8 | 706,928 B | — | — | 失敗: `ConvInteger` 未実装 |
| 音声蒸留学生 fp32 `s6_audio_student_distilled.onnx` | 43,364 B | — | — | **ロード失敗**: 外部テンソルファイル `s6_audio_student_distilled.onnx.data` が Stage6 weights に存在しない |
| 音声蒸留学生 動的 INT8 | 237,222 B | — | — | 失敗: `ConvInteger` 未実装 |
| ReID MobileNetV3-small CE fp32 `s6_reid_mobilenetv3_ce.onnx` | 4,449,060 B | 47.3 ms | 平均 **1.20 ms** / p95 1.70（15 回、ゼロ入力） | 実行は成功。**未統合**（人物検出・追跡なし、MOT17 非商用、学習ヘッドは未知 ID で弱い） |
| ReID CE 動的 INT8 | 1,298,946 B | — | — | 失敗: `ConvInteger` 未実装 |

推論は 1 スレッド設定での単発実行です。音声 CRNN と ReID は**ゼロテンソルでの速度測定のみ**で、前処理・精度評価は行っていません。

### 動的 INT8 と外部データ欠落について

- Stage6 の動的 INT8 エクスポートは量子化済み Conv を `ConvInteger` ノードとして含みます。Microsoft.ML.OnnxRuntime 1.23.2 の Windows CPU ExecutionProvider はこのノードを実装していないため、ロードまたは推論時に `NotImplemented` になります。Stage6 の Colab 環境（別バージョンの ONNX Runtime / 別エクスポート）では動いていた可能性がありますが、**本試作環境では fp32 のみ利用可能**でした。
- 本試作の `HudOnnxModel` はロード時にゼロテンソルで互換性セルフチェックを行い、実行不能なモデルは明確なエラーを出して利用不可にします（モード C は OCR のみにフォールバック）。自動探索は fp32 を優先します。INT8 を使いたい場合は QDQ 形式や fp16 への再エクスポート、または対応ランタイムでの再検証が必要です。
- `s6_audio_student_distilled.onnx` は外部データ参照型で、`.onnx.data` が保存されていないため単体ではロードできません。再エクスポートまたはデータファイルの再取得が必要です。

## 2. HUD CNN の簡易サニティ検査（一般化精度ではない）

12 枚の合成フィクスチャ（6 ジャンル × イベントオーバーレイ、128×128、Stage6 の自作レンダラー文法を再現。`scripts/make_stage6_fixtures.py` で生成、`tests/fixtures/stage6_synthetic/`）に対する fp32 モデルの出力:

| 指標 | 値 |
|---|---:|
| HP MAE | 23.77 |
| MP MAE | 18.32 |
| リソース MAE | 40.96 |
| スコア MAE | 3332.95 |
| 進行度 MAE | 18.58 |
| アイテム数 MAE | 1.36 |
| danger 正解率 | 1.00（12/12） |
| イベント top-1 正解率 | 0.667（8/12） |

- これは **同じ合成レンダラー文法** の手書き状態 12 枚に対するパイプライン／パリティのサニティ検査であり、独立テストでも一般化精度でもありません。画像は GDI+ の高品質リサンプルで 96×96 に変換しており、学習時の PIL リサンプルと完全には一致しません。
- Stage6 の公式評価（未見 2 ジャンル 840 フレーム、イベント macro-F1 0.874、HP MAE 15.5 等）より数値が悪いのは、この違いとサンプル数の少なさによるものです。
- 精密な数値回帰（スコア・HP 等）が弱いことは Stage6 の既存報告と整合的です。対象タイトルでの校正がないため、本試作は HUD 出力を `game_state` / `game_event` の `state="uncertain"`（信頼度上限 0.70）として送信し、事実として扱いません。

## 3. PC ブリッジへの適性比較

| モデル | 用途 | 本試作での扱い | 理由 |
|---|---|---|---|
| **ゲーム HUD CNN fp32** | ゲーム画面の状態・イベント予測 | **モード C で任意利用** | 0.33MB・1.1ms と軽量で PC 側推論に適する。ただし合成ミニゲーム学習・実ゲーム未検証のため `uncertain` 扱い |
| 音声 CRNN v2 fp32 | 50 クラス音響イベント | 未統合（速度のみ測定） | (1) 16kHz モノラル 5 秒 → 64×501 log-mel の前処理が別途必要、(2) Stage6 報告の clean top1 0.5425 / macro-F1 0.4963、イベント precision 0.186 と低く、誤発火が多い、(3) ESC-50 由来の非商用研究ライセンス。ブリッジの音声観測はレベル検出に留めるのが妥当 |
| 音声蒸留学生 | 軽量音響イベント | 未統合 | 外部データ欠落でロード不能。精度・ライセンスも上記と同様 |
| ReID MobileNetV3-small | 人物再同定 | 未統合 | ブリッジには人物検出器・追跡器がなく、PC 側で人物 ID を出す構成ではない。MOT17 非商用ライセンス。速度だけなら軽量だが要件に対して過剰 |
| CLAP 線形ヘッド | 音響イベント（高精度） | 対象外 | ヘッド 0.10MB でも CLAP backbone が約 614MB・VRAM 約 1GB で PC 常駐に不適。重みも一部未保存 |
| Speech U-Net | 音声強調 | 対象外 | Stage6 で SNR5/0 の ASR を悪化、イベント認識も破壊すると報告済み |
| Whisper-small 等の ASR | 音声書き起こし | 対象外 | T4 で約 0.8 秒/クリップ、研究用。ブリッジの要件は「再生音声取得」であり、生音声を送らずレベルに留める設計。導入する場合は別途 ASR パイプラインとプライバシー設計が必要 |

## 4. 二重認識を避ける構成（研究メモ）

- **モード A/C**: PC が OCR（+ C は HUD CNN）を実行し、Android はイベントを受け取って認知・反応に使うだけにします。Android 側で同じ画面の OCR や HUD 推論を再実行しません。
- **モード B**: PC は差分と JPEG 化だけを行い、Android が必要時にのみ画像認識を行います。PC 側は OCR を実行しないため、同じフレームを二重に処理しません。
- **音声**: 現状は PC でレベルイベントのみ生成し、Android 側で音声認識を二重実行しません。音声 CRNN を将来導入する場合も、PC 側でイベント化して構造化結果だけを送る（モード C 型）のが筋です。
- **どのモデルを PC に置くかの基準**: (a) PC で常時動かして CPU/GPU 負荷が小さい、(b) スマホ側の電池・発熱を減らす、(c) 生データを送らずに済む、(d) 対象ドメインで校正済み、の 4 点を満たすものだけを PC 側に置くべきです。今回の検証では HUD CNN fp32 だけが (a)(c) を満たし、(d) は未達のため `uncertain` 扱いとしました。

## 5. ライセンスと再配布

- ゲーム HUD CNN: 自己作成合成データ由来（研究試作）。実ゲーム未検証。
- 音声 CRNN・蒸留学生・CLAP ヘッド: ESC-50（CC BY-NC 4.0）由来の非商用研究限定。
- ReID ヘッド: MOT17 由来の非商用研究限定。ImageNet 事前学習 MobileNetV3 は BSD 系。
- 詳細は Stage6 の `LICENSE_AUDIT.md` / `MODEL_COMPARISON.csv` / `ANDROID_MODEL_HANDOFF.md` を参照。
- 本ブランチはウェイトを同梱せず、実行時にローカルパスを参照するだけです。製品化・APK 同梱時には再学習・ライセンス再確認・再配布可否の判断が別途必要です。
