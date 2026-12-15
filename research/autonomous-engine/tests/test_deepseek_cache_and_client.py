"""Tests for DeepSeekCache determinism, HTTPS enforcement, privacy gate, pricing, and mocked live HTTP."""
from __future__ import annotations

import pytest

from engawa_research.llm import (
    DeepSeekCache,
    DeepSeekClient,
    DeepSeekClientConfig,
    calculate_cost_usd,
)
from engawa_research.llm.client import BudgetExceededError, extract_json_object


def test_pricing_matches_verified_2026_rates():
    # deepseek-flash peak: $0.30/1M miss, $1.20/1M output
    cost = calculate_cost_usd("deepseek-flash", prompt_tokens=1_000_000, completion_tokens=1_000_000, cache_hit_tokens=0, tier="peak")
    assert abs(cost - 1.50) < 1e-6
    # off-peak with 100% cache hit: $0.003/1M input + $0.60/1M output
    cost_hit = calculate_cost_usd("deepseek-flash", prompt_tokens=1_000_000, completion_tokens=1_000_000, cache_hit_tokens=1_000_000, tier="off_peak")
    assert abs(cost_hit - 0.603) < 1e-6


def test_https_only_for_external_endpoint():
    with pytest.raises(ValueError):
        DeepSeekClient(DeepSeekClientConfig(base_url="http://api.deepseek.com"))
    # Localhost HTTP allowed for dev testing
    c = DeepSeekClient(DeepSeekClientConfig(base_url="http://127.0.0.1:8080"))
    assert c.base_url == "http://127.0.0.1:8080"


def test_live_client_caches_and_replays_with_zero_extra_network_calls(tmp_path):
    calls = {"n": 0}

    def fake_transport(url, headers, body, timeout):
        calls["n"] += 1
        assert url == "https://api.deepseek.com/chat/completions"
        assert body["response_format"] == {"type": "json_object"}
        assert body["thinking"] == {"type": "disabled"}
        assert headers["Authorization"] == "Bearer sk-test-dummy"
        return {
            "choices": [{"message": {"content": '{"inner_thought":"確認","text":"素敵な場面ですわね。","intent":"react","emotion":"happy","animation_hint":"win","urge":0.8,"expected_impact":0.7,"information_gap":0.2,"memory_summary":""}'}}],
            "usage": {"prompt_tokens": 500, "prompt_cache_hit_tokens": 300, "completion_tokens": 60},
        }

    db = tmp_path / "cache.sqlite"
    cache = DeepSeekCache(db)
    client = DeepSeekClient(
        DeepSeekClientConfig(mode="live_deepseek", api_key="sk-test-dummy", max_budget_usd=1.0),
        cache=cache,
        transport=fake_transport,
    )
    ctx = {"tick_id": "x1", "observation": "朝日の灯台", "entities": ["ミナ"]}
    r1, u1 = client.generate_thought(context=ctx, model="deepseek-flash", external_allowed=True)
    r2, u2 = client.generate_thought(context=ctx, model="deepseek-flash", external_allowed=True)
    assert calls["n"] == 1
    assert u1.is_live_deepseek and not u1.cache_hit
    assert u2.is_live_deepseek and u2.cache_hit
    assert r1 == r2

    # Export JSONL and re-import into fresh cache_only client
    jsonl = tmp_path / "cache.jsonl"
    assert cache.export_jsonl(jsonl) == 1
    cache.close()

    cache2 = DeepSeekCache(":memory:")
    assert cache2.import_jsonl(jsonl) == 1
    replay = DeepSeekClient(DeepSeekClientConfig(mode="cache_only"), cache=cache2)
    r3, u3 = replay.generate_thought(context=ctx, model="deepseek-flash", external_allowed=True)
    assert u3.cache_hit and r3["text"] == "素敵な場面ですわね。"


def test_privacy_block_never_calls_transport():
    called = {"n": 0}

    def fail_transport(*args, **kwargs):
        called["n"] += 1
        raise AssertionError("Transport must not be called when external_allowed=False")

    client = DeepSeekClient(
        DeepSeekClientConfig(mode="live_deepseek", api_key="sk-test-dummy"),
        transport=fail_transport,
    )
    _, usage = client.generate_thought(context={"observation": "秘密"}, model="deepseek-flash", external_allowed=False)
    assert usage.blocked_privacy and not usage.called and called["n"] == 0


def test_budget_cap_and_think_tag_stripping():
    parsed = extract_json_object('<think>internal</think>```json\n{"text":"hi"}\n```')
    assert parsed == {"text": "hi"}

    client = DeepSeekClient(
        DeepSeekClientConfig(mode="live_deepseek", api_key="sk-test-dummy", max_budget_usd=0.0000001),
        transport=lambda *a, **k: {},
    )
    with pytest.raises(BudgetExceededError):
        client.generate_thought(context={"observation": "長文テスト" * 50}, model="deepseek-flash", external_allowed=True)
