#!/usr/bin/env python3
"""Automated recovery / security / privacy tests for Engawa PC Companion Bridge.

Runs the real Windows bridge headless process, the synthetic target game, and the independent
Python receiver over loopback. No Android device is involved. Results are written to
results/recovery_tests.json (and printed). All tests are honest pass/fail; failures are kept.
"""
from __future__ import annotations

import base64
import ctypes
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import time
import traceback
from pathlib import Path
from typing import Any, Callable, Optional

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "clients"))
import receiver_client as rc  # type: ignore  # noqa: E402
from receiver_client import BridgeClient, BridgeError, b64u_encode  # type: ignore  # noqa: E402

BRIDGE_EXE = ROOT / "src" / "Engawa.PcBridge" / "bin" / "Release" / "net10.0-windows10.0.19041.0" / "Engawa.PcBridge.exe"
GAME_EXE = ROOT / "src" / "Engawa.TargetGame" / "bin" / "Release" / "net10.0-windows" / "Engawa.TargetGame.exe"
SCHEMA = ROOT / "protocol" / "EVENT_SCHEMA.json"
BASE_TMP = Path(os.environ.get("ENGAWA_TEST_TMP", str(Path(os.environ.get("TEMP", ".")) / "engawa-pc-bridge-recovery")))


def now_ms() -> int:
    return int(time.time() * 1000)


def free_port() -> int:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def wait_until(pred: Callable[[], bool], timeout: float, interval: float = 0.05) -> bool:
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            if pred():
                return True
        except Exception:
            pass
        time.sleep(interval)
    try:
        return bool(pred())
    except Exception:
        return False


def find_window(title: str) -> int:
    try:
        return int(ctypes.windll.user32.FindWindowW(None, title))
    except Exception:
        return 0


def stop_game(proc: Optional[subprocess.Popen], title: str = "Engawa Target Game") -> None:
    if proc is None or proc.poll() is not None:
        return
    try:
        hwnd = ctypes.windll.user32.FindWindowW(None, title)
        if hwnd:
            ctypes.windll.user32.PostMessageW(hwnd, 0x0010, 0, 0)
        proc.wait(timeout=3)
    except Exception:
        try:
            proc.kill()
        except Exception:
            pass


