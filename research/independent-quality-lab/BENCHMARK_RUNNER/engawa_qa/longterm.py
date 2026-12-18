"""Long-term virtual-time result post-processing and desktop SQLite DB-size proxy.

DB proxy: a real desktop SQLite database using the same table names/columns as the app's Store
v4 (entries / narrative / api_usage) is filled with rows matching the Java simulation counts.
This is an explicitly labelled PROXY for Android SQLite file size and NOT a device measurement.
"""
from __future__ import annotations

import json
import sqlite3
import tempfile
from pathlib import Path

from .util import rnd, safe_div

SCHEMA = """
CREATE TABLE IF NOT EXISTS entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL,
  weight INTEGER NOT NULL, updated INTEGER NOT NULL, confidence INTEGER NOT NULL DEFAULT 100, disabled INTEGER NOT NULL DEFAULT 0, UNIQUE(kind, body, source));
CREATE TABLE IF NOT EXISTS narrative (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS api_usage (id TEXT PRIMARY KEY, at INTEGER NOT NULL, day TEXT NOT NULL, month TEXT NOT NULL, purpose TEXT NOT NULL,
  model TEXT NOT NULL, outcome TEXT NOT NULL, input_tokens INTEGER, output_tokens INTEGER, hit_tokens INTEGER, cost_micros REAL, reserved_micros INTEGER, price_id TEXT, jpy_per_usd REAL);
"""


