#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Validator for the artificial scenario corpus. Read-only."""
from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
REQUIRED_TOPICS = [
    "ゲームの勝敗", "戦況変化", "アニメ鑑賞", "映画鑑賞", "読書", "音楽", "講堂", "雑談",
    "勉強", "ユーザーの発話", "長時間の沈黙", "以前の作品への復帰", "予測の失敗", "人物の再登場",
    "画面取得失敗", "音声取得失敗", "API障害", "ネットワーク切断",
]
# canonical key names used in scenario_manifest.json
REQUIRED_CATEGORIES = [
    "game_outcome", "battle_shift", "anime_viewing", "movie_viewing", "reading", "music",
    "lecture", "chat", "study", "user_utterance", "long_silence", "return_to_work",
    "prediction_failure", "character_reentry", "screen_capture_failure", "audio_capture_failure",
    "api_failure", "network_disconnect",
]
ALLOWED_EVENT_TYPES = {
    "frame", "sound", "words", "acoustic", "user_speech", "user_chat", "silence", "bind_work",
    "note", "user_comment", "predict", "check", "round", "proposal", "failure", "network", "recall",
}
PII_PATTERNS = [
    ("email", re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")),
    ("api_key", re.compile(r"\bsk-[A-Za-z0-9]{16,}\b")),
    ("phone", re.compile(r"\b0\d{1,4}-\d{1,4}-\d{3,4}\b")),
    ("url", re.compile(r"https?://")),
]
FAKE_WORKS = {"星灯りの遺跡", "蒼穹のレガリア", "まほろば釣り日和", "鋼鉄のランナー", "風待ちの図書室",
              "玻璃色の楽団", "夜明け前の手紙", "星屑鉄道の旅人", "灯台守の最後の冬", "真昼の交響曲",
              "砂の設計図", "百景の料理帖", "銀河鉄道の設計士", "雨音の手紙", "真夜中のセッション",
              "風待ちのワルツ", "公開講義『認知と記憶』", "数学基礎『確率と統計』", "世界史『海と交易』",
              "情報基礎『アルゴリズム』", "確率統計の演習", "英単語と長文読解", "記憶法のノート",
              "理科の実験レポート", "風待ちの図書室 下巻"}


def validate(path: Path | None = None):
    path = path or (HERE / "scenarios.jsonl")
    scenarios = []
    with path.open(encoding="utf-8") as f:
        for lineno, line in enumerate(f, 1):
            line = line.strip()
            if not line:
                continue
            try:
                sc = json.loads(line)
            except json.JSONDecodeError as e:
                return False, [f"line {lineno}: invalid JSON: {e}"]
            scenarios.append(sc)
    errors, warnings = [], []
    if len(scenarios) < 500:
        errors.append(f"scenario count {len(scenarios)} < 500")
    ids = [sc.get("id") for sc in scenarios]
    if len(set(ids)) != len(ids):
        errors.append("duplicate scenario ids")
    cat_counts = Counter(sc.get("category") for sc in scenarios)
    for cat in REQUIRED_CATEGORIES:
        if cat not in cat_counts:
            errors.append(f"missing required category: {cat}")
        elif cat_counts[cat] < 20:
            errors.append(f"required category {cat} has only {cat_counts[cat]} scenarios (<20)")
    sigs = Counter(sc.get("summary", {}).get("structural_signature", "") for sc in scenarios)
    dup = sum(c - 1 for c in sigs.values() if c > 1)
    unique_ratio = len([s for s in sigs if s]) / max(1, len(scenarios))
    if dup > 0:
        # structural duplicates are allowed only in a small fraction
        if unique_ratio < 0.98:
            errors.append(f"structural signature uniqueness too low: {unique_ratio:.3f} ({dup} duplicates)")
        else:
            warnings.append(f"{dup} structurally identical variants (ratio {unique_ratio:.3f})")
    # content diversity: unique full event-type sequence & unique text payload
    text_payloads = Counter()
    for sc in scenarios:
        sid = sc.get("id", "?")
        if sc.get("artificial") is not True:
            errors.append(f"{sid}: artificial must be true")
        if "人工" not in sc.get("notice", "") or "架空" not in sc.get("notice", ""):
            errors.append(f"{sid}: notice missing artificial/fictional declaration")
        events = sc.get("events", [])
        if len(events) < 4:
            errors.append(f"{sid}: too few events ({len(events)})")
        last_t = -1.0
        for i, e in enumerate(events):
            et = e.get("type")
            if et not in ALLOWED_EVENT_TYPES:
                errors.append(f"{sid}[{i}]: unknown event type {et}")
            t = e.get("t")
            if not isinstance(t, (int, float)) or t < last_t:
                errors.append(f"{sid}[{i}]: timestamps must be non-decreasing")
            last_t = t if isinstance(t, (int, float)) else last_t
            if et == "proposal":
                if e.get("expect") not in ("speak", "not_speak", "body", "any"):
                    errors.append(f"{sid}[{i}]: bad proposal expectation {e.get('expect')}")
                if not isinstance(e.get("score"), int) or not (0 <= e["score"] <= 100):
                    errors.append(f"{sid}[{i}]: proposal score out of range")
            if et == "recall":
                if not e.get("expect"):
                    errors.append(f"{sid}[{i}]: recall without expectation")
                if not e.get("query"):
                    errors.append(f"{sid}[{i}]: recall without query")
            if et == "frame":
                if not isinstance(e.get("hash"), int) or e["hash"] <= 0:
                    errors.append(f"{sid}[{i}]: frame hash must be positive int")
                if e.get("screen_ok", True) and not e.get("text"):
                    warnings.append(f"{sid}[{i}]: empty frame text with screen_ok")
            if et == "sound":
                if e.get("audio_ok", True) and not e.get("label"):
                    warnings.append(f"{sid}[{i}]: sound without label")
            if et == "note":
                n = e.get("note") or {}
                if not n.get("scene"):
                    errors.append(f"{sid}[{i}]: note without scene")
        blob = json.dumps(sc, ensure_ascii=False)
        for name, pat in PII_PATTERNS:
            if pat.search(blob):
                errors.append(f"{sid}: possible real PII pattern ({name}) in scenario text")
        if "com.example." not in blob:
            warnings.append(f"{sid}: no com.example fictional app id")
        # payload fingerprint ignores numeric ids/timestamps
        payload = json.dumps([{k: v for k, v in e.items() if k not in ("t", "hash")} for e in events],
                             ensure_ascii=False, sort_keys=True)
        text_payloads[payload] += 1
    duplicate_payloads = sum(c - 1 for c in text_payloads.values() if c > 1)
    if duplicate_payloads > len(scenarios) * 0.02:
        errors.append(f"too many identical payloads ({duplicate_payloads})")
    # category-specific evidence checks (reuse generator rules)
    try:
        sys.path.insert(0, str(HERE))
        import generate_scenarios as g
        for sc in scenarios:
            cat = sc.get("category")
            rule = g.CATEGORY_EVIDENCE.get(cat)
            if rule and not rule(sc):
                errors.append(f"{sc['id']}: category evidence rule failed for {cat}")
    except Exception as e:  # pragma: no cover
        warnings.append(f"evidence rule import skipped: {e}")
    stats = {
        "total": len(scenarios),
        "unique_ids": len(set(ids)),
        "categories": len(cat_counts),
        "min_required_category_count": min(cat_counts[c] for c in REQUIRED_CATEGORIES if c in cat_counts),
        "unique_structural_signatures": len([s for s in sigs if s]),
        "structural_uniqueness_ratio": round(unique_ratio, 4),
        "duplicate_payloads": duplicate_payloads,
        "total_events": sum(len(sc.get("events", [])) for sc in scenarios),
        "speak_expected": sum(1 for sc in scenarios for e in sc["events"] if e.get("type") == "proposal" and e.get("expect") == "speak"),
        "hold_expected": sum(1 for sc in scenarios for e in sc["events"] if e.get("type") == "proposal" and e.get("expect") == "not_speak"),
        "recall_probes": sum(1 for sc in scenarios for e in sc["events"] if e.get("type") == "recall"),
        "counts_by_category": dict(sorted(cat_counts.items())),
    }
    return (len(errors) == 0), {"errors": errors, "warnings": warnings[:20], "warning_count": len(warnings), "stats": stats}


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)
    ok, result = validate()
    if args.json:
        print(json.dumps({"ok": ok, **result}, ensure_ascii=False, indent=2))
    else:
        print("VALID" if ok else "INVALID")
        print(json.dumps(result["stats"], ensure_ascii=False, indent=2))
        for w in result["warnings"][:10]:
            print("WARN:", w)
        for e in result["errors"][:40]:
            print("ERROR:", e)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