class Env:
    def __init__(self, base: Path):
        self.base = base
        if base.exists():
            shutil.rmtree(base)
        base.mkdir(parents=True)
        self._counter = 0
        self._games: list[tuple[subprocess.Popen, str]] = []

    def dir(self, name: str) -> Path:
        d = self.base / name
        if d.exists():
            shutil.rmtree(d)
        d.mkdir(parents=True)
        return d

    def start_game(self, d: Path, title: str = "Engawa Target Game", log_name: str = "game.json", duration: float = 60.0) -> subprocess.Popen:
        log = d / log_name
        proc = subprocess.Popen([str(GAME_EXE), "--title", title, "--duration", f"{duration:g}", "--log", str(log)],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self._games.append((proc, title))
        ok = wait_until(lambda: find_window(title) != 0, 10.0)
        if not ok:
            raise RuntimeError(f"target game window '{title}' did not appear")
        time.sleep(1.2)
        return proc

    def start_bridge(self, d: Path, *, mode: str = "A", fps: str = "2", duration: float = 12.0,
                     consent_screen: bool = True, consent_audio: bool = False, target: str = "Engawa Target Game",
                     extra: Optional[list[str]] = None, connect_timeout: float = 12.0) -> dict[str, Any]:
        port = free_port()
        invite_path = d / "invite.json"
        summary_path = d / "bridge_summary.json"
        log_path = d / "bridge.log"
        args = [str(BRIDGE_EXE), "headless", "--listen", "127.0.0.1", "--port", str(port),
                "--target", target, "--mode", mode, "--fps", fps,
                "--duration", f"{duration:g}", "--connect-timeout", f"{connect_timeout:g}",
                "--invite-out", str(invite_path), "--summary-out", str(summary_path),
                "--log-out", str(log_path), "--state-dir", str(d / "state")]
        if consent_screen:
            args.append("--consent-screen")
        if consent_audio:
            args.append("--consent-audio")
        if extra:
            args += extra
        proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        ok = wait_until(invite_path.exists, 15.0)
        if not ok or not invite_path.exists():
            self.kill_bridge(proc)
            raise RuntimeError("bridge did not write invite file: " + (log_path.read_text(encoding="utf-8", errors="replace")[-800:] if log_path.exists() else "no log"))
        invite = json.loads(invite_path.read_text(encoding="utf-8"))
        return {"proc": proc, "port": port, "invite": invite, "dir": d, "summary_path": summary_path, "log_path": log_path, "invite_path": invite_path}

    @staticmethod
    def kill_bridge(proc: subprocess.Popen) -> None:
        if proc.poll() is None:
            try:
                proc.terminate()
                proc.wait(timeout=2)
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass

    @staticmethod
    def wait_bridge(b: dict[str, Any], timeout: float = 15.0) -> tuple[Optional[int], dict[str, Any]]:
        proc: subprocess.Popen = b["proc"]
        try:
            code = proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            Env.kill_bridge(proc)
            code = None
        data = {}
        if b["summary_path"].exists():
            try:
                data = json.loads(b["summary_path"].read_text(encoding="utf-8"))
            except Exception:
                data = {}
        return code, data

    def cleanup(self) -> None:
        for proc, title in self._games:
            stop_game(proc, title)
        self._games.clear()


def make_client(port: int, d: Path, out_name: str, *, auto_ack: bool = True) -> BridgeClient:
    return BridgeClient("127.0.0.1", port, schema_path=SCHEMA, out_path=d / out_name, ping_interval=0.8,
                        log=None, auto_ack=auto_ack, name="Recovery test receiver (Android-compatible)")


def read_state(d: Path) -> dict[str, Any]:
    return json.loads((d / "client_state.json").read_text(encoding="utf-8"))


def read_frame_raw(sock: socket.socket) -> bytes:
    hdr = b""
    while len(hdr) < 4:
        chunk = sock.recv(4 - len(hdr))
        if not chunk:
            raise EOFError("closed while reading header")
        hdr += chunk
    (n,) = struct.unpack(">I", hdr)
    if n > 65536:
        raise ValueError("oversized frame from server")
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError("closed while reading body")
        buf += chunk
    return buf


def raw_send(sock: socket.socket, body: bytes) -> None:
    sock.sendall(struct.pack(">I", len(body)) + body)


# ----------------------------------------------------------------------------- scenarios

def scenario_pair_wrong_secret_then_correct(env: Env) -> dict[str, Any]:
    d = env.dir("pair_wrong_then_correct")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=9)
    wrong = make_client(b["port"], d, "wrong.jsonl")
    wrong_error = None
    wrong_invite = dict(b["invite"])
    wrong_invite["pairing_secret"] = b64u_encode(os.urandom(32))
    try:
        try:
            wrong.connect_pair(wrong_invite)
            raise AssertionError("wrong pairing secret unexpectedly authenticated")
        except BridgeError as exc:
            wrong_error = exc.code
        finally:
            wrong.close(graceful=False)
        assert wrong_error == "auth_failed", f"unexpected error {wrong_error}"
        invite = json.loads((d / "invite.json").read_text(encoding="utf-8"))
        client = make_client(b["port"], d, "events.jsonl")
        client.connect_pair(invite, state_path=d / "client_state.json")
        assert client.wait_for_state(lambda s: s == "observing", 5.0), f"not observing: {client.capture_states}"
        assert wait_until(lambda: client.stats.events_received >= 2, 5.0), "no events after correct pairing"
        client.close(graceful=True)
        code, summary = env.wait_bridge(b)
        assert code == 0, f"bridge exit {code}"
        s = client.summary()
        assert s["schema_errors_count"] == 0 and s["protocol_errors_count"] == 0, s
        log = (d / "bridge.log").read_text(encoding="utf-8", errors="replace")
        assert "auth_failed" in log, "log should record auth failure"
        return {"wrong_secret_error": wrong_error, "invite_still_valid_after_one_failure": True,
                "events_after_correct_pair": s["events_received"], "schema_errors": s["schema_errors_count"],
                "capture_states": s["capture_states"]}
    finally:
        stop_game(game)