def db_proxy_size(horizon: dict, out_path: Path | None = None) -> dict:
    """Create a desktop SQLite file with Store-like tables sized from simulation counts."""
    ext = horizon.get("ext") or {}
    events = int(horizon.get("story_events_stored", 0))
    archive_items = int(ext.get("archive_unique_added") or ext.get("archive_added") or 0)
    total_rows = max(events, archive_items)
    api_calls = int(ext.get("gate_asks", 0))
    works = int(horizon.get("works_retained", 0))
    store_chars = int(horizon.get("store_chars", 0))
    path = out_path or (Path(tempfile.gettempdir()) / "engawa-quality-lab" / "db_proxy.sqlite")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.unlink(missing_ok=True)
    con = sqlite3.connect(str(path))
    try:
        con.executescript("PRAGMA page_size=4096; PRAGMA journal_mode=DELETE; PRAGMA auto_vacuum=FULL;")
        con.executescript(SCHEMA)
        rows = []
        for i in range(total_rows):
            body = f"人工評価用の記憶 {i}: アキラは古い栞を図書室で見つけた。千年前の約束と3人の仲間についての記録。" * 2
            rows.append(("episode" if i % 5 else "long", body, "user" if i % 3 == 0 else "ai", 2 + i % 4, 1767225600000 + i * 60000, 70 + i % 30))
        con.executemany("INSERT OR IGNORE INTO entries(kind, body, source, weight, updated, confidence) VALUES (?,?,?,?,?,?)", rows)
        for w in range(max(1, works)):
            blob = json.dumps({"key": f"work:{w}", "events": max(1, events // max(1, works)), "summary": "x" * max(200, store_chars * 3)})[:4000]
            con.execute("INSERT OR REPLACE INTO narrative(key, value) VALUES (?,?)", (f"work:{w}", blob))
        api_rows = []
        for i in range(min(api_calls, 200000)):
            day = f"2026-{(i // 28) % 12 + 1:02d}-{(i % 28) + 1:02d}"
            api_rows.append((f"call-{i}", 1767225600000 + i * 3600000, day, day[:7], "spontaneous" if i % 3 else "screen", "deepseek-flash",
                             "reported" if i % 7 else "unreported", 420 if i % 7 else None, 180 if i % 7 else None, 200 if i % 7 else None,
                             0.06 if i % 7 else None, 0, "deepseek-flash@2026-12-16/off-peak", 150.0))
        con.executemany("INSERT OR REPLACE INTO api_usage(id, at, day, month, purpose, model, outcome, input_tokens, output_tokens, hit_tokens, cost_micros, reserved_micros, price_id, jpy_per_usd) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", api_rows)
        con.commit()
        try:
            con.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        except sqlite3.Error:
            pass
        entries = con.execute("SELECT COUNT(*) FROM entries").fetchone()[0]
        usage = con.execute("SELECT COUNT(*) FROM api_usage").fetchone()[0]
        pages = con.execute("PRAGMA page_count").fetchone()[0]
        page_size = con.execute("PRAGMA page_size").fetchone()[0]
    finally:
        con.close()
    size = path.stat().st_size
    return {"evidence_type": "proxy_db", "sqlite_file_bytes": size, "page_count": pages, "page_size": page_size,
            "entries_rows": entries, "narrative_rows": max(1, works), "api_usage_rows": usage,
            "note": "Desktop SQLite (same table names/columns as Store v4) with representative rows; not Android SQLite and not measured on device."}


def extract_horizon_row(role: str, hz: dict, db_proxy: dict | None = None) -> dict:
    ext = hz.get("ext") or {}
    row = {
        "role": role, "key": hz.get("key"), "virtual_days": hz.get("virtual_days"), "seconds": hz.get("seconds"),
        "active_hours": hz.get("active_hours"), "sessions": hz.get("sessions"),
        "frames_processed": hz.get("frames_processed"), "frames_per_hour": hz.get("frames_per_hour"),
        "avg_frame_gap_ms": hz.get("avg_frame_gap_ms"),
        "story_notes_applied": hz.get("story_notes_applied"), "story_events_stored": hz.get("story_events_stored"),
        "memory_items_requested": ext.get("archive_items_requested", hz.get("expected_memory_items")),
        "memory_unique_added": ext.get("archive_unique_added", ext.get("archive_added")),
        "archive_total_stored": ext.get("archive_total_stored", ext.get("archive_archived")),
        "archive_active": ext.get("archive_active"), "archive_compressed_bytes": ext.get("archive_compressed_bytes"),
        "archive_index_bytes_est": ext.get("archive_index_bytes_est"), "archive_ram_bytes_est": ext.get("archive_ram_bytes_est"),
        "recall_index_size": hz.get("recall_index_size"), "recall_queries": hz.get("recalls"),
        "recall_hit_rate": hz.get("recall_hit_rate"), "recall_expected_hit_rate": hz.get("recall_expected_hit_rate"),
        "recall_nonempty_rate": hz.get("recall_nonempty_rate"),
        "recall_mean_us": hz.get("recall_mean_us"), "recall_p95_us": hz.get("recall_p95_us"), "recall_max_us": hz.get("recall_max_us"),
        "recall_latency_growth_note": "JVM measured; cold start included in first horizon; device latency unverified",
        "cross_work_labeled_line_rate": hz.get("cross_work_leak_rate"), "cross_work_top1_rate": hz.get("cross_work_top1_rate"),
        "deletion_resurrection_count": hz.get("deletion_resurrection_count"),
        "post_delete_reload_recalls": hz.get("post_delete_reload_recalls"),
        "resume_moments": hz.get("resume_moments"), "utterance_attempts": hz.get("utterance_attempts"),
        "utterances_spoken": hz.get("utterances_spoken"), "utterances_repeat_suppressed": hz.get("utterances_repeat_suppressed"),
        "unique_utterance_templates": hz.get("unique_utterance_templates"),
        "heap_delta_kb_jvm": hz.get("heap_delta_kb"), "store_entries": hz.get("store_entries"), "store_chars": hz.get("store_chars"),
        "archive_queries": ext.get("archive_queries"), "archive_hit_rate": ext.get("archive_hit_rate"),
        "archive_query_mean_us": ext.get("archive_query_mean_us"), "archive_query_p95_us": ext.get("archive_query_p95_us"),
        "archive_query_max_us": ext.get("archive_query_max_us"),
        "first_add_after_delete_reload": ext.get("first_add_after_delete_reload"),
        "add_failures_after_delete_reload_8_tries": ext.get("add_failures_after_delete_reload_8_tries"),
        "deleted_newest_id": ext.get("deleted_newest_id"), "deleted_newest_ok": ext.get("deleted_newest_ok"),
        "deleted_work_rows": ext.get("deleted_work_rows"),
        "add_after_deleting_newest_then_reload": ext.get("add_after_deleting_newest_then_reload"),
        "second_add_after_deleting_newest_then_reload": ext.get("second_add_after_deleting_newest_then_reload"),
        "add_after_newest_delete_fails": ext.get("add_after_newest_delete_fails"),
        "bus_offers": ext.get("bus_offers"), "bus_max_size": ext.get("bus_max_size"), "bus_capacity": ext.get("bus_capacity"),
        "bus_evicted": ext.get("bus_evicted"), "bus_expired": ext.get("bus_expired"), "bus_final_size": ext.get("bus_final_size"),
        "bus_invalid_order": ext.get("bus_invalid_order"),
        "gate_frames": ext.get("gate_frames"), "gate_asks": ext.get("gate_asks"), "gate_locals": ext.get("gate_locals"),
        "gate_local_rate": ext.get("gate_local_rate"), "gate_calls_per_hour": ext.get("gate_calls_per_hour"),
        "gate_periodic_asks": ext.get("gate_periodic_asks"), "gate_saved_tokens_est": ext.get("gate_saved_tokens_est"),
        "estimated_api_cost_usd": ext.get("estimated_api_cost_usd"), "estimated_api_cost_jpy": ext.get("estimated_api_cost_jpy"),
        "estimated_api_cost_jpy_per_30days": ext.get("estimated_api_cost_jpy_per_30days"),
        "api_cost_basis": ext.get("api_cost_basis", "estimate only"),
        "emotion_events": ext.get("emotion_events"), "emotion_final_dominant": ext.get("emotion_final_dominant"),
        "presence_motions": ext.get("presence_motions"), "presence_invalid_ids": ext.get("presence_invalid_ids"),
        "audio_windows": ext.get("audio_windows"), "audio_published": ext.get("audio_published"),
        "audio_max_channel_depth": ext.get("audio_max_channel_depth"), "audio_dropped_total": ext.get("audio_dropped_total"),
        "audio_channels_bounded": ext.get("audio_channels_bounded"),
        "evidence_type": "measured_jvm_virtual_time" if ext or hz else "not_implemented",
        "db_proxy": db_proxy,
    }
    return row


def build_longterm_section(raw_by_role: dict) -> dict:
    """raw_by_role: role -> longterm JSON from QualityHarness (or None)."""
    roles = {}
    for role, raw in raw_by_role.items():
        if not raw:
            roles[role] = {"available": False, "reason": "long-term simulator needs pure-JVM NarrativeMemory (not present in this ref)"}
            continue
        rows = []
        for hz in raw.get("horizons", []):
            proxy = db_proxy_size(hz)
            rows.append(extract_horizon_row(role, hz, proxy))
        roles[role] = {"available": True, "evidence_type": "measured_jvm_virtual_time", "horizons": rows}
    return {
        "schema": "engawa-quality-lab/longterm/1.0",
        "mode": "virtual_time",
        "disclosure": "仮想時間によるJVMシミュレーション。記憶とイベント件数は実際に増加させる。実機の発熱・電池消費・描画負荷、"
                      "Android SQLiteの実容量、実API費用・レイテンシは未検証。DB容量は同スキーマのデスクトップSQLiteによる代理計測。",
        "horizon_definitions": [
            {"key": "1h", "label": "1時間", "seconds": 3600, "active_hours": 1},
            {"key": "10h", "label": "10時間", "seconds": 36000, "active_hours": 10},
            {"key": "100h", "label": "100時間", "seconds": 360000, "active_hours": 100},
            {"key": "30d", "label": "30日", "seconds": 2592000, "days": 30, "active_hours_per_day": 3, "active_hours": 90},
            {"key": "90d", "label": "90日", "seconds": 7776000, "days": 90, "active_hours_per_day": 3, "active_hours": 270},
            {"key": "365d", "label": "365日", "seconds": 31536000, "days": 365, "active_hours_per_day": 3, "active_hours": 1095},
        ],
        "assumptions": {
            "frames_per_hour": 300, "avg_frame_gap_ms": 12000, "memory_items_per_hour": 10, "story_notes_per_hour": 4,
            "utterances_per_hour_proxy": 10, "session_length": "90分 (連続) / 1日2セッション (30日以上)",
            "active_hours_per_day_long_horizons": 3,
            "screen_change_analyzer_sampling": "QualityHarness long-term は共通 ContextEngine/EventDetector を全フレームに適用。"
                                                "Phase9Ext のアーカイブ・イベントバス・APIゲートは別シミュレーション。",
            "workload_note": "人工的な合成負荷。実利用の分布ではなく、増加傾向・上限・劣化点を測るための固定条件。",
        },
        "roles": roles,
    }
