#!/usr/bin/env python3
"""Host benchmark for Engawa PC Companion Bridge (synthetic target game).

Measures on THIS host:
  * 0.5 / 1 / 2 / 5 fps and adaptive observation (Mode A)
  * Mode A vs B vs C at 2 fps and adaptive
  * bridge CPU/RAM (process, ResourceSampler), GPU engine counters (PDH), network bytes,
    recognition latency, RTT/clock sync, event/dedup/schema results, and synthetic target FPS.
All reported numbers come from actual runs; estimates for other environments live in docs.

Run with the project venv (cryptography + jsonschema):
  python scripts/benchmark.py --duration 15 --out-dir results/benchmark
"""
from __future__ import annotations

import argparse
import ctypes
import json
import os
import platform
import shutil
import socket
import statistics
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Optional

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "clients"))
import receiver_client  # type: ignore  # noqa: E402

BRIDGE_EXE = ROOT / "src" / "Engawa.PcBridge" / "bin" / "Release" / "net10.0-windows10.0.19041.0" / "Engawa.PcBridge.exe"
GAME_EXE = ROOT / "src" / "Engawa.TargetGame" / "bin" / "Release" / "net10.0-windows" / "Engawa.TargetGame.exe"
SAMPLER_EXE = ROOT / "src" / "Engawa.GpuSampler" / "bin" / "Release" / "net10.0-windows" / "Engawa.GpuSampler.exe"
SCHEMA = ROOT / "protocol" / "EVENT_SCHEMA.json"

DEFAULT_WEIGHTS_CANDIDATES = [
    Path(os.environ.get("ENGAWA_STAGE6_WEIGHTS", "")),
    ROOT.parents[2] / "Engawa-research-stage6" / "research" / "real-world-cognition-lab" / "stage6" / "weights",
    ROOT.parents[2] / "Engawa-research-stage6" / "weights",
]

RUN_SPECS = [
    {"id": "A_0.5fps", "kind": "capture", "mode": "A", "fps": "0.5"},
    {"id": "A_1fps", "kind": "capture", "mode": "A", "fps": "1"},
    {"id": "A_2fps", "kind": "capture", "mode": "A", "fps": "2"},
    {"id": "A_5fps", "kind": "capture", "mode": "A", "fps": "5"},
    {"id": "A_adaptive", "kind": "capture", "mode": "A", "fps": "adaptive"},
    {"id": "B_2fps", "kind": "capture", "mode": "B", "fps": "2"},
    {"id": "C_2fps", "kind": "capture", "mode": "C", "fps": "2"},
    {"id": "B_adaptive", "kind": "capture", "mode": "B", "fps": "adaptive"},
    {"id": "C_adaptive", "kind": "capture", "mode": "C", "fps": "adaptive"},
]


def clean_dir(path: Path) -> Path:
    """Create a fresh directory, clearing read-only flags / transient Windows locks if needed."""
    if path.exists():
        def onexc(func, p, exc):
            try:
                os.chmod(p, 0o700)
                func(p)
            except Exception:
                pass
        try:
            shutil.rmtree(path, onexc=onexc)
        except Exception:
            pass
        if path.exists():
            path = path.with_name(path.name + f"_{int(time.time() * 1000) % 100000}")
    path.mkdir(parents=True, exist_ok=True)
    return path


def now_ms() -> int:
    return int(time.time() * 1000)


def free_port() -> int:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def wait_for(predicate, timeout: float, interval: float = 0.05) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if predicate():
            return True
        time.sleep(interval)
    return predicate()


def find_window(title: str) -> int:
    try:
        return int(ctypes.windll.user32.FindWindowW(None, title))
    except Exception:
        return 0


def close_game(proc: subprocess.Popen) -> None:
    if proc.poll() is not None:
        return
    try:
        hwnd = ctypes.windll.user32.FindWindowW(None, "Engawa Target Game")
        if hwnd:
            ctypes.windll.user32.PostMessageW(hwnd, 0x0010, 0, 0)  # WM_CLOSE
    except Exception:
        pass
    try:
        proc.wait(timeout=3)
    except subprocess.TimeoutExpired:
        proc.kill()
        try:
            proc.wait(timeout=2)
        except Exception:
            pass