def scenario_tampered_and_malformed_connections(env: Env) -> dict[str, Any]:
    d = env.dir("tamper_malformed")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=10)
    invite = b["invite"]
    details: dict[str, Any] = {}

    # 1) Oversized clear frame header
    s1 = socket.create_connection(("127.0.0.1", b["port"]), timeout=3)
    s1.settimeout(3)
    s1.sendall(struct.pack(">I", 0xFFFFFFFF))
    s1.settimeout(2.0)
    closed1 = False
    try:
        data = s1.recv(16)
        closed1 = data == b""
    except (ConnectionResetError, ConnectionAbortedError, OSError):
        closed1 = True
    s1.close()
    details["oversized_header_rejected"] = closed1
    assert closed1, "server accepted an oversized frame header"

    # 2) Valid clear hello, then corrupted encrypted auth frame (wrong GCM tag / sequence)
    s2 = socket.create_connection(("127.0.0.1", b["port"]), timeout=3)
    s2.settimeout(3)
    key = ec.generate_private_key(ec.SECP256R1())
    pub = b64u_encode(key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))
    hello = {"type": "hello", "v": 1, "mode": "pair", "pairing_id": invite["pairing_id"],
             "client_nonce": b64u_encode(os.urandom(16)), "client_eph": pub, "client_name": "tamper-probe"}
    raw_send(s2, json.dumps(hello, separators=(",", ":")).encode())
    challenge = json.loads(read_frame_raw(s2).decode())
    assert challenge.get("type") == "challenge", challenge
    tampered = os.urandom(96)
    raw_send(s2, tampered)
    closed2 = False
    s2.settimeout(2.5)
    try:
        data = s2.recv(64)
        closed2 = data == b"" or data[:1] == b""
    except (ConnectionResetError, ConnectionAbortedError, OSError):
        closed2 = True
    s2.close()
    details["tampered_auth_frame_rejected"] = closed2
    assert closed2, "server did not close after tampered encrypted auth frame"

    # 3) Server remains healthy and serves a legitimate pairing
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(invite, state_path=d / "client_state.json")
    assert client.wait_for_state(lambda s: s == "observing", 5.0)
    assert wait_until(lambda: client.stats.events_received >= 2, 5.0)
    client.close(graceful=True)
    code, _summary = env.wait_bridge(b)
    assert code == 0, f"bridge exit {code}"
    s = client.summary()
    details["legit_pair_after_attacks_events"] = s["events_received"]
    details["schema_errors"] = s["schema_errors_count"]
    details["protocol_errors"] = s["protocol_errors_count"]
    assert s["schema_errors_count"] == 0 and s["protocol_errors_count"] == 0
    stop_game(game)
    return details


