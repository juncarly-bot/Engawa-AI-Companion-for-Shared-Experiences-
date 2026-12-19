# 再現手順（Long-Video Teacher Lab）

## 0. 前提
- 独立作業ディレクトリ: `Engawa-long-video-teacher-lab`（ブランチ `research/long-video-teacher-lab`、起点 `origin/research/perception-stage6` `4ce1af3`）。
- Colab CLI（WSL 経由）: `wsl -d Ubuntu -- /home/sou/.local/bin/colab --auth adc ...`。ローカル ASCII ステージ `C:\Users\junca\AppData\Local\Temp\opencode\lv_lab` 経由で upload/download する。
- 生メディア・字幕 tar・モデル重みは Colab `/content/lv_work` に一時取得し、リポジトリには置かない。
- 有料 API は未使用。Astra 封印評価にはアクセスしない。
- GPU 予算: 追加最大 20 CU、最低予備 28 CU。`CU_USAGE.md` の計上ルールに従う。

## 1. CPU ローカル: マニフェスト・job 生成
```bash
# LongVideoBench サブセット（lvb_val.json は HF ミラーから取得可能; ローカルキャッシュ指定可）
python3 scripts/select_public_eval.py --out data/public_eval_manifest.json
# Video-MME サブセット（parquet 注釈を pandas/pyarrow で読む）
uv run --with pandas --with pyarrow python scripts/select_vmme_eval.py \
    --annotations-parquet /path/to/videome_test.parquet --out data/vmme_public_manifest.json
```
dev ナラティブスイートは `data/dev_narrative_suite.json` に固定（著者作成、出典・証拠付き）。job JSON は `gpu/` の手順に従い `/content/lv_job.json` 等へアップロードする。

## 2. Colab GPU セッション
推奨は T4（1.32 CU/hr）。空き枠で `colab new -s engawa-lv1 --gpu T4`。セッション作成後、`lv_core.py`, `lv_probe.py`, `lv_prep_media.py`, `lv_run_eval.py`, `lv_extract_events.py`, `lv_event_qa.py`, 2 つの公開マニフェスト, `dev_narrative_suite.json`, `s6_audio_crnn_v2.onnx` を `/content/` に upload。

### 2.1 モデル疎通プローブ
```bash
# /content/lv_probe_job.json = {"models":["smolvlm2_2b","qwen25_3b","qwen3_4b"]}
colab exec -s engawa-lv1 -f lv_probe.py --timeout 1200
colab download /content/lv_out/probe_report.json .../probe_report.json -s engawa-lv1
```
### 2.2 メディア準備（フレーム 64 枚・最大辺 448px、字幕、Stage6 CRNN v2 音響タグ）
```bash
colab exec -s engawa-lv1 -f lv_prep_media.py --timeout 1800
colab download /content/lv_out/prep_summary.json .../prep_summary.json -s engawa-lv1
```
- LongVideoBench ミラー動画は音声ストリームを持たない（`has_audio=false`）。Video-MME サブセットと dev 映画は音声あり。
- 音響タグは Stage6 `s6_audio_crnn_v2.onnx`（CPU onnxruntime）で 5 秒窓 → 30 秒要約行。再学習しない。

### 2.3 VLM 評価ジョブ（各ジョブは `/content/lv_job.json` を差し替えて実行、resumable）
- `qwen25_3b`: `datasets=["lvb"]` / `["vmme"]`, `conditions=["frames8","frames16","frames32","frames64","frames32_time","frames32_subs","frames32_audio","frames32_full"]`
- `qwen3_4b`: 同上
- `smolvlm2_2b`: `datasets=["lvb","vmme"]`, `conditions=["frames32_full","frames32"]`
- `qwen3_8b`: 余力があれば L4（bf16）または T4 4-bit で同条件
- dev: `datasets=["dev"]`, `conditions=["frames32_full","frames32"]`（各モデル）
```bash
colab upload job_<...>.json /content/lv_job.json -s engawa-lv1
colab exec -s engawa-lv1 -f lv_run_eval.py --timeout 1800
colab download /content/lv_out/eval_<job_id>.json .../eval_<job_id>.json -s engawa-lv1
```
### 2.4 教師イベント抽出（single 64 フレーム / 5 分 chunk 16 フレーム）
```bash
colab upload lv_event_job.json /content/lv_event_job.json -s engawa-lv1
colab exec -s engawa-lv1 -f lv_extract_events.py --timeout 1800
colab download /content/lv_out/events_events_qwen3_4b_v1.json .../events_qwen3_4b_v1.json -s engawa-lv1
```

## 3. CPU ローカル: 変換・検証・イベント QA 準備
```bash
python3 scripts/convert_teacher_events.py --input events_qwen3_4b_v1.json --out-dir event_fixtures
uv run --with jsonschema python scripts/validate_events.py --conv-dir event_fixtures \
    --narrative-schema data/narrative_event_schema.json \
    --common-schema ../real-world-cognition-lab/stage6/EVENT_SCHEMA.json \
    --out results/raw/jsonschema_validation.json
# Java 参照コンシューマ
javac -d /tmp/lv_java scripts/java/JsonLite.java scripts/java/EngawaEventLite.java
java -cp /tmp/lv_java EngawaEventLite --input event_fixtures/<vid>__single.common.jsonl --out results/raw/event_lite_java_benchmark.json
# イベント QA job 生成（イベントのみ・字幕ベースラインのテキスト QA）
python3 scripts/prepare_event_qa.py --events-raw events_qwen3_4b_v1.json --conv-dir event_fixtures \
    --lvb-manifest data/public_eval_manifest.json --dev-suite data/dev_narrative_suite.json \
    --out lv_event_qa_job.json --summary-out results/raw/event_qa_prep_summary.json
```
### 3.1 イベント QA（Colab GPU, テキストのみ）
```bash
colab upload lv_event_qa_job.json /content/lv_event_qa_job.json -s engawa-lv1
colab exec -s engawa-lv1 -f lv_event_qa.py --timeout 1800
colab download /content/lv_out/eventqa_evqa_<...>.json .../eventqa_evqa_<...>.json -s engawa-lv1
```

## 4. 集計・レポート・SHA256
```bash
python3 analysis/analyze_results.py --raw-dir results/raw --results-dir results
```
- 結果 CSV/JSON、失敗ログ（UTF-8 変換）、`results/SHA256SUMS.txt` を生成し、`git add/commit/push`。

## 5. セッション終了時の必須確認
```bash
colab stop -s engawa-lv1
colab sessions   # 自分のセッションが空であること（Stage7 分には触れない）
colab usage      # 残高が 28 CU 以上、本ラボ消費が 20 CU 以内であることを CU_USAGE.md に記録
```
