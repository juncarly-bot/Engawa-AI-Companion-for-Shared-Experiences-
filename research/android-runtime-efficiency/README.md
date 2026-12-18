# Engawa Android Runtime Efficiency & Reliability — Research Branch

- **Branch:** `research/android-runtime-efficiency`
- **Baseline:** `feature/phase9-cognition` @ `19bef4615dfadc61d0ce61494bfcbe2c0b885066`（`19bef46`）
- **References:** Stage 5 `6246f84` / Stage 6 `4ce1af3`（参照のみ）。Phase 10 / Stage 7 は origin になし。Issue #20（PC Companion Bridge）は保留のため対象外。
- **Scope:** 独立した試作・仮想時間リプレイ・JVM プロキシ計測・未適用パッチ・ADB 計測スクリプト・実機チェックリスト。**Android 本体（`engawa/`）・`main`・既存研究・他担当ファイルは変更していない。**
- **実機 Motorola edge 40 は未接続。** 本ブランチに実機の電池・温度・CPU・PSS・fps の実測値は無い。すべての数値は証拠クラスを明記している（下記）。

## 証拠クラスの区別

| クラス | 意味 | 本ブランチの成果物 |
|---|---|---|
| `simulated` | 決定論的仮想時間リプレイ（解析的コストモデル）。端末/エミュレーター実測ではない | `results/replay_results.json`, `replay_results.csv`, `summary_table.md` |
| `jvm_proxy` | デスクトップ OpenJDK 17 のプロトタイプマイクロベンチ。ART/端末実測ではない | `results/jvm_proxy_bench.txt`, `prototype-java/` |
| `static` | Phase 9 ソースの静的解析・コード定数からの理論値 | `reports/01_STATIC_ANALYSIS.md` |
| `emulator_reference` | 既存 Phase 7/8/9 レポートの Android 15 x86_64 エミュレーター記録（引用のみ） | `reports/02_EXPERIMENT_REPORT.md` §5, `03_ANDROID_PORTING_GUIDE.md` §5 |
| `patch_check` | `git apply` + `javac`（キャッシュ jar + スタブ `R`）+ 一部 JUnitCore。Gradle/AGP ビルドではない | `results/patches_apply_check.txt`, `results/patch_verification.txt` |
| `device_measured` | Motorola edge 40 実機での測定 | **なし（未実施）** — 手順は `reports/04_DEVICE_TEST_CHECKLIST.md`、`tools/adb_measure.*` |

## 主な結果（シミュレーション、すべて `simulated`）

- **ベースラインの重大な構造問題:** v3 自律モードで `salientAudio` がリセットされず、AdaptiveTurbo が 1.2 秒バーストに固定される（パッチ 01 で修正）。既存 soak/device test は `MuseOverlay` の v3 経路を通らないため未検出だった。
- **30 分シナリオ（baseline → 全候補 `ALL`）:**
  - `game`: 重要イベント検出 21/40 → **40/40**、proxy **86.3%**（-13.7%）、a11y schedule 3,698→1,904、tree scan 19,422→2,384、audio block 確保 7,200→0、一時 Bitmap 割り当て 8,638 MB→0。捕捉は 679→1,192（正確な観察 cadence 復帰のため増加）。
  - `video`: 検出 13/20 → **20/20**、proxy **63.2%**（-36.8%）、OCR 1,053→612、描画 27,082→23,754。
  - `study`: proxy **33.7%**、OCR 334→114（-65.9%）、描画 25,887→18,862、VAD window 56,250→8,328（-85.2%）。
  - `idle`: proxy **23.4%**、描画 25,349→13,856（-45.3%）、VAD window -97.9%。
- **8 時間 `mixed_8h`:** 検出 105/213 → **193/213**、proxy **2,662,059 vs 4,667,131（-43.0%）**、音声エンジンロード 19→9、OCR 7,328→5,854、描画 -24.8%、tree scan -91.6%、割り当て 95,114 MB→98 MB（残りはクラウド画像の JPEG/Base64 推定 96→98 MB）。
- **60 分 `thermal_ramp`:** 描画 -55.2%、YAMNet -49.2%、ASR -55.8%（非優先 134 フレーズを意図的にドロップ = 品質トレードオフ）、検出 23/80 → 48/80、proxy **57.5%**。
- **JVM プロキシ:** イベント合流 -93.3%、10 分純待機の描画 -54.3%、音声プール 7.45 ns/op vs 割り当て 112.9 ns/op、permit 判定メモ化 約266倍（デスクトップ JVM の値）。
- **A 単体は proxy を悪化**（game +31%）— 検出改善のための捕捉増が理由。単体採用せず、B/C/D と併用する。詳細と不採用案は `reports/05_FAILURE_ANALYSIS.md`。

