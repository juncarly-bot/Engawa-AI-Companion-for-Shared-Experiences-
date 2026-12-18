# Stage 7 計算資源使用状況（CU_USAGE）

## 1. 方針・上限
- 開始残高: **121.00 compute units（CU）**（2026-12-19開始時点、`sessions`空・`Active assignments: 0`・`Usage rate: 0.00/hr`を確認）。
- 上限消費 **40 CU**、最低予備 **28 CU**（残高≥28維持）。有料外部API・追加課金なし。Colab CLI（ADC認証）のみ使用。
- GPU: **T4 1セッション `engawa-stage7-b`** のみを使用。L4/A100・複数同時GPUセッションは不使用。全GPU作業（追跡/ReID学習、YOLO11s-FT、実ゲーム、画面変化、音響、ASR、統合、Android軽量化）を同一T4セッション内で実行し、終了時に停止した。長時間学習はチェックポイント・学習曲線・成果物を逐次保存し、exec直後にdownload・検証した。

## 2. 残高の推移（Colab CLI `usage`の実測表示）
| 時刻（ローカル目安） | 残高 [CU] | 局面 |
|---|---:|---|
| 開始時 | **121.00** | Stage7開始（Active 0, Usage rate 0.00/hr） |
| 05:55頃 | 117.83 | 画面変化（frame）完了・音響実行中 |
| 06:14 | 117.28 | 音響（audio）完了・download後 |
| 06:22 | 117.17 | 統合 offline（15/30/60分）完了・download後 |
| 06:39 | 116.74 | 統合 realtime＋ASR並列実行完了・download後 |
| 06:51 | 116.51 | ASRアドオン完了・Android初回実行完了 |
| 06:55 | 116.40 | Android再実行（MLP評価修正）完了 |
| 06:59 | 116.30 | Android再実行（重み復元・プルーニング修正・TFLite）完了 |
| 07:02（自セッション停止後） | **116.30** | `colab stop -s engawa-stage7-b` → Session terminated |
| 07:13（push完了後・再確認） | 116.14 | 自セッション停止済み。`sessions`は外部`engawa-lv1`のみ。116.30→116.14の減少は外部セッション継続消費（Usage rate 1.32/hr、Active 1）による |

- **Stage7総消費: 121.00 − 116.30 = 4.70 CU**（上限40 CUの11.8%、開始残高の3.9%）。自セッション停止後（07:13）の残高116.14 CUは外部セッション`engawa-lv1`の継続消費による減少であり、Stage7の消費には含めない。
- **自セッション停止時点の最終残高 116.30 CU** は最低予備28 CUを **88.30 CU上回る**（予備制約を大幅に遵守）。07:13再確認時も116.14 CUで予備を88.14 CU上回る。
- 総消費4.70 CUはT4セッション約4時間（03:05〜07:02頃、待機・ダウンロード・CPU実行時間を含む）での実測差。タスク別内訳はCLIが提供しないため**未計測**（概算: 追跡/ReID/YOLO学習〜55分、実ゲーム〜50分、画面変化〜90分、音響〜17分、並列ASR+realtime〜15分、Android計3回〜5分、その他レポート作成・待機）。
- 有料API・追加課金: **なし**（0円/0ドル）。使用した外部サービスは無料のHuggingFaceモデル/データ取得（FLEURS test、AST、CLAP、Whisper、SenseVoice、Demucs等）、Wikimedia Commons、Blender/archive.org、GitHubのESC-50のみ。

## 3. 終了時のセッション確認（正直な記録）
- 自セッション: `colab stop -s engawa-stage7-b` → `[colab] Stopping session 'engawa-stage7-b'... / Session terminated.`。以後の`colab sessions`一覧に`engawa-stage7-b`は**表示されない**。
- ただし最終確認時点（07:02〜07:03頃）の`colab sessions`には**外部セッション `engawa-lv1`（T4）**が表示され、`usage`は `Current balance: 116.30 compute units / Usage rate: 1.32/hr / Active assignments: 1` であった。このActive 1・Usage rate 1.32/hrは外部セッション`engawa-lv1`によるもので、当Stage7の自セッションは停止済み・非アクティブである。外部セッションは当方の管理外であり、停止していない（実行中に一時的にT4を占有した同セッションが、当方の停止後に再び現れたもの）。
- したがって「終了時 sessions空・Active 0・Usage rate 0.00/hr」という**アカウント全体の表示は、外部セッションのため達成・確認できていない**。自セッションの停止（terminated）と自セッション起因の課金停止は確認済み。残高表示116.30 CUは停止後の値で、Stage7の消費は4.70 CUで確定。
