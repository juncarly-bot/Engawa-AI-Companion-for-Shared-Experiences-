# Stage 8 Phase 0 監査 — Stage 7 再監査と基準値確定（BASELINE_AUDIT）

- 監査日: 2026-12-19 / ブランチ `research/active-perception-stage8`（起点 `3c7b11402918d754f870baec31c1290b8d9d4330`）
- 監査スクリプト: `scripts/phase0_audit_stage8.py` → `results/phase0_audit_stage8.json`
- 参考: Long-Video Teacher Lab `669436f50eaf28488fe5e989f98cbc404ee7902d`、`research/episodic-memory-relationship` `49727d0`、`research/personality-conversation-lab` `251edd1` を確認（同一実験の重複実施なし）。

## 1. ファイル整合性
- Stage 7 `results/SHA256SUMS.txt` の **157 エントリを全件再計算し、157/157 一致**（mismatch 0, missing 0, 未列挙ファイル 0）。`SHA256SUMS.txt` 自身の SHA256: `d93d84a9fd04c790d3383479b9bb8f24817523fc32ae9e66d9433d7e0861592c`。
- Long-Video Teacher Lab `results/SHA256SUMS.txt` **136 エントリを全件再計算し 136/136 一致**。
- すべてコミット済みファイルのみで検証（未コミット生成物に依存しない）。

## 2. 主要指標の再計算（JSON成果物から再計算し、報告値と照合）
`results/phase0_audit_stage8.json` の `checks.stage7_key_metrics` は全チェック `match=true`。

| 指標 | 再計算値 | 報告値 | 判定 |
|---|---:|---:|---|
| HGB7 重要イベント macro recall | 0.4389（notification .3667 / subtitle .55 / hud_change .40） | 0.4389 | 一致 |
| HGB7 NEW映画 mean F1 / P / R / FA | .8779 / .8608 / .8987 / .798/min（frame-level） | 同 | 一致 |
| HGB6 NEW映画 mean F1 | .8913 | .8913 | 一致 |
| 蒸留MLP（元実行）NEW mean F1 | .8057 | .8057 | 一致 |
| 蒸留MLP復元 held-out distill val F1 | .8136（n=1,121, pos=65） | .8136 | 一致 |
| 追跡 selected config test11 IDF1 / MOTA / IDSW / 再登場 | .5323 / .5307 / 36 / .440 | 同 | 一致 |
| 追跡 Stage6等価 test11 IDF1 | .5874（IDSW 60, 再登場 .303） | 同 | 一致 |
| Conformer-lite calibrated event P / R / F1 / onset | .4466 / .5175 / .4794 / .454s（FA 1.4175/mix） | 同 | 一致 |
| AST+CLAP ensemble 混合 Macro-F1（val threshold .3） | .6890（default .6053） | 同 | 一致 |
| SenseVoice ja SNR0 CER（FLEURS test 16本） | .0786（clean .0536 / snr10 .0611 / snr5 .0686） | 同 | 一致 |
| 保留v4 test reject micro / macro / answerable answered | .9858 / .9917 / .963 | 同 | 一致 |

補足（JSON実測の再確認）:
- ReID test11: s7_mobilenet rank1 .7494 / mAP .5905。
- 検出器 test11: YOLO11s-FT F1 .6999 / AP50 .6291、public FRCNN F1 .7349 / AP50 .6059、dev F1 .7691 / .6926。
- 追跡 dev 10/13（selected config）: IDF1 .55 / .5644、IDSW 89 / 215、再登場 same-ID .5172 / .5085。
- 世界モデル合成QA 840（dev 600 / test 240）、未来リーク 0、test accuracy: rules 1.0、temporal retrieval / semantic .725、bm25 .629、GRU .479、Transformer .517。
- 統合 offline 15/30/60分: wall 34.0 / 67.2 / 134.6s、RTF .0378/.0373/.0374、events 958/1,768/3,346。real-time 15分: 900.0s、compute busy 5.38%、max backlog .0123s、dropped 0、offlineと完全一致（30/60分 realtime は Stage7 未実施）。
- Android: frame MLP fp32 ONNX 30,284B F1 .8136、dynamic INT8 12,278B F1 .7748、**static INT8 10,568B F1 0.0（破綻）**、pruned50 fp32 13,340B F1 .7517、QAT は `NotImplementedError quantized::linear CPU backend` で失敗。バンドル 5MB は 4,896,152B、10/25/50MB は 9,796,065B で同一（Stage7 の課題）。Colab VM CPU のみ、Android実機/APKなし。

## 3. Long-Video Teacher Lab の再計算（字幕効果・音響タグ悪化）
`results/raw/eval_qwen3_4b_vmme_ablation.json` の45問×8条件を直接再集計（`checks.long_video_lab.qwen3_4b_vmme_ablation_recomputed`）:

| 条件 | 正解/45 | 正解率 | frames32比 |
|---|---:|---:|---:|
| frames8 | 23 | .5111 | +.0222 |
| frames16 | 23 | .5111 | +.0222 |
| frames32 | 22 | .4889 | — |
| frames64 | 23 | .5111 | +.0222 |
| frames32_time | 21 | .4667 | −.0222 |
| **frames32_subs** | 30 | **.6667** | **+.1778** |
| **frames32_audio** | 21 | **.4667** | **−.0222** |
| frames32_full | 31 | .6889 | +.2000 |