## 成果物マップ

| パス | 内容 |
|---|---|
| `reports/01_STATIC_ANALYSIS.md` | Phase 9 ランタイムの静的解析（F1〜F12、行番号、理論値、既存検証の穴） |
| `reports/02_EXPERIMENT_REPORT.md` | 手法・30/60/120 分・8 時間・熱・シード感度・JVM プロキシ・パッチ検証・採用/不採用 |
| `reports/03_ANDROID_PORTING_GUIDE.md` | 未適用パッチの適用順・変更点・リスク・必要テスト・ロールバック・dHash 互換手順 |
| `reports/04_DEVICE_TEST_CHECKLIST.md` | Motorola edge 40 実機試験手順（未実施） |
| `reports/05_FAILURE_ANALYSIS.md` | 失敗・不採用・トレードオフ・モデルの穴・未検証 |
| `simulator/` | 仮想時間リプレイ実装（`runtime_replay.py`, `policies.py`, `cost_model.py`, `run_experiments.py`, `test_simulator.py`） |
| `prototype-java/` | 独立 Java プロトタイプ（`RuntimeBudget`, `EventCoalescer`, `RenderCadence`, `AudioBlockPool`, `OcrReuseGate`, `VadSilenceGate`, `EngineRetention`, `PermitCheck`, `PrototypeBench`） |
| `patches/` | 未適用パッチ 01〜05（`19bef46` へ順に `git apply`） |
| `tools/adb_measure.sh` / `.ps1` | 読み取り専用 ADB 計測スクリプト（PSS/Java/Native/Graphics、battery、thermal、CPU、gfxinfo を時系列保存） |
| `tools/javac_check.ps1` | Gradle を使わない軽量 `javac` 構文・型チェック（スタブ R/BuildConfig） |
| `results/` | 生データ・集計・検証ログ（`replay_results.json/csv`, `summary_table.md`, `jvm_proxy_bench.txt`, `patches_apply_check.txt`, `patch_verification.txt`） |
| `PROGRESS.md` / `RESEARCH_STATE.json` | 進捗・再開用状態 |
| `SHA256SUMS` | 本ディレクトリ成果物の SHA-256（自身を除く） |

## 再現手順

```powershell
# 1) simulator tests + experiments (~90 s, writes results/replay_results.*, summary_table.md)
cd research/android-runtime-efficiency
python -m unittest discover -s simulator -p "test_*.py"
python simulator/run_experiments.py

# 2) JVM proxy prototype (OpenJDK 17; writes stdout like results/jvm_proxy_bench.txt)
$out = Join-Path $env:TEMP 'engawa-proto-build'
New-Item -ItemType Directory -Force $out | Out-Null
javac -encoding UTF-8 -d $out prototype-java/src/dev/muse/research/runtime/*.java
java -cp $out dev.muse.research.runtime.PrototypeBench

# 3) Apply patches on a fresh integration branch (NOT on main / other research)
git switch -c feature/runtime-efficiency-integration feature/phase9-cognition   # 19bef46
for p in research/android-runtime-efficiency/patches/0*.patch; do git apply --check "$p" && git apply "$p"; done

# 4) Lightweight javac check on a scratch worktree (needs Android SDK platform 35 + cached deps; see guide)
powershell -File research/android-runtime-efficiency/tools/javac_check.ps1 -Worktree <scratch-worktree>

# 5) Real device (unverified; reads dumpsys only; never run against a shared emulator)
bash research/android-runtime-efficiency/tools/adb_measure.sh 1800 30 edge40_30min_baseline
# or
powershell -File research/android-runtime-efficiency/tools/adb_measure.ps1 -DurationSeconds 1800 -IntervalSeconds 30 -Tag edge40_30min_baseline
```

## 制約の遵守

- PC Companion Bridge（Issue #20）には着手していない。端末内汎用 LLM なし。VOICEVOX なし。有料 API 呼び出し 0 回・$0。Astra 封印評価データ未使用。個人情報・API キー・生メディアなし。
- 他担当の作業ツリー・既存研究ブランチ・`main` を変更していない。共有エミュレーター（`emulator-5556`）と他担当の Java/Gradle プロセスには触れず、Gradle/エミュレーターの追加起動を行っていない。
- マージ・リリースは行わない。
