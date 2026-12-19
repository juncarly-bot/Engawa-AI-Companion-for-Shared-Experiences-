"""Generate raw multimodal observation suites (dev/test) with gold structured events and QA.

Synthetic data: modalities subtitle/ASR/OCR/text, pronouns, speaker turns, state updates,
correlations without causation, explicit causal claims, predictions, foreshadow hints, payoffs.
Dev and test use disjoint name/place/object vocabularies and seeds.
"""
from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

BANKS = {
    "dev": {
        "names": ["Mio", "Taro", "Hana", "Ren", "Sora", "Yuki"],
        "places": ["harbor", "library", "market", "station", "garden", "museum"],
        "objects": ["brass compass", "silver key", "red lantern", "paper map", "glass bottle", "wooden box"],
        "emotions": ["happy", "sad", "anxious", "excited", "tired", "surprised"],
        "extra_objects": ["copper coin", "blue ribbon", "iron nail", "linen cloth"],
    },
    "test": {
        "names": ["Aoi", "Kenta", "Emi", "Haru", "Nagi", "Riku"],
        "places": ["airport", "bakery", "bridge", "castle", "temple", "tower"],
        "objects": ["copper ring", "blue scarf", "iron bell", "linen bag", "stone cup", "tin whistle"],
        "emotions": ["glad", "worried", "calm", "proud", "confused", "relieved"],
        "extra_objects": ["amber bead", "green thread", "steel hook", "wool cap"],
    },
}


