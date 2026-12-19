# FORGETTING_MODEL_REPORT.md — 忘却・保持・再想起の比較

## 1. 方式

`src/psmlab/forgetting.py` は以下を実装・比較する:

- **固定期間保持 (`fixed_ttl`)**: 30 日超でアーカイブ（L4 以下）。
- **FIFO / LRU / LFU**: 容量 600（非ピン）の対照ベースライン。
- **指数減衰 (`exponential`)**: 層・重要度・感情・確信度で実効半減期を変える単一指数。
- **べき乗則 (`power_law`)**: `(1 + t/τ)^(-0.7)`。Ebbinghaus/べき乗則研究の着想。
- **重要度依存 (`importance`) / 感情依存 (`emotion`)**: それぞれ重要度または感情のみで τ を可変。
- **hybrid adaptive (`hybrid_adaptive`)**: べき乗則保持 0.34 + 重要度 0.22 + 感情 0.16 + 情報源重み付き確信度 0.12 + 層ボーナス 0.16 + ユーザー確認/支持証拠/直近想起の小さな加点。閾値未満は L3/L4 をアーカイブ、L5 は支持証拠・確認が無い場合のみ例外的にアーカイブ。
- **再想起**: `retrieval_count` に対して `min(1.65, 1 + 0.18 ln(1+n))` の上限付きブースト。**accessibility のみで confidence は不変**。
- **ピン留め**: L6 は常に保持スコア 1.0、自動アーカイブ禁止。明示削除は別操作で tombstone。

## 2. プランテッド合成ベンチマーク（`results/forgetting_benchmark.json`）

対象: 重要 300（確認/高重要度・高感情）、medium 300、trivial AI 推測ノイズ 900、L6 ピン 30。容量系は非ピン 600 枠を FIFO/LRU/LFU で保持。

| モデル | 重要 recall@30d | 重要 recall@365d | ノイズ保持@365d | medium 保持@365d | 非ピン archived 率@365d |
|---|---|---|---|---|---|
| fixed_ttl | 0.1 | 0 | 0 | 0 | 1 |
| exponential | 1 | 0 | 0 | 0 | 1 |
| power_law | 1 | 1 | 0 | 0 | 0.8 |
| importance | 1 | 0 | 0 | 0 | 1 |
| emotion | 1 | 0 | 0 | 0 | 1 |
| hybrid_adaptive | 1 | 1 | 0 | 1 | 0.6 |
| fifo | 0 | 0 | 0.6667 | 0 | 0.6 |
| lru | 0.8333 | 0.8333 | 0.1667 | 0.6667 | 0.6 |
| lfu | 0.5 | 0.5 | 0.5 | 0 | 0.6 |

- **再想起チェック:** 50 回想起後 `confidence_delta = 0.0`, `retention_before = 0.51842`, `retention_after = 0.6316`, `retention_delta = 0.11318`, `rehearsal_strength = 1.65`（上限 1.65）。
- **所見:** 固定 TTL・指数・重要度のみ・感情のみは 365 日で重要記憶 recall 0.0。power-law と hybrid adaptive は重要記憶 1.0 を維持するが、power-law は medium も失う（archived 0.8）。hybrid は重要 + medium を保持しつつノイズ 900 をすべてアーカイブ（archived 0.6 = 900/1500）。FIFO/LRU/LFU は重要 recall 0.0–0.833 で、ピンも容量次第で失う（シミュレーションの A baseline では 90 日で pinned loss 11 件）。
- **注意:** 単一の合成配置・合成パラメータでの比較であり、実データの分布や個人差を反映しない。`confidence_inflation` は全モデル 0.0（このラボの実装が想起で確信度を変えないため）。

## 3. 長期シミュレーションでの検証（eval seed, 90 日）

- **B_hierarchy_only（fixed TTL、適応忘却なし）:** 重要記憶 Recall@10 平均 **0.0719**（最小 0.0714）。固定 30 日 TTL が古い L4 重要記憶をアーカイブし、プローブが外れる。
- **C_hierarchy_adaptive（hybrid adaptive）:** 同じ階層で **1**（最小 1）。pinned loss 0。
- **F_full_integration:** **0.9935**（最小 0.9286）。
- モデル比較の全列は `MODEL_COMPARISON.csv`、アブレーションは `ABLATION_RESULTS.csv`。アブレーション `minus_adaptive_forgetting` は 90 日モデル比較の B と同様の固定 TTL 挙動になるため、30 日 ablation では差が出にくい（30 日境界のため）。長期 90 日では C/F の優位が明確。

## 4. 残課題

1. 忘却パラメータ（τ、β、閾値、層係数）は合成データで固定した研究用初期値であり、実ユーザーでの校正が必要。
2. `importance` と `emotional_salience` の自己申告/推定バイアス、誤った重要度による保持・喪失のリスク。
3. 「優先度低下」と「アーカイブ」「物理削除」の UI 区別、復元・エクスポート・監査ログの製品設計。
4. Android 実機での SQLite サイズ・起動時間・バックアップ復元時の世代検査。
