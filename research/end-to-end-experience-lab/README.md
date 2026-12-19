# Engawa End-to-End Shared Experience Evaluation Lab

Engawa（`kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`）の**独立・End-to-End 共有体験評価ラボ**です。
日常利用で「画面・音声 → 会話・身体反応 → 長期記憶 → 削除・再起動」までが本当に成立するかを、
製品の主張や単体テストの点数ではなく、実行経路の監査・実メディア入力・製品コード実行・回帰テストで検証します。

- 起点: `research/independent-quality-lab` @ `a355cb5`
- 作業ブランチ: `research/end-to-end-experience-lab`
- 製品コード・Android本体・他担当実装・既存テストは**一切変更していない**（`git archive` の読み取り専用抽出のみ）。
- **Gradle・エミュレーターは実行しない**（Android実装担当との競合回避）。有料API **0回**、Astra封印データ **未使用**、PC連携 **未使用**。
- 入力はすべて人工データ（架空作品・人物・アプリ・記憶）。メディアはCC0自作の実PNG/実WAV/実字幕（音声は合成信号で肉声ではない）。

## 最重要の結論（詳細は `FINAL_REPORT.md`）

**単一の総合点は出しません。** 重大な不具合を平均点で隠さないため、重大バナー・重大4件回帰・到達可能性・E2Eハードチェック・証拠区分を並列に表示します。

- 旧ラボの重大3件 + 新規最高影響の **E2E-003** を重大4件回帰ターゲットとして常設（`REGRESSION_REPORT.md`）。旧15件すべても毎回再評価。
- **Phase 10 は評価中に公開されたため同一条件で評価済み**（最終実行では `origin/feature/phase10-integrated-companion` の最新 `aa70e5e0fb30` を自動選択。結果の `environment.refs.phase10` にSHAを記録。`--phase10-ref <SHA>` で任意SHAを固定再実行可能。未公開なら自動N/A）。
- Phase 10 では旧所見の多く（F-001/F-002/F-007/F-004/5/6/15/16/17/8/10/11等）が修正確認された一方、
  次のE2E欠陥は残っています（最新の赤はダッシュボード上部と `FAILURE_CASES.json` を参照）:
  - **E2E-001 [高]**: v3実行経路が物語記憶の想起・長期不在再開・人物再登場を呼ばない（legacy `evaluate()`専用のまま）
  - **E2E-002 [高]**: BodyPresence が敗北を勝利アニメ `win` として扱う（省電力時は fastBody 抑止で顕在化）
  - **E2E-003 [高]**: 全データ削除後も `AutonomyHost.close` の非同期保存が `autonomy:v3` を再作成
  - **E2E-004 [高]**: 既定初回起動は `mode=mock` 固定応答のみ／実会話は有料クラウド必須・端末内モードは会話拒否
  - 中: マイク音声経路/AEC/エコーガード未接続、記憶抽出・画面記憶候補・作品名設定の通常UI不在、誤字幕/矛盾の事実化と訂正不反映、会話字幕の勝敗語誤判定、同一静的結果での反応反復、削除済み記憶の同一プロセス想起残存、1文字漢字検索失敗 等
- Phase 9 時点の到達可能な高重要度には **F-007**（新規オンボーディング既定の wildcard 許可で機密アプリが観察可能）が含まれた（Phase 10 で修正確認）。
- 実メディアE2Eは実PNG画素・実WAVを製品純Javaコードで実行するが、**OCR/ASR/音響/LLMは代理、AndroidホストはJVMアダプタ、実機は未検証**（`RUNNER/CALL_MAPPING.md`・`SCORING_RATIONALE.md`）。

## まず読むもの

