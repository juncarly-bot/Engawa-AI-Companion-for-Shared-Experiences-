# 再現手順（自発発話ゲート蒸留・追加評価）

- 対象ブランチ: `feature/spontaneous-speech-policy-distillation`
- 作業ディレクトリ例: `spontaneous-speech-gate/`（リポジトリルートから）
- 環境（実測）: Windows 11 / Python **3.15.2** / NumPy **2.5.5** / OpenJDK **17.0.20.1**（`javac 17.0.20.1`）
- **GPU 不要・有料 API 不要**（すべて CPU・オフライン。実行中も外部 HTTP なし。DeepSeek 実 API 呼び出し 0 回・$0）
- 追加の Python 依存パッケージは不要（標準ライブラリ + 既存の NumPy のみ）。`scikit-learn` 等は使いません。
- Android 本体（`engawa/`）のビルド・端末テストは本ブランチでは対象外（統合ブランチで実施）。

---

## 1. 既存成果の再現（蒸留・ノイズ・Java テスト）

```powershell
cd spontaneous-speech-gate

# 1) 蒸留学習・評価・Java 重み書き出し（CPU 数秒）
python distill.py

# 2) センサーノイズ耐性評価
python stress_eval.py

# 3) Java コンパイルとテスト（PowerShell では -D 引数を引用符で囲む）
New-Item -ItemType Directory -Force android\.build | Out-Null
javac -encoding UTF-8 -d android\.build android\*.java
java "-Dfile.encoding=UTF-8" -cp android\.build dev.engawa.policy.DeepSeekContextBridgeTest
java "-Dfile.encoding=UTF-8" -cp android\.build dev.engawa.policy.SpontaneousSpeechGateTest java_parity_vectors.json
```

期待される要点:

- `distill.py`: `Dataset sizes: train=6000, val=1500, test_clean=2000, test_audio_dropout=2000, adv_edge=600`、`test_clean` で MLP Macro-F1 0.9682 / Accuracy 0.9750 / ECE 0.0544 / WastedAPI 14 / UnsafeSpeak 0.0。
- `weights.json`、`java_parity_vectors.json`、`android/SpontaneousSpeechGateWeights.java` は再実行しても同一 SHA-256（下記 §4）。`eval_report.json` は `python_single_infer_us` の実測値だけが実行ごとに変わる（性能値のため）。**差分が出たらそのフィールドのみ。**
- `stress_eval.py`: σ=0.00/0.05/0.10/0.15 で Macro-F1 0.9682 / 0.9538 / 0.9157 / 0.8787、UnsafeSpeak 0.0。`noise_stress_report.json` は再生成しても同一。
- `DeepSeekContextBridgeTest`: 2 種の JSON（224 字 / 130 字）、PII 除去、同一 prefix、FAST/DELIBERATE を確認。
- `SpontaneousSpeechGateTest`: `PASS parity: 32/32 exact label matches, max |p_java - p_py| = 0.0000036`、安全不変条件、SHADOW モード、24h ベンチ（p50/p95/p99 は実行ごとに変動。実測例: p50 1.30〜2.30 µs / p95 4.60 µs / p99 21.90〜27.00 µs、legacy 12,178 → distilled 2,051、silent 12,801、violations 0）。

> 注: `distill.py` を実行すると `eval_report.json` の `python_single_infer_us` が更新される。コミット済みの値に戻す場合は `git checkout -- spontaneous-speech-gate/eval_report.json`。

---

## 2. 追加評価一式の再生成

```powershell
cd spontaneous-speech-gate
python evaluation\run_all.py
```

実行順と出力（すべて CPU、数秒〜十数秒）:

1. `evaluation/independent_data.py` → `independent_eval.csv`（2,500 行、SHA-256 `cf95e7473b6a73da7e1b150c881eefa5f4d6016858b0c40263d67c3981cc5cf8`）と `independent_eval_manifest.json`
2. `evaluation/baselines_eval.py` → `comparison_report.json`（独立評価はここで一度だけ評価。検証グリッドで CART / Rule list を選択）
3. `evaluation/leakage_audit.py` → `leakage_audit.json`
4. `evaluation/silent_body_eval.py` → `silent_body_report.json`
5. `evaluation/opportunity_loss_eval.py` → `opportunity_loss_report.json`
6. `evaluation/api_cost_estimate.py` → `api_cost_report.json`

注意:

