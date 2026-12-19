# 再現手順（REPRODUCE）

## 0. 前提

- ブランチ: `research/dynamic-world-belief-lab`（起点 `19bef4615dfadc61d0ce61494bfcbe2c0b885066`）
- 必須: Python 3.10 以上（**標準ライブラリのみ**、サードパーティ依存なし）、JDK 17（`javac` / `java`）
- ネットワーク: 通常の再現では**不要**（Stage 7 840 問・長編動画イベント・Aozora 注釈は `data/` にコミット済み）。青空文庫の原典 HTML を再取得する場合のみ `https://www.aozora.gr.jp/` にアクセスする（下記 §4、SHA-256 は `data/aozora/aozora_manifest.json` に記録）。
- 有料 API・Colab・封印データ・生メディアは一切使用しない。
- 一時ディレクトリ: `%TEMP%/opencode/dwb-java-classes`（Java クラス出力のみ。リポジトリには入らない）。

## 1. 一括実行（推奨）

リポジトリの worktree ルートで:

```powershell
cd research\dynamic-world-belief-lab
python -X utf8 scripts\run_all.py
```

`run_all.py` は順次（CPU 計測を汚さないため並列化しない）で以下を実行し、`results/` と `docs/demo_*.html` を再生成する。目安 15–20 分（デスクトップ CPU）。

1. `scripts/run_experiments.py --refit` — 合成世界モデル: dev 校正器 fit → dev 40 シナリオ（2,160 問）・test 30 シナリオ（1,620 問）を 8 バリアント + test のみ `bm25` / `full_without_causal_guard` で評価。`results/synth_*.json|csv`, `calibrators_synth.json`, `calibration_fit_synth.json`, `synth_full_test_details.json`。
2. Stage 7 840 問リプレイ（dev 600 / test 240、パラフレーズ、全件先取り ingest ガード監査）、Stage 7 dev で校正器 fit。
3. 青空文庫 4 作品（125 イベント・60 問）を 9 バリアントで評価（calibrated/full は合成 dev 校正器を転移）。
4. 長編動画 12 fixture（215 イベント）を 9 バリアントで評価（教師ラベル代理・可視性監査）。
5. Java コンパイル・`TestSuite`（44 テスト）・Python/Java パリティ（`ParityCheck`）。
6. 可視化デモ HTML 3 種を生成。
7. `results/resources_summary.csv`, `results/run_manifest.json`。

個別に実行する場合:

```powershell
python -X utf8 bench\synth_world.py --out data\synth --dev 40 --test 30     # 合成データ再生成（決定的）
python -X utf8 scripts\run_experiments.py --refit                            # 合成評価
python -X utf8 scripts\run_java_tests.py                                     # Java テスト + パリティ
python -X utf8 bench\evaluate_stage7.py --variant full                       # 単発スモーク
python -X utf8 bench\evaluate_aozora.py --variant full --calibrators results\calibrators_synth.json
python -X utf8 bench\evaluate_longvideo.py --variant full
python -X utf8 scripts\build_aozora_annotations.py                           # Aozora 注釈 JSON 再生成
python -X utf8 tools\visualize.py demo                                       # docs/demo_*.html 再生成
python -X utf8 tools\validate_schema.py                                      # スキーマ・意味検証
python -X utf8 scripts\update_checksums.py                                   # SHA256SUMS 再生成
python -X utf8 scripts\update_checksums.py --check                           # 検証
```

## 2. 個別テスト

```powershell
# Python ライブラリのスモーク（Stage 7 840 問を全バリアントで確認）
python -X utf8 -c "import sys; sys.path.insert(0,'.'); from bench.evaluate_stage7 import evaluate_stage7_variant; r=evaluate_stage7_variant('full'); print(r['test']['accuracy'], r['test']['future_leak_count'])"

# Java 単体テスト + パリティ
python -X utf8 scripts\run_java_tests.py
# 直接実行する場合
javac -encoding UTF-8 -d "$env:TEMP\opencode\dwb-java-classes" java\src\dev\engawa\world\*.java java\test\dev\engawa\world\*.java
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -cp "$env:TEMP\opencode\dwb-java-classes" dev.engawa.world.TestSuite
java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -cp "$env:TEMP\opencode\dwb-java-classes" dev.engawa.world.ParityCheck data\parity_case.json parity_java.json
```

## 3. 可視化

```powershell
python -X utf8 tools\visualize.py demo
# 個別: 合成 test のシナリオ 4 を now=400000ms で描画
python -X utf8 tools\visualize.py synth --split test --index 4 --variant full --now-ms 400000 --out docs\demo_synth.html
# 保存済みスナップショット JSON から描画
python -X utf8 tools\visualize.py snapshot --snapshot snapshot.json --out out.html
```

## 4. 青空文庫原典の再取得（任意）

`data/aozora/*.json` は注釈済み構造化データのみをコミットしている。原典 HTML の URL・SHA-256・文字数は `data/aozora/aozora_manifest.json` に記録済み。再取得・再注釈する場合:

1. `aozora_manifest.json` の `url` から HTML を取得し SHA-256 を照合（4 作品とも shift_jis、`<div class="main_text">` から抽出）。
2. 原典を読んで `scripts/build_aozora_annotations.py` のイベント・QA を更新し、`python -X utf8 scripts/build_aozora_annotations.py` を実行。

## 5. 結果ファイルの見方

| ファイル | 内容 |
|---|---|
| `results/synth_summary_{dev,test}.json` | バリアント別の全指標（JSON） |
| `results/synth_variant_comparison.csv` | 主要指標の一覧 CSV |
| `results/synth_by_{qtype,genre,tag}_{dev,test}.csv` | 設問型・ジャンル・タグ別正答率 |
| `results/calibration_fit_synth.json` / `calibrators_synth.json` | 校正器の fit 内容（手法・CV Brier・受信特性） |
| `results/synth_full_test_details.json` | full の誤答・シナリオ別因果辺/予測/矛盾/考察/回復 |
| `results/stage7_summary.json` / `stage7_full_test_rows.jsonl` | Stage 7 再現結果と参照値 |
| `results/aozora_summary.json` / `aozora_full_details.json` | 青空文庫 4 作品の結果と考察候補例 |
| `results/longvideo_summary.json` / `longvideo_full_details.json` | 長編動画 12 fixture の結果 |
| `results/java_test_results.json` | Java テスト・パリティ結果 |
| `results/schema_validation.json` | スキーマ・意味検証 |
| `results/resources_summary.csv` | CPU・ピークメモリ・保存容量 |
| `SHA256SUMS.txt` / `results/SHA256SUMS.txt` | 全成果物の SHA-256 |

## 6. 環境差について

- CPU 時間は `time.process_time()`、ピークメモリは Python `tracemalloc` と Windows `GetProcessMemoryInfo`（RSS）で計測。マシン性能・負荷で変動する。
- Java コンパイル/実行の出力は Windows のコードページに依存するため、`scripts/run_java_tests.py` は UTF-8/CP932 をフォールバック付きで解読する。
- 合成データは `bench/synth_world.py` の seed 固定（`20261219`）で決定的に再生成できる。乱数は Python 標準 `random.Random` のみ。