def terminate(proc: Optional[subprocess.Popen]) -> None:
    if proc is None or proc.poll() is not None:
        return
    try:
        proc.terminate()
        proc.wait(timeout=2)
    except Exception:
        try:
            proc.kill()
        except Exception:
            pass


def read_json(path: Path) -> Optional[dict[str, Any]]:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return None


def read_jsonl(path: Path) -> list[dict[str, Any]]:
    rows = []
    if path.exists():
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            line = line.strip()
            if not line:
                continue
            try:
                rows.append(json.loads(line))
            except Exception:
                pass
    return rows


def pct(values: list[float], p: float) -> Optional[float]:
    if not values:
        return None
    s = sorted(values)
    idx = min(len(s) - 1, max(0, int(-(-p * len(s) // 1)) - 1))
    return s[idx]


def gpu_summary(samples: list[dict[str, Any]]) -> dict[str, Any]:
    if not samples:
        return {"samples": 0, "gpu_3d_avg_pct": None, "gpu_3d_p95_pct": None, "gpu_all_avg_pct": None, "bridge_gpu_avg_pct": None}
    g3 = [float(s.get("gpu_3d_util_sum_pct", 0.0)) for s in samples]
    ga = [float(s.get("gpu_all_util_sum_pct", 0.0)) for s in samples]
    bg = [float(s.get("bridge_gpu_util_sum_pct", 0.0)) for s in samples]
    return {
        "samples": len(samples),
        "gpu_3d_avg_pct": round(statistics.mean(g3), 3),
        "gpu_3d_p95_pct": round(pct(g3, 0.95) or 0.0, 3),
        "gpu_all_avg_pct": round(statistics.mean(ga), 3),
        "bridge_gpu_avg_pct": round(statistics.mean(bg), 3),
    }


def collect_host_info() -> dict[str, Any]:
    info: dict[str, Any] = {"platform": platform.platform(), "python": sys.version.split()[0], "logical_processors": os.cpu_count()}
    try:
        ps = (
            "$cpu=(Get-CimInstance Win32_Processor | Select-Object -First 1).Name;"
            "$cs=Get-CimInstance Win32_ComputerSystem;"
            "$gpu=(Get-CimInstance Win32_VideoController | Select-Object -First 1).Name;"
            "$os=(Get-CimInstance Win32_OperatingSystem).Caption;"
            "@{cpu=$cpu; gpu=$gpu; os=$os; total_ram_gb=[math]::Round($cs.TotalPhysicalMemory/1GB,2); "
            "physical_memory_gb=[math]::Round($cs.PhysicalMemory/1GB,2); model=$cs.Model} | ConvertTo-Json -Compress"
        )
        out = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, text=True, timeout=20)
        for line in reversed(out.stdout.splitlines()):
            line = line.strip()
            if line.startswith("{"):
                info.update(json.loads(line))
                break
    except Exception as exc:
        info["wmi_error"] = str(exc)
    try:
        out = subprocess.run(["dotnet", "--version"], capture_output=True, text=True, timeout=10)
        info["dotnet_sdk"] = out.stdout.strip()
    except Exception:
        pass
    return info


def start_gpu_sampler(run_dir: Path, samples: int, bridge_pid: Optional[int]) -> tuple[Optional[subprocess.Popen], Path, Path]:
    out = run_dir / "gpu_samples.jsonl"
    ready = run_dir / "gpu.ready"
    for p in (out, ready):
        if p.exists():
            p.unlink()
    args = [str(SAMPLER_EXE), "--out", str(out), "--ready-file", str(ready), "--samples", str(samples), "--interval-ms", "1000"]
    if bridge_pid:
        args += ["--bridge-pid", str(bridge_pid)]
    proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    ok = wait_for(ready.exists, 15.0, 0.05)
    if not ok:
        terminate(proc)
        return None, out, ready
    return proc, out, ready


def run_baseline(run_id: str, duration: float, window: float, fps_cap: float, raw_dir: Path) -> dict[str, Any]:
    d = clean_dir(raw_dir / run_id)
    sampler, gpu_path, _ = start_gpu_sampler(d, int(duration + 25), None)
    trigger_path = d / "trigger"
    game_log = d / "game.json"
    game = subprocess.Popen([
        str(GAME_EXE), "--trigger-file", str(trigger_path), "--measure-seconds", f"{window:.3f}",
        "--duration", "90", "--fps-cap", f"{fps_cap:g}", "--log", str(game_log),
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    window_ok = wait_for(lambda: find_window("Engawa Target Game") != 0, 10.0, 0.05)
    time.sleep(1.6)
    trigger_ms = now_ms()
    trigger_path.write_text("go", encoding="utf-8")
    end = time.monotonic() + window
    while time.monotonic() < end:
        time.sleep(0.05)
    trigger_end_ms = trigger_ms + int(window * 1000)
    time.sleep(1.4)  # allow trailing GPU sample
    close_game(game)
    terminate(sampler)
    gpu_samples = [s for s in read_jsonl(gpu_path) if trigger_ms <= int(s.get("timestamp_ms", 0)) <= trigger_end_ms + 350]
    game_data = read_json(game_log) or {}
    return {
        "run_id": run_id, "kind": "baseline", "window_s": window, "fps_cap": fps_cap, "trigger_epoch_ms": trigger_ms,
        "window_ok": window_ok, "game": game_data, "gpu_samples": gpu_samples, "gpu": gpu_summary(gpu_samples),
        "game_log_exists": game_log.exists(),
    }


def run_capture(spec: dict[str, Any], duration: float, window: float, fps_cap: float, weights: Optional[Path],
                raw_dir: Path) -> dict[str, Any]:
    run_id = spec["id"]
    d = clean_dir(raw_dir / run_id)
    port = free_port()
    invite_path = d / "invite.json"
    bridge_summary_path = d / "bridge_summary.json"
    bridge_log = d / "bridge.log"
    game_log = d / "game.json"
    trigger_path = d / "trigger"
    events_path = d / "events.jsonl"
    state_path = d / "client_state.json"

    bridge_args = [
        str(BRIDGE_EXE), "headless", "--listen", "127.0.0.1", "--port", str(port),
        "--target", "Engawa Target Game", "--mode", spec["mode"], "--fps", spec["fps"],
        "--consent-screen", "--ocr", "true",
        "--duration", f"{duration + 1.2:.3f}", "--connect-timeout", "30",
        "--invite-out", str(invite_path), "--summary-out", str(bridge_summary_path),
        "--log-out", str(bridge_log), "--state-dir", str(d / "state"),
    ]
    if spec["mode"] == "C" and weights is not None:
        bridge_args += ["--model-dir", str(weights)]
    bridge = subprocess.Popen(bridge_args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not wait_for(invite_path.exists, 15.0, 0.05) or not invite_path.exists():
        terminate(bridge)
        return {"run_id": run_id, "spec": spec, "error": "bridge_did_not_create_invite"}
    invite = json.loads(invite_path.read_text(encoding="utf-8"))

    sampler, gpu_path, _ = start_gpu_sampler(d, int(duration + 25), bridge.pid)

    game = subprocess.Popen([
        str(GAME_EXE), "--trigger-file", str(trigger_path), "--measure-seconds", f"{window:.3f}",
        "--duration", "90", "--fps-cap", f"{fps_cap:g}", "--log", str(game_log),
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    window_ok = wait_for(lambda: find_window("Engawa Target Game") != 0, 10.0, 0.05)
    time.sleep(1.6)

    client = receiver_client.BridgeClient("127.0.0.1", port, schema_path=SCHEMA, out_path=events_path,
                                          ping_interval=1.0, log=None, name="Benchmark receiver (Android-compatible)")
    connect_error: Optional[str] = None
    trigger_ms = 0
    trigger_end_ms = 0
    early_disconnect = False
    try:
        client.connect_pair(invite, state_path=state_path)
        trigger_ms = now_ms()
        trigger_path.write_text("go", encoding="utf-8")
        end = time.monotonic() + window
        while time.monotonic() < end:
            if client.disconnected.is_set():
                early_disconnect = True
                break
            time.sleep(0.05)
        trigger_end_ms = trigger_ms + int(window * 1000)
        time.sleep(1.4)  # trailing GPU sample while bridge finishes its own duration
    except Exception as exc:
        connect_error = f"{type(exc).__name__}: {exc}"
        try:
            trigger_ms = now_ms()
            trigger_path.write_text("go", encoding="utf-8")
        except Exception:
            pass
    try:
        client.close(graceful=True)
    except Exception:
        pass
    receiver_summary = client.summary()

    try:
        bridge_rc = bridge.wait(timeout=max(8.0, duration + 6.0))
    except subprocess.TimeoutExpired:
        bridge_rc = None
        terminate(bridge)
    close_game(game)
    try:
        game_rc = game.wait(timeout=6.0)
    except Exception:
        terminate(game)
        game_rc = None
    terminate(sampler)

    gpu_samples = [s for s in read_jsonl(gpu_path) if trigger_ms and trigger_ms <= int(s.get("timestamp_ms", 0)) <= trigger_end_ms + 350]
    bridge_wrap = read_json(bridge_summary_path) or {}
    game_data = read_json(game_log) or {}
    return {
        "run_id": run_id, "spec": spec, "kind": "capture", "window_s": window, "fps_cap": fps_cap,
        "port": port, "trigger_epoch_ms": trigger_ms, "window_ok": window_ok, "connect_error": connect_error,
        "early_disconnect": early_disconnect, "bridge_exit_code": bridge_rc, "game_exit_code": game_rc,
        "bridge": bridge_wrap, "receiver": receiver_summary if not connect_error else {"error": connect_error},
        "game": game_data, "game_log_exists": game_log.exists(), "gpu_samples": gpu_samples, "gpu": gpu_summary(gpu_samples),
    }


def derive_row(raw: dict[str, Any], baseline_fps: Optional[float], baseline_p99_ms: Optional[float]) -> dict[str, Any]:
    spec = raw.get("spec", {})
    bridge = raw.get("bridge", {}) or {}
    summary = bridge.get("summary", {}) or {}
    cap = summary.get("capture", {}) or {}
    srv = summary.get("server", {}) or {}
    res = summary.get("resources", {}) or {}
    rcv = raw.get("receiver", {}) or {}
    game = raw.get("game", {}) or {}
    gpu = raw.get("gpu", {}) or {}
    observed = float(cap.get("observing_seconds") or 0.0)
    obs_min = observed / 60.0 if observed > 0 else 0.0
    rtt = rcv.get("rtt_ms") or {}
    off = rcv.get("clock_offset_server_minus_client_ms") or {}
    fps_avg = game.get("measured_fps_avg")
    p99 = game.get("frame_ms_p99")
    delta_fps = round(fps_avg - baseline_fps, 3) if fps_avg is not None and baseline_fps is not None else None
    delta_fps_pct = round((fps_avg - baseline_fps) / baseline_fps * 100.0, 2) if fps_avg is not None and baseline_fps else None
    row = {
        "run_id": raw["run_id"], "mode": spec.get("mode"), "fps_mode": spec.get("fps"),
        "window_s": raw.get("window_s"), "observed_s": round(observed, 3),
        "frames_captured": cap.get("frames_captured"), "capture_fps_actual": cap.get("capture_fps_actual"),
        "ocr_runs": cap.get("ocr_runs"), "onnx_runs": cap.get("onnx_runs"), "onnx_available": cap.get("onnx_available"),
        "events_generated": cap.get("events_generated"), "events_accepted": cap.get("events_accepted"),
        "events_received": rcv.get("events_received"), "events_unique": rcv.get("unique_events"),
        "events_per_min": round((rcv.get("unique_events") or 0) / obs_min, 2) if obs_min > 0 else None,
        "dedup_pc": cap.get("dedup_suppressed"), "dedup_receiver": rcv.get("duplicates_suppressed"),
        "schema_errors": rcv.get("schema_errors_count"), "protocol_errors": rcv.get("protocol_errors_count"),
        "bytes_raw": srv.get("outbound_raw_bytes"), "bytes_payload": srv.get("outbound_payload_bytes"),
        "bytes_per_min_raw": round((srv.get("outbound_raw_bytes") or 0) / obs_min, 1) if obs_min > 0 else None,
        "bytes_per_min_payload": round((srv.get("outbound_payload_bytes") or 0) / obs_min, 1) if obs_min > 0 else None,
        "budget_spent": srv.get("budget_spent_bytes_total"),
        "budget_dropped_events": cap.get("events_budget_dropped"), "budget_dropped_media": cap.get("media_budget_dropped"),
        "media_included": cap.get("media_frames_included"), "images_received": rcv.get("images_received"),
        "images_saved": rcv.get("images_saved"),
        "bridge_cpu_avg_one_core_pct": res.get("bridge_cpu_avg_pct_one_core"),
        "bridge_cpu_avg_all_cores_pct": res.get("bridge_cpu_avg_pct_all_cores"),
        "bridge_ram_avg_mb": res.get("bridge_ram_avg_mb"), "bridge_ram_peak_mb": res.get("bridge_ram_peak_mb"),
        "gpu_3d_avg_pct": gpu.get("gpu_3d_avg_pct"), "gpu_3d_p95_pct": gpu.get("gpu_3d_p95_pct"),
        "gpu_all_avg_pct": gpu.get("gpu_all_avg_pct"), "bridge_gpu_avg_pct": gpu.get("bridge_gpu_avg_pct"),
        "gpu_samples": gpu.get("samples"),
        "capture_ms_avg": cap.get("capture_ms_avg"), "diff_ms_avg": cap.get("diff_ms_avg"),
        "ocr_ms_avg": cap.get("ocr_ms_avg"), "ocr_ms_p95": cap.get("ocr_ms_p95"),
        "onnx_ms_avg": cap.get("onnx_ms_avg"), "onnx_ms_p95": cap.get("onnx_ms_p95"),
        "recognition_ms_avg": cap.get("recognition_ms_avg"), "recognition_ms_p95": cap.get("recognition_ms_p95"),
        "change_score_avg": cap.get("change_score_avg"), "change_score_max": cap.get("change_score_max"),
        "adaptive_burst_entries": cap.get("adaptive_burst_entries"),
        "rtt_avg_ms": rtt.get("avg"), "rtt_p95_ms": rtt.get("p95"), "rtt_count": rtt.get("count"),
        "clock_offset_avg_ms": off.get("avg"),
        "clock_offset_abs_max_ms": max(abs(off.get("min") or 0.0), abs(off.get("max") or 0.0)) if off.get("count") else None,
        "game_fps_avg": fps_avg, "game_frame_p50_ms": game.get("frame_ms_p50"),
        "game_frame_p95_ms": game.get("frame_ms_p95"), "game_frame_p99_ms": p99,
        "game_frame_max_ms": game.get("frame_ms_max"),
        "game_drops_over_1_5x_budget": game.get("frame_drops_over_1_5x_budget"),
        "game_measured_seconds": game.get("measured_seconds"),
        "game_working_set_mb": game.get("working_set_mb"), "game_cpu_seconds": game.get("process_cpu_seconds"),
        "delta_game_fps_vs_baseline": delta_fps, "delta_game_fps_pct_vs_baseline": delta_fps_pct,
        "delta_game_p99_ms_vs_baseline": round(p99 - baseline_p99_ms, 3) if p99 is not None and baseline_p99_ms is not None else None,
        "event_type_counts": rcv.get("event_type_counts"),
    }
    checks = {
        "bridge_exit_zero": raw.get("bridge_exit_code") == 0,
        "game_log_present": bool(raw.get("game_log_exists")),
        "schema_clean": (rcv.get("schema_errors_count") == 0) and not rcv.get("error"),
        "protocol_clean": (rcv.get("protocol_errors_count") == 0) and not rcv.get("error"),
        "frames_captured_positive": (cap.get("frames_captured") or 0) > 0,
        "rtt_samples_present": (rtt.get("count") or 0) > 0,
    }
    if spec.get("mode") in ("A", "C"):
        checks["ocr_ran"] = (cap.get("ocr_runs") or 0) > 0
    if spec.get("mode") == "C":
        checks["onnx_ran"] = bool(cap.get("onnx_available")) and (cap.get("onnx_runs") or 0) > 0
    if spec.get("mode") == "B":
        checks["images_received"] = (rcv.get("images_received") or 0) > 0
    row["checks"] = checks
    row["all_checks_passed"] = all(checks.values())
    return row


def write_tables_markdown(result: dict[str, Any], path: Path) -> None:
    base = result["baseline"]
    rows = result["runs"]
    lines = []
    lines.append("# Host benchmark tables (auto-generated by scripts/benchmark.py)\n")
    lines.append(f"Host: {result['host'].get('cpu')} / {result['host'].get('gpu')} / RAM {result['host'].get('total_ram_gb')} GB / {result['host'].get('os')}\n")
    lines.append(f"Baseline (no bridge): {base['fps_avg']:.2f} fps avg, p50 {base['p50_ms']:.2f} ms, p95 {base['p95_ms']:.2f} ms, p99 {base['p99_ms']:.2f} ms, drops>1.5x budget {base['mean_drops_1_5x']:.1f}/run; window {result['methodology']['window_s']} s per run.\n")
    lines.append("\n## Mode A: observation rate comparison\n")
    lines.append("| Run | Actual capture fps | Frames | OCR runs | Unique events | Events/min | Wire bytes/min | Bridge CPU (% 1 core) | Bridge RAM avg MB | GPU 3D avg % | Target FPS avg | ΔFPS vs base | p99 frame ms | Δp99 ms | Recognition avg / p95 ms | RTT avg ms |")
    lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|")
    for r in rows:
        if r["mode"] != "A":
            continue
        lines.append("| {run_id} | {capture_fps_actual:.2f} | {frames} | {ocr} | {ev} | {epm} | {bpm} | {cpu:.2f} | {ram:.1f} | {gpu:.2f} | {fps:.2f} | {dfps:+.2f} | {p99:.2f} | {dp99:+.2f} | {ra:.1f} / {rp:.1f} | {rtt:.2f} |".format(
            run_id=r["run_id"], capture_fps_actual=r["capture_fps_actual"] or 0, frames=r["frames_captured"] or 0,
            ocr=r["ocr_runs"] or 0, ev=r["events_unique"] or 0, epm=r["events_per_min"] or 0, bpm=r["bytes_per_min_raw"] or 0,
            cpu=r["bridge_cpu_avg_one_core_pct"] or 0, ram=r["bridge_ram_avg_mb"] or 0, gpu=r["gpu_3d_avg_pct"] or 0,
            fps=r["game_fps_avg"] or 0, dfps=r["delta_game_fps_vs_baseline"] or 0, p99=r["game_frame_p99_ms"] or 0,
            dp99=r["delta_game_p99_ms_vs_baseline"] or 0, ra=r["recognition_ms_avg"] or 0, rp=r["recognition_ms_p95"] or 0, rtt=r["rtt_avg_ms"] or 0))
    lines.append("\n## Method comparison (Mode A/B/C)\n")
    lines.append("| Run | Mode | Cadence | Actual capture fps | OCR runs | ONNX runs | Unique events | Images recv. | Wire bytes/min | Bridge CPU (% 1 core) | GPU 3D avg % | Target FPS avg | ΔFPS | Recognition avg ms |")
    lines.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for r in rows:
        if r["run_id"] not in ("A_2fps", "B_2fps", "C_2fps", "A_adaptive", "B_adaptive", "C_adaptive"):
            continue
        lines.append("| {run_id} | {mode} | {fps_mode} | {capfps:.2f} | {ocr} | {onnx} | {ev} | {img} | {bpm:.1f} | {cpu:.2f} | {gpu:.2f} | {gfps:.2f} | {dfps:+.2f} | {ra:.1f} |".format(
            run_id=r["run_id"], mode=r["mode"], fps_mode=r["fps_mode"], capfps=r["capture_fps_actual"] or 0,
            ocr=r["ocr_runs"] or 0, onnx=r["onnx_runs"] or 0, ev=r["events_unique"] or 0, img=r["images_received"] or 0,
            bpm=r["bytes_per_min_raw"] or 0, cpu=r["bridge_cpu_avg_one_core_pct"] or 0, gpu=r["gpu_3d_avg_pct"] or 0,
            gfps=r["game_fps_avg"] or 0, dfps=r["delta_game_fps_vs_baseline"] or 0, ra=r["recognition_ms_avg"] or 0))
    lines.append("\n## Checks and extra metrics\n")
    lines.append("| Run | Checks | Events received / unique / dedup recv | Dedup PC | Schema err | Budget dropped e/m | Clock offset abs max ms | Bridge RAM peak MB |")
    lines.append("|---|---|---:|---:|---:|---:|---:|---:|")
    for r in rows:
        lines.append(f"| {r['run_id']} | {'PASS' if r['all_checks_passed'] else 'FAIL'} | {r['events_received']} / {r['events_unique']} / {r['dedup_receiver']} | {r['dedup_pc']} | {r['schema_errors']} | {r['budget_dropped_events']}/{r['budget_dropped_media']} | {r['clock_offset_abs_max_ms']} | {r['bridge_ram_peak_mb']} |")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--duration", type=float, default=15.0, help="Nominal observation seconds (window = duration + 1.1 s)")
    ap.add_argument("--fps-cap", type=float, default=60.0, help="Synthetic target game FPS cap")
    ap.add_argument("--out-dir", type=Path, default=ROOT / "results" / "benchmark")
    ap.add_argument("--weights", type=Path, default=None, help="Stage-6 weights dir for Mode C ONNX")
    ap.add_argument("--runs", default="", help="Comma-separated capture run ids (baseline always runs). Empty = full matrix.")
    ap.add_argument("--skip-baseline", action="store_true", help=argparse.SUPPRESS)
    args = ap.parse_args()

    for exe in (BRIDGE_EXE, GAME_EXE, SAMPLER_EXE):
        if not exe.exists():
            print(f"missing executable: {exe}\nBuild Release first (scripts/build.ps1).", file=sys.stderr)
            return 2
    weights: Optional[Path] = args.weights
    if weights is None:
        for cand in DEFAULT_WEIGHTS_CANDIDATES:
            if str(cand) and (cand / "s6_game_hud_cnn.onnx").exists():
                weights = cand
                break
    if weights is None or not (weights / "s6_game_hud_cnn.onnx").exists():
        print("Stage-6 weights not found; pass --weights <stage6/weights> for Mode C.", file=sys.stderr)
        return 2

    duration = args.duration
    window = duration + 1.1
    out_dir: Path = args.out_dir
    raw_dir = clean_dir(out_dir / "raw")
    host = collect_host_info()
    print(f"[benchmark] host={host.get('cpu')} gpu={host.get('gpu')} ram={host.get('total_ram_gb')}GB")
    print(f"[benchmark] duration={duration}s window={window:.2f}s weights={weights}")

    requested = [s.strip() for s in args.runs.split(",") if s.strip()]
    specs = [s for s in RUN_SPECS if (not requested or s["id"] in requested or s["mode"] + "_" + s["fps"] in requested or s["id"].split("_")[1] in requested)]
    if requested:
        # convenience: allow --runs A_2fps,B_adaptive,C_adaptive
        specs = [s for s in RUN_SPECS if s["id"] in requested]

    raw_runs: dict[str, dict[str, Any]] = {}
    baselines = []
    for name in ("baseline_start", "baseline_end"):
        print(f"[benchmark] running {name} ...", flush=True)
        r = run_baseline(name, duration, window, args.fps_cap, raw_dir)
        raw_runs[name] = r
        baselines.append(r)
        print(f"  baseline fps={r['game'].get('measured_fps_avg')} p95={r['game'].get('frame_ms_p95')} gpu3d={r['gpu'].get('gpu_3d_avg_pct')}%", flush=True)

    for spec in specs:
        print(f"[benchmark] running {spec['id']} ...", flush=True)
        r = run_capture(spec, duration, window, args.fps_cap, weights, raw_dir)
        raw_runs[spec["id"]] = r
        raw_path = raw_dir / f"{spec['id']}.json"
        raw_path.write_text(json.dumps(r, ensure_ascii=False, indent=2), encoding="utf-8")
        g = r.get("game", {})
        rc = r.get("receiver", {})
        b = (r.get("bridge", {}) or {}).get("summary", {}).get("capture", {})
        print(f"  fps_actual={b.get('capture_fps_actual')} frames={b.get('frames_captured')} events={rc.get('unique_events')} "
              f"recv={rc.get('events_received')} imgs={rc.get('images_received')} schema_err={rc.get('schema_errors_count')} "
              f"game_fps={g.get('measured_fps_avg')} p99={g.get('frame_ms_p99')}", flush=True)

    baseline_fps_values = [r["game"].get("measured_fps_avg") for r in baselines if r["game"].get("measured_fps_avg") is not None]
    baseline_p99_values = [r["game"].get("frame_ms_p99") for r in baselines if r["game"].get("frame_ms_p99") is not None]
    baseline_fps = statistics.mean(baseline_fps_values) if baseline_fps_values else None
    baseline_p99 = statistics.mean(baseline_p99_values) if baseline_p99_values else None
    baseline_block = {
        "runs": [{"run_id": r["run_id"], "fps": r["game"].get("measured_fps_avg"), "p50_ms": r["game"].get("frame_ms_p50"),
                  "p95_ms": r["game"].get("frame_ms_p95"), "p99_ms": r["game"].get("frame_ms_p99"),
                  "drops_over_1_5x_budget": r["game"].get("frame_drops_over_1_5x_budget"), "gpu": r["gpu"]} for r in baselines],
        "fps_avg": round(baseline_fps, 3) if baseline_fps is not None else None,
        "p50_ms": round(statistics.mean([r["game"].get("frame_ms_p50") for r in baselines if r["game"].get("frame_ms_p50") is not None]), 3) if baselines else None,
        "p95_ms": round(statistics.mean([r["game"].get("frame_ms_p95") for r in baselines if r["game"].get("frame_ms_p95") is not None]), 3) if baselines else None,
        "p99_ms": round(baseline_p99, 3) if baseline_p99 is not None else None,
        "mean_drops_1_5x": round(statistics.mean([r["game"].get("frame_drops_over_1_5x_budget") or 0 for r in baselines]), 2) if baselines else None,
    }

    derived = []
    for spec in specs:
        raw = raw_runs[spec["id"]]
        row = derive_row(raw, baseline_fps, baseline_p99)
        derived.append(row)
        raw["derived"] = row

    result = {
        "note": "HOST MEASUREMENTS ONLY on a self-authored synthetic GDI+ target game (not a commercial GPU game). Other-environment figures in docs are estimates and labelled separately.",
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "host": host,
        "methodology": {
            "target": "Engawa.TargetGame (self-authored synthetic 1024x600 GDI+ animation, fps cap %g)" % args.fps_cap,
            "duration_nominal_s": duration, "window_s": round(window, 2),
            "trigger": "game FPS window starts when the receiver has authenticated (file trigger); bridge duration = duration + 1.2 s",
            "cpu": "bridge process CPU delta / wall delta x 100; '% of one logical core' (can exceed 100) and divided by logical CPUs for whole-machine equivalent",
            "ram": "bridge process working set (ResourceSampler, 250 ms)",
            "gpu": "PDH \\GPU Engine(*)\\Utilization Percentage sampled at 1 Hz, summed across engine instances (not directly comparable to vendor 'GPU %'); host iGPU Radeon 760M",
            "network": "raw TCP bytes on the wire (after AES-GCM framing) and plaintext payload bytes reported by the bridge server; bytes/min = total / observing seconds x 60",
            "recognition_latency": "capture start through diff + OCR/ONNX decision, before network send (avg / p95 over captured frames)",
            "fps_baseline": "two baseline runs with the target game alone (no bridge process)",
            "weights": str(weights),
            "caveats": [
                "Synthetic target uses GDI+/CPU rendering, not a GPU-bound commercial game; absolute CPU/GPU numbers won't transfer to real games.",
                "Mode C ONNX HUD CNN was trained on Stage-6 synthetic mini-games with a different renderer grammar; its events are labelled uncertain and target accuracy is not claimed.",
                "Loopback network measurements exclude Wi-Fi/Ethernet latency, Android decode, and phone power/thermal behaviour.",
            ],
        },
        "baseline": baseline_block,
        "runs": derived,
        "raw_runs": raw_runs,
    }
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "benchmark_results.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    # CSV of derived rows
    if derived:
        cols = [k for k, v in derived[0].items() if k not in ("checks", "event_type_counts")]
        import csv
        with (out_dir / "benchmark_results.csv").open("w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=cols, extrasaction="ignore")
            w.writeheader()
            for row in derived:
                w.writerow({k: row.get(k) for k in cols})
    write_tables_markdown(result, out_dir / "benchmark_tables.md")
    print(f"[benchmark] wrote {out_dir / 'benchmark_results.json'}")
    print("\n" + "\n".join(l for l in (out_dir / "benchmark_tables.md").read_text(encoding="utf-8").splitlines()[:45]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
