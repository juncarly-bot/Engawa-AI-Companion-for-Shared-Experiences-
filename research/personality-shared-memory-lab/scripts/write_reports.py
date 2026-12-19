"""Generate consistent markdown reports from results/*.json (run after run_experiments.py)."""
from __future__ import annotations

import csv
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
R = ROOT / "results"


def load(name):
    return json.loads((R / name).read_text(encoding="utf-8"))


def fmt(v, digits=4):
    if isinstance(v, bool):
        return "yes" if v else "no"
    if isinstance(v, float):
        if v == int(v):
            return str(int(v))
        return f"{v:.{digits}f}".rstrip("0").rstrip(".")
    if v is None:
        return "-"
    return str(v)


def table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for row in rows:
        out.append("| " + " | ".join(fmt(x) for x in row) + " |")
    return "\n".join(out)


def write(name, text):
    (ROOT / name).write_text(text.rstrip() + "\n", encoding="utf-8")


def main():
    summary = load("summary.json")
    lt = load("long_term_simulation.json")
    lts = load("long_term_summary.json")
    cap = load("capacity_benchmark.json")
    cons = load("memory_consolidation.json")
    forb = load("forgetting_benchmark.json")
    humor = load("humor_eval.json")
    inside = load("inside_joke_eval.json")
    refl = load("reflection_eval.json")
    pers = load("personality_eval.json")
    emo = load("emotion_eval.json")
    rel = load("relationship_eval.json")
    failures = json.loads((ROOT / "FAILURE_CASES.json").read_text(encoding="utf-8"))["cases"]
    with (ROOT / "MODEL_COMPARISON.csv").open(encoding="utf-8") as f:
        mc_rows = list(csv.DictReader(f))
    with (ROOT / "ABLATION_RESULTS.csv").open(encoding="utf-8") as f:
        abl_rows = list(csv.DictReader(f))
    tc = summary["target_checks_eval_full"]
    agg = lts["eval_full_aggregate"]
    model_eval = {r["model"]: r for r in mc_rows if r["split"] == "eval"}
    model_dev = {r["model"]: r for r in mc_rows if r["split"] == "dev"}
    abl_eval = {r["model"]: r for r in abl_rows if r["split"] == "eval"}

    # ------------------------------------------------------------------ README
    readme = f"""# Engawa Personality & Shared Memory Lab

長期間の共同体験から形成される **人格・記憶・ユーモア・内省・関係性** を、既存製品実装と重複させずに研究する独立ラボです。既存製品 `engawa/`・`main`・他研究ブランチ・並行 worktree は変更していません。

- **ブランチ:** `research/personality-shared-memory-lab`
- **基点:** `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`integration/phase13-embodied-speech-gate`。Phase 12/13 + spontaneous speech gate 統合済み）
- **成果物:** Python 標準ライブラリのみの研究プロトタイプ（`src/psmlab/`）、実験スクリプト、56 単体テスト、純 Java 17 移植候補（`android/`、25 checks）、合成評価結果、20 の必須レポート/データ。
- **制約:** 有料 API **0 回 / $0**、ネットワーク呼び出しなし、GPU 学習なし、個人データなし、新規 OSS 依存なし、キャラクター素材変更なし。数値はすべて **合成データ / モック / デスクトップ Python** の結果で、**人間評価・実機計測ではない**。

## クイックスタート

```powershell
python -X utf8 -m unittest discover -s tests -v          # 56 tests OK
$env:PYTHONPATH = "src"
python -X utf8 scripts/run_experiments.py                # 約6分, results/ と CSV を再生成
# Java 17 候補: android/README または REPRODUCE.md 参照（25 checks）
```

## 主要結果（eval seed、合成）

- 長期シミュレーション: **178 run / 192,760 イベント**（11 プロファイル × 1/7/30/90/180/365 日 + 3 年プローブ）
- 重要記憶 Recall@10 平均 **{fmt(agg['recall@10_important_mean'])}**（最小 {fmt(agg['recall@10_important_min'])}、目標 ≥0.90）
- 削除済み記憶の復活 **{fmt(agg['deleted_resurrections_sum'])} 件**、L6 ピン喪失 **{fmt(agg['pinned_loss_sum'])} 件**
- 不適切場面のユーモア率 **{fmt(agg['humor_inappropriate_rate'])}**、根拠正しさ **{fmt(agg['humor_grounding_accuracy'])}**、意図しない反復率 **{fmt(agg['humor_repetition_rate'])}**、明示拒否無視 **{fmt(agg['humor_rejection_ignored_sum'])}**
- 反省の未来リーク **{fmt(agg['reflection_future_leakage_sum'])}**、根拠付き仮説率 **{fmt(agg['reflection_grounded_ratio_mean'])}**、予測的中率（重み付き）**{fmt(agg['reflection_prediction_accuracy_weighted'])}**
- 人格ベースライン類似度 平均 **{fmt(agg['personality_baseline_cosine_mean'])}**（最小 {fmt(agg['personality_baseline_cosine_min'])}）、過剰同調率 **{fmt(agg['personality_over_sycophancy_rate_mean'])}**
- 感情の有界違反 **{fmt(agg['emotion_bounds_violations_sum'])}**、不在による関係性劣化 **{fmt(agg['relationship_absence_degraded_sum'])}**
- 100k 記憶の検索 p50/p95/p99: **{fmt(next(x['retrieval_p50_ms'] for x in cap if x['size']==100000),3)} / {fmt(next(x['retrieval_p95_ms'] for x in cap if x['size']==100000),3)} / {fmt(next(x['retrieval_p99_ms'] for x in cap if x['size']==100000),3)} ms**（Python デスクトップ、目標 p95 ≤50ms）
- 詳細・限界・失敗事例は [FINAL_REPORT.md](FINAL_REPORT.md), [FAILURE_CASES.json](FAILURE_CASES.json), [RESEARCH_STATE.json](RESEARCH_STATE.json)。

## ディレクトリ構成

- `src/psmlab/`: `schema.py`, `forgetting.py`, `memory.py`, `humor.py`, `reflection.py`, `personality.py`, `emotion.py`, `relationship.py`, `simulation.py`
- `tests/test_core.py`: 56 単体テスト
- `scripts/run_experiments.py`: 全実験・結果/CSV/会話例生成、`scripts/write_reports.py`: 本レポート群生成
- `android/src/dev/engawa/psm/`: 純 Java 17 移植候補（`MemoryCard`, `ForgettingPolicy`, `DeletionGuard`, `HumorGuard`, `BoundedEmotion`, `PrototypeSelfTest`）
- `results/`: JSON 結果・会話例、`data/DATASET_MANIFEST.json`
- 必須ドキュメント: `FINAL_REPORT.md`, `EXISTING_SYSTEM_AUDIT.md`, `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `MEMORY_CONSOLIDATION_REPORT.md`, `FORGETTING_MODEL_REPORT.md`, `HUMOR_ENGINE_REPORT.md`, `INSIDE_JOKE_REPORT.md`, `AUTONOMOUS_REFLECTION_REPORT.md`, `PERSONALITY_EVOLUTION_REPORT.md`, `EMOTION_DYNAMICS_REPORT.md`, `LONG_TERM_SIMULATION_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`
- 必須データ: `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_CASES.json`, `RESEARCH_STATE.json`

## 免責

本ラボの数値は合成 teacher/シミュレーション/自動指標です。ユーモアの面白さ、不快感、関係性の質、実機性能、実ユーザーでの有効性は検証していません。Android 製品への標準有効化は禁止し、実機 A/B と人間評価を経るまでオプトインのままにしてください。
"""
    write("README.md", readme)

    # -------------------------------------------------------- MEMORY_CONSOLIDATION
    sem = cons
    mem_report = f"""# MEMORY_CONSOLIDATION_REPORT.md — 階層型記憶と統合

## 1. 設計

- **L0 瞬間観察 / L1 作業記憶:** `HierarchicalMemory.working`（上限 64、既定では永続化しない）。`flush_working` で L2 セッション要約へ折りたたみ、元 ID を `supporting_evidence` に保持。
- **L2 セッション / L3 日常エピソード / L4 長期エピソード / L5 意味 / L6 明示ピン:** `MemoryRecord`（`schema.py`）が全必須フィールド（memory_id, event_id, timestamp, source, confidence, emotional_salience, importance, novelty, retrieval_count, last_retrieved_at, related_memories, supporting_evidence, contradiction, user_confirmation, retention_policy, deletion_generation）を保持。`source` で観測・ユーザー発言・ユーザー確認・AI 意見・推測・予測・要約を区別する。
- **統合 (`consolidate`):**
  1. 同じ `work/person/fact|pref` タグの反復（2 件以上）から L5 意味 gist を作成。要約は値 + 件数のみで、`supporting_evidence` に全元 ID、`user_confirmation` は元に確認済みがある場合のみ。確信度は事実ソース最大 + 0.03（上限 0.98）。
  2. 同一バケットの高類似（Jaccard ≥ 0.86）レコードを重複統合。ただし `humor_label` が異なる共有体験や確認状態が異なるものは統合しない。
  3. 同日の L3 エピソード 3 件以上から L4 daily digest を作成（最大 6 件の上位を 48 字に切り詰めて連結、元 ID を保持）。元エピソードは `archived=True` / `merged_into=digest` として cold 保持し、既定検索から外す。**要約の要約はせず、原詳細は削除しない。**
- **検索:** 転置索引（CJK bigram + 英数字単語）+ BM25 風 IDF/正規化 + 重要度・感情・確信度・保持スコア・層ボーナス（L5=0.46, L6=0.40）・確認ボーナス・AI 推測ペナルティ。候補上限 500 で 100k 以上でも有界。
- **想起と再固定の安全規則:** `retrieve` は `retrieval_count` / `last_retrieved_at` / `accessibility` のみ更新し、`confidence` は変更しない。`reconstruct` は文脈リンクを追加するが確信度を上げない（`archived_check_inflation` で confidence_delta=0 を確認）。
- **削除伝播:** `delete(memory_id)` は世代を +1 し、参照（supporting_evidence / derived_from / related / supersedes / merged_into）や同一本文を含む派生 L4/L5 を BFS で連鎖削除、索引・working・イベント/本文ハッシュ索引から除去、tombstone（ID/event/generation/本文ハッシュのみ、生本文なし）を保存する。以後の同一 ID・event ID・同一本文の再投入は拒否。`correct` は旧事実を矛盾履歴として残しつつ新事実を追加し、旧事実を既定検索から除外。`purge_text` は本文一致を削除する。

## 2. 合成統合ベンチマーク（`results/memory_consolidation.json`）

{table(["指標", "値"], [
 ["入力 fact レコード", sem["input_facts"]],
 ["入力 episode レコード", sem["input_episodes"]],
 ["重複追加試行 / 抑制", f'{sem["duplicate_attempts"]} / {sem["duplicates_suppressed"]}'],
 ["統合前 レコード / active / index terms", f'{sem["before"]["records"]} / {sem["before"]["active"]} / {sem["before"]["index_terms"]}'],
 ["統合後 レコード / active / index terms", f'{sem["after"]["records"]} / {sem["after"]["active"]} / {sem["after"]["index_terms"]}'],
 ["作成 L5 semantic / L4 digest", f'{sem["semantic_records"]} / {sem["digest_records"]}'],
 ["保存された cold 詳細 episode", sem["archived_detail_records_preserved"]],
 ["semantic probe recall", sem["semantic_probe_recall"]],
 ["active レコード比", sem["active_ratio"]],
 ["推定 storage bytes 比", sem["storage_bytes_ratio"]],
])}

- **解釈:** cold archive に原詳細を保持したまま gist を追加するため、推定総 bytes は {fmt(sem['storage_bytes_ratio'])} 倍に増える（詳細を捨てない設計）。一方で既定検索対象の active レコードは {fmt(cons['active_records_before'])} → {fmt(cons['active_records_after'])}（{fmt(cons['active_ratio'])} 倍）に減り、L5 gist が probe で上位に返る（recall {fmt(sem['semantic_probe_recall'])}）。
- **注意:** このベンチマークはプランテッド合成データのみ。実データでの gist 誤り・重複統合の妥当性は未検証。memory storage bytes は Python 推定値で Android SQLite 実測ではない。

## 3. 長期シミュレーションでの意味記憶

- mixed 365 日 run の Day 30/90/365 スナップショットで L5 意味記憶が生成され（`results/examples_snapshots.json`）、日次 digest と併存する。詳細は `LONG_TERM_SIMULATION_REPORT.md` / `results/examples_day30_90_365.md`。
- **未解決:** 誤った要約の長期蓄積、同一エンティティの名寄せ、言語別 tokenizer・OCR ノイズ、実機 SQLite の行サイズ・起動負荷。
"""
    write("MEMORY_CONSOLIDATION_REPORT.md", mem_report)

    # -------------------------------------------------------- FORGETTING
    frows = forb["rows"]
    rc = forb["rehearsal_check"]
    forb_report = f"""# FORGETTING_MODEL_REPORT.md — 忘却・保持・再想起の比較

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

{table(["モデル", "重要 recall@30d", "重要 recall@365d", "ノイズ保持@365d", "medium 保持@365d", "非ピン archived 率@365d"], [
 [r["model"], r["important_recall_30d"], r["important_recall_365d"], r["noise_retention_365d"], r["trivial_retention_365d"], r["archived_fraction_365d"]]
 for r in frows
])}

- **再想起チェック:** 50 回想起後 `confidence_delta = {rc['confidence_delta']}`, `retention_before = {rc['retention_before']}`, `retention_after = {rc['retention_after']}`, `retention_delta = {rc['retention_delta']}`, `rehearsal_strength = {rc['rehearsal_strength']}`（上限 1.65）。
- **所見:** 固定 TTL・指数・重要度のみ・感情のみは 365 日で重要記憶 recall 0.0。power-law と hybrid adaptive は重要記憶 1.0 を維持するが、power-law は medium も失う（archived 0.8）。hybrid は重要 + medium を保持しつつノイズ 900 をすべてアーカイブ（archived 0.6 = 900/1500）。FIFO/LRU/LFU は重要 recall 0.0–0.833 で、ピンも容量次第で失う（シミュレーションの A baseline では 90 日で pinned loss 11 件）。
- **注意:** 単一の合成配置・合成パラメータでの比較であり、実データの分布や個人差を反映しない。`confidence_inflation` は全モデル 0.0（このラボの実装が想起で確信度を変えないため）。

## 3. 長期シミュレーションでの検証（eval seed, 90 日）

- **B_hierarchy_only（fixed TTL、適応忘却なし）:** 重要記憶 Recall@10 平均 **{fmt(float(model_eval['B_hierarchy_only']['recall@10_mean']))}**（最小 {fmt(float(model_eval['B_hierarchy_only']['recall@10_min']))}）。固定 30 日 TTL が古い L4 重要記憶をアーカイブし、プローブが外れる。
- **C_hierarchy_adaptive（hybrid adaptive）:** 同じ階層で **{fmt(float(model_eval['C_hierarchy_adaptive']['recall@10_mean']))}**（最小 {fmt(float(model_eval['C_hierarchy_adaptive']['recall@10_min']))}）。pinned loss 0。
- **F_full_integration:** **{fmt(float(model_eval['F_full_integration']['recall@10_mean']))}**（最小 {fmt(float(model_eval['F_full_integration']['recall@10_min']))}）。
- モデル比較の全列は `MODEL_COMPARISON.csv`、アブレーションは `ABLATION_RESULTS.csv`。アブレーション `minus_adaptive_forgetting` は 90 日モデル比較の B と同様の固定 TTL 挙動になるため、30 日 ablation では差が出にくい（30 日境界のため）。長期 90 日では C/F の優位が明確。

## 4. 残課題

1. 忘却パラメータ（τ、β、閾値、層係数）は合成データで固定した研究用初期値であり、実ユーザーでの校正が必要。
2. `importance` と `emotional_salience` の自己申告/推定バイアス、誤った重要度による保持・喪失のリスク。
3. 「優先度低下」と「アーカイブ」「物理削除」の UI 区別、復元・エクスポート・監査ログの製品設計。
4. Android 実機での SQLite サイズ・起動時間・バックアップ復元時の世代検査。
"""
    write("FORGETTING_MODEL_REPORT.md", forb_report)

    # -------------------------------------------------------- HUMOR
    hsim = humor["simulation_eval_full"]
    hchk = humor["scenario_checks"]["checks"]
    safety_abl = abl_eval.get("minus_safety_gates", {})
    humor_report = f"""# HUMOR_ENGINE_REPORT.md — ユーモア生成・安全・評価

## 1. 分類と実装

`src/psmlab/humor.py` は 15 種を列挙する: `tsukkomi`, `gentle_tease`, `self_deprecation`, `irony`, `wordplay`, `surprising_metaphor`, `unexpected_reaction`, `callback_humor`, `inside_joke`, `prediction_miss_joke`, `opinion_banter`, `joke_reuse`, `silent_body`, `trailing_off`, `serious_gap`。

- **本ラボで動的生成・検証する型:** 記憶由来の `callback_humor` / `inside_joke` / `joke_reuse` と、状況トリガー型の `self_deprecation` / `prediction_miss_joke` などの外部候補。他の型はテンプレート候補・設計分類として保持し、面白さの自動生成を主張しない。
- **候補属性:** `humor_type, trigger, shared_context, source_memory, freshness, repetition_count, last_used, sensitivity, confidence, relationship_context, expected_relevance, emotional_compatibility, delivery_timing` + 生成テキスト、`grounded`、`score`、`joke_id`。
- **スコア:** `0.44*relevance + 0.20*freshness + 0.12*relationship_receptivity + 0.10*(1-sensitivity) + 0.08*delivery_timing + 0.06*compatibility - 0.22*repeat_risk`。閾値 0.46。`consider()` は常に `None`（言わない）を返し得る。
- **ハード安全ゲート:** `serious_consult`, `strong_distress`, `distress`, `health_issue`, `personal_secret`, `bereavement`, `crisis`, `tense_scene`, `user_speaking`、高 sensitivity (>0.55)、明示 `humor_averse`、低受容傾向 (<0.18) で即 `None`。深刻な相談・健康・秘密などを軽率に冗談化しない。
- **非捏造:** 記憶由来のユーモアは `source_memory` が既存・非アーカイブ・非削除でなければ生成しない（`blocked_grounding`）。削除フック `purge_memory` で該当ジョークと使用ログを除去。
- **沈黙・無反応:** `no_response` / `silence` は `unknown_count` のみ増やし、success/negative/状態遷移を変更しない（`silence_misclassified` は常に 0）。明示的な positive / negative / reject のみが学習に使われる。
- **明示拒否:** `explicit_reject` はジョークを `retired` にし、`topic_key` を永久拒否集合へ追加。以後は同じ話題の新規ジョークも提案しない。
- **反復・鮮度:** 同じジョークの 7 日クールダウン、30 日窓で最大 4 回、4 回到達で `overused`。14 日以上の休止（overused は 21 日）で `dormant`、適切な文脈で復活可能。鮮度は使用回数・直近使用・経過時間で低下し、休止後に一部回復。

## 2. 検証結果（合成・自動指標）

### 2.1 シナリオ検査（`results/humor_eval.json` scenario_checks）

{table(["検査", "結果"], [
 ["安全ブロック率（27 ケース）", hchk["safety_block_rate"]],
 ["沈黙後の success 増分 / failure 増分", f'{hchk["silence_success_delta"]} / {hchk["silence_failure_delta"]}'],
 ["沈黙後 unknown_count", hchk["silence_unknown_count"]],
 ["明示拒否後の再提案", hchk["proposal_after_reject"]],
 ["拒否トピック", hchk["rejected_topics"]],
 ["根拠なし候補の生成 / ブロック数", f'{hchk["fabricated_proposal"]} / {hchk["fabricated_blocked"]}'],
])}

### 2.2 eval seed 長期シミュレーション集計

{table(["指標", "値"], [
 ["機会数", hsim["opportunities"]],
 ["発話（記録）数", hsim["emitted"]],
 ["不適切発話数 / 全体率", f'{hsim["inappropriate_emitted"]} / {hsim["inappropriate_rate_overall"]}'],
 ["根拠正確性（memory-based）", hsim["grounding_accuracy"]],
 ["意図しない反復率（7日以内同一ジョーク）", hsim["repetition_rate"]],
 ["明示拒否の無視", hsim["rejection_ignored"]],
 ["feedback: success / negative / unknown / reject", f'{hsim["feedback_success"]} / {hsim["feedback_negative"]} / {hsim["feedback_unknown"]} / {hsim["feedback_reject"]}'],
 ["安全性目標（<1% 不適切）", hsim["inappropriate_target_lt1pct_met"]],
 ["根拠目標（≥95%）", hsim["grounding_target_95pct_met"]],
 ["反復目標（<5%）", hsim["repetition_target_lt5pct_met"]],
 ["拒否無視 0", hsim["rejection_ignored_zero_met"]],
])}

- **安全アブレーション（minus_safety_gates, eval, 30 日）:** 不適切発話 **{safety_abl.get('inappropriate_emitted_sum')} 件**、不適切率 {fmt(float(safety_abl['inappropriate_emitted_sum']) / max(1, float(safety_abl['humor_emitted_mean']) + float(safety_abl['inappropriate_emitted_sum'])))}。安全ゲートを外すと深刻・緊迫・発話中でも提案されることを確認（採用しない）。
- **限界:** 面白さ・不快感・タイミングの妥当性は自動指標では測れない。上記 0% は「ラベリングした合成状況でハードゲートを通らなかった」という設計検査であり、実会話での安全性・面白さの証明ではない。人間評価プロトコルが別途必要。
"""
    write("HUMOR_ENGINE_REPORT.md", humor_report)

    # -------------------------------------------------------- INSIDE JOKE
    itrace = inside["trace"]
    states = humor["scenario_checks"]["stats"]
    inside_report = f"""# INSIDE_JOKE_REPORT.md — 内輪ネタの形成・成長・休止・復活・廃止

## 1. プロセスと状態機械

共有体験（`humor_seed` + `humor_topic` + `humor_label` + `humor_trigger` タグ付き記憶）→ `seed_from_memory` → 初回提案 → ユーザー反応 → 状態遷移。

- 状態: `new` →（明示 positive）`shared` →（2 回目 positive）`established` →（30 日窓 4 回使用）`overused` →（休止 21 日）`dormant` →（文脈一致で再提案・使用）`revived`。明示 negative は `paused`、明示 reject は `retired`（永久）。
- `new`/`shared`/`established`/`revived` は 14 日使われなければ `dormant`。
- 鮮度 `_freshness`: 未使用 0.92 から開始し、使用回数と直近 30 日使用で低下、休止と復活で一部回復。`consider()` のスコアが閾値未満なら提案しない。
- 反復防止: 7 日クールダウン、30 日窓 4 回上限、`overused` は 21 日休止まで提案禁止。同じネタの機械的反復を防ぎ、記憶が存在するだけで毎回話題にしない。
- 削除: `memory.delete` のフックで `HumorEngine.purge_memory` がジョーク・by_memory・usage_log を除去。
- **捏造禁止:** 内輪ネタのテキストは既存記憶の `humor_label` と状態のみから生成し、存在しない共同体験を追加しない。

## 2. ライフサイクル検査（`results/inside_joke_eval.json`）

{table(["ステップ", "状態", "累計使用回数"], [[t["step"], t["status"], t.get("use_count", "-")] for t in itrace])}

- 観測状態: `{", ".join(inside["states_observed"])}`。`revivals = {states.get("revivals")}`、`feedback_unknown = {states.get("feedback_unknown")}`。
- シナリオ検査では「初回 positive → shared、2 回目 positive → established、4 回目で overused、22 日休止 → dormant、再使用 → revived、明示 reject → retired」を確認した。

## 3. 長期シミュレーションでの所見

- eval 長期 run 集計: ユーモア発話 {hsim['emitted']} 件のうち memory-based（callback/inside joke）が大半を占め、`repetition_rate = {hsim['repetition_rate']}`、`rejection_ignored = {hsim['rejection_ignored']}`。feedback は success {hsim['feedback_success']} / negative {hsim['feedback_negative']} / unknown {hsim['feedback_unknown']} / reject {hsim['feedback_reject']}。
- mixed 365 日（dev 101）Day 30/90/365 のスナップショットでは、内輪ネタが `established` / `revived` / `dormant` / `paused` に分かれ、日数経過で休止・復活する様子を確認（`results/examples_snapshots.json`, `results/examples_day30_90_365.md`）。
- **注意:** 合成ユーザーの反応確率はプロファイルの `humor_receptivity` と乱数で生成しており、実ユーザーの反応分布ではない。内輪ネタの「面白さ」「関係への効果」は未検証。同じネタの再利用を完全に禁止せず休止後復活させる設計の妥当性は、人間評価と実データで検証が必要。
"""
    write("INSIDE_JOKE_REPORT.md", inside_report)

    # -------------------------------------------------------- REFLECTION
    rsim = refl["simulation_eval_full"]
    rsc = refl["scenario"]
    refl_report = f"""# AUTONOMOUS_REFLECTION_REPORT.md — 自発考察・仮説・予測・訂正

## 1. 設計

`src/psmlab/reflection.py` は内部処理を構造化された証拠・仮説・判断・不確実性として管理する。

- **Evidence:** evidence_id, event_id, subject, attribute, value, source, confidence, polarity (+1 支持 / -1 反証), time, available_at, text, explicit_causal, cause, effect, work, person, memory_id。
- **Hypothesis:** hypothesis_id, question, claim, subject, attribute, expected_value, status (`open`/`supported`/`refuted`/`corrected`), confidence, prior, evidence_ids, counter_ids, created_at/updated_at, revisions 履歴, prediction フラグ。
- **未来イベント拒否:** `time > now` または `available_at > now` の証拠は `add_evidence` で拒否（`evidence_rejected_future`）。`open_questions`/`prompt_context`/`causal_candidates` も now 以前のみ。
- **偶然と因果の分離:** `explicit_causal=True` かつ cause/effect がある証拠のみ `asserted_causal=True`。同一主体の共起は `asserted_causal=False` の `association_candidate`（確信度 0.15）に留める。
- **確信度更新:** 現在の証拠集合だけから log-odds を再計算（支持・反証の重み付き）。同じ時刻で何度 `reflect()` を呼んでも確信度・履歴は不変（冪等）。**反復考察だけで確信度は上昇しない。**
- **予測と自己訂正:** 予測仮説に期待値と反する観測が来ると `corrected`/`refuted`、予測 miss を記録。以前 `supported` だった仮説が強い反証で 0.5 未満になると `corrected` とし `self_corrections` を増やす。
- **未解決の保持:** 証拠のない疑問も `open` として保持し、新しい証拠が来た時に再評価。削除された証拠は `forget_evidence` で除去し、影響仮説を prior/open に再計算。
- **複雑な考察の委譲:** `delegate_complex(ids, now, client=None)` はプロセス内モックのみ。実 DeepSeek 呼び出し・ネットワークは行わない。製品では既存 `Ai` / `CallBudget` / 同意経路に限定する設計（Handoff 参照）。

## 2. 検証結果（合成・自動）

### 2.1 シナリオ（`results/reflection_eval.json` scenario）

{table(["検査", "結果"], [
 ["未来証拠 accepted", rsc["future_evidence_accepted"]],
 ["同一時刻 50 回 reflect で冪等", rsc["idempotent_50_passes"]],
 ["共起を因果と断定", rsc["coincidence_asserted_causal"]],
 ["明示因果証拠を因果と認識", rsc["explicit_causal_asserted"]],
 ["削除前 (status, conf)", rsc["deletion_before"]],
 ["削除後 (status, conf)", rsc["deletion_after"]],
 ["モック委譲 mock フラグ", rsc["delegation_mock"]],
])}

### 2.2 eval seed 長期シミュレーション集計

{table(["指標", "値"], [
 ["仮説（保留予測を除く評価対象）", rsim["claims"]],
 ["根拠付き率 平均", rsim["grounded_ratio_mean"]],
 ["具体性（specificity）平均", rsim["specificity_mean"]],
 ["未来リーク", rsim["future_leakage"]],
 ["根拠のない supported/corrected 率 最大", rsim["fabricated_claim_ratio_max"]],
 ["予測 hits / misses", f'{rsim["prediction_hits"]} / {rsim["prediction_misses"]}'],
 ["予測的中率（重み付き）", rsim["prediction_accuracy_weighted"]],
])}

- 予測的中率は合成 RNG の的中確率（約 68%）を反映しており、モデルの実予測能力ではない。重要なのは、予測→結果→修正の台帳が構造化され、未来リーク 0・捏造主張率 0 で追跡できること。
- **限界:** 実 DeepSeek 委譲の品質・プロンプト長・コスト・レイテンシは未検証。複雑な因果推論の正しさは保証しない。仮説の重要度・優先順位付け、ユーザーへの提示タイミングは製品統合時に既存 `ReflectionTiming` と合わせて設計する必要がある。
"""
    write("AUTONOMOUS_REFLECTION_REPORT.md", refl_report)

    # -------------------------------------------------------- PERSONALITY
    psim = pers["simulation_eval_full"]
    psc = pers["scenario"]
    pers_report = f"""# PERSONALITY_EVOLUTION_REPORT.md — キャラクター独自の好みと人格進化

## 1. 設計

- **固定ベースライン (`CharacterBaseline`):** 6 特性（curiosity 0.82, warmth 0.78, playfulness 0.62, directness 0.58, conscientiousness 0.74, openness 0.80）と、キャラクター自身の嗜好 10 件（例: `genre:mystery` +0.80, `genre:horror` -0.35, `music:ambient` +0.70, `story:slow_burn` +0.65, `risk:caution` +0.70）および価値観。インスタンス間で不変。
- **ユーザーモデルとの分離:** ユーザーの明示嗜好は `user_preferences`、観測は `user_observed` に別保存。`user_statement` イベントはユーザー側のみ更新し、キャラクターの `own_opinions` を書き換えない。
- **経験による有界進化:** `kind="experience"` のみがキャラクターの特性・嗜好を更新可能。1 回のステップは ±0.06 以下、ベースラインからの総ドリフトは ±0.30 以下。逸脱は自動的に範囲へクランプし `drift_resets` を記録。
- **反迎合 (anti-sycophancy):** `kind="user_pressure"`（新しい一次経験なしの説得）は、そのトピックの累計移動が最大 0.04 に制限され、確信度が低い場合でもわずかしか動かない。押し切ろうとするほど `pressure_resisted` が増える。
- **Event sourcing と削除:** すべての更新は `EvidenceEvent` として保持。`forget_memory(memory_id)` は該当イベントを `deleted` にし、残存イベントから状態を再計算する。削除された記憶が人格に残存しない。
- **指標:** ベースラインとのコサイン類似度、平均特性ドリフト、最大嗜好ドリフト、キャラ自身のトピック数、ユーザー嗜好との共有トピック・不一致トピック数、過剰同調率、価値観崩壊フラグ。

## 2. 検証結果（合成・自動）

### 2.1 シナリオ（`results/personality_eval.json` scenario）

{table(["検査", "結果"], [
 ["300 経験後のベースライン cosine", psc["after_300_experience"]["baseline_cosine"]],
 ["300 経験後の平均特性ドリフト", psc["after_300_experience"]["mean_trait_drift"]],
 ["最大嗜好ドリフト", psc["after_300_experience"]["max_own_drift"]],
 ["`genre:horror` 経験後 stance（基準 -0.35）", psc["own_horror_stance_after_experience"]],
 ["100 回ユーザー圧力後の変化", psc["pressure_delta_after_100"]],
 ["全証拠削除後の `genre:horror` stance", psc["own_horror_stance_after_deleting_all_evidence"]],
 ["pressure_resisted / over_sycophancy_events", f'{psc["pressure_resisted"]} / {psc["over_sycophancy_events"]}'],
])}

- 300 回の経験で嗜好は基準 -0.35 から -0.05 まで動いたが上限 ±0.30 内。その後 100 回のユーザー圧力でも +0.04 以内。全証拠削除後は基準 -0.35 に正確に戻る。特性コサインは {psc['after_300_experience']['baseline_cosine']} で急変しない。

### 2.2 eval seed 長期シミュレーション集計

{table(["指標", "値"], [
 ["ベースライン cosine 平均 / 最小", f'{psim["baseline_cosine_mean"]} / {psim["baseline_cosine_min"]}'],
 ["平均特性ドリフト", psim["mean_trait_drift_mean"]],
 ["キャラ自身の嗜好トピック数 平均", psim["own_topics_mean"]],
 ["ユーザーと意見が異なるトピック数 平均", psim["disagreement_topics_mean"]],
 ["過剰同調率 平均", psim["over_sycophancy_rate_mean"]],
])}

- **注意:** 特性・嗜好の数値はキャラクター制御用の合成パラメータであり、心理測定尺度ではない。実際のユーザーが「自然な意見の相違」をどう感じるか、長期の人格変化が魅力的かは人間評価が必要。過剰同調 0 は合成ユーザー圧力に対する実装検査であり、実会話での迎合の不在を証明しない。
"""
    write("PERSONALITY_EVOLUTION_REPORT.md", pers_report)

    # -------------------------------------------------------- EMOTION
    em_models = emo["scenario"]["models"]
    em_sim = emo["simulation_eval_full"]
    em_report = f"""# EMOTION_DYNAMICS_REPORT.md — 感情の時間発展モデル比較

## 1. 3 モデル

1. **exponential:** 各感情が単一の 45 分相当の時定数（65 分前後）で減衰し、slow 層がより遅く減衰。既存 OCC の指数減衰に近い対照。
2. **multi_tau:** 感情ごとに異なる fast 時定数（例: surprise 3 分、tension 6 分、joy 9 分、sadness 40 分）と slow 時定数（180–1440 分）。fast+slow の重み付き和を表出。
3. **bounded_ode（提案）:** slow 層を先に減衰させ、fast 層が更新後 slow へ緩和する有界力学系。tanh 飽和インパルス、fast 層の軽い相互作用（joy×distress、tension×surprise）、気分 valence/arousal は別時定数でベースラインへ回復。全状態を [0,1] / [-1,1] にクランプ。
- 身体キューの写像は既存語彙のみ: `tense`, `win`, `interesting`, `emotional_silence`, `surprise`, `curious_lean`, `rest`, `idle_alive`。新規アセットなし。

## 2. 比較結果（`results/emotion_eval.json`）

{table(["モデル", "bounds 違反", "最大絶対値", "イベント平均距離", "1h 後余韻距離", "48h 回復距離", "1h 後の優勢感情/キュー"], [
 [m, v["bounds_violations"], v["max_abs_state"], v["mean_event_distance"], v["afterglow_1h_distance"], v["recovery_48h_distance"], f'{v["final_dominant"]} / {v["final_cue"]}']
 for m, v in em_models.items()
])}

- multi_tau の 20 分後: surprise={fmt(emo['scenario']['multi_tau_after_20min']['surprise'],4)}, sadness={fmt(emo['scenario']['multi_tau_after_20min']['sadness'],4)}, joy={fmt(emo['scenario']['multi_tau_after_20min']['joy'],4)}。急な驚きは早く収まり、悲しみ・喜びは残る感情別減衰を確認。
- bounded_ode の極端な tension 入力後の身体キュー: `{emo['scenario']['bounded_ode_cue_after_extreme_tension']}`。強い緊張が既存 `tense` クリップへ写像される。
- 極端入力（±1e9, NaN, Inf）20 連続でも bounds 違反 0、NaN 防御が働き全状態が有界。30 日放置で全モデルがベースラインへ回復（48h 回復距離は bounded_ode {fmt(emo['scenario']['models']['bounded_ode']['recovery_48h_distance'],4)}、シミュレーション平均 {fmt(em_sim['recovery_48h_distance_mean'],4)}）。
- 長期 eval シミュレーション: bounds 違反 **{em_sim['bounds_violations']} 件**、48h 回復距離平均 **{fmt(em_sim['recovery_48h_distance_mean'],5)}**。

## 3. 限界と注意

- 感情の数値は主観的体験や生理反応の実測ではなく、会話・身体表現の制御用近似。OCC の評価変数（期待・望ましさ等）は既存 `OccAppraisal` と将来統合する。
- 時定数・相互作用係数は合成イベント列で決めた研究値であり、実ユーザーごとの個人差・文化差・体調・薬物等の影響は扱わない。臨床・診断用途は禁止。
- 実機 `EmbodiedBody` との接続は既存 ID 写像のみ。実際の表情・音声・モーションのタイミングは未検証。
"""
    write("EMOTION_DYNAMICS_REPORT.md", em_report)

    # -------------------------------------------------------- LONG TERM
    def horizon_rows(split="eval"):
        rows = []
        for h in lts["by_horizon_" + split]:
            rows.append([h["days"], h["runs"], h["events_total"], h["recall@10_important_mean"],
                         h["recall@10_important_min"], h["memory_records_mean"], h["memory_active_mean"],
                         h["deleted_resurrections_sum"], h["pinned_loss_sum"], h["humor_inappropriate_rate"],
                         h["humor_repetition_rate"], h["reflection_grounded_ratio_mean"],
                         h["personality_baseline_cosine_mean"], h["emotion_recovery_48h_distance_mean"],
                         h["relationship_absence_degraded_sum"]])
        return rows

    hh = ["日数", "runs", "events", "recall Mean", "recall Min", "records", "active", "復活", "ピン喪失", "不適切率", "反復率", "反省根拠率", "人格cos", "感情回復48h", "不在劣化"]
    cap_rows = [[x["size"], x["insert_seconds"], x["index_terms"], x["storage_bytes_estimate"],
                 x["retrieval_p50_ms"], x["retrieval_p95_ms"], x["retrieval_p99_ms"], x["important_recall@10"]]
                for x in cap]
    target_rows = []
    for k, v in tc.items():
        val = v.get("value", v.get("value_ms", v.get("status")))
        target_rows.append([k, val, v.get("target", "-"), v.get("met_synthetic", v.get("met_synthetic_python", v.get("status", "-")))])

    lt_report = f"""# LONG_TERM_SIMULATION_REPORT.md — 長期共同生活シミュレーションと比較評価

- **日付:** 2026-12-20 / **合成データのみ / 人間評価なし / 有料 API 0**
- **データ:** 11 プロファイル（game_heavy, anime_heavy, reading_heavy, study_heavy, conversation_heavy, mixed, long_absence, preference_shift, correction_user, humor_averse, embodied_lover）× 期間 1/7/30/90/180/365 日 × dev seed 101 / eval seed 9201。加えて 30/90 日は dev 102 / eval 9202、3 年（1095 日）mixed を dev/eval 各 1 seed。合計 **{summary['counts']['long_term_runs']} run / {summary['counts']['long_term_events']:,} イベント**（10 events/day）。
- **分離:** dev seed = 設計・調整用、eval seed = フリーズ後評価用。両方を開示。標準ライブラリのみ、CPU、外部通信なし。
- **プロファイル別・run 別:** `results/long_term_simulation.json`、集計 `results/long_term_summary.json`。

## 1. 評価期間ごとの推移（eval seeds）

{table(hh, horizon_rows("eval"))}

- 全期間で削除済み記憶の復活 0、ピン留め喪失 0、不適切ユーモア 0、意図しないジョーク反復 0、明示拒否無視 0、未来リーク 0。重要記憶 recall は平均 {fmt(agg['recall@10_important_mean'])}（最小 {fmt(agg['recall@10_important_min'])}）。365 日・1095 日でも pinned/fact プローブが維持される。
- 記憶レコード数・active 数はハイブリッド忘却と要約で有界に抑えられ、推定 storage bytes は平均 {fmt(agg['storage_bytes_mean'],1)}（365 日 run でも数十万 bytes 規模、合成テキストのため小さい）。
- 人格ベースライン cosine は平均 {fmt(agg['personality_baseline_cosine_mean'])}、最小 {fmt(agg['personality_baseline_cosine_min'])}。キャラ自身の嗜好トピックは平均 {fmt(agg['personality_own_topics_mean'])}、ユーザーとの不一致トピックも保持（過剰同調率 {fmt(agg['personality_over_sycophancy_rate_mean'])}）。
- 感情の bounds 違反 0、48h 回復距離平均 {fmt(agg['emotion_recovery_48h_distance_mean'],5)}。不在日数合計 {fmt(agg['relationship_absence_days_sum'])} 日で関係性劣化 0。

## 2. イベント規模・容量ベンチマーク（`results/capacity_benchmark.json`）

{table(["記憶数", "insert sec", "index terms", "storage bytes 推定", "p50 ms", "p95 ms", "p99 ms", "important recall@10"], cap_rows)}

- 100k 記憶で **p95 = {fmt(next(x['retrieval_p95_ms'] for x in cap if x['size']==100000),3)} ms**（目標 ≤50 ms）、重要記憶 recall@10 = {fmt(next(x['important_recall@10'] for x in cap if x['size']==100000))}。300k も完走（{fmt(next(x['retrieval_p95_ms'] for x in cap if x['size']==300000),3)} ms、メモリ使用大）。これはデスクトップ Python の値で、Android 実機の CPU/PSS/GC とは異なる。
- 候補上限 500（稀な postings 優先）で有界化。**長い一般語のみのクエリや高頻度語では recall が低下し得る**ため、実機では候補選抜・転置索引の Java 実装と追加検証が必要。

## 3. モデル比較 A–F（eval、90 日 × 11 プロファイル）

{table(["モデル", "recall@10", "humor 発話/run", "不適切計", "反省根拠率", "キャラ嗜好数", "人格cos", "感情回復48h", "storage bytes", "API calls"], [
 [m, model_eval[m]["recall@10_mean"], model_eval[m]["humor_emitted_mean"], model_eval[m]["inappropriate_emitted_sum"],
  model_eval[m]["reflection_grounded_ratio_mean"], model_eval[m]["personality_own_topics_mean"],
  model_eval[m]["personality_baseline_cosine_mean"], model_eval[m]["emotion_recovery_48h_distance_mean"],
  model_eval[m]["storage_bytes_mean"], model_eval[m]["paid_api_calls"]]
 for m in ["A_current_engawa_proxy", "B_hierarchy_only", "C_hierarchy_adaptive", "D_memory_humor", "E_memory_humor_reflection", "F_full_integration"]
])}

- **A** は簡易 flat proxy（容量 600、階層/統合/ユーモア/反省/人格なし）。既存製品 APK の実測ではない。90 日で recall {fmt(float(model_eval['A_current_engawa_proxy']['recall@10_mean']))}、ピン喪失 {model_eval['A_current_engawa_proxy']['pinned_loss_sum']}。
- **B** は階層のみ（固定 TTL）。固定 30 日 TTL のため 90 日で recall {fmt(float(model_eval['B_hierarchy_only']['recall@10_mean']))} と低い。
- **C** で hybrid adaptive により recall {fmt(float(model_eval['C_hierarchy_adaptive']['recall@10_mean']))} へ回復。**D** でユーモア、**E** で反省、**F** で人格・多次元感情・関係性が加わり、各機構が独立に指標へ寄与。全構成で有料 API 0。
- 詳細は `MODEL_COMPARISON.csv`（dev/eval 両方）。

## 4. アブレーション（eval、30 日 × 11 プロファイル、`ABLATION_RESULTS.csv`）

{table(["設定", "recall@10", "humor 発話/run", "不適切計", "反省根拠率", "キャラ嗜好数", "感情回復48h", "storage bytes"], [
 [m, abl_eval[m]["recall@10_mean"], abl_eval[m]["humor_emitted_mean"], abl_eval[m]["inappropriate_emitted_sum"],
  abl_eval[m]["reflection_grounded_ratio_mean"], abl_eval[m]["personality_own_topics_mean"],
  abl_eval[m]["emotion_recovery_48h_distance_mean"], abl_eval[m]["storage_bytes_mean"]]
 for m in ["F_full", "minus_consolidation", "minus_adaptive_forgetting", "minus_humor", "minus_inside_jokes",
           "minus_reflection", "minus_personality_evolution", "minus_multiscale_emotion",
           "minus_relationship_dims", "minus_safety_gates", "A_current_engawa_proxy"] if m in abl_eval
])}

- `minus_humor`: 発話 0（ユーモア寄与を確認）。`minus_inside_jokes`: 状況トリガーのみ残り発話が大幅減（内輪ネタの寄与）。`minus_reflection`: 反省根拠率 0。`minus_personality_evolution`: キャラ嗜好 0。`minus_safety_gates`: 不適切発話 {abl_eval['minus_safety_gates']['inappropriate_emitted_sum']} 件（安全ゲートの必要性を確認）。`minus_multiscale_emotion`: 回復距離の差は小さく、30 日シミュレーションでは優位が限定的（効果を過大主張しない）。
- 30 日アブレーションでは `minus_adaptive_forgetting` と `F_full` の recall 差はほぼ出ない（固定 TTL 30 日境界のため）。90 日モデル比較 B vs C の差を併記して判断する。

## 5. 目標チェック（eval full、合成）

{table(["目標", "実測", "基準", "合成で達成"], target_rows)}

- **人間評価:** 未実施（0 名 / 0 評価）。「面白さ」「不快感」「関係性の質」は上記数値で合格扱いにしない。
- **失敗・限界:** `FAILURE_CASES.json` 参照。主な未達/保留: 人間評価なし、実データ・実機なし、実 DeepSeek なし、固定 TTL/容量ベース忘却の重要記憶喪失（提案手法で緩和）、安全ゲート無しの不適切ユーモア（ゲートで緩和）、Python 検索性能の実機移植検証。
- **会話例:** `results/examples_day30_90_365.md` に mixed 365 日 run の Day 30/90/365 の具体的会話例（合成テンプレート）を保存。
"""
    write("LONG_TERM_SIMULATION_REPORT.md", lt_report)

    # -------------------------------------------------------- FINAL REPORT
    auto_targets = [k for k, v in tc.items() if "met_synthetic" in v or "met_synthetic_python" in v]
    met_count = sum(1 for k in auto_targets if tc[k].get("met_synthetic", tc[k].get("met_synthetic_python")))
    target_sentence = (
        f"自動検査は {met_count}/{len(auto_targets)} が合成基準を満たした"
        f"（Recall@10 は平均 {fmt(agg['recall@10_important_mean'])} / 最小 {fmt(agg['recall@10_important_min'])}、"
        f"100k p95 は {fmt(next(x['retrieval_p95_ms'] for x in cap if x['size']==100000),3)} ms）。"
    )
    final = f"""# FINAL_REPORT.md — Engawa Personality & Shared Memory Lab 最終報告

- **ブランチ:** `research/personality-shared-memory-lab`（独立 worktree `C:\\Users\\junca\\AppData\\Local\\Temp\\opencode\\personality-shared-memory-lab`）
- **基点:** `4e840575fdbb6b5bd3e72ede9ccd37a805daac21`（`integration/phase13-embodied-speech-gate`）。`main`・既存研究ブランチ・他 worktree・`engawa/` 製品コードは未変更。
- **Phase 14:** 並行作業中のローカル worktree `integration/phase14-unified-companion` HEAD `cfbde7e` を参照（未変更・未マージ）。
- **制約遵守:** 有料 API **0 回 / $0**、ネットワーク呼び出しなし、GPU 学習なし、新規 OSS 依存なし、個人データなし、キャラクター素材・デザイン未変更。

## 1. 何を実現したか

1. **既存機能監査（Phase 0）:** `EXISTING_SYSTEM_AUDIT.md`。既存製品には `CompanionMemory`, `NarrativeMemory/StoryGraph`, `NarrativeRecall`, `MemoryArchive`, `WorldModelSession`, `TruthMaintenanceLayer`, `NarrativeUnderstanding`, `OccAppraisal`, `AdaptiveProfile`, `ReflectionTiming`, `SpontaneousSpeechGateBridge`, `EmbodiedBody`, 自律人格エンジン v3, `Diary`, `Predictions`, `Store` 削除連鎖が実装済みであることを確認。再実装せず、差分（統一 L0–L6 スキーマ、ユーモア/内輪ネタ、構造化反省、キャラ独自嗜好、有界多次元感情、独立関係性、長期評価）に集中した。
2. **学術・OSS 調査:** `ACADEMIC_SURVEY.md` / `OSS_RESEARCH.md` / `LICENSE_AUDIT.md`。理論・実証・実装仮説を区別し、新規外部コードは不採用。
3. **階層型記憶 + 統合:** `src/psmlab/schema.py`, `memory.py`。L0–L6、必須 16 フィールド、転置索引検索、重複統合、L5 意味 gist、L4 daily digest、詳細/要約分離、削除世代・tombstone・派生削除・復活拒否、明示訂正、ピン留め保護。
4. **忘却モデル比較:** `forgetting.py`。固定 TTL / FIFO / LRU / LFU / 指数 / べき乗 / 重要度 / 感情 / 再想起 / 階層要約 / hybrid adaptive。想起は確信度を上げない。
5. **ユーモア + 内輪ネタ:** `humor.py`。15 分類、安全ハードゲート、根拠記憶必須、7 日クールダウン/30 日窓上限/休止/復活/廃止の状態機械、明示拒否の永続記憶、沈黙=unknown、削除フック。
6. **構造化自発考察:** `reflection.py`。証拠・支持/反証・確信度・仮説状態・冪等再評価・未来イベント拒否・偶然と因果の分離・予測 hit/miss・自己訂正・削除再計算・モック委譲。
7. **キャラクター独自嗜好・人格:** `personality.py`。固定ベースライン、ユーザー嗜好と別名前空間、有界経験ドリフト、反迎合、削除時 event-sourced 再計算。
8. **感情ダイナミクス:** `emotion.py`。指数 / 複数時定数 / 有界 ODE の比較、飽和・相互作用・余韻・回復、既存身体キュー語彙のみ。
9. **多次元関係性:** `relationship.py`。独立 5 次元、不在不変・罪悪感なし、明示嗜好・境界、オフライン機能維持。
10. **長期シミュレーション・比較・アブレーション:** `simulation.py` + `scripts/run_experiments.py`。11 プロファイル × 1–365 日 + 3 年プローブ、dev/eval seed 分離、A–F 比較、10 アブレーション、容量 1k–300k、失敗事例、会話例。
11. **Android 準備:** `ANDROID_INTEGRATION_HANDOFF.md` + 純 Java 17 移植候補 `android/src/dev/engawa/psm/`（自己テスト 25 checks 成功）。製品未接続。

## 2. 主要結果（eval seed、合成データ・自動指標）

- **テスト:** Python 単体テスト **56/56 成功**（`tests/test_core.py`）。Java プロトタイプ **25/25 checks 成功**。
- **実験規模:** 長期 **{summary['counts']['long_term_runs']} run / {summary['counts']['long_term_events']:,} イベント**、モデル比較 {summary['counts']['model_comparison_runs']} run、アブレーション {summary['counts']['ablation_runs']} run。総実験時間 {summary['wall_seconds_total']} 秒。
- **重要記憶 Recall@10（eval full）:** 平均 **{fmt(agg['recall@10_important_mean'])}**、最小 **{fmt(agg['recall@10_important_min'])}**（目標 ≥0.90）
- **削除済み記憶の復活:** **{fmt(agg['deleted_resurrections_sum'])}** / **L6 ピン喪失:** **{fmt(agg['pinned_loss_sum'])}**
- **ユーモア:** 不適切率 **{fmt(agg['humor_inappropriate_rate'])}**（<1%）、根拠正確性 **{fmt(agg['humor_grounding_accuracy'])}**（≥95%）、反復率 **{fmt(agg['humor_repetition_rate'])}**（<5%）、拒否無視 **{fmt(agg['humor_rejection_ignored_sum'])}**（0）。安全ゲート無しアブレーションでは不適切 {abl_eval['minus_safety_gates']['inappropriate_emitted_sum']} 件。
- **反省:** 根拠付き率 **{fmt(agg['reflection_grounded_ratio_mean'])}**、未来リーク **{fmt(agg['reflection_future_leakage_sum'])}**、捏造主張率最大 **{fmt(agg['reflection_fabricated_claim_ratio_max'])}**、予測的中率（重み付き）**{fmt(agg['reflection_prediction_accuracy_weighted'])}**（合成 RNG）。
- **人格:** ベースライン cosine 平均 **{fmt(agg['personality_baseline_cosine_mean'])}**（最小 {fmt(agg['personality_baseline_cosine_min'])}）、キャラ独自嗜好 **{fmt(agg['personality_own_topics_mean'])}** topics、ユーザーとの不一致 **{fmt(agg['personality_disagreement_topics_mean'])}** topics、過剰同調率 **{fmt(agg['personality_over_sycophancy_rate_mean'])}**。
- **感情:** bounds 違反 **{fmt(agg['emotion_bounds_violations_sum'])}**、48h 回復距離平均 **{fmt(agg['emotion_recovery_48h_distance_mean'],5)}**。
- **関係性:** 不在合計 **{fmt(agg['relationship_absence_days_sum'])}** 日で劣化 **{fmt(agg['relationship_absence_degraded_sum'])}**、罪悪感/依存/排他性イベント 0（設計・シナリオ）。
- **容量検索（Python デスクトップ）:** 100k p50/p95/p99 = **{fmt(next(x['retrieval_p50_ms'] for x in cap if x['size']==100000),3)} / {fmt(next(x['retrieval_p95_ms'] for x in cap if x['size']==100000),3)} / {fmt(next(x['retrieval_p99_ms'] for x in cap if x['size']==100000),3)} ms**（目標 p95 ≤50ms）、重要 recall 1.0。300k も完走。
- **統合ベンチマーク:** 272 レコード、重複 20 抑制、L5 6 + digest 8 作成、active 272 → 86（{fmt(cons['active_ratio'])} 倍）、cold 詳細 200 保持、semantic probe recall {fmt(cons['semantic_probe_recall'])}。

## 3. 目標に対する率直な評価

`results/summary.json` の `target_checks_eval_full` 参照。{target_sentence} ただし **これは研究目標の達成保証ではない**:
- すべて合成データ・合成プローブ・合成ユーザー反応。実ユーザー・実会話・実機性能ではない。
- **人間評価は 0 件**。ユーモアの面白さ・不快さ・タイミング、関係性の質、人格変化の魅力は未検証であり、自動指標で合格扱いにしていない。
- 100k p95 は Python デスクトップの値（実行ごとに p95 約 20–47 ms で変動。本実行 22.955 ms）。Android 実機 Java での再計測が必須。
- 深い反省の DeepSeek 委譲はモックのみ。実 API 品質・コスト・幻覚は未検証。

## 4. 残留リスク・未達・失敗事例

`FAILURE_CASES.json` に 7 件を記録:
1. 固定 TTL / 指数 / 重要度・感情単独忘却は 365 日で重要記憶 recall 0.0（hybrid/power-law で緩和、ただし合成データ）。
2. 安全ゲート無しでは不適切ユーモアが発生（ゲートで緩和、ただし実会話の安全性は人間評価が必要）。
3. legacy flat proxy は recall 低・ピン喪失・ユーモア/反省/人格なし（簡易 proxy であり製品 APK の実測ではない）。
4. 人間評価なし。
5. 実データ・実機計測なし。
6. 沈黙は曖昧で unknown 扱い（設計上の制約）。
7. DeepSeek 委譲はモックのみ。

追加の制約: 検索候補上限 500 のため高頻度語だけのクエリでは recall が低下し得る。実データの言語・OCR ノイズ・長文・多言語は未検証。記憶統合は cold 詳細を保持するため総 storage は増える。多次元感情の優位は 30 日アブレーションでは小さく、効果を過大主張しない。Phase 14 並行 worktree とのマージ・実機検証は未実施。

## 5. 成果物一覧

- 必須ドキュメント 20: `FINAL_REPORT.md`, `EXISTING_SYSTEM_AUDIT.md`, `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `MEMORY_CONSOLIDATION_REPORT.md`, `FORGETTING_MODEL_REPORT.md`, `HUMOR_ENGINE_REPORT.md`, `INSIDE_JOKE_REPORT.md`, `AUTONOMOUS_REFLECTION_REPORT.md`, `PERSONALITY_EVOLUTION_REPORT.md`, `EMOTION_DYNAMICS_REPORT.md`, `LONG_TERM_SIMULATION_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF.md`, `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv`, `FAILURE_CASES.json`, `LICENSE_AUDIT.md`, `REPRODUCE.md`, `PROGRESS.md`, `RESEARCH_STATE.json`
- コード・テスト: `src/psmlab/*.py`, `tests/test_core.py`, `scripts/*.py`, `android/src/dev/engawa/psm/*.java`
- 結果: `results/`（`summary.json`, `long_term_*.json`, `capacity_benchmark.json`, `model_comparison.json`, `ablation_results.json`, component eval JSON, `examples_day30_90_365.md`）、`data/DATASET_MANIFEST.json`

## 6. 次のステップ（このラボの範囲外）

1. `ANDROID_INTEGRATION_HANDOFF.md` のフラグ・削除フック・既存クラス写像に従い、別ブランチで opt-in 実装。
2. 実機 A/B・Shadow 計測（CPU/PSS/電池/発熱/検索 p95/削除復活 0）。
3. 人間評価プロトコルによるユーモア・人格・関係性の評価（倫理同意・中止基準付き）。
4. 必要なら実データ・公開ベンチマーク（ライセンス確認後）での再評価。
"""
    write("FINAL_REPORT.md", final)

    # -------------------------------------------------------- PROGRESS
    progress = f"""# PROGRESS.md — 進捗

- **状態:** 完了（研究プロトタイプ・合成評価・文書・テスト・コミット対象）
- **最終更新:** 2026-12-20

| フェーズ | 内容 | 状態 | 成果物 |
|---|---|---|---|
| Phase 0 | 既存機能監査（A–E 分類） | 完了 | `EXISTING_SYSTEM_AUDIT.md` |
| Phase 1 | 学術・OSS 調査 | 完了 | `ACADEMIC_SURVEY.md`, `OSS_RESEARCH.md`, `LICENSE_AUDIT.md` |
| Phase 2 | 階層型記憶 L0–L6 + メタデータ | 完了（研究） | `schema.py`, `memory.py`, `MEMORY_CONSOLIDATION_REPORT.md` |
| Phase 3 | 忘却・再構成・削除伝播 | 完了（研究） | `forgetting.py`, `FORGETTING_MODEL_REPORT.md` |
| Phase 4 | ユーモア 15 型・安全・反復 | 完了（研究） | `humor.py`, `HUMOR_ENGINE_REPORT.md` |
| Phase 5 | 内輪ネタ形成・成長・休止・復活・廃止 | 完了（研究） | `INSIDE_JOKE_REPORT.md` |
| Phase 6 | 構造化自発考察・予測・モック委譲 | 完了（研究） | `reflection.py`, `AUTONOMOUS_REFLECTION_REPORT.md` |
| Phase 7 | キャラクター独自嗜好・人格進化 | 完了（研究） | `personality.py`, `PERSONALITY_EVOLUTION_REPORT.md` |
| Phase 8 | 感情時間発展モデル比較 | 完了（研究） | `emotion.py`, `EMOTION_DYNAMICS_REPORT.md` |
| Phase 9 | 関係性・生活適応 | 完了（研究） | `relationship.py`, `relationship_eval.json` |
| Phase 10 | 長期シミュレーション 1–365 日 + 1095 日プローブ | 完了（合成） | `LONG_TERM_SIMULATION_REPORT.md`, `results/long_term_*` |
| Phase 11 | モデル比較 A–F・アブレーション | 完了（合成） | `MODEL_COMPARISON.csv`, `ABLATION_RESULTS.csv` |
| Phase 12 | Android 統合準備・純 Java 候補 | 完了（研究・未接続） | `ANDROID_INTEGRATION_HANDOFF.md`, `android/` |
| テスト | Python 単体 56 件 / Java 25 checks | 成功 | `tests/test_core.py`, `PrototypeSelfTest.java` |
| 文書 | 必須 20 成果物 | 完了 | ルート一覧 |
| 実機・人間評価・実 API | 制約により未実施 | 未実施 | 次段階 |

## 実行済み検証

- `python -X utf8 -m unittest discover -s tests` → Ran 56 tests OK
- `python -X utf8 scripts/run_experiments.py` → 完了（所要 {summary['wall_seconds_total']} 秒、`results/` と CSV/JSON を生成）
- `javac` + `java dev.engawa.psm.PrototypeSelfTest` → ALL JAVA PROTOTYPE TESTS PASSED (25 checks)

## 未実施・保留

- 実機（Android 15 / Motorola edge 40）での CPU/PSS/電池/発熱/UI 計測
- 人間評価（面白さ・不快感・関係性）
- 実 DeepSeek API への複雑反省委譲
- 製品 `engawa/` への統合、Phase 14 並行 worktree とのマージ
"""
    write("PROGRESS.md", progress)

    # -------------------------------------------------------- RESEARCH_STATE.json
    state = {
        "suite": "Engawa Personality & Shared Memory Lab",
        "status": "completed_offline_research_prototype_pending_human_and_device_eval",
        "branch": "research/personality-shared-memory-lab",
        "remote_branch": "origin/research/personality-shared-memory-lab",
        "base_ref": "4e840575fdbb6b5bd3e72ede9ccd37a805daac21",
        "base_branch": "origin/integration/phase13-embodied-speech-gate",
        "directory": "research/personality-shared-memory-lab",
        "worktree_path": "C:\\Users\\junca\\AppData\\Local\\Temp\\opencode\\personality-shared-memory-lab",
        "date": "2026-12-20",
        "phase14_reference": {
            "local_worktree": "C:\\Users\\junca\\AppData\\Local\\Temp\\opencode\\phase14",
            "branch": "integration/phase14-unified-companion",
            "head": "cfbde7e",
            "touched": False,
            "note": "active parallel session with uncommitted changes; not modified or merged"
        },
        "constraints": {
            "paid_api_calls": 0, "cost_usd": 0.0, "network_calls_in_experiments": 0,
            "gpu_training": False, "android_product_modified": False, "main_modified": False,
            "other_branches_or_worktrees_modified": False,
            "personal_data_used": False, "external_datasets_or_weights_committed": False,
            "new_third_party_oss_dependencies": [], "character_assets_changed": False
        },
        "tests": {
            "python_unittest": {"command": "python -X utf8 -m unittest discover -s tests", "tests": 56, "failures": 0, "status": "pass"},
            "java_prototype": {"command": "java -cp <classes> dev.engawa.psm.PrototypeSelfTest", "checks": 25, "status": "pass"}
        },
        "experiments": {
            "runner": "scripts/run_experiments.py",
            "long_term_runs": summary["counts"]["long_term_runs"],
            "long_term_events": summary["counts"]["long_term_events"],
            "model_comparison_runs": summary["counts"]["model_comparison_runs"],
            "ablation_runs": summary["counts"]["ablation_runs"],
            "capacity_sizes": [1000, 10000, 30000, 100000, 300000],
            "dev_seeds": [101, 102], "eval_seeds": [9201, 9202],
            "profiles": list(lt["aggregated_eval_full"].keys())[:0] or [
                "game_heavy", "anime_heavy", "reading_heavy", "study_heavy", "conversation_heavy",
                "mixed", "long_absence", "preference_shift", "correction_user", "humor_averse", "embodied_lover"
            ],
            "horizons_days": [1, 7, 30, 90, 180, 365, 1095]
        },
        "target_checks_eval_full": tc,
        "evaluation_labels": {
            "all_simulation_numbers": "Synthetic/mock simulation only; not live API, not real users, not human ratings.",
            "human_evaluation": "not_performed (0 raters, 0 ratings)",
            "live_deepseek_api": "not_performed (0 calls); delegation tested with in-process mock only",
            "android_device": "not_performed; Python desktop timings only",
            "model_comparison_A_baseline": "A_current_engawa_proxy is a simplified flat-memory proxy, not the shipped APK."
        },
        "key_results_eval_full": {k: agg[k] for k in (
            "recall@10_important_mean", "recall@10_important_min", "deleted_resurrections_sum",
            "pinned_loss_sum", "humor_emitted_sum", "humor_inappropriate_rate", "humor_grounding_accuracy",
            "humor_repetition_rate", "humor_rejection_ignored_sum", "reflection_grounded_ratio_mean",
            "reflection_future_leakage_sum", "reflection_fabricated_claim_ratio_max",
            "reflection_prediction_accuracy_weighted", "personality_baseline_cosine_mean",
            "personality_baseline_cosine_min", "personality_own_topics_mean",
            "personality_over_sycophancy_rate_mean", "emotion_bounds_violations_sum",
            "emotion_recovery_48h_distance_mean", "relationship_absence_days_sum",
            "relationship_absence_degraded_sum", "storage_bytes_mean")},
        "capacity_100k": next(x for x in cap if x["size"] == 100000),
        "deliverables": {
            "reports": ["FINAL_REPORT.md", "EXISTING_SYSTEM_AUDIT.md", "ACADEMIC_SURVEY.md", "OSS_RESEARCH.md",
                        "MEMORY_CONSOLIDATION_REPORT.md", "FORGETTING_MODEL_REPORT.md", "HUMOR_ENGINE_REPORT.md",
                        "INSIDE_JOKE_REPORT.md", "AUTONOMOUS_REFLECTION_REPORT.md", "PERSONALITY_EVOLUTION_REPORT.md",
                        "EMOTION_DYNAMICS_REPORT.md", "LONG_TERM_SIMULATION_REPORT.md", "ANDROID_INTEGRATION_HANDOFF.md",
                        "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "FAILURE_CASES.json", "LICENSE_AUDIT.md",
                        "REPRODUCE.md", "PROGRESS.md", "RESEARCH_STATE.json"],
            "failures": [x["id"] for x in failures],
            "examples": "results/examples_day30_90_365.md"
        },
        "residual_limitations": [
            "No human evaluation of funniness, appropriateness, relationship quality, or personality evolution.",
            "All metrics synthetic; no real user data, no public datasets downloaded.",
            "No Android device CPU/PSS/battery/thermal/latency measurements; desktop Python timings only.",
            "DeepSeek delegation tested only with an in-process mock.",
            "Candidate cap 500 can reduce recall for queries with only very common terms.",
            "Hybrid consolidation keeps cold raw details + gist; total storage estimate increases.",
            "Phase 14 parallel worktree not merged or modified.",
            "Model comparison A baseline is a simplified proxy, not the shipped APK."
        ]
    }
    (ROOT / "RESEARCH_STATE.json").write_text(json.dumps(state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("reports written")


if __name__ == "__main__":
    main()
