# RESEARCH_PLAN — 継続的認知・記憶研究の実行計画

予算上限: 100 CU（開始残量128.56 CU − 予備28 CU = 100.56 と上限100の小さい方）。L4目安50 CU、A100目安40 CU、再実験10 CU。ただし実測レートと結果に応じて再配分する。GPUは1セッションずつ、CPU作業中は停止。

| Phase | 内容 | 予定CU | 実施状況 |
|---|---|---:|---|
| 0 | 既存実装・研究報告・環境監査 | 0 | 完了（`BASELINE_AUDIT.md`、`LICENSE_AUDIT.md`） |
| 1 | 凍結評価スイート・共通評価基盤（B0移植、指標、統制＋ToS/FLEURS/Aozora） | 0（CPU） | 完了（`DATASET_AUDIT.md`、`data/suites/`、`results/`） |
| 2 | 継続的視覚・聴覚理解（L4 Qwen3-VL-8B単一フレーム/3フレーム時系列、Qwen2-Audio音声観測） | 5 | GPU実行・計測（`gpu/`、`CONTINUOUS_UNDERSTANDING_REPORT.md`） |
| 3 | 非同期統合・情報到着時刻・時系列順序（後日判明事実、now_msカットオフ、順序クエリ） | 14の一部（CPU） | 完了（統制コーパスで実測） |
| 4 | 長期記憶・連想検索（B0/C1/C2/C3/C4/C5/P1、ruri-v3-30m、BM25、グラフ拡散、RRF） | 17の一部（CPU） | 完了（5 seed × 統制＋実素材） |
| 5 | 忘却・圧縮・矛盾処理（FadeMem/FSRS/ACT-R風強度、抽出型要約、削除カスケード） | 12の一部（CPU） | 完了（`run_forgetting_eval.py`、削除テスト） |
| 6 | 自発的反応判断（2段階政策、割り込み・過剰静観・反復・答え合わせ） | 10の一部（CPU） | 代理評価完了（`run_autonomy_eval.py`） |
| 7 | 選択的蒸留（Qwen3-VL教師ラベル→純Java再現可能な線形ゲート等、5fold×5seed） | 14の一部（L4＋CPU） | GPUラベル生成後にCPU蒸留（`run_distill_eval.py`） |
| 8 | 独立評価・再現性確認・監査・引き継ぎ | 6の一部 | レポート・SHA・`RESEARCH_STATE.json`・GPU停止確認 |

## GPU選択方針と実測に基づく判断
- 実測L4レート: **2.73 CU/hr**（`colab usage`、アクティブ1件時）。L4は22.03 GB VRAM、12 vCPU、52 GB RAM。4096^2 fp16 matmul 14.97 ms（推定9.18 TFLOPS）。
- L4でQwen3-VL-8B-Instruct bf16（約16.7 GB VRAM）が動作する見込みを実測確認。大型教師のフル動画反復生成やマルチモーダル同時学習が必要になった場合のみA100へ切替える。A100の実レート・性能は別途計測し、費用対効果（処理速度/CU）で判断する。
- H100は不使用。同時に2台以上のGPUセッションを確保しない。異常終了に備え `colab exec --timeout` とスクリプト内の逐次JSONL保存、終了時の `colab stop` を徹底。
- すべてのGPUセッション終了後に `sessions` が空であることと `usage` 残量を確認し `CU_USAGE.md` に記録。

## 評価設計の要約
- **B0**: 既存 `MemoryRank/Rules.relevance` の忠実なPythonミラー（作品・時点フィルターなし）。
- **C1**: `ruri-v3-30m`（Apache-2.0、256次元、プレフィックス「検索クエリ: / 検索文書:」）。`summary_only`（抽出型要約のみ）と `raw`（原文）を分離。
- **C2**: 追記型ログへのBM25（文字bigram、mem0 sigmoid正規化）。
- **C3**: B0＋二重時間軸（valid_from/valid_to・recorded_at・now_ms・viewer cap）と状態順序。
- **C4**: BM25＋型分離＋有効期間＋関連グラフ（共有エンティティ/因果/明示リンク、2ホップ拡散活性化、次数上限24）。
- **C5**: 字幕/テキストのみ vs GPU映像・音声観測の追加。
- **P1**: 二重時間軸＋型分離＋忘却減衰＋ハイブリッド検索＋関連グラフ＋順序用軽量リランカー＋未観測話abstention＋代表キーフレーム参照。各要素のアブレーションを実施。
- 指標: Recall@5/10, nDCG@10, MRR, 古い状態の誤認率, 予想/事実混同率, 順序正答率, 誤想起率, 未来情報漏洩率, 数値/固有名詞スパン保持率, p50/p95検索遅延, 削除再出現。
- 目標値（暫定、未達成を含め報告）: 順序正答率85%以上、古い状態の誤認3%以下、予想と事実の混同1%以下、誤想起5%以下、Recall@5 85%以上、削除再出現0件。
