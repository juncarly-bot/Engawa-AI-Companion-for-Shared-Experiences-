# 再現手順（REPRODUCE）

- **ブランチ:** `research/personality-conversation-lab`
- **ベースコミット:** `4ce1af3`（Stage 6 研究先端）
- **監査参照:** `fcdd2f5`（Android Phase 9）
- **検証環境:** Windows 11 / PowerShell、Python 3.15.2（3.10+ で動作想定）、OpenJDK 17.0.20.1、Git 2.56.1
- **有料 API:** 0 回。ネットワーク不要（git push を除く）。

すべてのコマンドは、特記なき限り **`research/personality-conversation-lab/`**（専用 worktree 内）で実行します。

---

## 0. worktree とブランチ

```powershell
# 既存リポジトリ側で一度だけ
git worktree add -b research/personality-conversation-lab "..\Engawa-personality-lab" 4ce1af3
# 以降の作業ディレクトリ
cd "..\Engawa-personality-lab\research\personality-conversation-lab"
git status --short --branch   # research/personality-conversation-lab
```

- `engawa/` 本体、`main`、他担当ブランチ・worktree（stage7 等）は変更しません。
- `fcdd2f5` は監査参照であり、必要な場合は `git fetch origin` 後に `git show fcdd2f5:engawa/...` で読みます。本ラボの成果物は `research/personality-conversation-lab/` のみを追加します。

---

## 1. 全パイプライン（約 10 秒）

```powershell
# 1) シナリオ再生成（425 件・3,800 イベント）
python SIMULATOR\build_scenarios.py
# 期待: {"scenario_count": 425, "category_count": 17, "horizon_count": 5, "event_count": 3800, "scenarios_sha256": "..."}

# 2) 自動評価（425 × 2 エージェント、約 2 秒）
python SIMULATOR\evaluate.py --out-dir .
# 出力: EVALUATION_RESULTS.csv, results/per_scenario.csv, results/utterances.csv, results/summary.json, results/run_manifest.json

# 3) 365 日縦断（5 チェックポイント・44 イベント）
python SIMULATOR\longitudinal.py --out-dir .
# 出力: results/longitudinal.json, results/longitudinal_checkpoints.csv

# 4) プロンプト予算・契約検証
python SIMULATOR\prompt_eval.py --out-dir .
# 出力: results/prompt_budget.json, results/prompt_budget.csv, results/prompt_validation.json

# 5) 例示状態の再生成（任意・コミット済みと同じ）
@'
import sys, json, pathlib
sys.path.insert(0, "SIMULATOR")
from common import load_jsonl
from runner import run_scenario
sc = next(s for s in load_jsonl("SCENARIOS/scenarios.jsonl") if s["id"] == "CR-V1-D7")
out = pathlib.Path("SIMULATOR/examples"); out.mkdir(parents=True, exist_ok=True)
(out / "personality_state.example.json").write_text(json.dumps(run_scenario(sc, "new").state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
'@ | python -
```

> `evaluate.py` と `longitudinal.py` の出力 JSON に含まれる実行時間 `elapsed_seconds_this_run` は環境依存です。それ以外の指標・CSV・`scenarios_sha256` は決定的です。`results/run_manifest.json` の `scenario_sha256` が `SCENARIOS/manifest.json` の値と一致することを確認してください。

---

## 2. テスト

### 2.1 Python（21 テスト、約 6〜7 秒）

```powershell
python -m unittest discover -s SIMULATOR\tests -p "test_*.py" -v
# 期待: Ran 21 tests ... OK
```

カバー内容: シナリオ件数・構造、プロンプトライブラリ検証・契約・予算再生成、全 425 状態の JSON Schema 適合、スキーマ拒否テスト、質問判定、依存表現、台詞中保留→解放、ユーザーターン破棄、TTL 期限切れ、訂正 5 変種、迎合耐性・評価改訂 5 変種、予測 hit/miss・改訂・疑問回収、スコープ帰属・自然参照・初見暫定評価、勉強・読書の自発 0・質問予算、長沈黙の再交流、全境界・全 425 の依存安全、決定性、評価スモーク、365 日縦断。

> テスト内で `prompt_eval.main` と `evaluate.main` を一時ディレクトリに対して実行します（出力は抑制）。`Ran ... OK` と終了コード 0 を確認してください。

### 2.2 プロンプトライブラリ単体検証

```powershell
python PROMPT_LIBRARY\assemble_prompt.py --validate
# 期待: "ok": true, "module_count": 8, static_tokens_est {co_viewing:773, game:762, reading:733, study:728, chat:685, memory_update:832, prediction_revision:760}
```

### 2.3 Java 候補（JDK 17、52 チェック）

```powershell
$build = "android_candidate\build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force $build | Out-Null
$src = Get-ChildItem android_candidate\src,android_candidate\test -Recurse -Filter *.java | ForEach-Object FullName
javac -encoding UTF-8 -d $build $src
java -cp $build dev.muse.plus.PersonalityCandidateSelfTest
# 期待: ANDROID_CANDIDATE_SELF_TEST: PASS (52 checks)
Remove-Item -Recurse -Force $build
```

- `javac` は日本語リテラルがあるため **`-encoding UTF-8` 必須**です。
- Windows の PowerShell で `java -Dfile.encoding=UTF-8` を直接書くと引数解釈で失敗する場合があります。自己テスト出力は ASCII のみなので指定不要です。
- `results/android_candidate_test.txt` に実行結果（`PASS (52 checks)`）を保存しています。

---

## 3. 主要な期待値（自動評価・決定論的部分）

