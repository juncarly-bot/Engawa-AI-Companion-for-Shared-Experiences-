# Stage 4 CU 使用実績（最終確認）

## 1. 残高と消費
| 項目 | 値 |
|---|---|
| 第四次研究 開始時残高 | **124.03 CU**（Stage3終了時と一致） |
| 最終残高 | **122.45 CU** |
| 第四次研究 新規消費 | **1.58 CU** |
| 新規消費上限 | 90 CU（遵守、消費率 約1.8%） |
| 最低予備残量 | 28 CU（最終残高 122.45 CU、余裕 94.45 CU） |
| L4 実測レート | 2.73 CU/hr |
| T4 実測レート | 1.32 CU/hr |
| 最終 `sessions` | **No active sessions found** |
| 最終 `usage` | Active assignments **0**、Usage rate **0.00/hr** |

- 残高の実測推移: 124.03（開始）→ 123.85（初期CLIトラブルの孤立ランタイム停止後）→ 122.80（L4 音声評価セッション喪失後）→ 122.67（L4 再割当失敗・孤立停止後）→ **122.45（最終）**。差額合計 1.58 CU。
- 有料外部API呼び出し 0、追加CU購入 0、追加課金 0、有料データセット購入 0。

## 2. GPU セッション内訳
| セッション | GPU | 内容 | 結果・費用 |
|---|---|---|---|
| `engawa-stage4-l4`（初期トラブル） | L4 | stale exec／孤立ランタイム。`colab stop -s <endpoint>` で解放 | 成果なし、約0.31 CU を浪費（123.85→122.67の一部含む） |
| `engawa-stage4-l4`（音声評価） | L4 | Qwen2-Audio-7B 10本（ロード58.1s、6.16s/clip、16,572MB）、Whisper-base（40本、平均0.47s、CER .2626）、Whisper-small（40本、平均0.704s、CER .1179）、ESC-50 AST埋め込み（2000本） | メトリクスはログ保存、一部生成物はセッション喪失で未download。消費 123.85→122.80（1.05 CU、待機・喪失含む） |
| `engawa-s4`（T4 再評価） | T4 | ESC-50 再計算（log-mel/AST/CLAP埋め込み、線形プローブ、zero-shot、計測）、COCO val2017 120枚で YOLOS-tiny / DETR-R50 検出評価 | 全出力 download 済み。消費 122.67→122.45（0.22 CU、約10分） |

- 終了時: 出力を download → `colab stop -s engawa-s4` → `sessions` 空、`usage` **Current balance 122.45 / Usage rate 0.00/hr / Active assignments 0** を確認。
- CPU 実験（記憶・因果プローブ・蒸留・Android/API推計・Phase0）はローカル venv 実行で CU 消費なし。
- 注意: GPUセッションを exec 間でアイドル放置するとランタイムが喪失し、生成物が消える（今回の反省）。各 exec 直後に download すべきだった。T4 は L4 より安価（1.32 vs 2.73 CU/hr）だが遅く、Qwen2-Audio-7B bf16 は T4 15GB に収まらないため L4 が必要。