def scenario_disconnect_reconnect(env: Env) -> dict[str, Any]:
    d = env.dir("disconnect_reconnect")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=14)
    invite = b["invite"]
    c1 = make_client(b["port"], d, "events_phase1.jsonl")
    c1.connect_pair(invite, state_path=d / "client_state.json")
    assert c1.wait_for_state(lambda s: s == "observing", 5.0), c1.capture_states
    assert wait_until(lambda: c1.stats.events_received >= 3, 6.0), "not enough events before disconnect"
    n1 = c1.stats.events_received
    c1.abort()  # abrupt socket loss, no goodbye
    time.sleep(1.2)

    # Wrong token reconnect must be rejected without breaking the existing paired client
    bad_state = read_state(d)
    bad_state["token"] = b64u_encode(os.urandom(32))
    bad = make_client(b["port"], d, "bad_reconnect.jsonl")
    bad_error = None
    try:
        try:
            bad.connect_reconnect(bad_state)
            raise AssertionError("wrong reconnect token unexpectedly authenticated")
        except BridgeError as exc:
            bad_error = exc.code
    finally:
        bad.close(graceful=False)
    assert bad_error == "auth_failed", f"unexpected bad reconnect error {bad_error}"

    c2 = make_client(b["port"], d, "events_phase2.jsonl")
    c2.connect_reconnect(read_state(d), last_ack_seq=0)
    assert c2.wait_for_state(lambda s: s in ("observing",), 6.0), f"phase2 states: {c2.capture_states}"
    assert wait_until(lambda: c2.stats.events_received >= 3, 6.0), "no events after reconnect"
    n2 = c2.stats.events_received
    c2.close(graceful=True)
    code, summary = env.wait_bridge(b)
    assert code == 0, f"bridge exit {code}"
    stop_game(game)
    s2 = c2.summary()
    log = (d / "bridge.log").read_text(encoding="utf-8", errors="replace")
    assert s2["schema_errors_count"] == 0 and s2["protocol_errors_count"] == 0, f"schema={s2['schema_errors']} protocol={s2['protocol_errors']}"
    assert "peer disconnected" in log and "mode=reconnect" in log, "expected disconnect + reconnect log entries"
    cap = summary.get("summary", {}).get("capture", {})
    assert cap.get("frames_captured", 0) > n1, "capture did not continue after reconnect"
    return {"phase1_events": n1, "wrong_token_error": bad_error, "phase2_events": n2,
            "phase2_capture_states": s2["capture_states"], "total_frames_captured": cap.get("frames_captured"),
            "total_observing_seconds": cap.get("observing_seconds"), "bridge_outbound_bytes": summary.get("summary", {}).get("server", {}).get("outbound_raw_bytes")}


def scenario_pause_resume_from_phone(env: Env) -> dict[str, Any]:
    d = env.dir("pause_resume")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=13)
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(b["invite"], state_path=d / "client_state.json")
    assert client.wait_for_state(lambda s: s == "observing", 5.0)
    assert wait_until(lambda: client.stats.events_received >= 2, 5.0)
    client.send_control("pause")
    assert wait_until(lambda: client.capture_state == "paused_remote", 3.0), f"states: {client.capture_states}"
    time.sleep(0.5)  # allow in-flight event frames to drain
    n0 = client.stats.events_received
    time.sleep(2.2)
    n1 = client.stats.events_received
    assert n1 == n0, f"events kept arriving while paused: {n0} -> {n1}"
    client.send_control("resume")
    assert wait_until(lambda: client.capture_state == "observing", 3.0), f"states: {client.capture_states}"
    assert wait_until(lambda: client.stats.events_received > n1, 5.0), "events did not resume"
    n2 = client.stats.events_received
    client.close(graceful=True)
    code, summary = env.wait_bridge(b)
    assert code == 0
    stop_game(game)
    s = client.summary()
    assert s["schema_errors_count"] == 0 and s["protocol_errors_count"] == 0
    return {"events_before_pause": n0, "events_during_pause_window": n1 - n0, "events_after_resume": n2 - n1,
            "capture_states": s["capture_states"], "frames_captured": summary.get("summary", {}).get("capture", {}).get("frames_captured")}


