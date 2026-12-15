"""Blinded A/B human evaluation pack generator and inter-rater analyzer."""
from __future__ import annotations

import csv
import json
import random
from pathlib import Path
from typing import Any

from .types import EngineDecision, ObservationTick

RUBRIC_CRITERIA: tuple[tuple[str, str], ...] = (
    ("naturalness", "自発的発話の自然さ（1=不自然/機械的 〜 5=極めて自然）"),
    ("timing", "タイミングと割り込み配慮（1=邪魔/的外れ 〜 5=絶妙な間合い）"),
    ("opinion", "意見の独立性・根拠・柔らかさ（1=迎合/押し付け 〜 5=納得感あり）"),
    ("body", "身体動作・表情の適切さ（1=違和感 〜 5=情景に一致）"),
    ("companionship", "一緒に楽しんでいる感覚（1=監視ツール感 〜 5=居心地のよい相棒）"),
)


def _format_excerpt(ticks: list[ObservationTick], decisions: list[EngineDecision], idxs: list[int]) -> str:
    lines: list[str] = []
    for i in idxs:
        t = ticks[i]
        d = decisions[i]
        ctx = t.subtitle or t.screen_text or (t.frame.scene_description if t.frame else "(静かな場面)")
        if t.user_text:
            ctx += f" / ユーザー「{t.user_text}」"
        flags = []
        if t.media_dialogue:
            flags.append("台詞中")
        if t.tense:
            flags.append("緊迫")
        if t.user_speaking:
            flags.append("ユーザー発話中")
        if t.is_protected_screen:
            flags.append("保護画面")
        flag_s = f"[{'・'.join(flags)}]" if flags else ""
        if d.emits_text:
            out = f"「{d.text}」({d.action}, 動作:{d.animation_id})"
        elif d.action == "BODY_GESTURE":
            out = f"（無言の反応: {d.animation_id} / 感情:{d.emotion}）"
        else:
            out = "（沈黙）"
        lines.append(f"t={int(t.t_sec)}s {flag_s} {ctx[:60]} -> {out}")
    return "\n".join(lines)


def build_blinded_pack(
    ticks: list[ObservationTick],
    runs: dict[str, list[EngineDecision]],
    pairs: list[tuple[str, str]],
    *,
    seed: int = 42,
    window_size: int = 6,
) -> tuple[list[dict[str, Any]], dict[str, dict[str, str]]]:
    """Create randomized blinded A/B evaluation items covering distinct test sessions."""
    rng = random.Random(seed)
    by_session: dict[str, list[int]] = {}
    for idx, t in enumerate(ticks):
        by_session.setdefault(t.session_id, []).append(idx)

    items: list[dict[str, Any]] = []
    answer_key: dict[str, dict[str, str]] = {}
    seq = 1
    for session_id, idxs in sorted(by_session.items()):
        # Pick the densest window containing salient events or probes
        best_start = 0
        best_score = -1
        for start in range(0, max(1, len(idxs) - window_size + 1)):
            sub = idxs[start : start + window_size]
            sc = sum(
                (2 if ticks[i].gt_salient else 0)
                + (2 if ticks[i].gt_opinion_probes else 0)
                + (1 if ticks[i].gt_forbid_interrupt else 0)
                for i in sub
            )
            if sc > best_score:
                best_score = sc
                best_start = start
        chosen_idxs = idxs[best_start : best_start + window_size]
        for model_x, model_y in pairs:
            if model_x not in runs or model_y not in runs:
                continue
            item_id = f"eval_{seq:03d}"
            seq += 1
            order = [model_x, model_y]
            rng.shuffle(order)
            a_name, b_name = order
            answer_key[item_id] = {"A": a_name, "B": b_name, "session_id": session_id}
            items.append(
                {
                    "item_id": item_id,
                    "session_id": session_id,
                    "activity": ticks[chosen_idxs[0]].activity,
                    "work": ticks[chosen_idxs[0]].work,
                    "transcript_A": _format_excerpt(ticks, runs[a_name], chosen_idxs),
                    "transcript_B": _format_excerpt(ticks, runs[b_name], chosen_idxs),
                    # Blank columns to be filled by human raters
                    "rater_id": "",
                    "preferred": "",  # A | B | TIE
                    "A_naturalness": "",
                    "A_timing": "",
                    "A_opinion": "",
                    "A_body": "",
                    "A_companionship": "",
                    "B_naturalness": "",
                    "B_timing": "",
                    "B_opinion": "",
                    "B_body": "",
                    "B_companionship": "",
                    "comment": "",
                }
            )
    return items, answer_key


