"""DeepSeek API client with Colab Secrets loading, privacy gating, budget cap, and caching.

Wire format aligns with `engawa/app/src/main/java/dev/muse/plus/DeepSeekProtocol.java`.
Supports three explicit modes:
  - "live_deepseek": queries https://api.deepseek.com/chat/completions on cache miss.
  - "cache_only":    reads local SQLite cache only; raises/returns fallback on miss (0 network).
  - "offline_replay": reads cache first, otherwise calls the transparent deterministic responder
                      (`is_live_deepseek=False`) so offline Optuna/ablation runs remain 100% honest.
"""
from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from typing import Any, Callable, Literal

from ..persona import build_reflection_messages, build_thought_messages
from ..types import LLMUsageRecord
from .cache import DeepSeekCache, make_cache_key
from .mock_replay import offline_reflect, offline_think
from .pricing import calculate_cost_usd, estimate_tokens

ClientMode = Literal["live_deepseek", "cache_only", "offline_replay"]
TransportFn = Callable[[str, dict[str, str], dict[str, Any], float], dict[str, Any]]

_THINK_TAG_RE = re.compile(r"(?is)<(think|analysis)>.*?(?:</\1>|\Z)")


class PrivacyBlockError(RuntimeError):
    """Raised internally when external transmission is disallowed."""


class BudgetExceededError(RuntimeError):
    """Raised when accumulated live DeepSeek spend exceeds max_budget_usd."""


def resolve_deepseek_api_key(explicit_key: str | None = None) -> str:
    """Resolve API key from explicit arg, Google Colab userdata secrets, or env var."""
    if explicit_key and explicit_key.strip():
        return explicit_key.strip()
    try:
        from google.colab import userdata  # type: ignore
        secret = userdata.get("DEEPSEEK_API_KEY")
        if secret and str(secret).strip():
            return str(secret).strip()
    except Exception:
        pass
    return os.environ.get("DEEPSEEK_API_KEY", "").strip()


def _validate_https_endpoint(base_url: str) -> str:
    url = base_url.strip().rstrip("/")
    parsed = urllib.parse.urlparse(url)
    is_local = parsed.hostname in ("127.0.0.1", "localhost")
    if parsed.scheme != "https" and not (is_local and parsed.scheme == "http"):
        raise ValueError(f"External DeepSeek endpoint must use HTTPS: {base_url}")
    if parsed.username or parsed.password:
        raise ValueError("Endpoint URL must not embed credentials.")
    return url


def _default_transport(url: str, headers: dict[str, str], body: dict[str, Any], timeout: float) -> dict[str, Any]:
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers=headers, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def extract_json_object(raw_content: str) -> dict[str, Any]:
    cleaned = _THINK_TAG_RE.sub("", raw_content or "").strip()
    if cleaned.startswith("```"):
        lines = cleaned.splitlines()
        if len(lines) >= 3:
            cleaned = "\n".join(lines[1:-1]).strip()
    try:
        parsed = json.loads(cleaned)
        if isinstance(parsed, dict):
            return parsed
    except json.JSONDecodeError:
        pass
    start = cleaned.find("{")
    end = cleaned.rfind("}")
    if start >= 0 and end > start:
        parsed = json.loads(cleaned[start : end + 1])
        if isinstance(parsed, dict):
            return parsed
    raise ValueError(f"Model response did not contain a valid JSON object: {cleaned[:120]}")


@dataclass
class DeepSeekClientConfig:
    mode: ClientMode = "offline_replay"
    base_url: str = "https://api.deepseek.com"
    api_key: str | None = None
    pricing_tier: Literal["off_peak", "peak"] = "off_peak"
    max_budget_usd: float = 2.0
    timeout_sec: float = 25.0
    max_retries: int = 2
    enable_thinking: bool = False
    # Never record privacy-blocked payloads into cache
    cache_offline_responses: bool = False