- レポート JSON には実行時間（`runtime_seconds`、`decision_tree_tuning_seconds` 等）や Python 推論時間など実行ごとに変わる参考値が含まれる。指標（accuracy / macro_f1 / ECE / 件数）と `independent_eval.csv` の SHA-256 は決定的。
- `comparison_report.json` は浮動小数 4 桁丸めの指標を出力する。`independent_data.py` は固定種 `4101–4105` を使用。
- 独立評価は学習・ハイパーパラメータ選択に使っていない（編集する場合はその原則を守る）。

### 個別実行（デバッグ時）

```powershell
python evaluation\independent_data.py
python evaluation\baselines_eval.py
python evaluation\leakage_audit.py
python evaluation\silent_body_eval.py
python evaluation\opportunity_loss_eval.py
python evaluation\api_cost_estimate.py
```

`leakage_audit.py` / `opportunity_loss_eval.py` / `api_cost_estimate.py` は `comparison_report.json` の指標を参照するため、`baselines_eval.py` を先に実行すること。

---

## 3. テスト

```powershell
cd spontaneous-speech-gate
python -m unittest discover -s evaluation -p "test_*.py" -v
```

期待結果: `Ran 6 tests ... OK`（失敗 0・スキップ 0）。

- `test_independent_generator_does_not_import_teacher`: `independent_data.py` が `teacher_dataset` を import せず、独立ラベルがオラクルと完全一致しないこと、件数・重要機会数（420）を確認。
- `test_legacy_vectorised_matches_reference`: ベクトル化 Legacy が元の関数と一致。
- `test_safety_invariants_on_independent_set`: 重複・ユーザー発話・予算切れで SPEAK しないこと。
- `test_original_and_independent_metrics_are_honest`: 同一生成分布の Accuracy が独立評価より高く、独立評価が 0.95 未満であること（過大推定の記録をテストで保持）。
- `test_cost_price_table`: 既存価格表の計算。
- `test_shadow_validator_accepts_minimal_and_rejects_prohibited_or_inconsistent`: 許可リスト外キー（例 `raw_screen`）、不整合ヒント、API フラグ不整合、メール様 `session_id`、minimal 時の `features_q` を拒否し、extended の正常形を受理。

SHADOW ログの検証（実データ収集後）:

```powershell
python evaluation\shadow_spec_validate.py path\to\shadow_events.jsonl
# {"total": N, "invalid": 0, ...} なら合格（invalid > 0 は終了コード 1）
```

---

## 4. 主要成果物の SHA-256（再現確認用）

| ファイル | SHA-256 |
|---|---|
| `weights.json` | `88c8eed37c9024e741764637f59c385ff074f097e8c697752079601f87029c91` |
| `java_parity_vectors.json` | `347e35a9f230a6de55fd71b2331f60edd2c238b6808fdb13b71d9ce45ddbf715` |
| `android/SpontaneousSpeechGateWeights.java` | `f3c487ca88095450b55bcc840a2c58612f6fa4bb4a1a061d8acf13ae9e70d8b2` |
| `eval_report.json`（コミット済み値） | `714f3c63ee617748327380b3f689b2ce69f14574c29b965eb4c7e775e6260da9` |
| `noise_stress_report.json` | `3615481afbe8164643245e6b92ad879fb2cf9daeca731ec161a90b66155420a1` |
| `evaluation/independent_eval.csv` | `cf95e7473b6a73da7e1b150c881eefa5f4d6016858b0c40263d67c3981cc5cf8` |
| `evaluation/shadow_event_schema.json` | `bc9c56e8665f028621b706353a1c62fee60f89013d5bd31bbc65367c39a23fe1` |

全ファイルの一覧は `SHA256SUMS.txt`（`spontaneous-speech-gate/` 直下、評価生成物・文書を含む固定時点のマニフェスト）を参照。`eval_report.json` は再実行でハッシュが変わるため、`distill.py` 実行後は `git diff` で `python_single_infer_us` 以外の差分が無いことを確認すること。

---

## 5. 参照コミット・ブランチ

- ベース: `b7cb0f6`（`feature/phase12-personal-companion`、タグ `phase12-embodied-eval-20261219`）
- 研究参照: 外部研究ではなく本ブランチの元成果 `d7722e3` / `38d4ad5`。統合先参照: `feature/phase13-cognitive-companion`（`7058105`）、`research/active-perception-stage8`（`20198ca`）、`main`（`4a61653`、未変更）。
- 本ブランチの評価・文書コミットは `feature/spontaneous-speech-policy-distillation` に追加し、`origin` へ通常 push（force push なし）。既存タグは変更しない。
- 有料 API 承認・GPU 学習・実機接続はこの再現手順に含めない（実行しない）。
