# Stage 4 ベースライン監査（Phase 0）

実行: `scripts/phase0_baseline.py` → `results/phase0_baseline_audit.json` / `.log`。作業ブランチ `research/real-world-cognition-stage4`、HEAD 起点 `4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a`（第三次研究最終コミット）。

## 1. 確認した第三次研究資産
- `STAGE3_FINAL_REPORT_JA.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `INDEPENDENT_EVALUATION_HANDOFF.md`, `RESEARCH_STATE.json`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `results/SHA256SUMS.txt`, `independent_submission/predict.py` の存在を確認。
- 第三次研究レポート・失敗分析・Android引継ぎ・独立評価引継ぎと Stage3 の結果 JSON を参照。Stage4 の新規結果と Stage3 の合成結果を混在させない。

## 2. SHA-256 監査（発見事項）
- 元 Stage3 ワークツリー（`Engawa-research-stage3`）では `results/SHA256SUMS.txt` の **86/86 エントリが一致**（mismatch 0）。
- 一方、Stage4 ワークツリー内に git チェックアウトされた Stage3 コピーでは **53/86 ファイルの生バイト SHA-256 が不一致**。全 53 件は `core.autocrlf=true` による LF→CRLF 変換が原因で、LF 正規化後は 53/53 一致した。
- 対策: Stage4 ディレクトリに `.gitattributes`（`* -text`）を置き、今後 Stage4 ファイルの改行変換を無効化。Stage3 の既存ファイルは変更していない。

## 3. 主要結果の再現（Stage2公開独立パイロット 272問、6作品）
| 指標 | 保存値（Stage2/3） | Stage4 再計算 | 一致 |
|---|---|---|---|
| M_v1_lex work_equal_success | .8530 | **.8530** | 一致 |
| M_v1_lex all_query_success | .8456 | **.8456** | 一致 |
| M_v3_full work_equal_success | .8600 | **.8600** | 一致 |
| M_v3 causal all_query_success | .5714 | **.5714** | 一致 |
| M_v3 foreshadow all_query_success | .3333 | **.3333** | 一致 |
- 使用レコード 297、クエリ 272。再現スクリプトは元 Stage3 ワークツリーの `stage3_memory.py` / `stage2_memory.py` / `run_stage2_independent.py` を読み取り専用でインポート。

## 4. データ資産の確認
- `data_raw/` に Stage1 由来の `botchan.txt`（夏目漱石『坊っちゃん』公共ドメイン）・`kokoro.txt`（『こころ』公共ドメイン）・FLEURS ja dev/test/train TSV・TOS字幕をコピー。Stage4 実テキスト評価に使用。
- 新規ダウンロード: ESC-50メタデータ（`data/esc50_meta.csv`）、FLEURS ja dev から決定的に選択した Whisper用40本・Qwen用10本の記述子（`data/fleurs_whisper_40.json`, `data/fleurs_qwen_10.json`）。音声本体は Colab 一時領域のみでリポジトリ非保存。
- 15000件データ・Drive重みは Stage3 同様に未取得（本環境からアクセス不能）。

## 5. 計算資源
- 開始残量 **124.03 CU**（3次終了時と一致）。L4 で 2.73 CU/hr、T4 で 1.32 CU/hr を実測（同一作業の比較ではなく単純な時間課金レート）。
- Phase 0 開始前の Colab CLI 接続トラブル（stale exec・孤立ランタイム）で約 1.36 CU を消費し、孤立ランタイムを `colab stop -s <endpoint>` で停止した。最終的な利用内訳は `CU_USAGE.md`。