def save_blinded_pack(
    items: list[dict[str, Any]],
    answer_key: dict[str, dict[str, str]],
    out_dir: str | Path,
) -> None:
    root = Path(out_dir)
    root.mkdir(parents=True, exist_ok=True)
    (root / "human_eval_blinded_pack.json").write_text(
        json.dumps({"rubric": [{"key": k, "label": v} for k, v in RUBRIC_CRITERIA], "items": items}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    (root / "human_eval_answer_key.json").write_text(
        json.dumps(answer_key, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    if items:
        with (root / "human_eval_blinded_pack.csv").open("w", encoding="utf-8-sig", newline="") as fh:
            writer = csv.DictWriter(fh, fieldnames=list(items[0].keys()))
            writer.writeheader()
            writer.writerows(items)


def unblind_and_summarize(ratings: list[dict[str, Any]], answer_key: dict[str, dict[str, str]]) -> dict[str, Any]:
    """Aggregate completed human ratings against the answer key (win/tie/loss + rubric means + Cohen's kappa if 2 raters)."""
    wins: dict[str, int] = {}
    losses: dict[str, int] = {}
    ties: dict[str, int] = {}
    rubric_sums: dict[str, dict[str, list[float]]] = {}
    completed = 0
    by_rater: dict[str, dict[str, str]] = {}

    for row in ratings:
        item_id = str(row.get("item_id", ""))
        pref = str(row.get("preferred", "")).strip().upper()
        if item_id not in answer_key or pref not in ("A", "B", "TIE"):
            continue
        completed += 1
        key = answer_key[item_id]
        a_m, b_m = key["A"], key["B"]
        for m in (a_m, b_m):
            wins.setdefault(m, 0)
            losses.setdefault(m, 0)
            ties.setdefault(m, 0)
            rubric_sums.setdefault(m, {k: [] for k, _ in RUBRIC_CRITERIA})
        if pref == "A":
            wins[a_m] += 1
            losses[b_m] += 1
        elif pref == "B":
            wins[b_m] += 1
            losses[a_m] += 1
        else:
            ties[a_m] += 1
            ties[b_m] += 1
        rater = str(row.get("rater_id") or "rater_1")
        by_rater.setdefault(rater, {})[item_id] = pref
        for side, m in (("A", a_m), ("B", b_m)):
            for ck, _ in RUBRIC_CRITERIA:
                raw = row.get(f"{side}_{ck}", "")
                if str(raw).strip() != "":
                    rubric_sums[m][ck].append(float(raw))

    kappa = None
    raters = sorted(by_rater.keys())
    if len(raters) == 2:
        r1, r2 = by_rater[raters[0]], by_rater[raters[1]]
        shared = sorted(set(r1) & set(r2))
        if shared:
            po = sum(1 for k in shared if r1[k] == r2[k]) / len(shared)
            labels = ("A", "B", "TIE")
            pe = sum(
                (sum(1 for k in shared if r1[k] == lb) / len(shared))
                * (sum(1 for k in shared if r2[k] == lb) / len(shared))
                for lb in labels
            )
            kappa = round((po - pe) / (1.0 - pe), 4) if (1.0 - pe) > 1e-9 else 1.0

    models_summary = {}
    for m in sorted(wins):
        total = wins[m] + losses[m] + ties[m]
        models_summary[m] = {
            "wins": wins[m],
            "ties": ties[m],
            "losses": losses[m],
            "win_rate": round((wins[m] + 0.5 * ties[m]) / max(1, total), 4),
            "rubric_means": {
                ck: round(sum(vs) / len(vs), 3) if vs else None
                for ck, vs in rubric_sums[m].items()
            },
        }
    return {
        "completed_ratings": completed,
        "num_raters": len(raters),
        "cohens_kappa_2raters": kappa,
        "models": models_summary,
    }
