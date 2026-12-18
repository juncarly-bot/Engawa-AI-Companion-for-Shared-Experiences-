# Stage 6 CU・GPU利用状況（CU_USAGE）

## 1. 結論（最終確認 2026-12-19 02:41 JST、Colab CLI `usage` / `sessions`）
| 項目 | 値 |
|---|---|
| 開始残高（Stage5終了時） | **122.20 CU** |
| 終了残高 | **121.00 CU** |
| Stage6消費 | **1.20 CU**（上限40 CUの3.0%） |
| 予備28 CUの維持 | **維持**（121.00 ≥ 28。予備を超える余剰 93.00 CU） |
| 使用アクセラレータ | **T4のみ**（1.32 CU/hr）。L4/A100等は未使用 |
| 有料API・追加課金 | **なし（0件、$0）** |
| 終了時 `sessions` | **No active sessions found on server**（空） |
| 終了時 `Active assignments` | **0** |
| 終了時 `Usage rate` | **0.00/hr** |

## 2. 残高推移（各セッション停止直後の `usage` 実測）
| 順 | セッション/作業 | 残高 [CU] | 消費 [CU] | 主な内容 |
|---:|---|---:|---:|---|
| 0 | Stage5終了時点 | 122.20 | — | 起点 |
| 1 | 追跡・ReID（T4）＋音響v1初期 | 121.92 | 0.28 | MOT17 ReID学習・追跡評価、音響CRNN v1学習（評価式エラー→後修正） |
| 2 | `engawa-stage6-aud3` | 121.87 | 0.05 | 音響CRNN v1＋CLAP zero-shot評価（成功） |
| 3 | `engawa-stage6-enh` | 121.78 | 0.09 | 音声強調U-Net学習→istft次元エラー（失敗） |
| 4 | `engawa-stage6-enh2` | 121.74 | 0.04 | 音声強調U-Net＋Whisper small/base CER・環境音保持（成功） |
| 5 | `engawa-stage6-audv2` | 121.53 | 0.21 | CLAPヘッド学習＋CRNN v2学習＋ONNX出力（成功） |
| 6 | `engawa-stage6-multi` | 121.51 | 0.02 | ゲームHUD CNN（成功）、フレーム選択（デバイス不一致で失敗）、ReID ONNX export（成功） |
| 7 | `engawa-stage6-rest` | 121.26 | 0.25 | フレーム選択（成功）、ゲームONNX export（ファイル名不一致で失敗）、蒸留（クリップ次元エラーで失敗）※セッション開始/execに待機が発生 |
| 8 | `engawa-stage6-final` | 121.00 | 0.26 | ゲームONNX export（成功）、蒸留（成功・ONNX出力含む） |
| | **合計** | **121.00** | **1.20** | |

## 3. GPU実行時間（ログのタイムスタンプ基準・参考値）
CUが課金上の正式値。以下は各GPUスクリプトのログ内タイムスタンプのspan（アップロード/ダウンロード/セッション準備/待機は含まない）:
| 作業 | ログ | span [s] | 成否 |
|---|---|---:|---|
| 追跡・ReID（初回） | `gpu/s6_tracking.log` | 119 | 失敗/準備（再実行） |
| 追跡・ReID（成功） | `gpu/s6_tracking2.log` | 207 | 成功 |
| 音響イベントv1（試行1） | `gpu/s6_audio_event.log` | 104 | 失敗（AxisError以前） |
| 音響イベントv1（試行2） | `gpu/s6_audio_event2.log` | 111 | 失敗（AxisError→ValueError） |
| 音響イベントv1（成功） | `gpu/s6_audio_event3.log` | 185 | 成功 |
| 音声強調（失敗） | `gpu/s6_enhance.log` | 51 | 失敗（istft次元） |
| 音声強調・ASR（成功） | `gpu/s6_enhance2.log` | 380 | 成功 |
| 音響イベントv2・CLAPヘッド（成功） | `gpu/s6_audio_event_v2.log` | 474 | 成功 |
| ゲームHUD CNN（成功） | `gpu/s6_game.log` | 26 | 成功 |
| フレーム選択（失敗） | `gpu/s6_frame.log` | 0 | 失敗（デバイス不一致） |
| フレーム選択（成功） | `gpu/s6_frame2.log` | 143 | 成功 |
| ReID ONNX export（成功） | `gpu/s6_export_reid.log` | 1（ログ内のみ） | 成功 |
| ゲームONNX export（試行・失敗/成功） | `gpu/s6_export_game.log` | 各自数十秒 | 3回目で成功（パリティ一致） |
| 蒸留（試行1・失敗） | `gpu/s6_distill_audio.log` | 566 | 失敗（クリップ次元） |
| 蒸留（成功） | `gpu/s6_distill_audio2.log` | 706（17:28:20–17:40:06） | 成功 |
- 成功runのログspan合計は約 **35分**（2,140秒前後）、失敗・再試行分は約 **16分**（約990秒）。これにセッション起動・アップロード・ダウンロード・待機が加わり、課金上は1.20 CU（T4 1.32 CU/hr換算で約54.5分相当）となった。
- 長時間学習は各スクリプトが学習済み重みを `/content/s6_outputs` に保存し、各exec直後にdownload・確認した（checkpoint運用）。ただしCLAP埋め込み等の中間計算はセッション破棄時に失われ、蒸留の再実行で再計算が発生した（CU消費の一因、軽微）。
- CPUで足りる処理（Stage5監査、v3評価、イベントfixture検証、統合replay、テーブル・マニフェスト生成、文書）はすべてローカルCPUで実行し、CU消費はない。
