# GPU / 計算ユニット使用記録（CU_USAGE）

- 記録日時: 2026-12-20（JST）／UTC 表記併記。取得方法: WSL 上の `colab --auth adc usage` / `colab --auth adc sessions`（Colab CLI、ADC 認証）。有料外部 API 0。
- 開始時点: **16:28:57 UTC（01:28:57 JST）: 残高 94.65 CU、usage rate 2.73 CU/hr、Active assignments 1（`engawa-s9-lead` = L4 GPU、Stage 9 の別セッション）**。
- 本研究の予算案: 初期パイロット最大 5 CU、本研究全体で初期分を含め最大 37 CU、共通予備残高として約 18 CU を維持。**実際の GPU 消費は 0.00 CU**（A100 割当が 4 回とも拒否、GPU セッション未作成）。Stage 9 の L4 セッションには干渉・停止していない。

## 1. A100 割当試行（すべて拒否・課金なし）
| # | UTC 時刻（目安） | コマンド | 結果 | 残高 |
|---:|---|---|---|---:|
| 1 | 16:28–16:29 | `colab --auth adc new -s engawa-psm-lead --gpu A100` | `Allocation refused (precondition failed)`（active assignment 1: Stage9 L4） | 94.65 |
| 2 | 16:29–16:34 | `colab --auth adc run -s engawa-psm-probe --gpu A100 ...` | 同上 | 94.43 |
| 3 | 16:48–16:49 | `colab --auth adc new -s engawa-psm-lead --gpu A100` | 同上 | 93.51 |
| 4 | 17:14 | `colab --auth adc new -s engawa-psm-a100 --gpu A100` | 同上（active assignments 1: Stage9 L4 のまま） | 92.59 |

- A100 の VRAM 容量（40GB/80GB）・CU レート・利用可能時間は**セッションを作成できなかったため実測できていない**（未検証）。したがって A100 上での Qwen3-14B/32B/Gemma3-27B 比較・大規模教師生成は未実施。
- `colab stop` で Stage 9 セッションを停止する選択肢は、指示「Stage 9 の GPU セッションには干渉しない」に反するため採らなかった。

## 2. CPU Colab セッション（GPU なし、0 CU）
| セッション | 目的 | 期間（UTC） | 結果 | 終了処理 |
|---|---|---|---|---|
| `engawa-psm-probe`（CPU、`colab run`） | torch/transformers/ディスク確認 | 16:53 頃 | 226GB disk、torch 2.14.1+cpu、transformers 5.24.1 を確認 | 自動終了 |
| `engawa-psm-teacher-cpu`（CPU、`colab run`） | Qwen3-0.6B 直接実行 | 16:54–16:56 頃 | モデルロード中に CLI 接続切断（Connection was lost）。出力なし | 自動終了 |
| `engawa-psm-cpu`（CPU、persistent） | Qwen3-0.6B/1.7B pilot を背景実行、逐次 JSON 保存 | 16:56–17:12 頃 | 15 プロンプト×2 モデル完走（0.6B 141s、1.7B 364s）。結果をダウンロード | `colab stop -s engawa-psm-cpu` で停止確認 |

- CPU ランタイムは 0 CU。**本研究の成功した GPU 実行は 0 セッション・0 時間・0 CU**。
- 16:59–17:05 の `usage rate` 表示が 2.73→2.81 CU/hr に変動したが、同時刻 active assignment は Stage 9 L4 + 本研究 CPU の 2 件、残高減少速度は約 0.03 CU/min（≒1.8 CU/hr）で、Stage 9 の 2.7–2.8 CU/hr の範囲内。CPU セッションによる GPU 課金は確認されなかった（Colab CPU は無料）。**残高減少は並行する Stage 9 L4 によるものと解釈しているが、アカウント単位の課金内訳は CLI から分離取得できないため、厳密な帰属は未確認**。

## 3. 残高スナップショット
| UTC | 残高 CU | rate CU/hr | Active | 備考 |
|---|---:|---:|---:|---|
| 16:28:57 | 94.65 | 2.73 | 1 | 本研究開始時。Stage 9 L4 のみ |
| 16:49:28 | 93.51 | 2.73 | 1 | A100 拒否後。Stage 9 のみ |
| 16:54–17:05 | 93.29 → 92.82 | 2.81 | 2 | Stage 9 L4 + 本研究 CPU |
| 17:12–17:14 | 92.59 | 2.73 | 1 | 本研究 CPU 停止後。Stage 9 L4 のみ |
| 17:20:50（push 後最終確認） | **92.13** | **2.73** | **1（engawa-s9-lead のみ）** | 本研究のセッションは残っていない |

- 開始→終了の残高差: **−2.52 CU**（94.65 → 92.13、約 52 分経過）。並行する Stage 9 L4 の表示レート 2.73–2.81 CU/hr で説明可能な範囲（2.73 × 52/60 ≈ 2.37、2.81 × 52/60 ≈ 2.44。残差 0.1–0.15 CU はアカウント集計タイミング等と推定）。**本研究の GPU 消費は 0.00 CU、CPU 0 CU**。
- 予算案との比較: 初期パイロット上限 5 CU、全体上限 37 CU、予備 18 CU のいずれも本研究からは消費していない。残高 92.13 CU は予備 18 CU を大きく上回る。ただし Stage 9 が並行消費中のため、最終的なアカウント残高・予備は Stage 9 終了後に再確認が必要。

## 4. セッション停止・最終状態
- 本研究が作成した全セッション（`engawa-psm-probe`, `engawa-psm-teacher-cpu`, `engawa-psm-teacher-cpu` 等の一時セッション、`engawa-psm-cpu`）は終了済み。`colab --auth adc sessions` の最終出力は `[engawa-s9-lead] gpu-l4-s-ut-ase1b0-1ibseszmif1xm` のみ。
- Stage 9 への干渉・停止・再起動・ファイル変更は一切行っていない。
- 結果として A100 GPU を用いた教師比較・1,000–2,000 件生成は**未実施（割当制約）**。CPU 公開小モデル pilot と CPU 全コンポーネント実験を完了した。