class DeepSeekClient:
    """Caching, privacy-gated DeepSeek API client matching Engawa's DeepSeekProtocol."""

    def __init__(
        self,
        config: DeepSeekClientConfig | None = None,
        cache: DeepSeekCache | None = None,
        transport: TransportFn | None = None,
    ) -> None:
        self.config = config or DeepSeekClientConfig()
        self.base_url = _validate_https_endpoint(self.config.base_url)
        self.cache = cache or DeepSeekCache(":memory:")
        self._transport = transport or _default_transport
        self._api_key = (
            resolve_deepseek_api_key(self.config.api_key)
            if self.config.mode == "live_deepseek"
            else ""
        )
        self.live_spend_usd = 0.0
        self.network_calls = 0

    def _call_structured(
        self,
        *,
        model: str,
        task: str,
        messages: list[dict[str, str]],
        external_allowed: bool,
        max_tokens: int,
        thinking: bool,
        offline_fn: Callable[[], tuple[dict[str, Any], float]],
        fallback_fn: Callable[[], dict[str, Any]],
    ) -> tuple[dict[str, Any], LLMUsageRecord]:
        if not external_allowed:
            return (
                fallback_fn(),
                LLMUsageRecord(called=False, model=model, task=task, blocked_privacy=True),
            )

        key = make_cache_key(
            model=model,
            task=task,
            messages=messages,
            thinking=thinking,
            response_format="json_object",
        )
        cached = self.cache.get(key)
        if cached is not None:
            cost = calculate_cost_usd(
                cached.model,
                cached.prompt_tokens,
                cached.completion_tokens,
                cached.cache_hit_tokens,
                self.config.pricing_tier,
            )
            return (
                cached.response_json,
                LLMUsageRecord(
                    called=True,
                    cache_hit=True,
                    is_live_deepseek=cached.is_live_deepseek,
                    model=cached.model,
                    task=task,
                    prompt_tokens=cached.prompt_tokens,
                    cache_hit_tokens=cached.cache_hit_tokens,
                    completion_tokens=cached.completion_tokens,
                    cost_usd=cost,
                    latency_ms=cached.latency_ms,
                ),
            )

        if self.config.mode == "cache_only":
            return (
                fallback_fn(),
                LLMUsageRecord(called=False, cache_hit=False, model=model, task=task),
            )

        if self.config.mode == "offline_replay":
            response_json, sim_latency_ms = offline_fn()
            sys_tokens = estimate_tokens(messages[0]["content"])
            usr_tokens = estimate_tokens(messages[1]["content"])
            prompt_tokens = sys_tokens + usr_tokens
            # Simulate realistic DeepSeek automatic prefix caching on immutable system prompt
            cache_hit_tokens = sys_tokens if self.cache.misses > 1 else 0
            completion_tokens = estimate_tokens(json.dumps(response_json, ensure_ascii=False))
            cost = calculate_cost_usd(
                model, prompt_tokens, completion_tokens, cache_hit_tokens, self.config.pricing_tier
            )
            if self.config.cache_offline_responses:
                self.cache.put(
                    cache_key=key,
                    model=model,
                    task=task,
                    response_json=response_json,
                    prompt_tokens=prompt_tokens,
                    cache_hit_tokens=cache_hit_tokens,
                    completion_tokens=completion_tokens,
                    latency_ms=sim_latency_ms,
                    is_live_deepseek=False,
                    source_label="offline_replay_not_live_deepseek",
                )
            return (
                response_json,
                LLMUsageRecord(
                    called=True,
                    cache_hit=False,
                    is_live_deepseek=False,
                    model=model,
                    task=task,
                    prompt_tokens=prompt_tokens,
                    cache_hit_tokens=cache_hit_tokens,
                    completion_tokens=completion_tokens,
                    cost_usd=cost,
                    latency_ms=sim_latency_ms,
                ),
            )

        # live_deepseek mode
        if not self._api_key:
            raise RuntimeError(
                "DEEPSEEK_API_KEY is not set. Store it in Colab Secrets or env var DEEPSEEK_API_KEY."
            )
        est_in = sum(estimate_tokens(m["content"]) for m in messages)
        est_cost = calculate_cost_usd(model, est_in, max_tokens, 0, self.config.pricing_tier)
        if self.live_spend_usd + est_cost > self.config.max_budget_usd:
            raise BudgetExceededError(
                f"Live DeepSeek budget limit exceeded: ${self.live_spend_usd:.4f} + ${est_cost:.4f} > ${self.config.max_budget_usd:.4f}"
            )

        body: dict[str, Any] = {
            "model": model,
            "stream": False,
            "messages": messages,
            "max_tokens": max_tokens,
            "response_format": {"type": "json_object"},
            "thinking": {"type": "enabled" if thinking else "disabled"},
        }
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "Authorization": f"Bearer {self._api_key}",
        }
        endpoint = f"{self.base_url}/chat/completions"

        last_err: Exception | None = None
        last_usage: LLMUsageRecord | None = None
        for attempt in range(self.config.max_retries + 1):
            t0 = time.perf_counter()
            try:
                raw_resp = self._transport(endpoint, headers, body, self.config.timeout_sec)
                latency_ms = (time.perf_counter() - t0) * 1000.0
                self.network_calls += 1
                content = raw_resp["choices"][0]["message"]["content"]
                usage = raw_resp.get("usage") or {}
                prompt_tokens = int(usage.get("prompt_tokens", est_in))
                completion_tokens = int(usage.get("completion_tokens", estimate_tokens(content)))
                cache_hit_tokens = int(
                    usage.get(
                        "prompt_cache_hit_tokens",
                        (usage.get("prompt_tokens_details") or {}).get("cached_tokens", 0),
                    )
                )
                cost = calculate_cost_usd(
                    model, prompt_tokens, completion_tokens, cache_hit_tokens, self.config.pricing_tier
                )
                self.live_spend_usd += cost
                last_usage = LLMUsageRecord(
                    called=True,
                    cache_hit=False,
                    is_live_deepseek=True,
                    model=model,
                    task=task,
                    prompt_tokens=prompt_tokens,
                    cache_hit_tokens=cache_hit_tokens,
                    completion_tokens=completion_tokens,
                    cost_usd=cost,
                    latency_ms=latency_ms,
                )
                parsed = extract_json_object(content)
                self.cache.put(
                    cache_key=key,
                    model=model,
                    task=task,
                    response_json=parsed,
                    prompt_tokens=prompt_tokens,
                    cache_hit_tokens=cache_hit_tokens,
                    completion_tokens=completion_tokens,
                    latency_ms=latency_ms,
                    is_live_deepseek=True,
                    source_label="deepseek_api_live",
                )
                return parsed, last_usage
            except (urllib.error.URLError, TimeoutError, KeyError, ValueError) as exc:
                last_err = exc
                if isinstance(exc, ValueError) and attempt < self.config.max_retries:
                    # Bump max_tokens on retry in case JSON was truncated by max_tokens
                    body["max_tokens"] = min(1024, int(body["max_tokens"] * 1.5))
                if attempt < self.config.max_retries:
                    time.sleep(0.5 * (attempt + 1))
        if isinstance(last_err, ValueError) and last_usage is not None:
            # Graceful production fallback on persistent JSON formatting glitch without losing cost accounting
            fb = fallback_fn()
            return fb, last_usage
        raise RuntimeError(f"DeepSeek API request failed after retries: {last_err}")

    def generate_thought(
        self,
        *,
        context: dict[str, Any],
        model: str,
        external_allowed: bool,
    ) -> tuple[dict[str, Any], LLMUsageRecord]:
        messages = build_thought_messages(context)
        return self._call_structured(
            model=model,
            task="thought_and_utterance",
            messages=messages,
            external_allowed=external_allowed,
            max_tokens=420,
            thinking=self.config.enable_thinking,
            offline_fn=lambda: offline_think(context),
            fallback_fn=lambda: {
                "inner_thought": "",
                "text": "",
                "intent": "silent",
                "emotion": "none",
                "animation_hint": "idle_alive",
                "urge": 0.0,
                "expected_impact": 0.0,
                "information_gap": 0.0,
                "memory_summary": "",
            },
        )

    def reflect(
        self,
        *,
        nodes: list[dict[str, Any]],
        active_opinions: list[dict[str, Any]],
        model: str,
        external_allowed: bool,
    ) -> tuple[dict[str, Any], LLMUsageRecord]:
        messages = build_reflection_messages(nodes, active_opinions)
        return self._call_structured(
            model=model,
            task="reflection",
            messages=messages,
            external_allowed=external_allowed,
            max_tokens=768,
            thinking=self.config.enable_thinking and model == "deepseek-v4-pro",
            offline_fn=lambda: offline_reflect(nodes, active_opinions),
            fallback_fn=lambda: {"insights": []},
        )