def scenario_replay_and_dedup(env: Env) -> dict[str, Any]:
    d = env.dir("replay_dedup")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=13, fps="2", extra=["--pending-capacity", "64", "--pending-ttl-ms", "60000"])
    c1 = make_client(b["port"], d, "phase1.jsonl", auto_ack=False)  # deliberately never acknowledges
    c1.connect_pair(b["invite"], state_path=d / "client_state.json")
    assert c1.wait_for_state(lambda s: s == "observing", 5.0)
    assert wait_until(lambda: c1.stats.events_received >= 5, 7.0), f"only {c1.stats.events_received} events before abort"
    n1 = c1.stats.events_received
    seen_ids = set(c1._seen_event_ids)
    dedup_expiry = dict(c1._dedup_expiry)
    c1.abort()
    time.sleep(1.0)

    c2 = make_client(b["port"], d, "phase2.jsonl", auto_ack=True)
    # Model the same Android app keeping its dedup store across reconnects.
    c2._seen_event_ids = seen_ids
    c2._dedup_expiry = dedup_expiry
    c2.connect_reconnect(read_state(d), last_ack_seq=0)
    assert c2.wait_for_state(lambda s: s == "observing", 6.0), c2.capture_states
    assert wait_until(lambda: c2.stats.events_received >= n1, 6.0), f"replayed events not received ({c2.stats.events_received}/{n1})"
    time.sleep(1.2)
    c2.close(graceful=True)
    code, summary = env.wait_bridge(b)
    stop_game(game)
    assert code == 0, f"bridge exit {code}"
    s2 = c2.summary()
    srv = summary.get("summary", {}).get("server", {})
    assert srv.get("events_replayed", 0) >= n1, f"server did not replay all unacked events: {srv.get('events_replayed')} < {n1}"
    assert c2.stats.duplicates_suppressed >= n1, f"dedup suppressed {c2.stats.duplicates_suppressed}, expected >= {n1}"
    assert s2["schema_errors_count"] == 0 and s2["protocol_errors_count"] == 0
    return {"unacked_phase1_events": n1, "events_replayed_by_server": srv.get("events_replayed"),
            "phase2_received": s2["events_received"], "phase2_duplicates_suppressed": s2["duplicates_suppressed"],
            "phase2_unique_new_events": s2["unique_events"], "pending_events_after": srv.get("pending_events")}


def scenario_budget_limit_mode_b(env: Env) -> dict[str, Any]:
    d = env.dir("budget_mode_b")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=8, mode="B", fps="2", extra=["--max-bytes-per-minute", "60000", "--max-media-frame-bytes", "220000"])
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(b["invite"], state_path=d / "client_state.json")
    assert client.wait_for_state(lambda s: s == "observing", 5.0)
    time.sleep(5.8)
    rtt_during = len(client.stats.rtts_ms)
    client.close(graceful=True)
    code, summary = env.wait_bridge(b)
    assert code == 0
    stop_game(game)
    s = client.summary()
    srv = summary.get("summary", {}).get("server", {})
    cap = summary.get("summary", {}).get("capture", {})
    dropped_total = (srv.get("budget_dropped_media") or 0) + (srv.get("budget_dropped_events") or 0) + (cap.get("events_budget_dropped") or 0) + (cap.get("media_budget_dropped") or 0)
    assert dropped_total > 0, f"budget limit did not cause any drop: {srv}"
    # capacity 60,000 + token refill during the ~6 s run; total spent must stay near/below that envelope
    assert (srv.get("budget_spent_bytes_total") or 0) <= 72000, f"budget exceeded: {srv.get('budget_spent_bytes_total')}"
    assert rtt_during >= 2, "control channel did not stay responsive under budget pressure"
    assert s["schema_errors_count"] == 0 and s["protocol_errors_count"] == 0
    return {"budget_capacity_bytes": srv.get("budget_capacity_bytes"), "budget_spent_bytes_total": srv.get("budget_spent_bytes_total"),
            "budget_dropped_media": srv.get("budget_dropped_media"), "budget_dropped_events": srv.get("budget_dropped_events"),
            "events_received": s["events_received"], "images_received": s["images_received"], "images_saved_default": s["images_saved"],
            "pings_answered_during_budget_pressure": rtt_during, "rtt_avg_ms": (s.get("rtt_ms") or {}).get("avg")}


