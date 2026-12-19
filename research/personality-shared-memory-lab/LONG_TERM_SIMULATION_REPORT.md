# LONG_TERM_SIMULATION_REPORT.md — 長期共同生活シミュレーションと比較評価

- **日付:** 2026-12-20 / **合成データのみ / 人間評価なし / 有料 API 0**
- **データ:** 11 プロファイル（game_heavy, anime_heavy, reading_heavy, study_heavy, conversation_heavy, mixed, long_absence, preference_shift, correction_user, humor_averse, embodied_lover）× 期間 1/7/30/90/180/365 日 × dev seed 101 / eval seed 9201。加えて 30/90 日は dev 102 / eval 9202、3 年（1095 日）mixed を dev/eval 各 1 seed。合計 **178 run / 192,760 イベント**（10 events/day）。
- **分離:** dev seed = 設計・調整用、eval seed = フリーズ後評価用。両方を開示。標準ライブラリのみ、CPU、外部通信なし。
- **プロファイル別・run 別:** `results/long_term_simulation.json`、集計 `results/long_term_summary.json`。

## 1. 評価期間ごとの推移（eval seeds）

| 日数 | runs | events | recall Mean | recall Min | records | active | 復活 | ピン喪失 | 不適切率 | 反復率 | 反省根拠率 | 人格cos | 感情回復48h | 不在劣化 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | 11 | 110 | 1 | 1 | 12 | 12 | 0 | 0 | 0 | 0 | 1 | 1 | 0.0008 | 0 |
| 7 | 11 | 770 | 1 | 1 | 61.0909 | 28.1818 | 0 | 0 | 0 | 0 | 1 | 1 | 0.0009 | 0 |
| 30 | 22 | 6340 | 1 | 1 | 148.8182 | 52.0909 | 0 | 0 | 0 | 0 | 1 | 0.9994 | 0.0004 | 0 |
| 90 | 22 | 19340 | 0.9968 | 0.9286 | 241.8182 | 84.1818 | 0 | 0 | 0 | 0 | 1 | 0.9976 | 0.0006 | 0 |
| 180 | 11 | 19260 | 0.9939 | 0.9333 | 259.2727 | 90.5455 | 0 | 0 | 0 | 0 | 1 | 0.9972 | 0.001 | 0 |
| 365 | 11 | 39610 | 0.9939 | 0.9333 | 263.2727 | 91.9091 | 0 | 0 | 0 | 0 | 1 | 0.9929 | 0.0009 | 0 |
| 1095 | 1 | 10950 | 1 | 1 | 329 | 115 | 0 | 0 | 0 | 0 | 1 | 0.9912 | 0.0005 | 0 |

- 全期間で削除済み記憶の復活 0、ピン留め喪失 0、不適切ユーモア 0、意図しないジョーク反復 0、明示拒否無視 0、未来リーク 0。重要記憶 recall は平均 0.9977（最小 0.9286）。365 日・1095 日でも pinned/fact プローブが維持される。
- 記憶レコード数・active 数はハイブリッド忘却と要約で有界に抑えられ、推定 storage bytes は平均 93207.4（365 日 run でも数十万 bytes 規模、合成テキストのため小さい）。
- 人格ベースライン cosine は平均 0.9979、最小 0.9912。キャラ自身の嗜好トピックは平均 10、ユーザーとの不一致トピックも保持（過剰同調率 0）。
- 感情の bounds 違反 0、48h 回復距離平均 0.00071。不在日数合計 180 日で関係性劣化 0。

## 2. イベント規模・容量ベンチマーク（`results/capacity_benchmark.json`）

| 記憶数 | insert sec | index terms | storage bytes 推定 | p50 ms | p95 ms | p99 ms | important recall@10 |
|---|---|---|---|---|---|---|---|
| 1000 | 0.0465 | 235 | 423226 | 0.123 | 0.207 | 0.287 | 1 |
| 10000 | 0.2839 | 240 | 4045070 | 1.895 | 2.878 | 3.568 | 1 |
| 30000 | 0.8014 | 240 | 11742896 | 5.701 | 7.872 | 8.861 | 1 |
| 100000 | 3.1618 | 240 | 35320592 | 19.911 | 22.955 | 164.145 | 1 |
| 300000 | 9.4953 | 240 | 80731163 | 4.234 | 5.527 | 5.715 | 1 |

- 100k 記憶で **p95 = 22.955 ms**（目標 ≤50 ms）、重要記憶 recall@10 = 1。300k も完走（5.527 ms、メモリ使用大）。これはデスクトップ Python の値で、Android 実機の CPU/PSS/GC とは異なる。
- 候補上限 500（稀な postings 優先）で有界化。**長い一般語のみのクエリや高頻度語では recall が低下し得る**ため、実機では候補選抜・転置索引の Java 実装と追加検証が必要。

## 3. モデル比較 A–F（eval、90 日 × 11 プロファイル）

