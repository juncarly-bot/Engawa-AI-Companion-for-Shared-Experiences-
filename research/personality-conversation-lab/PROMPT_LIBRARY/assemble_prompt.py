#!/usr/bin/env python3
"""Assemble the modular Engawa personality prompts for DeepSeek.

Design goals
------------
* One immutable static prefix (``base_persona``) + exactly one mode module.
* Dynamic context lives only in the user message, serialised as compact JSON
  with sorted keys so the system prefix stays cacheable.
* No network, no API key, no paid calls.  Pure Python standard library.

CLI examples
------------
    python assemble_prompt.py --mode game --context context.json
    python assemble_prompt.py --mode chat --context context.json --bindings custom.json
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from pathlib import Path
from typing import Any, Iterable

ROOT = Path(__file__).resolve().parent
MANIFEST_PATH = ROOT / "manifest.json"
PLACEHOLDER = re.compile(r"\{\{([a-z_]+)\}\}")
MODES = ("co_viewing", "game", "reading", "study", "chat", "memory_update", "prediction_revision")
ACTIVITY_TO_MODE = {
    "動画": "co_viewing", "映画": "co_viewing", "音楽": "co_viewing", "自動": "co_viewing",
    "ゲーム": "game", "読書": "reading", "勉強": "study", "雑談": "chat",
}


def estimate_tokens(text: str) -> int:
    """Same conservative estimator as Android CallBudget.estimateTokens.

    CJK (Han, Hiragana, Katakana, Hangul) counts as ~1 token per code point;
    everything else as ~1 token per 4 code points.  It is an estimate, not
    provider-reported usage.
    """
    if not text:
        return 0
    cjk = 0
    other = 0
    for ch in text:
        cp = ord(ch)
        if (
            0x3040 <= cp <= 0x30FF  # Hiragana + Katakana
            or 0x3400 <= cp <= 0x4DBF
            or 0x4E00 <= cp <= 0x9FFF
            or 0xF900 <= cp <= 0xFAFF
            or 0xAC00 <= cp <= 0xD7AF
            or 0x20000 <= cp <= 0x2FA1F
        ):
            cjk += 1
        else:
            other += 1
    return cjk + (other + 3) // 4


def load_manifest() -> dict[str, Any]:
    return json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))


def load_module(module_id: str) -> dict[str, Any]:
    manifest = load_manifest()
    for entry in manifest["modules"]:
        if entry["id"] == module_id:
            return json.loads((ROOT / entry["file"]).read_text(encoding="utf-8"))
    raise KeyError(f"unknown prompt module: {module_id}")


def load_all_modules() -> dict[str, dict[str, Any]]:
    return {entry["id"]: json.loads((ROOT / entry["file"]).read_text(encoding="utf-8")) for entry in load_manifest()["modules"]}


def check_bindings(profile: dict[str, str] | None = None) -> dict[str, str]:
    base = load_module("base_persona")
    result = dict(base.get("default_bindings", {}))
    if profile:
        merged = dict(profile.get("bindings", profile))
        for key, value in merged.items():
            if key in result and isinstance(value, str) and value.strip():
                result[key] = value.strip()
    missing = sorted(k for k, v in result.items() if not v)
    if missing:
        raise ValueError(f"missing base_persona bindings: {missing}")
    return result


def render_module(module_id: str, profile: dict[str, str] | None = None, include_output: bool = True) -> str:
    manifest = load_manifest()
    module = load_module(module_id)
    bindings = check_bindings(profile)
    text = module["text"]
    if module_id == "base_persona":
        text = PLACEHOLDER.sub(lambda m: bindings[m.group(1)], text)
    elif PLACEHOLDER.search(text):
        raise ValueError(f"unexpected placeholder in non-base module {module_id}")
    out = text
    if include_output and module.get("output"):
        out += manifest["assembly"]["output_prefix"] + module["output"]
    return out


def has_volatile_placeholders(module_id: str) -> bool:
    text = load_module(module_id)["text"]
    found = PLACEHOLDER.findall(text)
    if module_id == "base_persona":
        allowed = set(load_module("base_persona").get("default_bindings", {}))
        return any(name not in allowed for name in found)
    return bool(found)


def static_system(mode: str, profile: dict[str, str] | None = None) -> str:
    """Return the cacheable system message for a mode."""
    if mode not in MODES:
        raise KeyError(f"unknown mode: {mode}; expected one of {MODES}")
    manifest = load_manifest()
    sep = manifest["assembly"]["system_separator"]
    prefix = sep.join(render_module(mid, profile, include_output=False) for mid in manifest["static_prefix_order"])
    overlay = render_module(mode, profile, include_output=True)
    return prefix + sep + overlay


def mode_for_activity(activity: str) -> str:
    return ACTIVITY_TO_MODE.get(activity or "", "co_viewing")


def _clean(value: Any, *, max_string: int, max_items: int, depth: int = 0) -> Any:
    if value is None:
        return None
    if isinstance(value, str):
        s = value.strip().replace("\r", " ").replace("\n", " ")
        if len(s) > max_string:
            s = s[: max_string - 1] + "…"
        return s
    if isinstance(value, bool) or isinstance(value, int):
        return value
    if isinstance(value, float):
        return round(value, 2)
    if isinstance(value, dict):
        out: dict[str, Any] = {}
        for k, v in value.items():
            cleaned = _clean(v, max_string=max_string, max_items=max_items, depth=depth + 1)
            if cleaned is None or cleaned == "" or cleaned == [] or cleaned == {}:
                continue
            out[str(k)] = cleaned
        return out
    if isinstance(value, (list, tuple)):
        items: list[Any] = []
        for item in list(value)[:max_items]:
            cleaned = _clean(item, max_string=max_string, max_items=max_items, depth=depth + 1)
            if cleaned is None or cleaned == "" or cleaned == [] or cleaned == {}:
                continue
            items.append(cleaned)
        return items
    return str(value)


def compact_context(mode: str, context: dict[str, Any] | None) -> str:
    """Serialise dynamic context as compact canonical JSON.

    The caller supplies logical keys.  ``None`` entries and empty strings/lists
    are dropped before serialisation.  Compact short aliases are the caller's
    responsibility; this function guarantees deterministic key order.
    """
    if mode not in MODES:
        raise KeyError(f"unknown mode: {mode}")
    manifest = load_manifest()
    budget = manifest["context_budget"]
    cleaned = _clean(
        context or {},
        max_string=int(budget["max_string_chars"]),
        max_items=int(budget["max_list_items"]),
    )
    return json.dumps(cleaned, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


def assemble(mode: str, context: dict[str, Any] | None = None, profile: dict[str, str] | None = None) -> dict[str, Any]:
    """Return a full prompt package including budgets and the static-prefix hash."""
    manifest = load_manifest()
    if mode not in MODES:
        raise KeyError(f"unknown mode: {mode}")
    system = static_system(mode, profile)
    user = compact_context(mode, context)
    static_tokens = estimate_tokens(system)
    context_tokens = estimate_tokens(user)
    max_tokens = int(manifest["mode_max_output_tokens"][mode])
    max_input = int(manifest["context_budget"]["max_input_tokens"])
    if context_tokens + static_tokens > max_input * 3:
        raise ValueError(
            f"prompt budget exceeded: system={static_tokens} context={context_tokens} > 3x{max_input} tokens"
        )
    return {
        "mode": mode,
        "system": system,
        "user": user,
        "static_tokens_est": static_tokens,
        "context_tokens_est": context_tokens,
        "input_tokens_est": static_tokens + context_tokens,
        "max_output_tokens": max_tokens,
        "worst_case_total_tokens_est": static_tokens + context_tokens + max_tokens,
        "static_sha256": hashlib.sha256(system.encode("utf-8")).hexdigest(),
        "system_bytes": len(system.encode("utf-8")),
        "user_bytes": len(user.encode("utf-8")),
        "module_ids": ["base_persona", mode],
        "prefix_cacheable": True,
    }


def validate_library() -> dict[str, Any]:
    """Structural self-check used by tests and prompt_eval.py."""
    manifest = load_manifest()
    modules = load_all_modules()
    errors: list[str] = []
    expected = {"base_persona", "co_viewing", "game", "reading", "study", "chat", "memory_update", "prediction_revision"}
    if set(modules) != expected:
        errors.append(f"module ids differ: {sorted(modules)}")
    static_tokens: dict[str, int] = {}
    for mid, module in modules.items():
        if has_volatile_placeholders(mid):
            errors.append(f"volatile placeholder in {mid}")
        if not module.get("cacheable", False):
            errors.append(f"module not marked cacheable: {mid}")
        if not module.get("text"):
            errors.append(f"empty module text: {mid}")
        if len(module["text"]) > 2200:
            errors.append(f"module text is unexpectedly long: {mid}")
        if mid in MODES:
            system = static_system(mid)
            tokens = estimate_tokens(system)
            static_tokens[mid] = tokens
            if tokens > int(manifest["static_max_tokens"][mid]) * 1.35:
                errors.append(f"static prompt exceeds soft budget: {mid}={tokens}")
            if static_system(mid) != static_system(mid):
                errors.append(f"non-deterministic system prompt: {mid}")
    base_system = render_module("base_persona", include_output=False)
    for mid in MODES:
        system = static_system(mid)
        if not system.startswith(base_system):
            errors.append(f"base_persona is not the byte-0 prefix for {mid}")
    # Ensure volatile values never leak into the static message through render_module.
    for mid in MODES:
        a = assemble(mid, {"obs": "A", "t": 1})
        b = assemble(mid, {"obs": "B", "t": 99})
        if a["static_sha256"] != b["static_sha256"]:
            errors.append(f"static prefix changed with context for {mid}")
    return {
        "ok": not errors,
        "errors": errors,
        "module_count": len(modules),
        "modes": list(MODES),
        "static_tokens_est": static_tokens,
        "base_only_tokens_est": estimate_tokens(base_system),
    }


def _read_json(path: str) -> dict[str, Any]:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def main(argv: Iterable[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Assemble an Engawa personality prompt (no API calls).")
    parser.add_argument("--mode", choices=MODES, help="prompt mode")
    parser.add_argument("--activity", help="activity name mapped to a mode (e.g. ゲーム)")
    parser.add_argument("--context", help="dynamic context JSON file")
    parser.add_argument("--bindings", help="optional character binding overrides JSON")
    parser.add_argument("--validate", action="store_true", help="run structural library validation")
    parser.add_argument("--show-system", action="store_true", help="print the system prompt")
    args = parser.parse_args(list(argv) if argv is not None else None)
    if args.validate:
        print(json.dumps(validate_library(), ensure_ascii=False, indent=2))
        return 0
    mode = args.mode or (mode_for_activity(args.activity) if args.activity else None)
    if not mode:
        parser.error("--mode or --activity is required unless --validate is used")
    context = _read_json(args.context) if args.context else {}
    profile = _read_json(args.bindings) if args.bindings else None
    package = assemble(mode, context, profile)
    if args.show_system:
        print(package["system"])
    else:
        print(json.dumps(package, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