def scenario_no_consent_no_capture(env: Env) -> dict[str, Any]:
    d = env.dir("no_consent")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=4, consent_screen=False)
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(b["invite"], state_path=d / "client_state.json")
    time.sleep(3.3)
    client.close(graceful=True)
    code, summary = env.wait_bridge(b)
    stop_game(game)
    s = client.summary()
    cap = summary.get("summary", {}).get("capture", {})
    assert summary.get("exit_reason") == "duration_elapsed" and code == 0
    assert s["events_received"] == 0, f"events emitted without consent: {s['events_received']}"
    assert cap.get("frames_captured", 0) == 0, f"frames captured without consent: {cap.get('frames_captured')}"
    assert cap.get("frames_attempted", 0) == 0
    assert "awaiting_consent" in s["capture_states"], f"capture states: {s['capture_states']}"
    return {"events_received": s["events_received"], "frames_attempted": cap.get("frames_attempted"),
            "frames_captured": cap.get("frames_captured"), "capture_states": s["capture_states"]}


def scenario_sensitive_window_blocked(env: Env) -> dict[str, Any]:
    d = env.dir("sensitive_blocked")
    sensitive_title = "1Password - Vault"
    game = env.start_game(d, title=sensitive_title)
    b = env.start_bridge(d, duration=4, target="1Password", consent_screen=True)
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(b["invite"], state_path=d / "client_state.json")
    assert wait_until(lambda: client.capture_state == "blocked", 5.0), f"states: {client.capture_states}"
    time.sleep(2.4)
    client.close(graceful=True)
    code, summary = env.wait_bridge(b)
    stop_game(game, sensitive_title)
    s = client.summary()
    cap = summary.get("summary", {}).get("capture", {})
    assert s["events_received"] == 0, "events emitted for blocked window"
    assert cap.get("frames_attempted", 0) == 0 and cap.get("frames_captured", 0) == 0
    assert "blocked" in s["capture_states"]
    return {"window_title": sensitive_title, "capture_states": s["capture_states"], "events_received": s["events_received"],
            "frames_attempted": cap.get("frames_attempted")}


def scenario_target_window_restart_recovery(env: Env) -> dict[str, Any]:
    d = env.dir("target_restart")
    game = env.start_game(d)
    b = env.start_bridge(d, duration=17, fps="2")
    client = make_client(b["port"], d, "events.jsonl")
    client.connect_pair(b["invite"], state_path=d / "client_state.json")
    assert client.wait_for_state(lambda s: s == "observing", 5.0)
    assert wait_until(lambda: client.stats.events_received >= 1, 5.0)
    e1 = client.stats.events_received
    stop_game(game, "Engawa Target Game")
    assert wait_until(lambda: client.capture_state == "waiting_for_target", 7.0), f"did not notice target loss: {client.capture_states}"
    e_lost = client.stats.events_received
    time.sleep(1.2)
    e_lost2 = client.stats.events_received
    assert e_lost2 == e_lost, "events continued while target was gone"
    game2 = env.start_game(d, log_name="game2.json")
    assert wait_until(lambda: client.capture_state == "observing", 8.0), f"did not resume observing: {client.capture_states}"
    assert wait_until(lambda: client.stats.events_received > e_lost2, 6.0), "events did not resume after target returned"
    e2 = client.stats.events_received
    client.close(graceful=True)
    code, summary = env.wait_bridge(b)
    stop_game(game2, "Engawa Target Game")
    assert code == 0
    s = client.summary()
    assert s["schema_errors_count"] == 0 and s["protocol_errors_count"] == 0
    assert "waiting_for_target" in s["capture_states"] and "observing" in s["capture_states"]
    cap = summary.get("summary", {}).get("capture", {})
    return {"events_before_close": e1, "events_while_target_gone": e_lost2 - e_lost, "events_after_relaunch": e2 - e_lost2,
            "capture_states": s["capture_states"], "frames_captured_total": cap.get("frames_captured")}


