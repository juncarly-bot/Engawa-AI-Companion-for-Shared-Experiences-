# REPRODUCE — 再現手順

## 前提

- Windows 10/11 + PowerShell、または bash。Python 3.10+（実績: 3.15）、Pillow（`MEDIA/generate_media.py` 実行時のみ。同梱済みメディアを使うだけなら不要）、OpenJDK 17（`java`/`javac` が PATH）。
- `org.json` jar: Gradleキャッシュ（`~/.gradle/caches/modules-2/files-2.1/org.json/json/.../json-20240303.jar`、SHA-256 `3cf6cd…414ed`）を自動使用。無ければ workdir の deps に Maven Central から取得（この1点のみネットワーク、有料APIではない）。
- Git リポジトリ（このラボのブランチ `research/end-to-end-experience-lab`）。評価対象refは `git archive` で一時ディレクトリへ展開し、製品コードは変更しない。
- **Gradle・Android SDK・エミュレーターは不要／実行しない。有料API・封印データ・PC連携も使わない。**

## 1. 一括実行（既定: main / Phase 8 / Phase 9 + 存在すれば Phase 10 を自動評価）

```powershell
cd research\end-to-end-experience-lab
$env:PYTHONIOENCODING = "utf-8"
python RUNNER\run_e2e_lab.py
```

- 既定ref: old=`origin/main`, mid=`origin/feature/perception-integration`, new=`origin/feature/phase9-cognition`。
- Phase 10 はローカルref（branches/tags）を検出し、`feature/phase10-*` が存在すれば `origin/<branch>` を自動評価する。無ければ未公開としてN/A。
- 目安時間: 3〜4 ref で約2分（JVMビルド・回帰・E2E 8シナリオ込み）。workdir既定: `%TEMP%\engawa-e2e-lab\run`。

## 2. 任意SHAを指定して再評価（Phase 10公開時など）

```powershell
# Phase 10 の任意コミットを追加評価（全評価を同じ条件で再実行）
python RUNNER\run_e2e_lab.py --phase10-ref <commit-sha>

# 世代比較のrefを差し替える
python RUNNER\run_e2e_lab.py --old-ref <sha> --mid-ref <sha|none> --new-ref <sha> --phase10-ref <sha>
```

例: 本ラボの最終実行では `origin/feature/phase10-integrated-companion` の最新コミット `aa70e5e0fb30` を自動検出して評価した。SHAを固定したい場合は `python RUNNER\run_e2e_lab.py --phase10-ref aa70e5e0fb30` のように指定する（以前の公開済みコミット `f83b8e089b29...` 等も同様に再評価可能）。
`run_all.ps1 -Phase10Ref <sha>` / `run_all.sh <sha>` でも同じ。

## 3. ラボ自己テスト

```powershell
python RUNNER\tests\run_tests.py
```

`results/self_tests.json` に結果を書き出す。テストはメディア/シナリオ/オラクル分離、静的監査の既知fixture、採点ロジック、ダッシュボードデータ整合、SHA生成などを検査する（製品コード不要）。

## 4. メディア・シナリオの再生成（通常は不要、同梱済み）

```powershell
python MEDIA\generate_media.py
python SCENARIOS\generate_scenarios.py
```

決定的生成。生成後に `MEDIA/media_manifest.json` / `SCENARIOS/scenarios.json` のハッシュが変わった場合は、評価結果の `environment.media` に新ハッシュが記録される。

## 5. 出力一覧

| パス | 内容 |
| --- | --- |
| `FINAL_REPORT.md` | 統合最終報告（重要度順・バージョン比較・限界） |
| `EXECUTION_PATH_AUDIT.md` / `results/execution_path_inventory.json` | 機能×バージョン到達可能性・フラグ・呼び出しグラフ |
| `E2E_SCENARIO_REPORT.md` | 実メディア8シナリオの結果・指標定義 |
| `REGRESSION_REPORT.md` | 旧15件再評価・重大4件回帰・新規所見 |
| `FAILURE_CASES.json` | 旧15件＋新規所見＋重大回帰ターゲットの機械可読版 |
| `MODEL_COMPARISON.csv` | 実行経路・E2E指標・旧/新所見の比較CSV |
| `DASHBOARD/index.html` | 独立ローカルHTMLダッシュボード（`data/dashboard_data.js` を読む） |
| `results/evaluation_results.json` | 全生データ（refs, 静的監査, 回帰probes, E2E評価, failures, environment） |
| `results/e2e_trace_{role}.json` | E2Eハーネスの生トレース（フレーム/音声/発話/身体/想起/削除等） |
| `results/regression_probes.json`, `old_findings_reevaluation.json`, `critical_regression.json`, `execution_path_inventory.json`, `harness_build_logs.json`, `self_tests.json` | 各スライス |
| `SHA256SUMS` | 本ラボ全成果物（自身を除く）のSHA-256。検証: `Get-FileHash` または `sha256sum -c SHA256SUMS` |

## 6. 検証・注意

- 出力の `environment.refs` に各refのcommit・snapshot_source_sha256、`environment.phase10` に検出/選択方法を記録。
- すべての入力は人工データ（架空作品・人物・アプリ・記憶）。メディアはCC0自作（合成音）。Astra封印データは不使用。
- 有料API実行0回。E2Eの発言はスクリプト化LLM代理、OCR/ASR/音響は代理入力、永続化/AndroidホストはJVMアダプタ（`RUNNER/CALL_MAPPING.md`）。
- 実機検証・人間評価は未実施。手順とテンプレートは `ANDROID_DEVICE/` と `HUMAN_EVALUATION/` を参照。
- 結果JSONにはJVM CPU時間など実行ごとに変動する実測値が含まれるため、`SHA256SUMS` はその実行時のファイル内容に対するハッシュである。再実行すると結果ファイルとSHAが更新される。
