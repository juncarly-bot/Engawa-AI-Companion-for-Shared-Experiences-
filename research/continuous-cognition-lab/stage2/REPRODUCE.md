# REPRODUCE — 第二次研究の再現手順

## 1. 固定バージョン・環境
- 研究ブランチ: `research/continuous-cognition-stage2`（起点 `audit/cognition-stage2-b88d60d` @ `cfbade1`、`b88d60d` の研究コード・監査A `a193f37` を包含）
- ローカルCPU: Windows 11 / Python 3.15.2（venv）/ numpy 2.5.5 / scipy 1.18.1 / scikit-learn 1.10.0 / torch 2.16.0+cpu / transformers 5.27.1 / sentence-transformers 6.3.0 / pillow 13.0.0
  - 注: 監査B仕様の例はPython 3.12だが、本環境は3.15.2。乱数はseed固定、BM25実装は純PythonでPython版差の影響を受けないが、完全一致検証は同一Python環境で行うこと。
- Java: OpenJDK 17.0.20.1（`javac` で b88d60d の `Rules`, `CallBudget`, `MemoryRank`, `MemoryIndex`, `NarrativeRecall` + Stage2ハーネスをコンパイル）
- GPU: Google Colab CLI 0.8.1 / NVIDIA L4 22.03GB / Python 3.13.18 / PyTorch 2.14.1+cu130
- 乱数seed: 統制v2 `[42,101,202,303,404]`、順序閾値はdev `[42,101]` で0.10に固定、蒸留CV `[42,101,202,303,404]`、独立スイート生成 seed `20261218`（FLEURS shuffle）、FLEURS dev重複除去後。
- 入力データ: `research/continuous-cognition-lab/data_raw/`（Git未追跡。`scripts/fetch_sources.py` を第一次研究側で実行して取得）。本研究では FLEURS dev.tsv（CC-BY 4.0）・TOS-JP.srt（CC-BY 3.0）を回帰/独立音声に使用。

## 2. Phase A（CPU・GPU不要）
```powershell
cd research/continuous-cognition-lab/stage2
# 1) Java検索ハーネスのコンパイル
$json = (Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.json\json" -Recurse -Filter json-20240303.jar | Select-Object -First 1).FullName
javac -encoding UTF-8 -cp $json -d java\classes `
  ..\..\..\engawa\app\src\main\java\dev\muse\plus\Rules.java `
  ..\..\..\engawa\app\src\main\java\dev\muse\plus\CallBudget.java `
  ..\..\..\engawa\app\src\main\java\dev\muse\plus\MemoryRank.java `
  ..\..\..\engawa\app\src\main\java\dev\muse\plus\MemoryIndex.java `
  ..\..\..\engawa\app\src\main\java\dev\muse\plus\NarrativeRecall.java `
  java\dev\muse\plus\Stage2JavaRecallHarness.java
# 2) 統制v2生成（入力・回答分離）
python scripts\stage2_synth.py
# 3) 修正済み比較（Java逐次再生 vs B0群 vs M_v1、順序6変種、未来差替、削除再起動）
python scripts\run_stage2_controlled.py --seeds 42,101,202,303,404 --embed-model cl-nagoya/ruri-v3-30m --output stage2_controlled
```
- 出力: `results/stage2_controlled.{json,csv}`、`results/stage2_controlled_predictions.jsonl`、`data/controlled_v2/MANIFEST.json`。
- ハーネス注意: `Stage2JavaRecallHarness` は `NarrativeRecall.search` を直接呼ぶ。`NarrativeMemory.context` 6件アダプタは未接続（`BASELINE_PARITY_REPORT.md` §6）。

## 3. Phase B（独立スイート・凍結・GPU前CPU評価）
```powershell
python scripts\build_stage2_independent.py      # 6作品272問・教師QA30問・フレーム生成
python scripts\prepare_gpu_trial.py             # 70キャプション区間追加、PRE_GPU_FREEZE_v1.json、zip作成
python scripts\duplicate_audit.py               # 重複監査 → FLEURS重複は builder で除去済み（要再凍結）
python scripts\assemble_dataset_manifest.py     # DATASET_MANIFEST.json / manifest.csv
python scripts\run_stage2_independent.py --embed-model cl-nagoya/ruri-v3-30m --output stage2_independent
python scripts\stage2_bootstrap.py
python scripts\run_stage2_memory_retention.py
python scripts\run_stage2_autonomy.py
```
- 注意: `prepare_gpu_trial.py` を再実行すると `PRE_GPU_FREEZE.json` の時刻が上書きされる。原本は `results/PRE_GPU_FREEZE_v1.json` と `data/independent_v2/MANIFEST_v1.json` に保存。凍結後のFLEURS重複修正は `LEAKAGE_AUDIT.md` §3を参照。

## 4. GPU（L4、1セッションのみ）
実行前に必ず `colab --auth adc usage` / `sessions` を確認。スクリプトはASCII一時パスへコピーしてuploadする（日本語パス・`file://`画像指定は不可）。
```powershell
# L4セッション作成（同時に1台だけ）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc new -s engawa-stage2-l4 --gpu L4
# 入力とスクリプトをupload
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload /mnt/c/Users/junca/AppData/Local/Temp/opencode/stage2_trial_input.zip /content/stage2_trial_input.zip -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload /mnt/c/Users/junca/AppData/Local/Temp/opencode/stage2_trial_l4.py /content/stage2_trial_l4.py -s engawa-stage2-l4
# 1) 100区間トライアル（QA30 + キャプション100）。画像パスは resolve_image で media/ フォールバック
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-stage2-l4 -f .../stage2_trial_l4.py --timeout 600
# 2) QA位置バイアス修正（全問Aだったため選択肢をA/B/C/D均等に並べ替えた balanced 版で再評価）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload .../teacher_visual_qa_balanced.jsonl /content/teacher_visual_qa_balanced.jsonl -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload .../stage2_qa_balanced_l4.py /content/stage2_qa_balanced_l4.py -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-stage2-l4 -f .../stage2_qa_balanced_l4.py --timeout 600
# 3) 蒸留訓練プールの教師ラベル（independent_v2除外）
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload .../distill_train_pool.jsonl /content/distill_train_pool.jsonl -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc upload .../stage2_distill_labels_l4.py /content/stage2_distill_labels_l4.py -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc exec -s engawa-stage2-l4 -f .../stage2_distill_labels_l4.py --timeout 600
# 回収・必ず停止
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc download /content/stage2_outputs/<file> /mnt/c/.../s2dl/<file> -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc stop -s engawa-stage2-l4
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc sessions
wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc usage
```
- 初回トライアルで `file://` パス指定によりQA30件が全滅（FileNotFound）、QA修正パスでは画像解決を修正したがキャプション出力がタイムアウト。QAは balanced 版で再評価、キャプションは70区間（extra）＋QAフレーム1件を保存（`gpu/outputs/`）。詳細 `FAILURE_ANALYSIS.md`。
- 教師出力後のCPU評価:
```powershell
python scripts\evaluate_teacher_stage2.py
python scripts\run_stage2_distill.py
python scripts\make_stage2_outputs.py   # MODEL_COMPARISON.csv 等
```

## 5. 成果物検証
```powershell
Get-ChildItem results\* -File | Sort-Object Name | ForEach-Object { "$((Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower())  $($_.Name)" } | Set-Content results\SHA256SUMS.txt
```
`results/` に生JSON/CSV、`gpu/outputs/` に教師QA結果・キャプション・メトリクス、`data/` に凍結マニフェスト。