def build_scenario(rng: random.Random, bank: dict, split: str, idx: int) -> dict:
    names = rng.sample(bank["names"], 4)
    p1, p2, p3 = names[0], names[1], names[2]
    places = rng.sample(bank["places"], 4)
    pl1, pl2, pl3, pl4 = places
    objs = rng.sample(bank["objects"] + bank["extra_objects"], 4)
    o1, o2, o3 = objs[0], objs[1], objs[2]
    emo = rng.choice(bank["emotions"])
    wrong_place = rng.choice([p for p in bank["places"] if p not in (pl1, pl2, pl3, pl4)] or places)
    sid = f"{split}_{idx:04d}"
    observations = []
    gold_events = []   # structured oracle events (normalised schema)
    atoms = []         # extraction gold atoms with obs_id
    t = 0

    def add_obs(obs_id, modality, text, gold_atoms, gold_events_spec=None, speaker=None, confidence=None, **extra):
        nonlocal t
        t += 10000
        o = {"id": f"{sid}_{obs_id}", "modality": modality, "text": text, "time_ms": t, "available_ms": t,
             "source": f"{modality}:{sid}:{obs_id}", "confidence": 1.0 if confidence is None else confidence}
        if speaker:
            o["speaker"] = speaker
        o.update(extra)
        observations.append(o)
        for ga in gold_atoms:
            a = dict(ga)
            a["obs_id"] = o["id"]
            a["modality"] = modality
            atoms.append(a)
        for ge in (gold_events_spec or []):
            g = dict(ge)
            g.setdefault("event_id", f"gold:{sid}:{obs_id}:{len(gold_events)}")
            g["media_ms"] = t
            g["available_ms"] = t
            g.setdefault("source", f"gold:{modality}")
            g.setdefault("source_type", "direct")
            g.setdefault("confidence", 0.95)
            g.setdefault("state", "observed")
            g.setdefault("origin", "raw_suite_gold")
            gold_events.append(g)
        return o

    def state_atom(et, **attrs):
        return {"event_type": et, "attrs": attrs}

    # 1) location P1 via text / subtitle (first-person in subtitle resolves via speaker)
    if rng.random() < 0.5:
        mod = "text"
        txt = f"{p1} went to the {pl1}."
    else:
        mod = "subtitle"
        txt = f"[00:05] {p1}: I went to the {pl1}."
    add_obs("loc1", mod, txt, [state_atom("location", person=p1, place=pl1)],
            [{"event_type": "location", "attrs": {"person": p1, "place": pl1}, "text": txt}],
            speaker=p1 if mod == "subtitle" else None)

    # 2) pronoun possession for P1: most recent person is P1 (before P2 is mentioned)
    pron = rng.choice(["She", "He"])
    mod = rng.choice(["text", "subtitle", "asr"])
    if mod == "text":
        txt = f"{pron} picked up a {o1}."
    elif mod == "subtitle":
        txt = f"[00:07] {p1}: {pron} picked up a {o1}."
    else:
        txt = f"um, {pron} picked up a {o1}."
    add_obs("pos1", mod, txt, [{"event_type": "possession", "attrs": {"owner": p1, "object": o1}, "pronoun_used": True, "expected_person": p1}],
            [{"event_type": "possession", "attrs": {"owner": p1, "object": o1}, "text": txt}], speaker=p1 if mod == "subtitle" else None)

    # 3) location P2 via OCR
    txt = f"[OCR] {p2} is at the {pl2}."
    add_obs("loc2", "ocr", txt, [state_atom("location", person=p2, place=pl2)],
            [{"event_type": "location", "attrs": {"person": p2, "place": pl2}, "text": txt}], confidence=0.95)

    # 4) give: P2 gave o2 to P1 -> owner P1
    txt = f"{p2} gave a {o2} to {p1}."
    add_obs("give", "text", txt, [state_atom("possession", owner=p1, object=o2)],
            [{"event_type": "possession", "attrs": {"owner": p1, "object": o2}, "text": txt}])

    # 5) emotion P2 via ASR/OCR/text
    mod = rng.choice(["text", "asr", "ocr"])
    if mod == "text":
        txt = f"{p2} felt {emo}."
    elif mod == "asr":
        txt = f"uh, {p2} felt {emo}."
    else:
        txt = f"[OCR] {p2} felt {emo}."
    add_obs("emo", mod, txt, [state_atom("emotion", person=p2, emotion=emo)],
            [{"event_type": "emotion", "attrs": {"person": p2, "emotion": emo}, "text": txt}])
    gold_emotion = emo

    # 6) relation P1/P3 (P3 will have no location -> abstention target)
    rel_verb = rng.choice(["met", "talked to", "helped"])
    rel_map = {"met": "met", "talked to": "talked", "helped": "helped"}
    txt = f"{p1} {rel_verb} {p3} near the {pl3}."
    add_obs("rel", "text", txt, [state_atom("relation", a=p1, b=p3, relation=rel_map[rel_verb])],
            [{"event_type": "relation", "attrs": {"a": p1, "b": p3, "relation": rel_map[rel_verb]}, "text": txt}])

    # 7) location update for P1 -> pl3, with low-confidence ASR wrong place just before
    txt = f"um, {p2} went to the {wrong_place}."
    add_obs("wrong_asr", "asr", txt, [state_atom("location", person=p2, place=wrong_place)],
            [{"event_type": "location", "attrs": {"person": p2, "place": wrong_place}, "text": txt, "confidence": 0.55}],
            confidence=0.7)
    txt = f"[00:20] {p1}: I moved to the {pl3}."
    add_obs("loc1_update", "subtitle", txt, [state_atom("location", person=p1, place=pl3)],
            [{"event_type": "location", "attrs": {"person": p1, "place": pl3}, "text": txt}], speaker=p1)
    txt = f"{p2} moved to the {pl4}."
    add_obs("loc2_correct", "text", txt, [state_atom("location", person=p2, place=pl4)],
            [{"event_type": "location", "attrs": {"person": p2, "place": pl4}, "text": txt}])

    # 8) causal sentence (explicit) + temporal/correlation traps (no causal)
    txt = f"{p1} missed the bus because the {pl1} road was flooded."
    add_obs("causal", "text", txt, [{"event_type": "causal_claim", "attrs": {}}],
            [{"event_type": "causal_claim", "attrs": {"cause": f"the {pl1} road was flooded", "effect": f"{p1} missed the bus",
                                                       "claim_type": "cause", "polarity": "support", "implicit": False}, "text": txt}])
    trap = rng.choice([
        f"The wind howled and then the lantern flickered.",
        f"After the bell rang, the curtains moved.",
        f"The rain fell while the clock ticked.",
    ])
    add_obs("corr_trap", "text", trap, [], [])

    # 9) prediction + foreshadow + payoff
    pred_sent = f"{p2} will visit the {pl1} tomorrow."
    add_obs("pred", "text", pred_sent, [{"event_type": "prediction", "attrs": {}}],
            [{"event_type": "prediction", "attrs": {"proposition": pred_sent, "predictor": p2, "probability": 0.75}, "text": pred_sent}])
    hint_sent = f"A strange clue was hidden near the {o1}."
    add_obs("hint", "text", hint_sent, [{"event_type": "foreshadow_hint", "attrs": {}}],
            [{"event_type": "foreshadow_hint", "attrs": {"hint": hint_sent}, "text": hint_sent}])
    payoff_sent = f"The truth was revealed: the {o1} was made by the gardener."
    add_obs("payoff", "text", payoff_sent, [{"event_type": "payoff", "attrs": {}}],
            [{"event_type": "payoff", "attrs": {"outcome": payoff_sent, "hint": "strange clue"}, "text": payoff_sent}])

    now_ms = t + 10000
    qas = []

    def add_qa(kind, question, gold_answer, options, gold_index, abstain_gold=False):
        qas.append({"qid": f"{sid}_qa{len(qas)}", "kind": kind, "question": question, "options": options,
                    "gold_answer": gold_answer, "gold_index": gold_index, "abstain_gold": abstain_gold, "now_ms": now_ms})

    # location QA (asked in Japanese so existing deterministic query parser applies; names/places are Latin)
    opts = [pl3, pl1, pl2, pl4]
    rng.shuffle(opts)
    add_qa("location", f"{p1}は今どこにいる？", pl3, opts, opts.index(pl3))
    opts = [pl4, pl2, pl1, pl3]
    rng.shuffle(opts)
    add_qa("location", f"{p2}は今どこにいる？", pl4, opts, opts.index(pl4))
    # possession owner QA
    opts = [p1, p2, p3, names[3]]
    rng.shuffle(opts)
    add_qa("possession_owner", f"{o1}を持っているのは誰？", p1, opts, opts.index(p1))
    opts = [p1, p2, p3, names[3]]
    rng.shuffle(opts)
    add_qa("possession_owner", f"{o2}を持っているのは誰？", p1, opts, opts.index(p1))
    # emotion QA
    emo_opts = [gold_emotion] + rng.sample([e for e in bank["emotions"] if e != gold_emotion], 3)
    rng.shuffle(emo_opts)
    add_qa("emotion", f"{p2}は今どんな気持ち？", gold_emotion, emo_opts, emo_opts.index(gold_emotion))
    # abstention: P3 exists (relation) but has no location recorded
    abstain_opt = "判断できない"
    opts = [pl1, pl2, pl3, abstain_opt]
    rng.shuffle(opts)
    add_qa("abstain_location", f"{p3}は今どこにいる？", abstain_opt, opts, opts.index(abstain_opt), abstain_gold=True)

    return {
        "scenario_id": sid, "split": split, "now_ms": now_ms,
        "persons": [p1, p2, p3], "final_location": {p1: pl3, p2: pl4},
        "final_possession": {o1: p1, o2: p1}, "final_emotion": {p2: gold_emotion},
        "observations": observations, "gold_events": gold_events, "gold_atoms": atoms, "qas": qas,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--split", choices=["dev", "test"], required=True)
    ap.add_argument("--n", type=int, default=30)
    ap.add_argument("--seed", type=int, default=7001)
    args = ap.parse_args()
    rng = random.Random(args.seed)
    bank = BANKS[args.split]
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8") as f:
        for i in range(args.n):
            f.write(json.dumps(build_scenario(rng, bank, args.split, i), ensure_ascii=False) + "\n")
    print(f"wrote {out} scenarios={args.n} split={args.split}")


if __name__ == "__main__":
    main()