| モデル | recall@10 | humor 発話/run | 不適切計 | 反省根拠率 | キャラ嗜好数 | 人格cos | 感情回復48h | storage bytes | API calls |
|---|---|---|---|---|---|---|---|---|---|
| A_current_engawa_proxy | 0.157382 | 0.0 | 0 | 0.0 | 0.0 | 1.0 | 0.0 | 204131.363636 | 0 |
| B_hierarchy_only | 0.0719 | 0.0 | 0 | 0.0 | 0.0 | 1.0 | 0.0 | 149100.181818 | 0 |
| C_hierarchy_adaptive | 1.0 | 0.0 | 0 | 0.0 | 0.0 | 1.0 | 0.0 | 115699.181818 | 0 |
| D_memory_humor | 1.0 | 56.272727 | 0 | 0.0 | 0.0 | 1.0 | 1e-06 | 121171.090909 | 0 |
| E_memory_humor_reflection | 1.0 | 48.181818 | 0 | 1.0 | 0.0 | 1.0 | 0.0 | 122704.363636 | 0 |
| F_full_integration | 0.993509 | 47.363636 | 0 | 1.0 | 10.0 | 0.997954 | 0.000535 | 124553.636364 | 0 |

- **A** は簡易 flat proxy（容量 600、階層/統合/ユーモア/反省/人格なし）。既存製品 APK の実測ではない。90 日で recall 0.1574、ピン喪失 11。
- **B** は階層のみ（固定 TTL）。固定 30 日 TTL のため 90 日で recall 0.0719 と低い。
- **C** で hybrid adaptive により recall 1 へ回復。**D** でユーモア、**E** で反省、**F** で人格・多次元感情・関係性が加わり、各機構が独立に指標へ寄与。全構成で有料 API 0。
- 詳細は `MODEL_COMPARISON.csv`（dev/eval 両方）。

## 4. アブレーション（eval、30 日 × 11 プロファイル、`ABLATION_RESULTS.csv`）

| 設定 | recall@10 | humor 発話/run | 不適切計 | 反省根拠率 | キャラ嗜好数 | 感情回復48h | storage bytes |
|---|---|---|---|---|---|---|---|
| F_full | 1.0 | 18.272727 | 0 | 1.0 | 10.0 | 0.000434 | 81978.636364 |
| minus_consolidation | 1.0 | 18.272727 | 0 | 1.0 | 10.0 | 0.000434 | 25891.090909 |
| minus_adaptive_forgetting | 1.0 | 18.272727 | 0 | 1.0 | 10.0 | 0.000434 | 81978.636364 |
| minus_humor | 1.0 | 0.0 | 0 | 1.0 | 10.0 | 0.000541 | 70215.909091 |
| minus_inside_jokes | 1.0 | 7.636364 | 0 | 1.0 | 10.0 | 0.000363 | 74665.454545 |
| minus_reflection | 1.0 | 21.090909 | 0 | 0.0 | 10.0 | 0.000297 | 83950.0 |
| minus_personality_evolution | 1.0 | 18.272727 | 0 | 1.0 | 0.0 | 0.000434 | 81978.636364 |
| minus_multiscale_emotion | 1.0 | 18.272727 | 0 | 1.0 | 10.0 | 0.0 | 81978.636364 |
| minus_relationship_dims | 1.0 | 18.181818 | 0 | 1.0 | 10.0 | 0.000468 | 81046.727273 |
| minus_safety_gates | 1.0 | 18.272727 | 17 | 1.0 | 10.0 | 0.000434 | 81978.636364 |
| A_current_engawa_proxy | 0.8449 | 0.0 | 0 | 0.0 | 0.0 | 0.0 | 103174.090909 |

- `minus_humor`: 発話 0（ユーモア寄与を確認）。`minus_inside_jokes`: 状況トリガーのみ残り発話が大幅減（内輪ネタの寄与）。`minus_reflection`: 反省根拠率 0。`minus_personality_evolution`: キャラ嗜好 0。`minus_safety_gates`: 不適切発話 17 件（安全ゲートの必要性を確認）。`minus_multiscale_emotion`: 回復距離の差は小さく、30 日シミュレーションでは優位が限定的（効果を過大主張しない）。
- 30 日アブレーションでは `minus_adaptive_forgetting` と `F_full` の recall 差はほぼ出ない（固定 TTL 30 日境界のため）。90 日モデル比較 B vs C の差を併記して判断する。

## 5. 目標チェック（eval full、合成）

| 目標 | 実測 | 基準 | 合成で達成 |
|---|---|---|---|
| fabricated_memory_generation_lt_1pct | 0 | < 0.01 | yes |
| deleted_memory_resurrections | 0 | == 0 | yes |
| pinned_memory_unintended_loss | 0 | == 0 | yes |
| important_memory_recall@10 | 0.9977 | >= 0.90 | yes |
| joke_grounding_accuracy | 1 | >= 0.95 | yes |
| inappropriate_humor_rate | 0 | < 0.01 | yes |
| unintended_joke_repetition_rate | 0 | < 0.05 | yes |
| explicit_joke_rejection_ignored | 0 | == 0 | yes |
| retrieval_p95_100k_memories | 22.955 | <= 50 ms | yes |
| human_evaluation | not_performed | - | not_performed |
| live_api_cost | not_used | - | not_used |

- **人間評価:** 未実施（0 名 / 0 評価）。「面白さ」「不快感」「関係性の質」は上記数値で合格扱いにしない。
- **失敗・限界:** `FAILURE_CASES.json` 参照。主な未達/保留: 人間評価なし、実データ・実機なし、実 DeepSeek なし、固定 TTL/容量ベース忘却の重要記憶喪失（提案手法で緩和）、安全ゲート無しの不適切ユーモア（ゲートで緩和）、Python 検索性能の実機移植検証。
- **会話例:** `results/examples_day30_90_365.md` に mixed 365 日 run の Day 30/90/365 の具体的会話例（合成テンプレート）を保存。