- 報告値「字幕 +17.8pt」「音響タグ −2.2pt（両モデルで悪化）」を生データから確認。Qwen2.5-3B 側も −6.7pt の悪化（報告値）。LongVideoBench ミラー動画に音声トラックがないため音声アブレーションは VMME のみ（報告済み）。
- イベント変換: 教師生出力 216 → スキーマ有効 215/215（Narrative/Common 投影）、unknown type 1 拒否、zlib 26,063B。イベントのみQA: 単一 65.4%、チャンク 76.9%、字幕 75.0%（共通20問でチャンク=字幕 75%）。数値・スキーマ・Java コンシューマ実測を報告書と照合（`event_conversion_metrics.json` 存在確認）。

## 4. 重み復元インシデントの監査
- 元の `s7_frame_mlp80.pt` 学習済み重みは export 例外後にカーネル再起動で消失し、**復元不能**。復元物は保存済み `frame_distill_data.npz`（n=7,479, pos=459, 80特徴, SHA256 `ecda3d9e…`）からの同一コード・seed 11・60エポック CPU 再学習（2.58s、held-out val F1 .8136）。
- コミット済み `weights/s7_frame_mlp80.pt`（31,957B）の SHA256 `c49dd7e2ff3233affc0d31d25c28ada5900000d447f635c0b9806820a5eb079b` は復元記録と一致。
- **Stage7 `frame_s7.json` の MLP NEW映画指標（F1 .8057 等）は消失した元モデルの実測値であり、再計算不能**。Stage8 では「元実行の記録値」としてのみ引用し、蒸留・量子化の検証には復元重み由来の held-out 値を使う。この教訓から Stage8 は学習直後に重みを保存し、ハッシュ・再ロード・推論照合を行う。

## 5. 量子化破綻の原因監査（Stage7）
- static INT8 frame MLP F1 0.0: 校正データがランダム入力のみで、実特徴分布（latent スケール）を代表していなかったこと、QDQ/QOperator の設定・活性化範囲が不適切だった可能性が高い。Stage8 は実特徴（OLD train クリップ）で校正し、変換ごとに held-out タスク精度を検証する。
- QAT: PyTorch ビルドに `quantized::linear` CPU バックエンドが無く失敗。Stage8 は FX-QAT を再試行し、失敗時は STE fake-quant で代替検証する。
- 動的/静的 INT8 の「最大差 .24〜1.55」は random 入力での数値差でありタスク精度未検証だった。Stage8 は必ずタスク精度を測る。
- fp16 ONNX は CPU ORT で読めないモデルがあった（CPU実行不可を明記）。

## 6. 実験条件・再現性・漏洩の監査所見
1. **Stage7 ReID の dev 漏洩**: ReID fine-tune 学習系列に dev `10`,`13` が含まれ、dev 選択が楽観的。test 11 は未使用。→ Stage8 で 02/04/05/09 のみの clean ReID を再学習。
2. **Stage7 YOLO FT の dev 漏洩**: 学習に 10/13 を含む（11 は除外）。dev の検出/追跡結果は楽観的。Stage8 は public FRCNN を dev 選択に併用し、この点を明記。
3. **Stage7 追跡の「最良 test11 IDF1 .5917」は dev 非選択の構成**（選択構成は .5323）。Stage8 は dev 選択→test 1回評価を厳守。
4. **画面変化**: NEW5本の ffmpeg scene>0.25 proxy は機械proxy。NEW5映画の特徴量・元MLP出力は保存されておらず、Stage7 の数値は JSON 記録のみが正本。Stage8 はベンチを再生成し、S7-HGB7 JSONを同一ベンチで再評価した上で Stage8 モデルと比較する。
5. **音響**: ESC-50 混合 seed607 は Stage6/7 同一。Stage8 は同一混合を再現し、教師再学習の数値が Stage7 と一致するか検証（完全一致しない場合は環境差として記録）。FSD50K は Stage7 未使用の新規実録音。
6. **ASR**: Stage7 は FLEURS test 16本/言語。Stage8 は非重複の64本/言語で再評価。TOS の SRT は CC-BY 映画の公式英字幕、Night の SRT は ASR生成であり正解字幕として扱わない。
7. **環境**: Stage7/Stage8 は同一 Colab イメージ系列（torch 2.14.1+cu130, transformers 5.24.1, TF 2.22.0）。ライブラリ更新・Colab 割当 GPU 差異で数値が数pt変動し得る。Stage8 の数値はすべて `results/` の生JSON/ログに基づく。
8. **予算記録の注意**: Long-Video Lab は開始残高 121.00、Stage7 終了時 116.30、外部セッション消費を含め 112.48。Stage8 開始時残高 **112.42 CU**（`colab usage`: Active 0 / rate 0.00/hr、`sessions` 空）を実測確認。

## 7. Stage 8 の比較基準値（固定）
- 画面重要イベント: HGB7 macro recall **.4389**、HGB7 NEW映画 mean F1 **.8779** / FA **.798/min**（frame-level）、S7 制御プロトコルは recurrence 用に再生成ベンチで S7-HGB7 を再評価した値を併記。
- 追跡: test11 IDF1 **.5323**（Stage7 selected）/ .5917（非選択 best）、再登場 **.440**（最高 .577 非選択）、IDSW 36（Stage6等価 60）。
- 音響: ensemble 混合 Macro-F1 **.6890**、Conformer event P **.4466** / R **.5175** / onset **.454s**（calibrated）。
- ASR: SenseVoice ja SNR0 CER **.0786**（Stage7 16本）。
- 長編QA: Long-Video Lab Qwen3-4B VMME frames32 **.4889**、+字幕 **.6667**、+音響 **.4667**、full **.6889**（45問）。
- 保留v4: test reject micro **.9858** / macro **.9917** / answerable .963（構築セット）。
