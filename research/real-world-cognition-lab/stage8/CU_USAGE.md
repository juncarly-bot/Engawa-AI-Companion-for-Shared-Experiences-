# Stage 8 GPU 計算資源使用記録（CU_USAGE）

- 参照日: 2026-12-19 / ブランチ `research/active-perception-stage8`
- 計測: WSL 上の `colab --auth adc usage`（balance / rate / Active）と `sessions` の実測値。有料 API 0、外部有料サービス 0（Colab のみ）。
- **予算規律（変更なし）**: Stage8 開始時残高 **112.42 CU**（10:39 JST、Active 0 / rate 0.00）。追加消費上限 **35 CU**、最低予備 **28 CU**（残高 ≥ 77.42 CU を維持）。他担当セッションの停止・操作は行っていない（後述の `engawa-s8` → `engawa-s8-lead` は当GPU担当内の移行）。

## 1. 残高の実測推移（JST）
| 時刻 | 残高 [CU] | rate [/hr] | Active | 主な出来事 |
|---|---:|---:|---:|---|
| 10:39 | **112.42** | 0.00 | 0 | Stage8 開始（旧GPU担当、T4 `engawa-s8` usc1b0 作成前） |
| 11:04 | 112.00 | 1.32 | 1 | Phase 2 視覚学習後半（消費 0.42） |
| 14:24 | 107.60 | 1.32 | 1 | Phase 5 ASR・Phase4 完了、media prep 実行時点（GPU研究所セッション引継ぎ確認時） |
| 14:31 | 107.38 | 1.32 | 1 | Qwen fp16 CPUロード起因のカーネル再起動後 |
| 14:41 | 107.16 | 1.32 | 1 | 旧セッションが `engawa-s8` 停止・`engawa-s8-lead`(usw1b2) 作成 |
| 14:47 | 107.00 | 1.32 | 1 | ユーザー承認により旧OpenCodeセッション中断、当GPU研究所セッションが引継ぎ |
| 15:54 | 106.45 | 1.32 | 1 | `engawa-s8-lead` 復元・評価準備中 |
| 16:19 | 105.79 | 1.32 | 1→0 | 評価182件時点で `engawa-s8-lead`(usw1b2) がサーバ側消失を確認 |
| 16:59 | 105.20 | 0.00 | 0 | asia-southeast1 再作成T4もアイドル中に消失（CPU/準備のみ） |
| 17:33 | 104.67 | 0.00 | 0 | usw1b1 再作成T4も消失後（累計消費 7.75 CU、残り上限まで 27.25 CU） |
| 21:36 | 99.43 | 1.32 | 1 | long-video eval完走・teacher・Android・games 実行後 |
| 22:17 | 98.55 | 1.32 | 1 | 統合offline開始前 |
| 23:06 | 97.45 | 1.32 | 1 | 統合offline 3本＋realtime 15分・verify・checkpoint push後 |
| 23:33 | 96.90 | 1.32 | 1 | realtime 30分完了、realtime 60分開始時点 |
| 00:36 | **95.47** | 0.00 | 0 | realtime 60分完了・`colab stop` 後（sessions 空） |

- **累計消費**: 112.42 − 95.47 = **16.95 CU**（追加消費上限35 CUの48.4%。セッション消失・再作成の空費を含む）。
- **残り追加可能量**: 予算上限 35 CU まで **18.05 CU**、予備28 CU（残高 77.42 CU）まで **18.05 CU**。最終残高 95.47 CU は下限 77.42 CU を **18.05 CU 上回る**。

