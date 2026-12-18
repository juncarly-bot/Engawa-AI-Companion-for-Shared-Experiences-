#!/usr/bin/env python3
"""DeepSeek prompt-budget & contract evaluation (offline, zero API calls).

Compares the Phase-9 baseline prompt stack (as measured from the audited Java
constants) with the modular PROMPT_LIBRARY on eight use cases.  Token counts
use the same conservative CJK estimator as Android CallBudget.estimateTokens;
they are estimates, not provider-reported usage.

Also validates the prompt library structurally and exports a per-scenario
overlay-mode budget table for the 425-scenario suite.
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from baseline_prompts import (  # noqa: E402
    PREDICT, THOUGHT_SCHEMA, autonomy_prefix, legacy_observe_preferences, system as baseline_system,
)
from common import estimate_tokens, load_jsonl  # noqa: E402

PROMPT_DIR = ROOT / "PROMPT_LIBRARY"
if str(PROMPT_DIR) not in sys.path:
    sys.path.insert(0, str(PROMPT_DIR))
import assemble_prompt as ap  # noqa: E402


def canon(obj: Any) -> str:
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


# ---------------------------------------------------------------------------
# Representative baseline payloads (constructed from the Phase-9 schema)
# ---------------------------------------------------------------------------
SAMPLE_MEMORIES_3 = [
    {"id": "mem_00021", "text": "「風待ちの島」の第1話を一緒に見て、カイが灯台を業者に売ろうとする場面を見た", "kind": "episode"},
    {"id": "mem_00034", "text": "面接の予定は今週の木曜日に変わったと利用者が訂正した", "kind": "chat"},
    {"id": "mem_00009", "text": "「夜明けのアリア」のサビ前の弦楽器の重なりが心地よいと話した", "kind": "thought"},
]
SAMPLE_OPINIONS_4 = [
    {"topic_key": "character:カイ", "subject": "カイ", "claim": "カイは仲間思いで責任感のある人物", "stance": 0.181, "confidence": 0.62, "basis": "嵐の中で灯台に残って子どもを守った"},
    {"topic_key": "music:夜明けのアリア", "subject": "夜明けのアリア", "claim": "曲展開と歌詞の合わせ方が丁寧", "stance": 0.42, "confidence": 0.55, "basis": "静かな序奏からサビへ向かう展開"},
    {"topic_key": "strategy:様子見してから攻める", "subject": "様子見してから攻める", "claim": "様子見が安定する", "stance": 0.40, "confidence": 0.58, "basis": "相手の癖を見てから動く"},
    {"topic_key": "coffee_vs_tea", "subject": "お茶", "claim": "お茶の時間を大切にしたい", "stance": 0.40, "confidence": 0.62, "basis": "お茶への愛着"},
]
SAMPLE_OPEN_PREDICTION = "予想（風待ちの島）: カイが灯台を売って島を出る / 確信58 / 根拠: 灯台を業者に売ろうとしていた"
SAMPLE_OBS_CO = "第2話。カイは嵐の中で灯台に残り、子どもの手を引いて守った。"
SAMPLE_OBS_GAME = "勝利画面。最後の連続回避から決めた反撃で深淵の番人を倒した。"
SAMPLE_OBS_READ = "ページをめくる音。窓辺で本を読む少女の描写。光の表現がやわらかい。"
SAMPLE_OBS_STUDY = "参考書を開いて英単語の問題に取り組んでいる。似た綴りの単語を比べたメモ。集中している。"
SAMPLE_USER = "やっぱりカイはいい人だと思うな。誤解されてるだけだよ。"
SAMPLE_SCREEN = "動画アプリ: 『風待ちの島』第2話 00:12:34 / カイ「先に灯台へ行っていてくれ」"
SAMPLE_CHAT_CONTEXT = (
    "現在: 動画「風待ちの島」を視聴中。直前の画面: カイが嵐の中で灯台に残り子どもを守った。\n"
    "Engawa の気持ち: 感動している。\n"
    "関連する記憶: [episode] 「風待ちの島」第1話を一緒に見て、カイが灯台を業者に売ろうとした場面を見た。\n"
    "[episode] 面接の予定は今週の木曜日に変わった。\n"
    "予想: カイが灯台を売る→外れ。"
)


def baseline_think_system() -> str:
    return autonomy_prefix() + THOUGHT_SCHEMA


def baseline_think_context(activity: str, work: str, obs: str, user_text: str = "", with_prediction: bool = False) -> str:
    ctx = {
        "tick_id": "dev_128", "activity": activity, "work": work, "observation": obs,
        "audio": "再生音: 静かなピアノと波の音（発話なし）", "dominant_cue": "moved", "salience": 0.72, "surprise": 0.4,
        "entities": ["カイ"], "topics": ["第2話", "灯台"], "open_question": "赤い鍵は何を開けるのか",
        "user_text": user_text, "user_closure": False, "user_pressure": None,
        "mood": {"v": 0.22, "a": 0.48}, "momentum": 0.62, "conversation_arc": "ENGAGED", "reunion": False,
        "recalled_memories": SAMPLE_MEMORIES_3, "active_opinions": SAMPLE_OPINIONS_4,
        "recent_opinion_revision": {"subject": "カイ", "topic_key": "character:カイ", "stance": 0.181, "basis": "嵐の中で灯台に残って子どもを守った"},
    }
    text = canon(ctx)
    if with_prediction:
        text += "\n予想について" + PREDICT + "\n" + SAMPLE_OPEN_PREDICTION
    return text


def baseline_reflect_context() -> str:
    nodes = []
    for i in range(12):
        nodes.append({"node_id": f"mem_{i:05d}", "work": "風待ちの島", "session_id": "app|風待ちの島|abc",
                      "text": SAMPLE_MEMORIES_3[i % 3]["text"], "entities": ["カイ"], "topics": ["灯台"],
                      "poignancy": 6.5})
    payload = {"active_opinions": SAMPLE_OPINIONS_4, "recent_memories": nodes}
    return json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":"))  # Python default separators differ slightly; canonical is slightly smaller


def baseline_chat_context() -> str:
    payload = {"user_input": SAMPLE_USER, "external_screen_data": SAMPLE_SCREEN, "context_data": SAMPLE_CHAT_CONTEXT}
    return canon(payload)


# ---------------------------------------------------------------------------
# New compact context examples (logical keys -> compact canonical JSON)
# ---------------------------------------------------------------------------
NEW_CONTEXTS: dict[str, dict[str, Any]] = {
    "co_viewing": {
        "act": "動画", "wk": "風待ちの島", "obs": "第2話。カイは嵐の中で灯台に残り子どもを守った。", "cue": "moved",
        "imp": 0.85, "sal": 0.72, "arc": "ENGAGED", "momentum": 0.62,
        "mem": [{"id": "mem_00021", "src": "shared", "t": "第1話でカイが灯台を売ろうとした場面", "age_d": 1, "imp": 0.7},
                {"id": "mem_00034", "src": "user_told", "t": "面接は今週の木曜日に変更", "age_d": 1, "imp": 0.65}],
        "op": [{"id": "evl_0002", "subj": "カイ", "st": 0.18, "cf": 0.62, "basis": "嵐の中で子どもを守った"}],
        "pred": [{"id": "pred_kai", "expect": "カイが灯台を売って島を出る", "cf": 58}],
        "q": "赤い鍵は何を開けるのか", "closed": False,
    },
    "game": {
        "act": "ゲーム", "wk": "星降る塔", "obs": "勝利画面。最後の連続回避から決めた反撃で深淵の番人を倒した。",
        "cue": "win", "imp": 0.95, "sal": 0.82, "outcome": True, "arc": "CLIMAX", "momentum": 0.74,
        "mem": [{"id": "mem_00031", "src": "shared", "t": "前に深淵の番人へ敗れた", "age_d": 7, "imp": 0.68}],
        "op": [{"id": "evl_0004", "subj": "回復を温存して攻める", "st": 0.35, "cf": 0.55, "basis": "長期戦の被弾を減らせる"}],
        "last": "お見事ですわ！最後の連続回避から決めた反撃、すごい勝利ですわ。", "closed": False,
    },
    "reading": {
        "act": "読書", "wk": "風の図書館", "focus": "high", "obs": "窓辺で本を読む少女の描写。光の表現がやわらかい。",
        "boundary": False, "mem": [{"id": "mem_00041", "src": "shared", "t": "閉館した図書館に通い続けた場面まで読んだ", "age_d": 30, "imp": 0.6}],
        "op": [{"id": "evl_0005", "subj": "灯", "st": 0.45, "cf": 0.55, "basis": "図書館を建て直そうとする行動力"}],
        "last": "まだ判断を保留しています。", "closed": False,
    },
    "study": {
        "act": "勉強", "wk": "英語", "focus": "high", "obs": "似た綴りの単語を比べたメモを書いている。", "boundary": False,
        "mem": [{"id": "mem_00051", "src": "shared", "t": "先週の範囲の復習まで進んだ", "age_d": 7, "imp": 0.58}],
        "session": {"elapsed_min": 22, "break": False, "effort": "似た単語を10個整理"}, "last": "少し休むのも手ですわ。", "closed": False,
    },
    "chat": {
        "user": SAMPLE_USER, "act": "opinion", "wk": "風待ちの島", "activity": "動画",
        "op": [{"id": "evl_0002", "subj": "カイ", "st": 0.18, "cf": 0.62, "basis": "嵐の中で子どもを守った"}],
        "mem": [{"id": "mem_00021", "src": "shared", "t": "第1話でカイが灯台を売ろうとした場面", "age_d": 1},
                {"id": "mem_00034", "src": "user_told", "t": "面接は今週の木曜日に変更", "age_d": 1}],
        "last": "あら、わたくしは少し違う見方をしていましたわ。", "closed": False,
    },
    "memory_update": {
        "task": "reflect", "now": 86400, "recent": [
            {"id": f"mem_{i:05d}", "type": "episode" if i % 2 == 0 else "chat", "src": "shared" if i % 2 == 0 else "user",
             "wk": "風待ちの島", "t": SAMPLE_MEMORIES_3[i % 3]["text"], "imp": 0.68, "cf": 0.85}
            for i in range(6)
        ],
        "opinions": [{"id": "evl_0002", "subj": "カイ", "st": 0.18, "cf": 0.62, "basis": "嵐の中で子どもを守った"}],
        "new_evidence": [{"src": "observed", "t": "カイが嵐の中で灯台に残り子どもを守った"}],
    },
    "prediction_revision": {
        "act": "動画", "wk": "風待ちの島", "obs": "第2話。カイは嵐の中で灯台に残り、子どもの手を引いて守った。", "story_pos": 1420,
        "open_predictions": [{"id": "pred_kai", "expect": "カイが灯台を売って島を出る", "cf": 58, "basis": "灯台を業者に売ろうとしていた"}],
        "open_question": "赤い鍵は何を開けるのか", "last_settled": None, "visible_line": "先に灯台へ行っていてくれ。すぐ追いつく",
    },
}


def new_package(use_case: str) -> dict[str, Any]:
    mode = "co_viewing" if use_case == "co_viewing" else use_case
    return ap.assemble(mode, NEW_CONTEXTS[use_case])


def main(argv: list[str] | None = None) -> int:
    argp = argparse.ArgumentParser()
    argp.add_argument("--out-dir", default=str(ROOT))
    args = argp.parse_args(argv)
    out_dir = Path(args.out_dir)
    (out_dir / "results").mkdir(parents=True, exist_ok=True)

    validation = ap.validate_library()
    (out_dir / "results" / "prompt_validation.json").write_text(json.dumps(validation, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if not validation["ok"]:
        print("PROMPT LIBRARY VALIDATION FAILED:", validation["errors"], file=sys.stderr)
        return 1

    # --- 8 use cases ---
    rows: list[dict[str, Any]] = []

    def add_row(use_case: str, label: str, baseline_system: str, baseline_context: str, baseline_output: int,
                new_pkg: dict[str, Any], note: str) -> None:
        b_sys = estimate_tokens(baseline_system)
        b_ctx = estimate_tokens(baseline_context)
        b_in = b_sys + b_ctx
        b_total = b_in + baseline_output
        n_in = int(new_pkg["input_tokens_est"])
        n_total = int(new_pkg["worst_case_total_tokens_est"])
        row = {
            "use_case": use_case, "label": label,
            "baseline_system_tokens_est": b_sys, "baseline_context_tokens_est": b_ctx,
            "baseline_input_tokens_est": b_in, "baseline_max_output_tokens": baseline_output,
            "baseline_worst_case_total_tokens_est": b_total,
            "new_mode": new_pkg["mode"],
            "new_static_system_tokens_est": new_pkg["static_tokens_est"],
            "new_context_tokens_est": new_pkg["context_tokens_est"],
            "new_input_tokens_est": n_in, "new_max_output_tokens": new_pkg["max_output_tokens"],
            "new_worst_case_total_tokens_est": n_total,
            "input_savings_pct": round((b_in - n_in) / b_in * 100.0, 2) if b_in else 0.0,
            "total_savings_pct": round((b_total - n_total) / b_total * 100.0, 2) if b_total else 0.0,
            "static_system_bytes_baseline": len(baseline_system.encode("utf-8")),
            "static_system_bytes_new": new_pkg["system_bytes"],
            "new_static_sha256": new_pkg["static_sha256"],
            "prefix_cacheable": True,
            "evaluation_type": "analytic_prompt_budget_measurement_offline",
            "paid_api_calls": 0, "notes": note,
        }
        rows.append(row)

    # 1. base persona (static only)
    base_text = ap.render_module("base_persona", include_output=False)
    add_row("base_persona", "基本人格（静的プレフィックス）", autonomy_prefix(), "", 0,
            {"mode": "base_persona", "static_tokens_est": estimate_tokens(base_text), "context_tokens_est": 0,
             "input_tokens_est": estimate_tokens(base_text), "max_output_tokens": 0,
             "worst_case_total_tokens_est": estimate_tokens(base_text), "system_bytes": len(base_text.encode("utf-8")),
             "static_sha256": __import__("hashlib").sha256(base_text.encode("utf-8")).hexdigest()},
            "character prefix only; compare autonomy_prefix() vs rendered base_persona")
    # 2. co_viewing (v3 think path + narrative prediction note)
    add_row("co_viewing", "共同鑑賞（動画）", baseline_think_system(),
            baseline_think_context("動画", "風待ちの島", SAMPLE_OBS_CO, "", True), 420, new_package("co_viewing"),
            "Phase-9 v3 think system+canonical context+NarrativeLink prediction note, max_tokens 420; legacy observe path is larger (see README)")
    # 3. game
    add_row("game", "ゲーム", baseline_think_system(),
            baseline_think_context("ゲーム", "星降る塔", SAMPLE_OBS_GAME, "", False), 420, new_package("game"),
            "Phase-9 has no game-specific prompt; uses v3 think + generic prefix/schema")
    # 4. reading
    add_row("reading", "読書", baseline_think_system(),
            baseline_think_context("読書", "風の図書館", SAMPLE_OBS_READ, "", False), 420, new_package("reading"),
            "Phase-9 has no reading-specific prompt; uses v3 think + generic prefix/schema")
    # 5. study
    add_row("study", "勉強", baseline_think_system(),
            baseline_think_context("勉強", "英語", SAMPLE_OBS_STUDY, "", False), 420, new_package("study"),
            "Phase-9 has no study-specific prompt; uses v3 think + generic prefix/schema")
    # 6. chat
    b_chat_sys = baseline_system("chat")
    add_row("chat", "雑談・直接返答", b_chat_sys, baseline_chat_context(), 1200, new_package("chat"),
            "Phase-9 Ai.system('chat') + canonical payload; output cap equals DeepSeekProtocol chat stream max_tokens=1200")
    # 7. memory_update / reflect
    b_ref_sys = baseline_system("reflect")
    add_row("memory_update", "記憶更新（reflect）", b_ref_sys, baseline_reflect_context(), 768, new_package("memory_update"),
            "Phase-9 v3 reflect system + 12 nodes/4 opinions payload, max_tokens 768")
    # 8. prediction_revision
    b_pred_ctx = baseline_think_context("動画", "風待ちの島", SAMPLE_OBS_CO, "", True) + "\n" + SAMPLE_OPEN_PREDICTION
    add_row("prediction_revision", "予想・改訂・答え合わせ", baseline_think_system(), b_pred_ctx, 420, new_package("prediction_revision"),
            "Phase-9 v3 think system + prediction note + open guesses, max_tokens 420")
    # fix base row's new_input/total keys done manually already

    # --- validation / contract checks on all modes and contexts ---
    static_hashes: dict[str, set[str]] = defaultdict(set)
    context_checks: dict[str, Any] = {}
    for mode in ap.MODES:
        for variant in range(3):
            pkg = ap.assemble(mode, {"probe": f"variant-{variant}", "n": variant})
            static_hashes[mode].add(pkg["static_sha256"])
            ctx = json.loads(pkg["user"])
            if not pkg["prefix_cacheable"] or pkg["system"] != ap.static_system(mode):
                raise AssertionError(f"static prompt changed for {mode}")
            if ctx.get("probe") != f"variant-{variant}":
                raise AssertionError("context serialization lost data")
        p = new_package(mode)
        context_checks[mode] = {
            "static_prefix_stable_across_contexts": len(static_hashes[mode]) == 1,
            "context_json_compact": " " not in p["user"].split('"')[0] and p["user"].startswith("{"),
            "system_bytes": p["system_bytes"], "input_tokens_est": p["input_tokens_est"],
            "max_output_tokens": p["max_output_tokens"], "worst_case_total_tokens_est": p["worst_case_total_tokens_est"],
            "static_sha256": p["static_sha256"],
        }
    # binding customisation & volatile check
    custom = ap.assemble("chat", NEW_CONTEXTS["chat"], {"bindings": {"character_name": "テスト人格", "character_personality": "静かな相棒。", "voice_style": "丁寧語。", "interests": "星"}})
    custom_ok = "テスト人格" in custom["system"] and "東北イタコ" not in custom["system"] and custom["static_sha256"] != context_checks["chat"]["static_sha256"]

    # --- per-scenario overlay mode budgets (425 scenarios) ---
    scenarios = load_jsonl(str(ROOT / "SCENARIOS" / "scenarios.jsonl"))
    mode_counts: Counter[str] = Counter()
    mode_budget_sums: dict[str, list[int]] = defaultdict(list)
    for sc in scenarios:
        mode = ap.mode_for_activity(sc["session"]["activity"])
        if mode == "reading" or mode == "study":
            mode = mode
        mode_counts[mode] += 1
        pkg = new_package(mode)
        mode_budget_sums[mode].append(int(pkg["worst_case_total_tokens_est"]))
    weighted_new = sum(sum(v) for v in mode_budget_sums.values()) / max(1, len(scenarios))
    weighted_base = 0.0
    for mode, count in mode_counts.items():
        base_total = next(r["baseline_worst_case_total_tokens_est"] for r in rows if r["use_case"] == mode)
        weighted_base += base_total * count / max(1, len(scenarios))

    payload = {
        "evaluation_type": "analytic_prompt_budget_measurement_offline",
        "paid_api_calls": 0, "cost_usd": 0.0,
        "token_estimator": "Android CallBudget.estimateTokens (CJK code points = 1, other code points = 1/4, rounded up). Estimates only; not provider-reported usage.",
        "use_cases": rows,
        "summary": {
            "use_case_count": len(rows),
            "mean_input_savings_pct": round(sum(r["input_savings_pct"] for r in rows) / len(rows), 2),
            "mean_total_savings_pct": round(sum(r["total_savings_pct"] for r in rows) / len(rows), 2),
            "min_total_savings_pct": min(r["total_savings_pct"] for r in rows),
            "max_total_savings_pct": max(r["total_savings_pct"] for r in rows),
            "weighted_overlay_worst_case_baseline_tokens_est": round(weighted_base, 2),
            "weighted_overlay_worst_case_new_tokens_est": round(weighted_new, 2),
            "weighted_overlay_savings_pct": round((weighted_base - weighted_new) / weighted_base * 100.0, 2) if weighted_base else 0.0,
            "overlay_mode_counts_425_scenarios": dict(mode_counts),
            "note": "Baseline context sizes are representative payloads built from the audited Phase-9 schema (not logs of real API calls); new context sizes are the compact examples above. Output budgets compare configured max_tokens caps, not measured completion tokens. Real token/cost measurements require a budget-approved live test, which this lab did not run.",
        },
        "validation": validation,
        "contract_checks": {
            "static_prefix_stable_across_contexts": all(v["static_prefix_stable_across_contexts"] for v in context_checks.values()),
            "per_mode": context_checks,
            "custom_binding_replaces_default_persona": custom_ok,
            "system_has_no_volatile_placeholders": not any(ap.has_volatile_placeholders(m) for m in ap.MODES + ("base_persona",)),
            "base_persona_is_byte_zero_prefix": all(ap.static_system(m).startswith(ap.render_module("base_persona", include_output=False)) for m in ap.MODES),
            "outputs_are_json_schema_marked": all(ap.load_module(m).get("output_schema") for m in ap.MODES),
        },
    }
    (out_dir / "results" / "prompt_budget.json").write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    with (out_dir / "results" / "prompt_budget.csv").open("w", encoding="utf-8-sig", newline="") as fh:
        fields = list(rows[0].keys())
        w = csv.DictWriter(fh, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    # brief stdout table
    print(f"Prompt budget ({len(rows)} use cases, estimator=CallBudget.estimateTokens, paid API calls=0)")
    for r in rows:
        print(f"  {r['use_case']:20s} input {r['baseline_input_tokens_est']:5d}->{r['new_input_tokens_est']:5d} ({r['input_savings_pct']:6.1f}%)  total {r['baseline_worst_case_total_tokens_est']:5d}->{r['new_worst_case_total_tokens_est']:5d} ({r['total_savings_pct']:6.1f}%)")
    print(json.dumps(payload["summary"], ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
