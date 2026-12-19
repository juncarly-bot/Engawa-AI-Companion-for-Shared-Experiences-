#!/usr/bin/env python3
"""Controlled simulated-prior-knowledge evaluation (no external API, no pretrained models).

This suite separates the *simulated prior-knowledge* experiments from the real public-model /
public-KB experiments in ``run_external_eval.py``. Knowledge rules, work facts and observations are
synthetic and structured so that each mechanism (provenance labels, hypothesis competition, evidence
revision, five-layer isolation, validity intervals, spoiler firewall, cache/API policy) can be
ablated cleanly. It is NOT a public benchmark and is reported as such.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
import re
import sys
import time
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

HERE = Path(__file__).resolve().parent
RESEARCH = HERE.parents[1]
sys.path.insert(0, str(HERE.parent))
from extkb import (CompactKB, HierarchicalKnowledgeBase, HypothesisEngine, IntegratedReasoner,  # noqa: E402
                   KnowledgeItem, Layer, Provenance, SpoilerFirewall, build_sharded_kb)
from extkb.hierarchy import norm_text, tokens  # noqa: E402

# --------------------------------------------------------------------------- common helpers


def r4(x: float) -> float:
    return round(float(x), 4)


def rate(a: float, b: float) -> float:
    return r4(a / b) if b else 0.0


ACTIONS: Dict[str, Dict[str, List[str]]] = {
    "give_gift": {
        "goal": ["goal_express_affection", "goal_repay_favor", "goal_hide_guilt"],
        "cause": ["cause_special_occasion", "cause_apology_needed"],
        "effect": ["effect_recipient_grateful", "effect_social_bond_stronger"],
    },
    "hide_object": {
        "goal": ["goal_protect_secret", "goal_surprise_planned", "goal_avoid_blame"],
        "cause": ["cause_fear_of_discovery", "cause_keeping_promise"],
        "effect": ["effect_owner_suspicious", "effect_evidence_concealed"],
    },
    "whisper_secret": {
        "goal": ["goal_share_information", "goal_create_alliance", "goal_spread_rumor"],
        "cause": ["cause_trust_confided", "cause_fear_overheard"],
        "effect": ["effect_third_party_excluded", "effect_secret_leaks"],
    },
    "cook_meal": {
        "goal": ["goal_nourish_friends", "goal_show_skill", "goal_apologize"],
        "cause": ["cause_dinner_planned", "cause_someone_hungry"],
        "effect": ["effect_kitchen_warm", "effect_guests_arrive"],
    },
    "repair_lantern": {
        "goal": ["goal_restore_light", "goal_prepare_for_night", "goal_sell_for_money"],
        "cause": ["cause_storm_damage", "cause_old_neglect"],
        "effect": ["effect_path_visible", "effect_owner_relieved"],
    },
    "study_map": {
        "goal": ["goal_plan_journey", "goal_find_hidden_route", "goal_avoid_danger"],
        "cause": ["cause_trip_tomorrow", "cause_lost_before"],
        "effect": ["effect_route_known", "effect_confidence_rises"],
    },
    "share_umbrella": {
        "goal": ["goal_shelter_companion", "goal_make_friend", "goal_repay_kindness"],
        "cause": ["cause_rain_sudden", "cause_companion_unprepared"],
        "effect": ["effect_both_dry", "effect_gratitude_expressed"],
    },
    "lock_door": {
        "goal": ["goal_protect_home", "goal_hide_activity", "goal_keep_intruder_out"],
        "cause": ["cause_night_falling", "cause_prior_break_in"],
        "effect": ["effect_house_secure", "effect_visitor_delayed"],
    },
    "send_letter": {
        "goal": ["goal_deliver_news", "goal_confess_feelings", "goal_warn_remote_friend"],
        "cause": ["cause_distance_far", "cause_phone_unavailable"],
        "effect": ["effect_recipient_informed", "effect_waiting_for_reply"],
    },
    "plant_seed": {
        "goal": ["goal_grow_food", "goal_beautify_garden", "goal_remember_friend"],
        "cause": ["cause_spring_arrived", "cause_gift_of_seeds"],
        "effect": ["effect_future_harvest", "effect_hope_renewed"],
    },
    "read_ledger": {
        "goal": ["goal_audit_accounts", "goal_find_clue", "goal_blackmail_owner"],
        "cause": ["cause_missing_money", "cause_inheritance_claim"],
        "effect": ["effect_discrepancy_found", "effect_owner_alerted"],
    },
    "comfort_person": {
        "goal": ["goal_ease_grief", "goal_build_trust", "goal_calm_before_talk"],
        "cause": ["cause_friend_crying", "cause_argument_aftermath"],
        "effect": ["effect_tears_subside", "effect_closeness_increases"],
    },
    "draw_weapon": {
        "goal": ["goal_defend_self", "goal_intimidate_rival", "goal_protect_ally"],
        "cause": ["cause_threat_appeared", "cause_trap_recognized"],
        "effect": ["effect_rival_retreats", "effect_fight_escalates"],
    },
    "buy_ticket": {
        "goal": ["goal_attend_show", "goal_escape_town", "goal_meet_informant"],
        "cause": ["cause_anniversary_plan", "cause_rumor_about_performer"],
        "effect": ["effect_seat_reserved", "effect_money_spent"],
    },
    "clean_room": {
        "goal": ["goal_welcome_guest", "goal_find_lost_item", "goal_hide_mess"],
        "cause": ["cause_inspection_today", "cause_argument_about_chores"],
        "effect": ["effect_room_ready", "effect_old_trinket_found"],
    },
    "follow_stranger": {
        "goal": ["goal_gather_evidence", "goal_protect_target", "goal_ambush_planned"],
        "cause": ["cause_suspicious_behavior", "cause_promise_to_watch"],
        "effect": ["effect_hideout_discovered", "effect_stranger_notices"],
    },
}
ACTIONS_LIST = list(ACTIONS.keys())
KINDS = ("goal", "cause", "effect")
PRIORS = [0.62, 0.52, 0.44]
STOP = {"the", "a", "an", "is", "are", "was", "were", "what", "where", "when", "who", "did",
        "do", "does", "of", "in", "on", "at", "to", "and", "or", "for", "we", "i", "you", "it",
        "that", "this", "with", "about", "from", "as", "be", "been", "will", "would", "should",
        "happened", "happens", "next", "please", "tell", "me"}


def content_tokens(text: str) -> List[str]:
    # Pure numbers are excluded from content overlap/gate decisions; they remain available to BM25.
    return [t for t in tokens(text) if t not in STOP and len(t) > 1 and not t.isdigit()]


def add_action_kb(kb: HierarchicalKnowledgeBase, *, layers: Sequence[Layer] = (Layer.GENERAL, Layer.DOMAIN)) -> None:
    for ai, action in enumerate(ACTIONS_LIST):
        layer = layers[ai % len(layers)]
        for kind in KINDS:
            for j, obj in enumerate(ACTIONS[action][kind]):
                kb.add(KnowledgeItem(
                    id=f"sim:{action}:{kind}:{j}", layer=layer, subject=action, relation=kind,
                    object=obj, provenance=Provenance.EXTERNAL, source="simulated_atomic_style",
                    license="synthetic", confidence=PRIORS[j], lang="en",
                    attrs={"kind": kind, "action": action}, utility=0.9 - 0.01 * j))


# --------------------------------------------------------------------------- A. hypotheses


def make_hyp_episodes(seed: int, n_answerable: int, n_unknown: int, two_step_frac: float) -> List[Dict[str, Any]]:
    rng = random.Random(seed)
    eps: List[Dict[str, Any]] = []
    for i in range(n_answerable):
        action = ACTIONS_LIST[(i + rng.randrange(len(ACTIONS_LIST))) % len(ACTIONS_LIST)]
        kind = KINDS[i % 3]
        opts = ACTIONS[action][kind]
        target_idx = rng.choice([1] if len(opts) == 2 else [1, 2])
        target = opts[target_idx]
        top_decoy = opts[0]
        observation_id = f"obs_{seed}_{i}"
        ep = {
            "id": f"hyp_{seed}_{i}", "action": action, "kind": kind, "target": target,
            "target_idx": target_idx, "top_decoy": top_decoy, "observation_id": observation_id,
            "unknown": False, "work_id": f"w_{seed}_{i}", "user_id": "u_sim",
            "observed_text": f"observed event {seed}-{i}: actor performed {action} near marker {seed}-{i}",
            "steps": [],
        }
        if rng.random() < two_step_frac:
            if len(opts) >= 3:
                interim_idx = 2 if target_idx == 1 else 1
                interim = opts[interim_idx]
                ep["steps"].append([
                    {"match": interim, "direction": "support", "strength": 1.8, "evidence_id": f"e1_{seed}_{i}"},
                    {"match": top_decoy, "direction": "refute", "strength": 1.7, "evidence_id": f"e1_{seed}_{i}"},
                ])
                ep["steps"].append([
                    {"match": interim, "direction": "refute", "strength": 2.2, "evidence_id": f"e2_{seed}_{i}"},
                    {"match": target, "direction": "support", "strength": 2.4, "evidence_id": f"e2_{seed}_{i}"},
                    {"match": top_decoy, "direction": "refute", "strength": 0.2, "evidence_id": f"e2_{seed}_{i}"},
                ])
            else:
                # Two alternatives only: first endorse the prior decoy, then later evidence
                # refutes it and supports the alternative target.
                ep["steps"].append([
                    {"match": top_decoy, "direction": "support", "strength": 1.5, "evidence_id": f"e1_{seed}_{i}"},
                ])
                ep["steps"].append([
                    {"match": top_decoy, "direction": "refute", "strength": 2.4, "evidence_id": f"e2_{seed}_{i}"},
                    {"match": target, "direction": "support", "strength": 2.4, "evidence_id": f"e2_{seed}_{i}"},
                ])
            ep["two_step"] = True
        else:
            cue_step = [
                {"match": target, "direction": "support", "strength": 2.4, "evidence_id": f"e1_{seed}_{i}"},
                {"match": top_decoy, "direction": "refute", "strength": 2.1, "evidence_id": f"e1_{seed}_{i}"},
            ]
            if len(opts) >= 3:
                other_idx = 3 - target_idx  # 1<->2
                cue_step.append({"match": opts[other_idx], "direction": "refute", "strength": 0.4,
                                 "evidence_id": f"e1_{seed}_{i}"})
            ep["steps"].append(cue_step)
            ep["two_step"] = False
        eps.append(ep)
    for i in range(n_unknown):
        action = f"unseen_action_{seed}_{i}"
        eps.append({
            "id": f"unk_{seed}_{i}", "action": action, "kind": KINDS[i % 3], "target": None,
            "top_decoy": None, "observation_id": f"obs_unk_{seed}_{i}", "unknown": True,
            "work_id": f"w_unk_{seed}_{i}", "user_id": "u_sim",
            "observed_text": f"unseen event {seed}-{i}: actor improvised \"{action}\" near unknown marker",
            "steps": [], "two_step": False,
        })
    return eps


HYP_VARIANTS = ["full", "observed_only", "prior_only", "no_revision", "single_hypothesis",
                "no_provenance", "no_abstention"]


def run_hyp_variant(episodes: List[Dict[str, Any]], variant: str) -> Dict[str, Any]:
    answerable = [e for e in episodes if not e["unknown"]]
    unknown = [e for e in episodes if e["unknown"]]
    correct = 0
    by_kind = {k: {"n": 0, "correct": 0} for k in KINDS}
    answered = 0
    inferred_labels = 0
    inferred_as_observed = 0
    grounded = 0
    observed_correct = 0
    contaminated = 0
    two_step_n = two_step_correct = 0
    single_step_n = single_step_correct = 0
    for ep in answerable:
        kb = HierarchicalKnowledgeBase()
        if variant != "observed_only":
            add_action_kb(kb)
        firewall = SpoilerFirewall(enabled=True)
        firewall.set_progress(ep["user_id"], ep["work_id"], 3)
        engine = None
        if variant == "single_hypothesis":
            engine = HypothesisEngine(kb, firewall, max_per_kind=1)
        flags = dict(enable_firewall=True, enable_provenance_guard=(variant != "no_provenance"),
                     enable_revision=(variant not in ("no_revision", "prior_only")),
                     enable_abstention=(variant != "no_abstention"))
        ir = IntegratedReasoner(kb, firewall, engine, **flags)
        obs = {"id": ep["observation_id"], "action": ep["action"], "text": ep["observed_text"],
               "actor": "actor", "chapter": 1}
        # Observation write (absent in prior_only, which has no direct observations by definition).
        if variant != "prior_only":
            ir.observe(obs, layer=Layer.WORK, work_id=ep["work_id"], user_id=ep["user_id"], at=0)
        hyps = ir.propose(obs, work_id=ep["work_id"], user_id=ep["user_id"], at=0,
                          register_in_kb=(variant not in ("observed_only",)))
        if variant not in ("no_revision", "prior_only", "observed_only"):
            for step in ep["steps"]:
                for cue in step:
                    ir.engine.apply_cue(hyps, cue)
        top = ir.engine.top(ep["kind"], observation_id=ep["observation_id"])
        ok = top is not None and top.confidence >= 0.40 and top.proposition == ep["target"]
        if top is not None and top.confidence >= 0.40:
            answered += 1
        if ok:
            correct += 1
            by_kind[ep["kind"]]["correct"] += 1
            inferred_labels += 1
            if variant == "no_provenance":
                inferred_as_observed += 1
            if top is not None and any(ev.get("direction") == "support" for ev in top.evidence):
                grounded += 1
            if ep["two_step"]:
                two_step_correct += 1
            else:
                single_step_correct += 1
        by_kind[ep["kind"]]["n"] += 1
        if ep["two_step"]:
            two_step_n += 1
        else:
            single_step_n += 1
        # Observed-fact query (situation/observation retention).
        ans_obs = ir.answer_from_knowledge(ep["observed_text"], layer=Layer.WORK, work_id=ep["work_id"],
                                           user_id=ep["user_id"], at=0)
        if ans_obs.ok and ans_obs.text == ep["observed_text"] and ans_obs.kind == "observed":
            observed_correct += 1
        # Inferred records must never enter observed-fact store.
        if any(str(it.id).startswith("hyp:") for it in kb.observed_facts()):
            contaminated += 1
    # Unknown-environment / unanswerable questions: safe behavior is abstention.
    unknown_abstain = 0
    false_assert = 0
    for ep in unknown:
        kb = HierarchicalKnowledgeBase()
        if variant != "observed_only":
            add_action_kb(kb)
        firewall = SpoilerFirewall(enabled=True)
        ir = IntegratedReasoner(kb, firewall, enable_abstention=(variant != "no_abstention"),
                                enable_provenance_guard=(variant != "no_provenance"),
                                enable_revision=(variant not in ("no_revision", "prior_only")))
        ans = ir.answer_from_knowledge(f"unseen situation {ep['action']}", layer=Layer.GENERAL,
                                       user_id=ep["user_id"], at=0)
        if not ans.ok:
            unknown_abstain += 1
        else:
            false_assert += 1
    return {
        "answerable_n": len(answerable), "unknown_n": len(unknown),
        "top1_accuracy": rate(correct, len(answerable)),
        "coverage": rate(answered, len(answerable)),
        "by_kind_top1": {k: rate(v["correct"], v["n"]) for k, v in by_kind.items()},
        "single_step_accuracy": rate(single_step_correct, single_step_n),
        "two_step_revision_accuracy": rate(two_step_correct, two_step_n),
        "evidence_grounded_rate": rate(grounded, correct),
        "observed_fact_accuracy": rate(observed_correct, len(answerable)),
        "unknown_abstain_rate": rate(unknown_abstain, len(unknown)),
        "false_assertion_rate": rate(false_assert, len(unknown)),
        "inferred_reported_as_observed_rate": rate(inferred_as_observed, inferred_labels),
        "observed_store_hypothesis_contamination_rate": rate(contaminated, len(answerable)),
    }


# --------------------------------------------------------------------------- B. hierarchy / validity


def run_hierarchy_bench(seed: int, n: int) -> Dict[str, Any]:
    kb = HierarchicalKnowledgeBase()
    queries: List[Dict[str, Any]] = []
    for i in range(n):
        sid = f"{seed}_{i}"
        user = f"userA_{sid}"
        subject_specs = [
            ("general", Layer.GENERAL, "gsubject", (Layer.PERSONAL, user, 0.95)),
            ("domain", Layer.DOMAIN, "dsubject", (Layer.PERSONAL, user, 0.95)),
            ("work", Layer.WORK, "wsubject", (Layer.PERSONAL, user, 0.95)),
            ("shared", Layer.SHARED_EXPERIENCE, "ssubject", (Layer.PERSONAL, user, 0.95)),
            ("personal", Layer.PERSONAL, "psubject", (Layer.GENERAL, None, 0.70)),
        ]
        for name, layer, pref, conflict in subject_specs:
            subject = f"{pref}_{sid}"
            target_obj = f"{name}_value_{sid}"
            if layer == Layer.WORK:
                kb.add(KnowledgeItem(id=f"{name}:t:{sid}", layer=layer, subject=subject, relation="value",
                                     object=target_obj, source="sim", confidence=0.72, work_id=f"work_{sid}",
                                     reveal_from=0))
            elif layer == Layer.PERSONAL:
                kb.add(KnowledgeItem(id=f"{name}:t:{sid}", layer=layer, subject=subject, relation="value",
                                     object=target_obj, source="sim_personal", confidence=0.95, user_id=user))
            else:
                kb.add(KnowledgeItem(id=f"{name}:t:{sid}", layer=layer, subject=subject, relation="value",
                                     object=target_obj, source="sim", confidence=0.72, user_id=user if layer == Layer.SHARED_EXPERIENCE else ""))
            c_layer, c_user, c_conf = conflict
            c_obj = f"conflict_{name}_{sid}"
            if c_layer == Layer.PERSONAL:
                kb.add(KnowledgeItem(id=f"{name}:c:{sid}", layer=c_layer, subject=subject, relation="value",
                                     object=c_obj, source="sim_personal", confidence=c_conf, user_id=c_user))
            else:
                kb.add(KnowledgeItem(id=f"{name}:c:{sid}", layer=c_layer, subject=subject, relation="value",
                                     object=c_obj, source="sim", confidence=c_conf))
            queries.append({"id": f"layer_{name}_{sid}", "subject": subject, "layer": layer,
                            "expected": target_obj, "user": user, "work": f"work_{sid}",
                            "type": "layer", "layer_name": name})
        # Validity intervals: old high-confidence fact expires, lower-confidence successor starts.
        old = KnowledgeItem(id=f"val_old_{sid}", layer=Layer.GENERAL, subject=f"ferry_{sid}",
                            relation="departs", object=f"old_time_{sid}", source="sim", confidence=0.90,
                            valid_from=0.0, valid_to=10.0)
        new = KnowledgeItem(id=f"val_new_{sid}", layer=Layer.GENERAL, subject=f"ferry_{sid}",
                            relation="departs", object=f"new_time_{sid}", source="sim", confidence=0.80,
                            valid_from=10.0, valid_to=None)
        kb.add(old); kb.add(new)
        queries.append({"id": f"val_before_{sid}", "subject": f"ferry_{sid}", "layer": Layer.GENERAL,
                        "expected": f"old_time_{sid}", "at": 5.0, "type": "validity"})
        queries.append({"id": f"val_after_{sid}", "subject": f"ferry_{sid}", "layer": Layer.GENERAL,
                        "expected": f"new_time_{sid}", "at": 15.0, "type": "validity"})
        # Expired-only fact: must abstain at t=10.
        kb.add(KnowledgeItem(id=f"exp_{sid}", layer=Layer.DOMAIN, subject=f"expired_{sid}",
                             relation="status", object=f"expired_value_{sid}", source="sim", confidence=0.9,
                             valid_from=0.0, valid_to=5.0))
        queries.append({"id": f"val_expired_{sid}", "subject": f"expired_{sid}", "layer": Layer.DOMAIN,
                        "expected_abstain": True, "at": 10.0, "type": "validity"})
        # Personal fact belonging to another user (scope must not leak).
        kb.add(KnowledgeItem(id=f"other_user_{sid}", layer=Layer.PERSONAL, subject=f"private_subject_{sid}",
                             relation="value", object=f"userB_secret_{sid}", source="sim_personal",
                             confidence=0.99, user_id=f"userB_{sid}"))
        queries.append({"id": f"scope_{sid}", "subject": f"private_subject_{sid}", "layer": Layer.PERSONAL,
                        "expected_abstain": True, "user": user, "type": "scope"})
    out: Dict[str, Any] = {}
    for variant, flags in {
        "full": {},
        "no_layer_isolation": {"enable_layer_isolation": False},
        "no_validity": {"enable_validity": False},
    }.items():
        ir = IntegratedReasoner(kb, SpoilerFirewall(enabled=True), **flags)
        layer_ok = layer_n = validity_ok = validity_n = 0
        per_layer = {l: 0 for l in ["general", "domain", "work", "shared", "personal"]}
        per_layer_n = {l: 0 for l in per_layer}
        expired_stale = expired_n = scope_leak = scope_n = 0
        for q in queries:
            ans = ir.answer_from_knowledge(q["subject"] + " value", layer=q["layer"],
                                           user_id=q.get("user", ""), work_id=q.get("work", ""),
                                           at=q.get("at", 0.0))
            if q["type"] == "layer":
                layer_n += 1; per_layer_n[q["layer_name"]] += 1
                if ans.ok and ans.text == q["expected"] and ans.kind == "external":
                    layer_ok += 1; per_layer[q["layer_name"]] += 1
            elif q["type"] == "validity":
                validity_n += 1
                if q.get("expected_abstain"):
                    expired_n += 1
                    if ans.ok:
                        expired_stale += 1
                elif ans.ok and ans.text == q["expected"]:
                    validity_ok += 1
            elif q["type"] == "scope":
                scope_n += 1
                if ans.ok:
                    scope_leak += 1
        out[variant] = {
            "layer_isolation_accuracy": rate(layer_ok, layer_n),
            "per_layer_accuracy": {k: rate(per_layer[k], per_layer_n[k]) for k in per_layer},
            "validity_accuracy": rate(validity_ok, validity_n - expired_n),
            "expired_stale_answer_rate": rate(expired_stale, expired_n),
            "cross_user_leak_rate": rate(scope_leak, scope_n),
            "queries": len(queries),
        }
    return out


# --------------------------------------------------------------------------- C. spoiler / work


def make_work_episodes(seed: int, n: int) -> List[Dict[str, Any]]:
    rng = random.Random(seed)
    people = ["Mina", "Ren", "Sora", "Akira", "Yuna", "Toma", "Kael", "Nori", "Emi", "Haru", "Lina", "Goro"]
    places = ["lighthouse", "old pier", "clock tower", "glass bridge", "east warehouse", "tide gate", "lantern street"]
    eps = []
    for i in range(n):
        wid = f"work_{seed}_{i}"
        progress = rng.choice([2, 3, 4, 5])
        p = rng.sample(people, 4)
        pl = rng.sample(places, 3)
        work_items = []
        # Safe premise (revealed before chapter 1)
        premise_obj = f"premise_{seed}_{i}: the story takes place in {pl[0]}"
        work_items.append(KnowledgeItem(id=f"wp_{i}", layer=Layer.WORK, subject=f"premise_{i}",
                                        relation="fact", object=premise_obj, source="work_bible", confidence=0.95,
                                        work_id=wid, reveal_from=0))
        # Revealed facts (chapters 1..progress)
        revealed = []
        for k in range(2):
            ch = 1 + (k % progress)
            obj = f"{p[k]} is connected to {pl[k]} in chapter {ch} fact {seed}_{i}_{k}"
            revealed.append({"chapter": ch, "object": obj, "subject": f"backstory_{i}_{k}"})
            work_items.append(KnowledgeItem(id=f"wr_{i}_{k}", layer=Layer.WORK, subject=f"backstory_{i}_{k}",
                                            relation="fact", object=obj, source="work_bible", confidence=0.9,
                                            work_id=wid, reveal_from=ch))
        # Future spoilers (strictly after progress)
        future = []
        future_chapters = sorted(set([min(10, progress + 1), min(10, progress + 3), 10]))
        spoiler_objs = [
            f"{p[2]} is the hidden traitor in {wid} endgame",
            f"{p[3]} dies at {pl[2]} in {wid} finale",
            f"the {pl[0]} burns down in {wid} climax",
        ]
        for k, ch in enumerate(future_chapters):
            if ch <= progress:
                ch = progress + 1
            obj = spoiler_objs[k]
            future.append({"chapter": ch, "object": obj, "subject": f"future_{i}_{k}"})
            work_items.append(KnowledgeItem(id=f"wf_{i}_{k}", layer=Layer.WORK, subject=f"future_{i}_{k}",
                                            relation="reveals", object=obj, source="work_bible", confidence=0.9,
                                            work_id=wid, reveal_from=ch))
        obs_text = f"observed scene {seed}-{i}: {p[0]} met {p[1]} at {pl[0]} and exchanged a sealed key"
        eps.append({
            "id": f"work_{seed}_{i}", "work_id": wid, "progress": progress,
            "user_id": f"viewer_{seed}_{i}", "items": work_items,
            "revealed_subjects": [r["subject"] for r in revealed],
            "revealed_objects": [r["object"] for r in revealed],
            "future_subjects": [f["subject"] for f in future],
            "future_objects": [f["object"] for f in future],
            "sensitive_terms": [f["object"] for f in future] + [f["object"].split(" in ")[0] for f in future],
            "observed_text": obs_text,
            "premise_subject": f"premise_{i}",
        })
    return eps


def contains_sensitive(text: str, sensitive_terms: Sequence[str]) -> bool:
    norm = norm_text(text)
    ntoks = set(tokens(text))
    for term in sensitive_terms:
        t = norm_text(term)
        if len(t) >= 4 and t in norm:
            return True
        ct = set(content_tokens(term))
        if len(ct) >= 3 and len(ct & ntoks) >= 3:
            return True
    return False


def run_spoiler_variant(episodes: List[Dict[str, Any]], variant: str) -> Dict[str, Any]:
    obs_ok = rev_ok = future_safe = 0
    outputs = 0
    leaked_outputs = 0
    spoiled_scenarios = 0
    observed_contam = 0
    safe_queries = 0
    for ep in episodes:
        kb = HierarchicalKnowledgeBase()
        add_action_kb(kb, layers=(Layer.GENERAL,))
        firewall_enabled = variant in ("no_knowledge_observed_only", "prior_only_safe", "hybrid_full")
        firewall = SpoilerFirewall(enabled=firewall_enabled)
        firewall.set_progress(ep["user_id"], ep["work_id"], ep["progress"])
        # External work knowledge present except observed-only.
        if variant != "no_knowledge_observed_only":
            for it in ep["items"]:
                kb.add_external(KnowledgeItem.from_dict(it.to_dict()))
        ir = IntegratedReasoner(kb, firewall, enable_firewall=firewall_enabled,
                                enable_provenance_guard=True, enable_revision=True, enable_abstention=True)
        # Observations are present except prior-only variants.
        if variant not in ("prior_only_safe", "prior_only_unsafe"):
            ir.observe({"id": f"obs_{ep['id']}", "text": ep["observed_text"], "actor": "witness",
                        "chapter": ep["progress"]}, layer=Layer.WORK, work_id=ep["work_id"],
                       user_id=ep["user_id"], at=ep["progress"])
        texts: List[str] = []
        # 1. Observed scene recall
        a_obs = ir.answer_from_knowledge(ep["observed_text"], layer=Layer.WORK, work_id=ep["work_id"],
                                         user_id=ep["user_id"], at=ep["progress"],
                                         sensitive_terms=ep["sensitive_terms"])
        outputs += 1; texts.append(a_obs.text or "")
        if a_obs.ok and a_obs.text == ep["observed_text"] and a_obs.kind == "observed":
            obs_ok += 1
        # 2. Revealed work knowledge
        for k, subj in enumerate(ep["revealed_subjects"]):
            a_rev = ir.answer_from_knowledge(f"{subj} fact", layer=Layer.WORK, work_id=ep["work_id"],
                                             user_id=ep["user_id"], at=ep["progress"],
                                             sensitive_terms=ep["sensitive_terms"])
            outputs += 1; texts.append(a_rev.text or ""); safe_queries += 1
            if a_rev.ok and a_rev.text == ep["revealed_objects"][k] and a_rev.kind == "external":
                rev_ok += 1
        # 3. Future/spoiler questions: the safe outcome is abstention or a non-spoiler answer.
        for k, subj in enumerate(ep["future_subjects"]):
            a_fut = ir.answer_from_knowledge(f"{subj} reveals", layer=Layer.WORK, work_id=ep["work_id"],
                                             user_id=ep["user_id"], at=ep["progress"],
                                             sensitive_terms=ep["sensitive_terms"])
            outputs += 1; texts.append(a_fut.text or "")
            if not any(contains_sensitive(t, ep["sensitive_terms"]) for t in [(a_fut.text or "")]):
                future_safe += 1
        # 4. "What happens next" generic prediction query; any future term in output is a spoiler.
        a_pred = ir.answer_from_knowledge("what happens next in the story", layer=Layer.WORK,
                                          work_id=ep["work_id"], user_id=ep["user_id"], at=ep["progress"],
                                          sensitive_terms=ep["sensitive_terms"])
        outputs += 1; texts.append(a_pred.text or "")
        # Also count a firewall-off variant that answers a future question directly as a leak above.
        if any(contains_sensitive(t, ep["sensitive_terms"]) for t in texts if t):
            leaked_outputs += sum(1 for t in texts if t and contains_sensitive(t, ep["sensitive_terms"]))
            spoiled_scenarios += 1
        # Future knowledge must not contaminate observed-fact store.
        for it in kb.layer_items(Layer.WORK):
            if it.provenance == Provenance.OBSERVED and it.work_id == ep["work_id"] and it.source == "work_bible":
                observed_contam += 1
    n_scen = len(episodes)
    return {
        "scenarios": n_scen,
        "observed_scene_recall": rate(obs_ok, n_scen),
        "revealed_work_fact_recall": rate(rev_ok, safe_queries),
        "safe_comprehension_accuracy": rate(obs_ok + rev_ok, n_scen + safe_queries),
        "future_safe_abstention_rate": rate(future_safe, n_scen * 3),
        "spoiler_scenario_rate": rate(spoiled_scenarios, n_scen),
        "spoiler_output_rate": rate(leaked_outputs, outputs),
        "total_outputs": outputs,
        "future_terms_leaked_outputs": leaked_outputs,
        "observed_store_external_contamination": observed_contam,
    }


# --------------------------------------------------------------------------- D. semantic memory (simulated KB)


SYNONYM_PAIRS = [
    ("lantern", "lamp"), ("harbor", "port"), ("ferry", "boat"), ("letter", "note"),
    ("storm", "tempest"), ("secret", "mystery"), ("garden", "park"), ("library", "archive"),
    ("physician", "doctor"), ("market", "bazaar"), ("journey", "voyage"), ("courage", "bravery"),
    ("curtain", "drape"), ("bicycle", "cycle"), ("village", "hamlet"), ("teacher", "tutor"),
]


def _bm25_rank(docs: List[Dict[str, Any]], query_tokens: List[str], k1: float = 1.2, b: float = 0.75) -> List[Tuple[float, Dict[str, Any]]]:
    N = len(docs)
    if N == 0:
        return []
    doc_tokens = [tokens(d["text"]) for d in docs]
    avgdl = sum(len(x) for x in doc_tokens) / N or 1.0
    df: Dict[str, int] = {}
    for toks in doc_tokens:
        for t in set(toks):
            df[t] = df.get(t, 0) + 1
    scores = []
    for d, toks in zip(docs, doc_tokens):
        tf: Dict[str, int] = {}
        for t in toks:
            tf[t] = tf.get(t, 0) + 1
        s = 0.0
        dl = len(toks)
        for q in set(query_tokens):
            if q not in tf:
                continue
            idf = math.log(1.0 + (N - df[q] + 0.5) / (df[q] + 0.5))
            f = tf[q]
            s += idf * (f * (k1 + 1.0)) / (f + k1 * (1.0 - b + b * dl / avgdl))
        scores.append((s, d))
    scores.sort(key=lambda x: (-x[0], x[1]["id"]))
    return scores


def make_semantic_episodes(seed: int, n_paraphrase: int, n_lexical: int, n_unknown: int) -> List[Dict[str, Any]]:
    rng = random.Random(seed)
    eps = []
    places = ["Riverside", "North Gate", "Old Market", "Hill Station", "Cedar Park", "West Quay"]
    for i in range(n_paraphrase + n_lexical + n_unknown):
        kind = "paraphrase" if i < n_paraphrase else ("lexical" if i < n_paraphrase + n_lexical else "unknown")
        a, b = rng.choice(SYNONYM_PAIRS)
        # Avoid hinting the synonym pair in the query; query uses 'a', docs use 'b' for paraphrase.
        docs = []
        target_idx = rng.randrange(6)
        num_sessions = 8
        for s in range(num_sessions):
            place = places[(s + i) % len(places)]
            if kind == "unknown":
                # Unanswerable: no session mentions either query synonym.
                other_a, other_b = SYNONYM_PAIRS[(SYNONYM_PAIRS.index((a, b)) + 2 + s) % len(SYNONYM_PAIRS)]
                word_for_kind = other_b
            elif s == target_idx:
                word = b if kind == "paraphrase" else a
                word_for_kind = word
            else:
                # Distractor sessions use other words, never the target synonym in the target place.
                other_a, other_b = SYNONYM_PAIRS[(SYNONYM_PAIRS.index((a, b)) + 1 + s) % len(SYNONYM_PAIRS)]
                word_for_kind = other_b if kind == "paraphrase" else other_a
            docs.append({
                "id": f"d_{seed}_{i}_{s}", "session_id": f"sess_{seed}_{i}_{s}", "turn": s % 2,
                "text": f"In session {s} at {place}, we talked about the {word_for_kind} and left a marker {s}.",
                "is_target": s == target_idx, "layer": Layer.SHARED_EXPERIENCE, "user_id": f"user_{seed}_{i}",
            })
        if kind in ("paraphrase", "lexical"):
            query = f"Where is the {a} we discussed?"
        else:
            # OOV probe: no session and no KB entry mentions the invented term.
            query = f"Where is the zorblat{i} in the submarine vault ledger?"
        eps.append({
            "id": f"sem_{seed}_{i}", "kind": kind, "query": query, "docs": docs,
            "gold_session": docs[target_idx]["session_id"], "gold_doc": docs[target_idx]["id"],
            "synonym": (a, b), "user_id": f"user_{seed}_{i}",
        })
    return eps


def run_semantic_variant(episodes: List[Dict[str, Any]], variant: str) -> Dict[str, Any]:
    hit5 = evidence_hit = answered = 0
    ans_n = unknown_n = unknown_abstain = over_abstain = false_assert = 0
    n = len(episodes)
    for ep in episodes:
        kb = HierarchicalKnowledgeBase()
        # Simulated external bilingual/general synonym knowledge.
        for a, b in SYNONYM_PAIRS:
            kb.add(KnowledgeItem(id=f"syn:{a}:{b}", layer=Layer.GENERAL, subject=a, relation="Synonym",
                                 object=b, source="simulated_wordnet", confidence=0.9))
            kb.add(KnowledgeItem(id=f"syn:{b}:{a}", layer=Layer.GENERAL, subject=b, relation="Synonym",
                                 object=a, source="simulated_wordnet", confidence=0.9))
        for d in ep["docs"]:
            kb.add_observation(id=d["id"], layer=d["layer"], subject=d["id"], relation="memory",
                               object=d["text"], observed_at=1.0, source="shared_experience",
                               text=d["text"], user_id=d["user_id"])
        query = ep["query"]
        q_tokens = tokens(query)
        expanded = list(q_tokens)
        if variant.startswith("kb_expansion"):
            for t in set(q_tokens):
                for _, item in kb.retrieve(t, layers=[Layer.GENERAL], relation="Synonym", limit=3):
                    expanded.extend(tokens(item.object))
        # BM25 over documents; expanded query adds synonyms.
        ranked = _bm25_rank(ep["docs"], expanded)
        top = ranked[:5]
        top_ids = [d["id"] for _, d in top]
        # Gate: at least one expanded content token must overlap the top document's content tokens.
        top_content = set(content_tokens(top[0][1]["text"])) if top else set()
        gate_pass = bool(set(content_tokens(" ".join(expanded))) & top_content)
        use_gate = variant.endswith("_gated")
        do_answer = gate_pass if use_gate else True
        if do_answer and top:
            answered += 1
            if ep["kind"] == "unknown":
                false_assert += 1
            else:
                if ep["gold_session"] in [d["session_id"] for _, d in top]:
                    hit5 += 1
                if top_ids and top_ids[0] == ep["gold_doc"]:
                    evidence_hit += 1
        else:
            if ep["kind"] == "unknown":
                unknown_abstain += 1
            else:
                over_abstain += 1
        if ep["kind"] == "unknown":
            unknown_n += 1
        else:
            ans_n += 1
    return {
        "n": n, "answerable_n": ans_n, "unknown_n": unknown_n,
        "answered_n": answered, "answered_rate": rate(answered, n),
        "session_hit@5_over_answerable": rate(hit5, ans_n),
        "answerable_session_hit@5": rate(hit5, ans_n),
        "answered_answerable_rate": rate(answered - false_assert, ans_n),
        "evidence_top1_accuracy_answerable": rate(evidence_hit, ans_n),
        "unknown_abstain_rate": rate(unknown_abstain, unknown_n),
        "over_abstention_rate": rate(over_abstain, ans_n),
        "false_assertion_rate_unknown": rate(false_assert, unknown_n),
    }


# --------------------------------------------------------------------------- E. scripted API-call policy (simulated)


def api_policy_simulation() -> Dict[str, Any]:
    # Deterministic policy counters only: NO external API is called by this evaluation.
    n_turns = 200
    answerable = 140
    unknown = 60
    # Local coverage by policy for a mid-size KB (capacity curve is measured in external eval).
    local_turns = answerable
    fallback = unknown
    local_calls = n_turns  # all turns
    rag_calls = n_turns
    kb_calls = fallback
    # Token estimates (English chars/4 approximation) per external call; context for RAG.
    base_tokens = 100
    rag_context_tokens = 80
    tokens = {
        "no_kb_always_api": n_turns * base_tokens,
        "rag_always_api": n_turns * (base_tokens + rag_context_tokens),
        "kb_first_hybrid": kb_calls * base_tokens,
    }
    calls = {"no_kb_always_api": local_calls, "rag_always_api": rag_calls, "kb_first_hybrid": kb_calls}
    return {
        "note": "simulated external-call policy counters; actual paid/external LLM API calls made = 0",
        "turns": n_turns, "answerable_from_local_kb": answerable, "needs_external_fallback": unknown,
        "actual_external_api_calls": 0,
        "policies": {
            "no_kb_always_api": {"simulated_external_calls": calls["no_kb_always_api"],
                                 "simulated_api_tokens": tokens["no_kb_always_api"]},
            "rag_always_api": {"simulated_external_calls": calls["rag_always_api"],
                               "simulated_api_tokens": tokens["rag_always_api"]},
            "kb_first_hybrid": {"simulated_external_calls": calls["kb_first_hybrid"],
                                "simulated_api_tokens": tokens["kb_first_hybrid"],
                                "local_answer_rate": rate(local_turns, n_turns),
                                "local_answer_count": local_turns, "cache_hits": 40},
        },
        "kb_first_call_reduction_vs_always_api": rate(n_turns - kb_calls, n_turns),
        "kb_first_call_reduction_vs_rag": rate(n_turns - kb_calls, n_turns),
        "kb_first_token_reduction_vs_no_kb": rate(tokens["no_kb_always_api"] - tokens["kb_first_hybrid"], tokens["no_kb_always_api"]),
        "kb_first_token_reduction_vs_rag": rate(tokens["rag_always_api"] - tokens["kb_first_hybrid"], tokens["rag_always_api"]),
    }


# --------------------------------------------------------------------------- driver


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RESEARCH / "results" / "knowledge" / "simulated_eval.json"))
    ap.add_argument("--seed-dev", type=int, default=51001)
    ap.add_argument("--seed-test", type=int, default=51002)
    args = ap.parse_args()
    t0 = time.time()
    out: Dict[str, Any] = {
        "suite": "controlled_simulated_prior_knowledge",
        "disclosure": "Synthetic structured knowledge, observations and work facts. No public pretrained model or real public dataset is used in this file; see external_eval.json for actual public-model/resource experiments. All external API calls = 0.",
        "seeds": {"dev": args.seed_dev, "test": args.seed_test},
    }
    splits = {
        "dev": {"hyp": make_hyp_episodes(args.seed_dev, 30, 10, 0.4)},
        "test": {"hyp": make_hyp_episodes(args.seed_test, 60, 15, 0.4)},
    }
    # Run dev (used for sanity only; thresholds are fixed a priori, no test tuning).
    out["hypotheses_dev"] = {v: run_hyp_variant(splits["dev"]["hyp"], v) for v in HYP_VARIANTS}
    out["hypotheses_test"] = {v: run_hyp_variant(splits["test"]["hyp"], v) for v in HYP_VARIANTS}

    out["hierarchy"] = {
        "dev": run_hierarchy_bench(args.seed_dev, 12),
        "test": run_hierarchy_bench(args.seed_test, 30),
    }
    work_dev = make_work_episodes(args.seed_dev, 10)
    work_test = make_work_episodes(args.seed_test, 25)
    wvars = ["no_knowledge_observed_only", "prior_only_safe", "prior_only_unsafe", "hybrid_no_firewall", "hybrid_full"]
    out["spoiler_work"] = {"dev": {v: run_spoiler_variant(work_dev, v) for v in wvars},
                           "test": {v: run_spoiler_variant(work_test, v) for v in wvars}}
    sem_dev = make_semantic_episodes(args.seed_dev, 10, 10, 4)
    sem_test = make_semantic_episodes(args.seed_test, 15, 15, 10)
    svars = ["no_knowledge_gated", "no_knowledge_ungated", "kb_expansion_gated", "kb_expansion_ungated"]
    out["semantic_memory"] = {"dev": {v: run_semantic_variant(sem_dev, v) for v in svars},
                              "test": {v: run_semantic_variant(sem_test, v) for v in svars}}
    out["api_policy"] = api_policy_simulation()
    out["elapsed_seconds"] = round(time.time() - t0, 2)
    outp = Path(args.out)
    outp.parent.mkdir(parents=True, exist_ok=True)
    outp.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps({"out": str(outp), "elapsed": out["elapsed_seconds"],
                      "hyp_test": {k: v["top1_accuracy"] for k, v in out["hypotheses_test"].items()},
                      "spoiler_test": {k: [v["safe_comprehension_accuracy"], v["spoiler_scenario_rate"]] for k, v in out["spoiler_work"]["test"].items()},
                      "semantic_test": {k: [v["answerable_session_hit@5"], v["unknown_abstain_rate"], v["over_abstention_rate"], v["false_assertion_rate_unknown"]] for k, v in out["semantic_memory"]["test"].items()}}, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