def scenario_bind_policy(env: Env) -> dict[str, Any]:
    d = env.dir("bind_policy")
    results = {}
    for addr in ("0.0.0.0", "8.8.8.8"):
        log_path = d / f"bind_{addr.replace('.', '_')}.log"
        summary_path = d / f"bind_{addr.replace('.', '_')}.json"
        proc = subprocess.run([
            str(BRIDGE_EXE), "headless", "--listen", addr, "--port", str(free_port()), "--target", "Dummy",
            "--consent-screen", "--duration", "1", "--connect-timeout", "1",
            "--state-dir", str(d / ("state_" + addr.replace(".", "_"))),
            "--log-out", str(log_path), "--summary-out", str(summary_path),
        ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
        log_text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.exists() else ""
        rejected = proc.returncode != 0 and ("Wildcard bind" in log_text or "Refusing to bind" in log_text)
        results[addr] = {"exit_code": proc.returncode, "rejected": rejected, "log_excerpt": log_text[-300:]}
        assert rejected, f"bind to {addr} was not rejected: rc={proc.returncode} log={log_text[-400:]}"
    return results


SCENARIOS: list[tuple[str, Callable[[Env], dict[str, Any]]]] = [
    ("pair_wrong_secret_then_correct", scenario_pair_wrong_secret_then_correct),
    ("tampered_and_malformed_connections", scenario_tampered_and_malformed_connections),
    ("disconnect_reconnect_resume", scenario_disconnect_reconnect),
    ("pause_resume_from_phone", scenario_pause_resume_from_phone),
    ("unacked_replay_and_dedup", scenario_replay_and_dedup),
    ("traffic_budget_limit_mode_b", scenario_budget_limit_mode_b),
    ("no_consent_no_capture", scenario_no_consent_no_capture),
    ("sensitive_window_blocked", scenario_sensitive_window_blocked),
    ("target_window_restart_recovery", scenario_target_window_restart_recovery),
    ("bind_policy_rejects_wildcard_and_public", scenario_bind_policy),
]


def main() -> int:
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=ROOT / "results" / "recovery_tests.json")
    ap.add_argument("--tmp", type=Path, default=BASE_TMP)
    ap.add_argument("--only", default="", help="comma-separated scenario names")
    args = ap.parse_args()
    for exe in (BRIDGE_EXE, GAME_EXE):
        if not exe.exists():
            print(f"missing executable: {exe}", file=sys.stderr)
            return 2
    only = {s.strip() for s in args.only.split(",") if s.strip()}
    env = Env(args.tmp)
    results = []
    all_ok = True
    try:
        for name, fn in SCENARIOS:
            if only and name not in only:
                continue
            t0 = time.monotonic()
            print(f"[recovery] {name} ...", flush=True)
            try:
                details = fn(env)
                passed = True
                error = None
            except Exception as exc:
                passed = False
                all_ok = False
                error = f"{type(exc).__name__}: {exc}"
                details = {"traceback_tail": traceback.format_exc()[-1500:]}
                print(f"  FAILED: {error}", flush=True)
            seconds = round(time.monotonic() - t0, 2)
            results.append({"name": name, "passed": passed, "seconds": seconds, "error": error, "details": details})
            print(f"  {'PASS' if passed else 'FAIL'} ({seconds}s)", flush=True)
    finally:
        env.cleanup()
    payload = {
        "note": "Automated loopback verification against the real Windows bridge process and synthetic target game. No Android device was connected in this environment.",
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "environment": {"host_os": os.name, "python": sys.version.split()[0], "loopback_only": True, "android_device_connected": False},
        "summary": {"scenarios": len(results), "passed": sum(1 for r in results if r["passed"]), "failed": sum(1 for r in results if not r["passed"])},
        "scenarios": results,
    }
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(payload["summary"]))
    return 0 if all_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