| ファイル | 内容 |
| --- | --- |
| [`FINAL_REPORT.md`](FINAL_REPORT.md) | 統合最終報告（重要度順・バージョン比較・限界・成果物マップ） |
| [`FAILURE_CASES.json`](FAILURE_CASES.json) | 旧15件再評価＋新規E2E所見＋重大4件回帰ターゲット（機械可読） |
| [`EXECUTION_PATH_AUDIT.md`](EXECUTION_PATH_AUDIT.md) | 機能×バージョン到達可能性、フラグUI、呼び出しグラフ監査 |
| [`E2E_SCENARIO_REPORT.md`](E2E_SCENARIO_REPORT.md) | 実メディア8統合シナリオの結果・指標定義 |
| [`REGRESSION_REPORT.md`](REGRESSION_REPORT.md) | 旧15件・重大4件・新規所見の回帰結果（main/P8/P9/P10） |
| [`SCORING_RATIONALE.md`](SCORING_RATIONALE.md) | 採点根拠・ハードゲート・総合点非使用・証拠区分 |
| [`DASHBOARD/index.html`](DASHBOARD/index.html) | 独立ローカルHTML比較ダッシュボード（重大バナー・経路表・E2E・旧15件・新規所見） |
| [`REPRODUCE.md`](REPRODUCE.md) | 再現手順・任意SHA評価・出力一覧 |
| [`HUMAN_EVALUATION/HUMAN_EVALUATION_FORM.md`](HUMAN_EVALUATION/HUMAN_EVALUATION_FORM.md) | 人間評価フォーム（**未実施テンプレート**） |
| [`ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md`](ANDROID_DEVICE/ANDROID_DEVICE_TEST_PROCEDURE.md) | Android実機試験手順（**未実施**） |
| [`SHA256SUMS`](SHA256SUMS) | 全成果物のSHA-256 |

## 構成

```
RUNNER/
  run_e2e_lab.py              独立評価ランナー（ref解決→静的監査→回帰→E2E→集計→レポート/ダッシュボード→SHA256SUMS）
  e2e_qa/                     config, refs, util, java_runner, source_audit, e2e_metrics, findings, reporting
  java/dev/muse/plus/         E2EHarness.java, E2EPhase9Ext.java, RegressionHarness.java（製品コード無変更）
  CALL_MAPPING.md             AndroidホストとJVMアダプタ・代理入力の対応（証拠区分）
  tests/                      ラボ自己テスト
MEDIA/                        CC0メディアパック（実PNG/実WAV/実SRT/VTT）、generate_media.py、manifest、LICENSE
SCENARIOS/                    8統合E2Eシナリオ（入力のみと独立オラクルを分離）、generate_scenarios.py
DASHBOARD/                    独立ローカルHTML（外部CDN/通信なし）
HUMAN_EVALUATION/             人間評価フォーム・テンプレート・比較プロトコル・ルーブリック（未実施）
ANDROID_DEVICE/               Android実機試験手順・記録テンプレート（未実施）
results/                      全生データ（evaluation_results.json、e2e_trace_*.json、各種スライス）
```

## クイックスタート

```powershell
cd research\end-to-end-experience-lab
$env:PYTHONIOENCODING = "utf-8"
python RUNNER\tests\run_tests.py
python RUNNER\run_e2e_lab.py
# 任意SHA（Phase 10 等）を追加評価
python RUNNER\run_e2e_lab.py --phase10-ref <commit-sha>
```

## 限界（未検証）

- 実機Android 14+ の ML Kit OCR、SenseVoice/Silero/YAMNet ネイティブ推論、AudioPlaybackCapture/MediaProjection、実マイク/AEC、描画/FPS/発熱/電池/PSS、Android SQLite（Phase 10 EpisodicMemoryEngine含む）、実DeepSeek APIの品質・費用、人間評価、既存Gradleテストは**未検証**。
- 本ラボのE2E数値は「実PNG画素・実WAV＋代理OCR/ASR/音響/LLM＋JVMホストアダプタ」の実測であり、実機性能や実LLM品質の数値ではない。
- オラクルは著者作成であり人手GTではない。評価者による確認・人間評価の実施は未完了。
- 製品コード・既存テスト・他担当実装は無変更。Gradle/エミュレーターは実行していない。
