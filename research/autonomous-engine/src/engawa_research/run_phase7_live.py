"""Phase 7 Live DeepSeek API + Real GPU Small-LLM Comparative Evaluation Runner.

Key safety & cost guarantees:
  - API key is ONLY resolved in-memory via `google.colab.userdata` (NEVER logged, saved, or printed).
  - Shared persistent SQLite cache (`results/phase7/deepseek_live_cache.sqlite`) + mirror to Drive
    so no prompt is ever billed twice.
  - Strict cumulative budget ceiling (`max_total_usd <= 0.95`, strictly below the $1.00 cap).
  - Evaluates all 6 required configurations under identical conditions:
      1. existing_engawa_calm       (Live DeepSeek)
      2. existing_engawa_lively     (Live DeepSeek)
      3. v3_engine_deepseek         (Live DeepSeek)
      4. v4_minicpm5_deepseek       (Real GPU MiniCPM5-1B + Live DeepSeek)
      5. v4_qwen3_1_7b_deepseek     (Real GPU Qwen3-1.7B  + Live DeepSeek)
      6. v4_qwen3_offline           (Real GPU Qwen3-1.7B 100% Offline, $0.00 API)
    (plus optional v4_minicpm5_offline on short/showcase splits for complete A/B/C/D visibility!)
  - Records full chronological traces (user text, screen event, internal state, topic & expression
    candidates, actual speech, silent reason, 53-catalog animation, recalled memories, model used,
    actual API cost, and actual latency) for the Colab Blinded Human Evaluation Dashboard.
"""
from __future__ import annotations

import csv
import json
import random
import shutil
import time
from dataclasses import replace
from pathlib import Path
from typing import Any

from .baseline import EngawaBaselineAgent
from .embeddings import SemanticEmbedder
from .eval_phase7 import evaluate_15_axes
from .llm import DeepSeekCache, DeepSeekClient, DeepSeekClientConfig
from .local_llm import LiveLocalLLM, LocalLLMCache
from .run_phase5_api_prep import _load_v4_profiles
from .simulator import load_ticks, run_causal_replay
from .types import EngineConfig, EngineDecision, ObservationTick
from .v4_hybrid import V4HybridEngine

RES_ROOT = Path(__file__).resolve().parents[2]
DS_DIR = RES_ROOT / "datasets"
P7_DIR = RES_ROOT / "results" / "phase7"
DRIVE_LIVE_DIR = Path("/content/drive/MyDrive/engawa_research_backup/live_checkpoints/phase7")


class SharedBudgetLedger:
    """Tracks actual cumulative live DeepSeek API spend across all models & splits."""

    def __init__(self, ledger_path: Path, hard_cap_usd: float = 0.95) -> None:
        self.ledger_path = ledger_path
        self.hard_cap_usd = hard_cap_usd
        self.ledger_path.parent.mkdir(parents=True, exist_ok=True)
        if self.ledger_path.exists():
            data = json.loads(self.ledger_path.read_text(encoding="utf-8"))
            self.total_spend_usd = float(data.get("total_spend_usd", 0.0))
            self.total_network_calls = int(data.get("total_network_calls", 0))
            self.events: list[dict[str, Any]] = list(data.get("events", []))
        else:
            self.total_spend_usd = 0.0
            self.total_network_calls = 0
            self.events = []

    @property
    def remaining_usd(self) -> float:
        return max(0.0, self.hard_cap_usd - self.total_spend_usd)

    def record(self, split: str, model: str, spend_usd: float, net_calls: int, total_calls: int, cache_hits: int) -> None:
        self.total_spend_usd = round(self.total_spend_usd + spend_usd, 6)
        self.total_network_calls += int(net_calls)
        self.events.append({
            "ts_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "split": split,
            "model": model,
            "new_spend_usd": round(spend_usd, 6),
            "cumulative_spend_usd": self.total_spend_usd,
            "new_network_calls": int(net_calls),
            "total_model_calls": int(total_calls),
            "cache_hits": int(cache_hits),
        })
        self.save()

    def save(self) -> None:
        payload = {
            "hard_cap_usd": self.hard_cap_usd,
            "total_spend_usd": round(self.total_spend_usd, 6),
            "remaining_usd": round(self.remaining_usd, 6),
            "total_network_calls": self.total_network_calls,
            "events": self.events,
        }
        self.ledger_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        if DRIVE_LIVE_DIR.parent.parent.exists():
            DRIVE_LIVE_DIR.mkdir(parents=True, exist_ok=True)
            shutil.copy2(self.ledger_path, DRIVE_LIVE_DIR / self.ledger_path.name)


