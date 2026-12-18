# Stage 3 CU 使用実績（最終確認）

## 1. 残高と消費
| 項目 | 値 |
|---|---|
| 第三次研究 開始時残高 | **125.25 CU** |
| 最終残高 | **124.03 CU** |
| 第三次研究 新規消費 | **1.22 CU** |
| 新規消費上限 | 90 CU（遵守、消費率 約 1.4%） |
| 最低予備残量 | 28 CU（最終残高 124.03 CU、余裕 96.03 CU） |
| L4 実測レート（開始時・終了時） | 2.73 CU/hr（run 中）／最終 `usage` 0.00 CU/hr |
| 同時 GPU セッション | 最大 1（`engawa-stage3-l4` のみ） |
| 最終 `sessions` | **No active sessions found** |
| 最終 `usage` | Active assignments **0**、Usage rate **0.00/hr** |

- 起動中の実測: 21:17 頃 125.25 CU → 21:35 頃 124.47 CU → 21:42 停止直前 124.03 CU。増分は約 0.8〜0.9 CU 前後だが、最終的な残高差分 **1.22 CU** を正式な第三次消費として記録する。
- 有料 API 呼び出し・追加 CU 購入・GCP 追加課金・有料データセット購入は **0 件**。

## 2. GPU セッション内訳（L4 1 台）
| 作業 | モデル | 時間・量 | 実測 |
|---|---|---|---|
| 音声教師 実音声評価 | Qwen2-Audio-7B-Instruct（bf16, `device_map={"":0}`） | FLEURS ja_jp dev 10 クリップ（7.74〜19.86 秒） | ロード 18.0 秒、推論平均 5.66 秒/クリップ、p95 8.41 秒、14.74 tok/s、ピーク割当 VRAM 16,512.6 MB、GPU util 平均 68.9%、平均電力 55.9 W、セッション総 81.3 秒 |
| 教師ラベル v2 | Qwen3-VL-8B-Instruct（bf16, `device_map={"":0}`） | 500 テキスト観測（314 既存＋186 合成多様） | ロード 81.9 秒、平均 1.84 秒/件、p95 1.92 秒、13.99 tok/s、ピーク割当 VRAM 16,830.8 MB、総 1,007.1 秒、JSON 妥当 500/500 |
| モデルダウンロード・カーネル再起動・初回失敗（WAV 形式／VRAM 残留 OOM） | — | 上記に含む | セッション総時間 約 26 分（21:16〜21:42 JST 頃） |

- 実行スクリプト: `gpu/stage3_audio_teacher_l4.py`、`gpu/stage3_teacher_labels_v2.py`。ログ: `gpu/l4_audio_teacher.log`、`gpu/l4_teacher_v2.log`。出力: `gpu/outputs/`。
- セッション終了後に出力を download → `colab stop -s engawa-stage3-l4` → `sessions` 空・`usage` Active 0 / rate 0.00 を確認済み。
- CPU 実験（追跡・世界モデル・記憶・自認・蒸留等）はすべてローカル venv 実行で CU 消費なし。外部有料 API なし。

## 3. 再確認コマンド（Colab CLI）
```
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc sessions
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
```
最終実行結果: `No active sessions found on server.` / `Current balance: 124.03 compute units` / `Usage rate: 0.00/hr` / `Active assignments: 0`。
