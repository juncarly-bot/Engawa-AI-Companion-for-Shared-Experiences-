"""Deterministic content-addressed SQLite + JSONL cache for DeepSeek responses."""
from __future__ import annotations

import hashlib
import json
import sqlite3
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


@dataclass
class CacheEntry:
    cache_key: str
    model: str
    task: str
    response_json: dict[str, Any]
    prompt_tokens: int
    cache_hit_tokens: int
    completion_tokens: int
    latency_ms: float
    is_live_deepseek: bool
    source_label: str
    created_at: str


def make_cache_key(
    *,
    model: str,
    task: str,
    messages: list[dict[str, str]],
    thinking: bool = False,
    response_format: str = "json_object",
) -> str:
    canonical = json.dumps(
        {
            "model": model,
            "task": task,
            "messages": messages,
            "thinking": thinking,
            "response_format": response_format,
        },
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


class DeepSeekCache:
    """Thread-safe local SQLite cache with optional JSONL export/import for Colab reproducibility."""

    def __init__(self, db_path: str | Path = ":memory:") -> None:
        self.db_path = str(db_path)
        if self.db_path != ":memory:":
            Path(self.db_path).parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(self.db_path, check_same_thread=False)
        self._conn.execute(
            """
            CREATE TABLE IF NOT EXISTS llm_cache (
                cache_key TEXT PRIMARY KEY,
                model TEXT NOT NULL,
                task TEXT NOT NULL,
                response_json TEXT NOT NULL,
                prompt_tokens INTEGER NOT NULL,
                cache_hit_tokens INTEGER NOT NULL,
                completion_tokens INTEGER NOT NULL,
                latency_ms REAL NOT NULL,
                is_live_deepseek INTEGER NOT NULL,
                source_label TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """
        )
        self._conn.commit()
        self.hits = 0
        self.misses = 0

    def get(self, cache_key: str) -> CacheEntry | None:
        row = self._conn.execute(
            """
            SELECT cache_key, model, task, response_json, prompt_tokens, cache_hit_tokens,
                   completion_tokens, latency_ms, is_live_deepseek, source_label, created_at
            FROM llm_cache WHERE cache_key = ?
            """,
            (cache_key,),
        ).fetchone()
        if row is None:
            self.misses += 1
            return None
        self.hits += 1
        return CacheEntry(
            cache_key=row[0],
            model=row[1],
            task=row[2],
            response_json=json.loads(row[3]),
            prompt_tokens=int(row[4]),
            cache_hit_tokens=int(row[5]),
            completion_tokens=int(row[6]),
            latency_ms=float(row[7]),
            is_live_deepseek=bool(row[8]),
            source_label=row[9],
            created_at=row[10],
        )

    def put(
        self,
        *,
        cache_key: str,
        model: str,
        task: str,
        response_json: dict[str, Any],
        prompt_tokens: int,
        cache_hit_tokens: int,
        completion_tokens: int,
        latency_ms: float,
        is_live_deepseek: bool,
        source_label: str,
    ) -> CacheEntry:
        entry = CacheEntry(
            cache_key=cache_key,
            model=model,
            task=task,
            response_json=response_json,
            prompt_tokens=prompt_tokens,
            cache_hit_tokens=cache_hit_tokens,
            completion_tokens=completion_tokens,
            latency_ms=latency_ms,
            is_live_deepseek=is_live_deepseek,
            source_label=source_label,
            created_at=datetime.now(timezone.utc).isoformat(),
        )
        self._conn.execute(
            """
            INSERT OR REPLACE INTO llm_cache
            (cache_key, model, task, response_json, prompt_tokens, cache_hit_tokens,
             completion_tokens, latency_ms, is_live_deepseek, source_label, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                entry.cache_key,
                entry.model,
                entry.task,
                json.dumps(entry.response_json, ensure_ascii=False, separators=(",", ":")),
                entry.prompt_tokens,
                entry.cache_hit_tokens,
                entry.completion_tokens,
                entry.latency_ms,
                1 if entry.is_live_deepseek else 0,
                entry.source_label,
                entry.created_at,
            ),
        )
        self._conn.commit()
        return entry

    def export_jsonl(self, path: str | Path) -> int:
        out = Path(path)
        out.parent.mkdir(parents=True, exist_ok=True)
        rows = self._conn.execute(
            """
            SELECT cache_key, model, task, response_json, prompt_tokens, cache_hit_tokens,
                   completion_tokens, latency_ms, is_live_deepseek, source_label, created_at
            FROM llm_cache ORDER BY created_at, cache_key
            """
        ).fetchall()
        with out.open("w", encoding="utf-8") as fh:
            for row in rows:
                entry = CacheEntry(
                    row[0], row[1], row[2], json.loads(row[3]),
                    int(row[4]), int(row[5]), int(row[6]), float(row[7]),
                    bool(row[8]), row[9], row[10],
                )
                fh.write(json.dumps(asdict(entry), ensure_ascii=False) + "\n")
        return len(rows)

    def import_jsonl(self, path: str | Path) -> int:
        src = Path(path)
        if not src.exists():
            return 0
        count = 0
        with src.open("r", encoding="utf-8") as fh:
            for line in fh:
                line = line.strip()
                if not line:
                    continue
                d = json.loads(line)
                self.put(
                    cache_key=d["cache_key"],
                    model=d["model"],
                    task=d["task"],
                    response_json=d["response_json"],
                    prompt_tokens=int(d.get("prompt_tokens", 0)),
                    cache_hit_tokens=int(d.get("cache_hit_tokens", 0)),
                    completion_tokens=int(d.get("completion_tokens", 0)),
                    latency_ms=float(d.get("latency_ms", 0.0)),
                    is_live_deepseek=bool(d.get("is_live_deepseek", False)),
                    source_label=str(d.get("source_label", "imported")),
                )
                count += 1
        return count

    def count(self) -> int:
        return int(self._conn.execute("SELECT COUNT(*) FROM llm_cache").fetchone()[0])

    def close(self) -> None:
        self._conn.close()
