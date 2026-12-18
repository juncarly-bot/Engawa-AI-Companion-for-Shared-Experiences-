# GitHub Actions 統合候補（未適用・手動実行のみ）

`quality-lab-candidate.yml` は **統合候補** です。次の理由で `.github/workflows/` には置いていません。

- 既存 workflow (`engawa-android.yml`, `engawa-model-metadata.yml`) は変更していない。
- 自動実行（push / pull_request / schedule）は有効化していない。`workflow_dispatch` のみ。
- 製品コード・既存テスト・既存研究結果には触れない。成果物は artifact としてアップロードするだけ。

## 採用する場合の手順（メンテナ作業）

1. `quality-lab-candidate.yml` を `.github/workflows/engawa-quality-lab.yml` にコピーする。
2. GitHub の Actions タブから手動実行し、`new_ref` に評価したいコミット SHA またはブランチを指定する。
3. artifact `engawa-quality-lab-<run_id>` に `REGRESSION_REPORT.md`, `PRIVACY_TEST_REPORT.md`, `FAILURE_CASES.json`, `MODEL_COMPARISON.csv`, `results/`, `DASHBOARD/` が保存される。ダウンロード後 `DASHBOARD/index.html` を開き「評価結果JSONを読み込む」で `results/evaluation_results.json` を指定すれば、そのコミットのダッシュボードになる。

## ローカルで同じことをする

```powershell
python BENCHMARK_RUNNER\run_benchmark.py --new-ref <commit-sha> --skip-longterm
# 長期も含める場合
python LONG_TERM_SIMULATOR\run_longterm.py --new-ref <commit-sha>
python BENCHMARK_RUNNER\tests\run_tests.py
```

## 注意

- `org.json` jar は Gradle キャッシュにあるものを使用（無ければ Maven Central から SHA-256 固定で取得）。有料API・外部SaaSは使わない。
- ランナーは `git archive` で対象 ref を一時ディレクトリへ展開してコンパイルするため、チェックアウト済みブランチを変更しない。
- 実機（エミュレータ含む）での計装テストや発熱・電池測定はこの候補に含めていない（未検証項目としてレポートに明記される）。
