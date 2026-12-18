# Stage 6 監査（STAGE6_AUDIT）

実行: `scripts/stage6_audit_stage7.py`（CPU、Stage6成果物をread-only参照）→ `results/stage6_audit.json`。**33チェックすべて一致（`all_checks_match: true`）**。

## 1. 主要9数値の再現結果
| 監査項目 | Stage6値 | 保存JSONからの再現 | 一致 | 条件・注記 |
|---|---:|---:|---|---|
| HGB画面変化F1 | .9139 | `frame_selection.json` methods.learned_hgb.f1=.9139 | ✓ | 映画3本 leave-one-film-out 平均。**参照はffmpeg scene>0.25の機械proxy**（人手GTでない） |
| 非カット誤発火/min | .8387 | 同 false_triggers_per_min_nonref=.8387 | ✓ | 同上。precision .9099 / recall .9185 / 選択率 .0833 も一致 |
| MOT17 IDF1（10 / 13） | .4283 / .4621 | `tracking_metrics_mot17.json` trackers['MOT17-10/13-FRCNN:bytetrack_like'].idf1 | ✓ | **公開FRCNN検出**、MOT17人手GT。IDSW 426/618も一致 |
| GT検出時IDF1（10 / 13） | .930 / .895 | `gt_detection_upper_bound['...:kalman_iou'].idf1` | ✓ | 診断用のGTボックス上限。公開検出detAは .5276/.5309（ByteTrack-like） |
| CLAP＋MLP混合Macro-F1 | .5848 | `audio_event_metrics_v2.json` clap.trained_heads.clap_mlp_head.mixtures_overall.macro_f1 | ✓ | ESC-50 fold4-5のみから構築した**人工混合285本**。mAP .6898も一致 |
| CRNN v2 precision | .1856 | `crnn_v2.event_metrics.event_precision=.1856`。hits/pred_events=342/1843=.1856を再計算 | ✓ | recall .5429（hits/630=342/630を再計算一致）、閾値0.4・最小2フレーム・IoU≥0.1。混合は人工 |
| Whisper-small SNR0 CER | .2050 | `enhancement_asr_metrics.json` models.small.conditions['snr0:noisy'].corpus_cer | ✓ | FLEURS ja dev **16本**独立split＋BBB BGM人工混合。clean .1126、U-Net SNR0 .218/SNR5 .1718（悪化）も一致 |
| HUD CNN合成Macro-F1 | .874 | `game_metrics.json` state_metrics.event_macro_f1=.874 | ✓ | **自作合成ゲーム**未見2タイトル。event acc .9869、danger acc .769、HP MAE 15.498、combat_end F1 0.0 も一致。実ゲームではない |
| 保留v3 future/evidence-hidden recall | .2333 | `rejection_v3_eval.json` sets.future_reject/evidence_hidden_reject.v3.abstain_rate=.2333 | ✓ | 公開Stage2パイロット＋**構築reject**（封印でない）。answerable回答率 .9375・id-hit@6 .875、矛盾保留 .300（v2 .1333）も一致 |

## 2. 監査で確認した比較条件・分割（Stage7で維持/更新）
- **追跡**: Stage6学習ReIDはMOT17 train `02/05` GTクロップ（2,442・132 ID）、評価は`10/13`。公開FRCNN検出はMOT17向け学習済み（ドメイン内）。GT検出上限は診断用。**Stage9/7の新規独立評価は`MOT17-11`**とし、`10/13`は開発用（閾値・ハイパラ決定）に降格する。
- **ゲーム**: Stage6は同一PILレンダラ・同一内部状態生成器を共有する合成6ジャンルのみ。実商用ゲーム・実録画は未評価。Stage7では実オープンソースゲームを別途取得し、合成結果と混同しない。
- **画面変化**: 参照カットはffmpeg scene>0.25（2fps・160×90、bbb 122/tos 119/ed 83件）。HGBの特徴にヒストグラム/SSIM/MAEを含み参照と同系シグナルに依存する循環性あり。3映画のみ・3fold。Stage7は新規映画・人手注釈・制御イベントGTで独立評価する。
- **音響イベント**: ESC-50公式fold1-3学習/fold4-5テスト、人工混合285本（seed607：2音源SNR −10/−5/0/5/10/20各35〜40＋3音源60）。CLAP zero-shot cleanは200本サブセット。CLAP＋MLPヘッドは**重み未回収**（ファイル名不一致、数値のみ）。CRNN v2 0.303M・2,200 steps、pos_weight=3.0、閾値0.4は未校正。
- **ASR**: FLEURS ja dev先頭24本でU-Net学習、残り16本で評価（同一dev話者・映画BGM共有）。SNR10/5/0は人工混合。環境音保持はESC-50 fold4-5 100本のCLAP zero-shot。**deep filtering/分離方式の比較は未実施**。
- **保留v3**: 凍結パラメータ継承、追加学習なし、封印評価なし・封印調整なし。構築rejectの内訳は future60/evidence-hidden60/nonexistent40/contradiction30。v3の構築rejectマイクロrecallは **.4053**（190問中77正解）、カテゴリ平均 .4416 と低く、future/evidence-hiddenの改善がStage7の主要課題。
- **データ規模**: Stage6の人手GTはMOT17・ESC-50・FLEURS・合成ゲーム内部状態のみ。映画カット参照とミニGTは自動/proxy。Stage7では実ゲーム・新規独立映画・大規模ReID・追加音響データを拡充する。

## 3. 再現性・既知の注意
- Stage6の保存JSONはすべて読み取り専用で参照し、Stage6ディレクトリは未変更。
- 数値はすべてJSONの丸め後値と一致（tol 1e-3）。Stage6 FINAL_REPORTの「detA .52」は丸め表記であり、JSON実値は .5276（本監査で明記）。
- Stage6の失敗ログ・重み・v3提出物・EVENT_SCHEMA・fixturesが存在することも確認（重み22ファイル、v3ディレクトリあり）。
- 有料APIなし・CU消費はStage6終了時121.00から変化なし（sessions空・Active 0・Usage rate 0.00/hr）。