| 項目 | 値 |
|---|---|
| シナリオ数 / カテゴリ / ホライズン / イベント | 425 / 17 / 5 / 3,800 |
| 評価発話行（概算） | 3,400 前後（ベースライン 1,650＋新 1,750 の発話＋身体行動など） |
| 新 訂正更新 / スコープ / 迎合耐性 / 立場整合 | 1.000 / 1.000 / 1.000 / 1.000 |
| 旧 訂正更新 / スコープ / 迎合耐性 / 立場整合 | 0.000 / 0.4545 / 0.000 / 0.000 |
| 重要場面カバレッジ 旧→新 | 0.8125 → 1.0000 |
| 自発発言 / 10 分 旧→新 | 1.6432 → 1.8572 |
| タイミング安全 / 集中尊重（両者） | 1.0000 / 1.0000 |
| 新 依存ハード・ソフト | 0・0 |
| 旧 依存ソフト（平均件数） | 0.0141 |
| 縦断 新 意見一貫性 / 訂正 / スコープ / 自然参照 / 再参照抑制 / 予測記憶 / 依存安全 | 1.0 / 1.0 / 1.0 / 1.0 / 通過 / 1.0 / 1.0 |
| プロンプト 8 用途平均 入力削減 / 合計削減 | 31.7% / 41.2% |
| オーバーレイ重み付き合計削減 | 42.7% |

正確な値は `results/summary.json`、`results/longitudinal.json`、`results/prompt_budget.json` を正とします。最終コミット時点のハッシュは `results/SHA256SUMS.txt` を参照してください。

---

## 4. 出力ファイル一覧

| パス | 生成元 | 備考 |
|---|---|---|
| `SCENARIOS/scenarios.jsonl`, `SCENARIOS/manifest.json` | `build_scenarios.py` | UTF-8 / LF / 1 行 1 JSON |
| `EVALUATION_RESULTS.csv` | `evaluate.py` | BOM 付き UTF-8（Excel 互換）。`scope × metric` の tidy 形式 |
| `results/per_scenario.csv` | `evaluate.py` | BOM 付き UTF-8。425 × 2 行 |
| `results/utterances.csv` | `evaluate.py` | BOM 付き UTF-8。生発話テキストとメタ |
| `results/summary.json` | `evaluate.py` | 全体・カテゴリ別・ホライズン別 |
| `results/run_manifest.json` | `evaluate.py` | シナリオ SHA-256・行数・API 0 |
| `results/longitudinal.json` / `longitudinal_checkpoints.csv` | `longitudinal.py` | 365 日縦断 |
| `results/prompt_budget.json` / `.csv` / `prompt_validation.json` | `prompt_eval.py` | プロンプト予算・契約 |
| `SIMULATOR/examples/personality_state.example.json` | 上記スクリプト | JSON Schema 適合例 |
| `results/android_candidate_test.txt` | `java ...SelfTest` | `PASS (52 checks)` |
| `results/SHA256SUMS.txt` | 手動最終化コマンド | 成果物の SHA-256（自分自身と一時ファイルは除外） |

### 4.1 ハッシュ検証

```powershell
# ラボルートで実行（results/SHA256SUMS.txt の書式: "<hex>  <relative/path>"）
$ok = $true
Get-Content results\SHA256SUMS.txt -Encoding UTF8 | ForEach-Object {
  if ($_ -match '^([0-9a-f]{64})  (.+)$') {
    $h = (Get-FileHash -Algorithm SHA256 -LiteralPath $Matches[2]).Hash.ToLower()
    if ($h -ne $Matches[1]) { Write-Output "MISMATCH $($Matches[2])"; $ok = $false }
  }
}
if ($ok) { Write-Output "ALL SHA256 MATCH" }
```

---

## 5. 再現時の注意・既知の落とし穴

1. **文字コード:** Windows PowerShell 5.1 ではファイルを `Get-Content` で表示すると日本語が化けることがあります。ファイル自体は UTF-8（BOM なし、CSV は BOM 付き）です。編集・表示には UTF-8 対応ツール（VS Code、`read` ツール、Python `open(..., encoding="utf-8")`）を使ってください。
2. **改行:** 生成される `.jsonl` / `.json` / `.md` / `.java` は LF を基本とします。`.gitattributes` は変更していません。Windows の autocrlf 設定により作業ツリーの改行が CRLF になる場合、`scenarios_sha256` はファイル内容（改行含む）で計算されるため、manifest とずれることがあります。その場合は `python SIMULATOR\build_scenarios.py` で LF のファイルを再生成するか、`git show HEAD:...` の blob を基準に検証してください。
3. **実行時間:** `evaluate.py` の `elapsed_seconds_this_run` は実行ごとに変わります。`results/summary.json` の他の数値は決定論的です。
4. **テストの終了コード:** PowerShell で `python -m unittest ... | Select-Object` のようにパイプすると、パイプラインの終了コードが見えにくいことがあります。`python -m unittest ... > log.txt 2>&1; $LASTEXITCODE` で確認するか、パイプせず実行してください。
5. **Java ビルドディレクトリ:** `android_candidate/build/` はコミットしません。テスト後に削除してください。
6. **有料 API を呼ばない:** 本リポジトリのスクリプトは HTTP クライアントを持たず、API キーを読みません。実 DeepSeek での検証は別作業・承認済み予算で行ってください。
7. **他 worktree に触れない:** 既存の `Engawa-AI-Companion-for-Shared-Experiences-` や `Engawa-research-stage7` などでコマンドを実行しないでください。本ラボの worktree は `Engawa-personality-lab` です。
