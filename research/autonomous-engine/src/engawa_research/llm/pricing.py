"""DeepSeek API pricing table and cost calculation (verified 2026-12-15).

Rates are USD per 1,000,000 tokens from api-docs.deepseek.com / Engawa UsageBudget.java.
Peak hours: Mon-Fri 01:00-04:00 UTC and 06:00-10:00 UTC (excl. Chinese public holidays).
Off-peak hours: all other times (50% lower than peak).
"""
from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class ModelRates:
    input_cache_hit_per_m: float
    input_cache_miss_per_m: float
    output_per_m: float


# Checked 2026-12-15; matches Engawa UsageBudget.java upper-bound peak estimate ($0.30 / $1.20)
DEEPSEEK_PRICING_USD_PER_M: dict[str, dict[str, ModelRates]] = {
    "deepseek-flash": {
        "off_peak": ModelRates(input_cache_hit_per_m=0.003, input_cache_miss_per_m=0.15, output_per_m=0.60),
        "peak": ModelRates(input_cache_hit_per_m=0.006, input_cache_miss_per_m=0.30, output_per_m=1.20),
    },
    "deepseek-v4-pro": {
        "off_peak": ModelRates(input_cache_hit_per_m=0.022, input_cache_miss_per_m=0.66, output_per_m=1.98),
        "peak": ModelRates(input_cache_hit_per_m=0.044, input_cache_miss_per_m=1.32, output_per_m=3.96),
    },
}


def get_rates(model: str, tier: str = "off_peak") -> ModelRates:
    model_table = DEEPSEEK_PRICING_USD_PER_M.get(model, DEEPSEEK_PRICING_USD_PER_M["deepseek-flash"])
    return model_table.get(tier, model_table["off_peak"])


def estimate_tokens(text: str) -> int:
    """Conservative token approximation for Japanese/ASCII mixed text."""
    if not text:
        return 0
    return max(1, int(len(text) * 1.15))


def calculate_cost_usd(
    model: str,
    prompt_tokens: int,
    completion_tokens: int,
    cache_hit_tokens: int = 0,
    tier: str = "off_peak",
) -> float:
    rates = get_rates(model, tier)
    hit = max(0, min(prompt_tokens, cache_hit_tokens))
    miss = max(0, prompt_tokens - hit)
    return (
        hit * rates.input_cache_hit_per_m
        + miss * rates.input_cache_miss_per_m
        + max(0, completion_tokens) * rates.output_per_m
    ) / 1_000_000.0