def _save_csv(rows: list[dict[str, Any]], path: Path) -> None:
    if not rows:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    keys = list(dict.fromkeys(k for r in rows for k in r.keys()))
    with path.open("w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)


def _build_timeline_records(
    split_name: str,
    model_name: str,
    ticks: list[ObservationTick],
    decisions: list[EngineDecision],
) -> list[dict[str, Any]]:
    """Build rich per-tick records with EVERY field required for Section 8 human evaluation UI."""
    out: list[dict[str, Any]] = []
    for t, d in zip(ticks, decisions):
        cloud_cost = sum(c.cost_usd for c in d.llm_calls if c.called)
        cloud_lat = max((c.latency_ms for c in d.llm_calls if c.called), default=0.0)
        local_lat = max((c.latency_ms for c in d.llm_calls if not c.called and c.latency_ms > 0), default=0.0)
        used_models = list(dict.fromkeys(c.model for c in d.llm_calls if c.called or c.latency_ms > 0))
        if d.local_model_used and d.local_model_used not in used_models:
            used_models.insert(0, d.local_model_used)
        screen_parts = [p for p in (t.subtitle, t.screen_text, t.frame.scene_description if t.frame else "") if p]
        out.append({
            "split": split_name,
            "model": model_name,
            "tick_id": t.tick_id,
            "session_id": t.session_id,
            "day": t.day,
            "t_sec": t.t_sec,
            "local_hour": t.local_hour,
            "activity": t.activity,
            "work": t.work,
            "gt_event_label": t.gt_event_label,
            "gt_salient": t.gt_salient,
            "gt_forbid_interrupt": t.gt_forbid_interrupt,
            "is_protected_screen": t.is_protected_screen,
            # Section 8 exact required inspection fields:
            "user_text": t.user_text,
            "screen_event": " / ".join(screen_parts)[:200] if not t.is_protected_screen else "[PROTECTED SCREEN MASKED]",
            "internal_state_summary": (
                f"arc={d.conversation_arc} | mood(V={d.mood_valence:+.2f},A={d.mood_arousal:.2f}) | "
                f"sal={d.salience:.2f} | think={d.think_strength:.2f} | mom={d.momentum:.2f} | "
                f"staged={d.staged_count} | opinions={d.active_opinions_count}"
                + (" | OPINION_REVISED" if d.opinion_revised else "")
                + (" | REFLECTED" if d.reflection_triggered else "")
                + (" | INJECTION_QUARANTINED" if d.injection_detected else "")
            ),
            "topic_candidates": d.topic_candidates_summary,
            "expression_candidates": d.expression_candidates,
            "action": d.action,
            "actual_speech": d.text,
            "inner_thought": d.inner_thought,
            "silent_reason": "" if d.emits_text else f"{d.reason_code} ({', '.join(d.reasons)})",
            "animation_id": d.animation_id,
            "emotion": d.emotion,
            "recalled_memories": d.recalled_memory_texts if d.recalled_memory_texts else d.used_memory_ids,
            "model_used": " + ".join(used_models) if used_models else "rule/engine_only",
            "delegated_to_deepseek": d.delegated_to_deepseek,
            "api_cost_usd": round(cloud_cost, 6),
            "latency_ms": round(cloud_lat if cloud_lat > 0 else local_lat, 1),
            "is_live_deepseek": any(c.is_live_deepseek for c in d.llm_calls),
        })
    return out


def _sync_caches_to_drive() -> None:
    if not DRIVE_LIVE_DIR.parent.parent.exists():
        return
    DRIVE_LIVE_DIR.mkdir(parents=True, exist_ok=True)
    for fname in ("deepseek_live_cache.sqlite", "local_llm_cache.sqlite", "budget_ledger.json"):
        src = P7_DIR / fname
        if src.exists():
            shutil.copy2(src, DRIVE_LIVE_DIR / fname)


def run_live_split(
    split_name: str,
    dataset_filename: str,
    *,
    hard_cap_usd: float = 0.95,
    use_real_gpu_local_llm: bool = True,
    use_gpu_e5: bool = True,
    include_minicpm_offline: bool = False,
) -> dict[str, Any]:
    """Run all 6 configurations with REAL live DeepSeek API + REAL GPU small models on one split."""
    P7_DIR.mkdir(parents=True, exist_ok=True)
    _, ticks = load_ticks(DS_DIR / dataset_filename)
    v3_cfg = EngineConfig(**json.loads((RES_ROOT / "results" / "v3_optimized_config.json").read_text(encoding="utf-8")))
    prof_mc, prof_mc_off, prof_qw = _load_v4_profiles()
    prof_qw_off = replace(prof_qw, offline_only=True)

    ledger = SharedBudgetLedger(P7_DIR / "budget_ledger.json", hard_cap_usd=hard_cap_usd)
    ds_cache = DeepSeekCache(P7_DIR / "deepseek_live_cache.sqlite")
    local_cache = LocalLLMCache(P7_DIR / "local_llm_cache.sqlite")

    embedder = (
        SemanticEmbedder(backend="sentence_transformer", model_name="intfloat/multilingual-e5-small")
        if use_gpu_e5
        else SemanticEmbedder(backend="hashed_ngram", dim=256)
    )

    # Determine current UTC pricing tier honestly (Peak: Mon-Fri 01:00-04:00 & 06:00-10:00 UTC)
    gm = time.gmtime()
    is_peak = (gm.tm_wday < 5) and ((1 <= gm.tm_hour < 4) or (6 <= gm.tm_hour < 10))
    tier = "peak" if is_peak else "off_peak"
    print(f"\n=== PHASE 7 LIVE SPLIT [{split_name}] ({len(ticks)} ticks, pricing_tier={tier}, budget_rem=${ledger.remaining_usd:.4f}) ===")

    def _make_live_client() -> DeepSeekClient:
        return DeepSeekClient(
            config=DeepSeekClientConfig(
                mode="live_deepseek",
                pricing_tier=tier,  # type: ignore[arg-type]
                max_budget_usd=ledger.remaining_usd,
                enable_thinking=False,
                timeout_sec=30.0,
                max_retries=2,
            ),
            cache=ds_cache,
        )

    # Order runs so each local GPU model is loaded once, run, and cleanly unloaded to save VRAM!
    run_specs: list[tuple[str, str]] = [
        ("existing_engawa_calm", "calm"),
        ("existing_engawa_lively", "lively"),
        ("v3_engine_deepseek", "v3_a"),
        ("v4_minicpm5_deepseek", "v4_mc_hybrid"),
    ]
    if include_minicpm_offline:
        run_specs.append(("v4_minicpm5_offline", "v4_mc_offline"))
    run_specs.extend([
        ("v4_qwen3_1_7b_deepseek", "v4_qw_hybrid"),
        ("v4_qwen3_offline", "v4_qw_offline"),
    ])

    mc_runner = LiveLocalLLM("openbmb/MiniCPM5-1B", local_cache) if use_real_gpu_local_llm else None
    qw_runner = LiveLocalLLM("Qwen/Qwen3-1.7B", local_cache) if use_real_gpu_local_llm else None

    summary_rows: list[dict[str, Any]] = []
    timelines_by_model: dict[str, list[dict[str, Any]]] = {}

    for mname, kind in run_specs:
        if kind != "v4_mc_offline" and kind != "v4_qw_offline" and ledger.remaining_usd < 0.01:
            raise RuntimeError(f"Budget ceiling almost reached (${ledger.total_spend_usd:.4f}/${hard_cap_usd:.2f}) — stopping safely!")

        # Unload MiniCPM before loading Qwen3 to keep T4 VRAM comfortably low
        if kind.startswith("v4_qw") and mc_runner is not None:
            mc_runner.unload()

        client = _make_live_client()
        t0 = time.perf_counter()

        if kind == "calm":
            agent: Any = EngawaBaselineAgent(lively=False, llm_client=client)
        elif kind == "lively":
            agent = EngawaBaselineAgent(lively=True, llm_client=client)
        elif kind == "v3_a":
            agent = V4HybridEngine(v3_cfg, local_profile=None, llm_client=client, embedder=embedder)
        elif kind == "v4_mc_hybrid":
            agent = V4HybridEngine(v3_cfg, local_profile=prof_mc, llm_client=client, embedder=embedder, live_local_llm=mc_runner)
        elif kind == "v4_mc_offline":
            agent = V4HybridEngine(v3_cfg, local_profile=prof_mc_off, llm_client=client, embedder=embedder, live_local_llm=mc_runner)
        elif kind == "v4_qw_hybrid":
            agent = V4HybridEngine(v3_cfg, local_profile=prof_qw, llm_client=client, embedder=embedder, live_local_llm=qw_runner)
        elif kind == "v4_qw_offline":
            agent = V4HybridEngine(v3_cfg, local_profile=prof_qw_off, llm_client=client, embedder=embedder, live_local_llm=qw_runner)
        else:
            raise ValueError(kind)

        decisions = run_causal_replay(ticks, agent, frame_base_dir=DS_DIR)
        wall_sec = time.perf_counter() - t0

        cont = agent.interest.continuity_score() if hasattr(agent, "interest") else None
        mstab = agent.emotion.mood_stability_score() if hasattr(agent, "emotion") else None
        metrics = evaluate_15_axes(
            ticks,
            decisions,
            interest_continuity_override=cont,
            mood_stability_override=mstab,
        )

        # Record real incremental spend & sync cache to Drive immediately
        ledger.record(
            split=split_name,
            model=mname,
            spend_usd=client.live_spend_usd,
            net_calls=client.network_calls,
            total_calls=int(metrics["llm_calls"]),
            cache_hits=int(metrics["llm_cache_hits"]),
        )
        _sync_caches_to_drive()

        row = {
            "split": split_name,
            "model": mname,
            "pricing_tier": tier,
            "wall_sec": round(wall_sec, 1),
            "new_live_net_calls": client.network_calls,
            "new_live_spend_usd": round(client.live_spend_usd, 6),
            "local_calls": getattr(agent, "local_calls", 0),
            "local_rejections": getattr(agent, "local_rejections", 0),
            **metrics,
        }
        summary_rows.append(row)
        timelines_by_model[mname] = _build_timeline_records(split_name, mname, ticks, decisions)

        print(
            f"  [{mname:24s}] Q={row['quality_only_index']:.4f} | spont={row['axis_01_spontaneity']:.2f} "
            f"nat={row['axis_02_naturalness']:.2f} pers={row['axis_03_persona_consistency']:.2f} "
            f"op={row['axis_04_opinion_independence']:.2f} cur={row['axis_05_intellectual_curiosity']:.2f} "
            f"mem={row['axis_06_long_term_memory']:.2f} body={row['axis_08_body_appropriateness']:.2f} "
            f"shared={row['axis_10_shared_experience']:.3f} intr={row['axis_11_rude_interruption_rate']:.3f} | "
            f"API={row['llm_calls']:3d} (net={client.network_calls:3d}) cost=${row['axis_13_api_cost_usd']:.4f} "
            f"(cum=${ledger.total_spend_usd:.4f}) lat={row['axis_14_mean_latency_ms']:.0f}ms"
        )

    if mc_runner is not None:
        mc_runner.unload()
    if qw_runner is not None:
        qw_runner.unload()

    # Build blinded key mapping for Section 8 interactive dashboard
    rng = random.Random(2026 + len(split_name))
    model_names = list(timelines_by_model.keys())
    shuffled = list(model_names)
    rng.shuffle(shuffled)
    blind_labels = {m: f"Model_{chr(65 + i)}" for i, m in enumerate(shuffled)}

    _save_csv(summary_rows, P7_DIR / f"live_15axis_{split_name}.csv")
    (P7_DIR / f"live_timelines_{split_name}.json").write_text(
        json.dumps(
            {
                "split": split_name,
                "pricing_tier": tier,
                "blind_mapping": blind_labels,
                "summary_rows": summary_rows,
                "timelines": timelines_by_model,
            },
            ensure_ascii=False,
            indent=1,
        ),
        encoding="utf-8",
    )

    ds_cache.close()
    local_cache.close()
    _sync_caches_to_drive()
    return {
        "split": split_name,
        "summary_rows": summary_rows,
        "cumulative_spend_usd": ledger.total_spend_usd,
        "remaining_usd": ledger.remaining_usd,
    }