## 2. セッション変遷とコスト
| # | Colab セッション | GPU / region | 期間（JST） | 実測/推定 CU | 備考 |
|---|---|---|---|---:|---|
| 1 | `engawa-s8` | T4 / usc1b0 | 10:39–14:41 | 112.42→107.16 = 5.26 | Phase 1–5・ASR・ReID/追跡・long-video prep/media prep。14:31 kernel restart（Qwen CPU load OOM）。14:41 旧セッションが停止 |
| 2 | `engawa-s8-lead` | T4 / usw1b2 | 14:43–16:20 | 107.16→105.79 = 1.37 | 移行データ展開・復元（映画/ESC/SenseVoice/yolo）・評価182件。16:20 サーバ側消失 |
| 3 | `engawa-s8-lead` | T4 / asia-southeast1 | 16:22–16:58 | 105.79→105.20 = 0.59 | 再作成。カーネル接続・curl確認後、アップロード停滞中に消失 |
| 4 | `engawa-s8-lead` | T4 / usw1b1 | 17:00–17:32 | 105.20→104.67 = 0.53 | 移行tar/固定メタ再アップロード成功。`-f` にVMパスを誤指定しexec未実行のままアイドル回収 |
| 5 | `engawa-s8-lead` | T4 /（再作成） | 17:33–00:36 | 104.67→95.47 = 9.20 | 長寿命exec（カーネル再起動・execハング復旧を実施）。long-video eval完走（2,410予測）・teacher events/narrative・Android変換/梱包・games・verify weights・統合offline 3本＋realtime 15/30/60分。00:35 `colab stop` 停止 |

- 注: Colab CLI の課金は「割当が生きている時間 × rate 1.32 CU/hr（T4）」。セッション消失・再作成の空費も予算に計上している。CPU のみの作業（ローカル集計・レポート・監査）は CU 0。
- 注: 旧セッションの Stage7/Stage6 や他研究で使われた CU は本表に含めない（Stage8 開始残高 112.42 からの差分のみ）。

## 3. 今後の見積り（T4 1.32 CU/hr、実測進捗で更新）
| 作業 | 見積時間 | 見積 CU | 状態 |
|---|---:|---:|---|
| Long-video eval（main 1,560 + ablation 500 + vmme 360、Qwen3-VL-4B fp16、~3.1s/frames32） | 1.5–2.0 h | 2.0–2.6 | 完了（2,410予測・resume/backup使用） |
| Teacher events + narrative（6動画 27チャンク＋ナラティブ） | 0.4–0.6 h | 0.5–0.8 | 完了 |
| Android 変換・TFLite/QAT/プルーニング・バンドル | 0.2–0.4 h | 0.3–0.5 | 完了 |
| Fusion sim・Games・verify weights | 0.2–0.3 h | 0.3–0.4 | 完了 |
| Integrated 15/30/60分 offline + realtime（実時間ペーシング 105分含む） | 2.5–3.0 h | 3.3–4.0 | 完了（offline 1,052s + realtime 888/1800/3600s） |
| 合計（残作業） | 4.8–6.3 h | 6.4–8.3 | 残り許容 27.25 CU 内 |
- 実行前予測最終残高: 約 **96–98 CU**（最低予備 77.42 CU を大幅に上回る見込み）。**実績は 95.47 CU**（詳細は最終節）。

## 4. 最終実測（2026-12-20 00:36 JST・全工程完了・セッション停止後）
- 残高 **95.47 CU**、usage rate **0.00/hr**、Active **0**、`colab sessions` は「No active sessions found on server」。`colab stop -s engawa-s8-lead` で停止済み。
- **Stage8 総消費: 112.42 − 95.47 = 16.95 CU**（追加消費上限35 CUの48.4%、残り許容 18.05 CU）。**最低予備28 CUは維持**（最終残高 95.47 CU ≥ 下限 77.42 CU、余裕 18.05 CU）。
- CU課金時間換算: 16.95 ÷ 1.32 = **12.84 h**（開始 10:39〜停止 00:36 の経過 13.95 h のうち、割当なし・セッション消失待機は約 1.1 h）。
- 最終作業: 統合 realtime 60分 wall 3,608.6s（実行 23:33:50 → 完了 00:33:53）、その後 00:35–00:36 に停止確認・usage 取得。統合6 run（offline 3 + realtime 3）の実測は `results/integrated/integrated_s8.json`。
- 予測（残作業 6.4–8.3 CU・最終残高 96–98 CU）に対し実績は消費 16.95 CU・残高 95.47 CU（残作業は予測範囲内、予算上限・予備下限ともに遵守）。
- 有料API 0、追加の有料サービス 0。Stage7/他研究・他担当セッションの CU は本表に含めない。
