# REPRODUCE — 独立品質評価の再現手順

すべての評価は **人工データのみ**、**有料API追加利用 0 回**、**Astra封印評価データ不使用**、**製品コード・既存テスト・既存研究結果の変更なし** で実行できます。

## 1. 前提環境

| ツール | 確認済みバージョン | 用途 |
| --- | --- | --- |
| Python | 3.12+（確認: 3.15.2） | ランナー・シナリオ・集計・レポート・ダッシュボードデータ（標準ライブラリのみ） |
| JDK | 17（`javac` / `java` が PATH） | 対象refの製品純Javaコード＋ハーネスのコンパイル・実行 |
| Git | 2.x（確認: 2.56） | ref解決と `git archive`（読み取り専用） |
| org.json jar | `json-20240303.jar` | ハーネスと製品クラスが使用。Gradleキャッシュにあればそれを使用、無ければ Maven Central から SHA-256 `3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed` を検証して取得 |

OS: Windows 10/11 で確認（PowerShell）。Linux/macOS でも `run_all.sh` と Python ランナーで同様に動作する想定（パス区切りは `os.pathsep` を使用）。文字化けを避けるため `PYTHONIOENCODING=utf-8` を推奨。

## 2. worktree とブランチ

```powershell
# リポジトリの親ディレクトリで（既に作成済みの場合は不要）
git -C <repo> worktree add -b research/independent-quality-lab "..\Engawa-quality-lab" origin/main
cd "..\Engawa-quality-lab\research\independent-quality-lab"
```

本評価は専用 worktree `Engawa-quality-lab` のブランチ `research/independent-quality-lab` で実施。製品ファイルは変更していません。

## 3. 一括再現（推奨）

```powershell
cd research\independent-quality-lab
$env:PYTHONIOENCODING = "utf-8"

# シナリオ再生成と検証（決定論的 seed=20261219）
python SCENARIOS\generate_scenarios.py
python SCENARIOS\validate_scenarios.py

# ラボ自己テスト
python BENCHMARK_RUNNER\tests\run_tests.py

# 一括評価（旧=main / 中=Phase 8 / 新=Phase 9、長期シミュレーション込みで約3分）
python BENCHMARK_RUNNER\run_benchmark.py

# ベンチマーク不変条件を反映して自己テスト結果を更新し、レポート再描画
python BENCHMARK_RUNNER\tests\run_tests.py
python -c "import sys; sys.path.insert(0,'BENCHMARK_RUNNER'); from engawa_qa import reporting, util; r=reporting.Path('.'); res=util.read_json(r/'results'/'evaluation_results.json'); res['regression_tests']=util.read_json(r/'results'/'regression_tests.json'); reporting.write_all(r, res)"
```

または `.\run_all.ps1`（`-SkipLongterm` で約45秒、`-NewRef <sha>` で新コミット指定）。

## 4. 固定した評価対象コミット（本レポートの数値）

| 役割 | ref | commit |
| --- | --- | --- |
| old | `origin/main` | `99254f90809bb7996c06c012f4e167086fa59078` |
| mid | `origin/feature/perception-integration` | `6a400593aa6a7aabf8feabbd052acbb0195c93e9` |
| new | `origin/feature/phase9-cognition` | `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（コードは `fcdd2f5c5ee8c37a7d07a6a17a95bf2f69d8ea7e` と同一、ドキュメント3ファイルのみ更新） |

完全に同じ結果を得るには SHA を明示指定する:

```powershell
python BENCHMARK_RUNNER\run_benchmark.py `
  --old-ref 99254f90809bb7996c06c012f4e167086fa59078 `
  --mid-ref 6a400593aa6a7aabf8feabbd052acbb0195c93e9 `
  --new-ref 19bef4615dfadc61d0ce61494bfcbe2c0b885066
```

> 2026-12-19 時点で `origin/feature/phase9-cognition` は `19bef46` を指していた（評価中に `fcdd2f5` からドキュメント更新が1件 push されたため、コード同一を確認して `19bef46` を new として採用）。再実行時は最新の ref を自動解決し、`results/evaluation_results.json` の `environment.refs` に解決後 SHA が記録される。

## 5. 新しいコミットを同じ条件で再評価する

```powershell
# 例: 新しい Phase 10 コミット / 任意のブランチ・SHA
python BENCHMARK_RUNNER\run_benchmark.py --new-ref <commit-sha または origin/<branch>> --workdir "$env:TEMP\engawa-qa-recheck"
# 長期も含める場合は --skip-longterm を付けない（約3分）
```

- 同じ固定シナリオ（`SCENARIOS/scenarios.jsonl`）、同じ固定 probe、同じ閾値・しきい値、同じ決定論的シードで評価。
- **Phase 10 ブランチが公開された場合**: 既定の `--new-ref` をそれに変えるか、`--phase10-ref origin/<phase10-branch> --new-ref origin/<phase10-branch>` を指定。現在は存在しないため F-019 として記録され、比較は main→Phase 8→Phase 9。
- 長期のみ再実行: `python LONG_TERM_SIMULATOR\run_longterm.py --new-ref <sha>`。

## 6. 個別に確認する（手動・デバッグ）

```powershell
# 作業ディレクトリ（run_benchmarkの --workdir。既定は %TEMP%\engawa-quality-lab\run）
$wd = "$env:TEMP\engawa-quality-lab\run"
$jar = (Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.json\json" -Recurse -Filter "json-*.jar" | Where-Object Name -notmatch 'sources' | Select-Object -First 1).FullName
$cp = "$wd\build\new\quality;$wd\build\new\product;$jar"

java -Dfile.encoding=UTF-8 -cp $cp dev.muse.plus.QualityHarness probes > "$wd\probes_new.json"
java -Dfile.encoding=UTF-8 -cp $cp dev.muse.plus.QualityHarness scenarios "$PWD\SCENARIOS\scenarios.jsonl" "$wd\scenarios_new.json"
java -Xmx2g -Dfile.encoding=UTF-8 -cp $cp dev.muse.plus.QualityHarness longterm "$wd\longterm_config.json" "$wd\longterm_new.json"
```

- 個別 probe の確認は `results/evaluation_results.json` の `versions.new.probes_all`（全ケースの expected/actual/finding 付き）を参照。
- 発見問題の再現手順は `FAILURE_CASES.json` の各ケース `reproduction_steps`、詳細は `QUALITY_EVALUATION_PLAN.md`。

## 7. ダッシュボード

`DASHBOARD/index.html` をブラウザで開く（`data/dashboard_data.js` が既定データ）。右上「評価結果JSONを読み込む」で `results/evaluation_results.json` を読み込むと、任意の再評価結果で全表示が更新される。ローカルHTTPサーバは不要（`file://` で動作）。

## 8. 出力物

| パス | 内容 |
| --- | --- |
| `results/evaluation_results.json` | 全評価データ（環境・refs・能力別スコア・全probeケース・シナリオ明細561件・長期・比較・失敗・代理評価・自己テスト） |
| `results/dashboard_data.json` / `DASHBOARD/data/dashboard_data.js` / `DASHBOARD/data/evaluation_results.json` | ダッシュボード用データ |
| `results/longterm_results.json` | 長期シミュレーション結果（ホライズン×役割、DB代理含む） |
| `results/scenario_aggregate.json`, `results/proxy_quality_results.json`, `results/build_logs.json`, `results/regression_tests.json` | 中間・検証データ |
| `REGRESSION_REPORT.md` | バージョン比較・回帰・シナリオ・長期・問題・未検証 |
| `PRIVACY_TEST_REPORT.md` | プライバシー・安定性の検証結果と静的解析 |
| `FAILURE_CASES.json` | 発見問題（再現手順・重大度・影響範囲・修正候補・根拠） |
| `MODEL_COMPARISON.csv` | バージョン×能力の比較CSV（代理候補セット行を含む） |
| `FINAL_REPORT.md` | 統合最終報告 |
| `results/regression_tests.json` | 本ラボ自己テスト＋ベンチマーク不変条件 |

## 9. 実行時間と注意

- `--skip-longterm`: 約45秒（初回コンパイル込み）。長期込み: 約3〜4分（Phase 8・9で各約70秒、365日は 328,500 フレーム・約6,500万回のイベント処理）。
- すべてのビルドは一時 workdir で行われ、作業ツリーの製品ファイルは読み取り専用のまま。`--workdir` を変えれば並列・クリーン実行可能。
- ネットワークは `org.json` jar がキャッシュに無い場合の Maven Central 取得のみ。GitHub への `ls-remote` は行わない（Phase 10 検査はローカル ref と `git log --all` のみ）。有料API・外部SaaSは不使用。
- `results/regression_tests.json` は `run_benchmark.py` 実行時点で読み込まれるため、順序は「自己テスト → ベンチマーク → 自己テスト（不変条件込み）→ 再描画」が最も新しい。`LONG_TERM_SIMULATOR/run_longterm.py` は既存 `evaluation_results.json` に長期結果をマージして再描画する。
- 文字化けする場合は `$env:PYTHONIOENCODING="utf-8"` と `-Dfile.encoding=UTF-8` を確認。生成ファイルはすべて UTF-8 (BOMなし・LF)。
- 既存アプリの Gradle テスト・Android 実機/エミュレータ計装テスト・実機発熱/電池/描画測定は本手順に含めていない（未検証として明記）。
