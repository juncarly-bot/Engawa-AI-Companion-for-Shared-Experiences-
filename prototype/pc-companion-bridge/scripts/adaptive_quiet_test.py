#!/usr/bin/env python3
"""Supplementary adaptive cadence check on a FROZEN target (--static).
Shows the idle branch: adaptive should settle at 0.5 fps when the screen does not change.
"""
from __future__ import annotations
import ctypes, json, os, shutil, socket, subprocess, sys, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "clients"))
from receiver_client import BridgeClient  # type: ignore

BRIDGE_EXE = ROOT / "src" / "Engawa.PcBridge" / "bin" / "Release" / "net10.0-windows10.0.19041.0" / "Engawa.PcBridge.exe"
GAME_EXE = ROOT / "src" / "Engawa.TargetGame" / "bin" / "Release" / "net10.0-windows" / "Engawa.TargetGame.exe"
SCHEMA = ROOT / "protocol" / "EVENT_SCHEMA.json"


def wait_until(pred, timeout):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if pred(): return True
        time.sleep(0.05)
    return pred()


def main() -> int:
    d = Path(os.environ.get("TEMP", ".")) / "engawa-pc-bridge-adaptive-quiet"
    if d.exists(): shutil.rmtree(d)
    d.mkdir(parents=True)
    s = socket.socket(); s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]; s.close()
    game = subprocess.Popen([str(GAME_EXE), "--static", "--duration", "30", "--log", str(d / "game.json")], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.5)
    bridge = subprocess.Popen([
        str(BRIDGE_EXE), "headless", "--listen", "127.0.0.1", "--port", str(port), "--target", "Engawa Target Game",
        "--mode", "A", "--fps", "adaptive", "--consent-screen", "--duration", "9.5", "--connect-timeout", "12",
        "--invite-out", str(d / "invite.json"), "--summary-out", str(d / "bridge_summary.json"),
        "--log-out", str(d / "bridge.log"), "--state-dir", str(d / "state"),
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        assert wait_until(lambda: (d / "invite.json").exists(), 12.0)
        invite = json.loads((d / "invite.json").read_text(encoding="utf-8"))
        client = BridgeClient("127.0.0.1", port, schema_path=SCHEMA, out_path=d / "events.jsonl", ping_interval=1.0)
        client.connect_pair(invite, state_path=d / "client_state.json")
        assert client.wait_for_state(lambda st: st == "observing", 5.0)
        time.sleep(9.2)
        client.close(graceful=True)
        bridge.wait(timeout=12)
        bs = json.loads((d / "bridge_summary.json").read_text(encoding="utf-8"))
        cap = bs.get("summary", {}).get("capture", {})
        rcv = client.summary()
        out = {
            "note": "Frozen synthetic target (--static), Mode A adaptive, ~9.2 s observation. Host loopback measurement.",
            "target": "Engawa.TargetGame --static", "fps_mode": "adaptive",
            "observing_seconds": cap.get("observing_seconds"), "frames_captured": cap.get("frames_captured"),
            "capture_fps_actual": cap.get("capture_fps_actual"), "ocr_runs": cap.get("ocr_runs"),
            "change_score_avg": cap.get("change_score_avg"), "change_score_max": cap.get("change_score_max"),
            "adaptive_burst_entries": cap.get("adaptive_burst_entries"),
            "events_unique": rcv.get("unique_events"), "schema_errors": rcv.get("schema_errors_count"),
            "passed": bool((cap.get("capture_fps_actual") or 9) < 0.75 and (rcv.get("schema_errors_count") or 0) == 0 and (cap.get("frames_captured") or 0) >= 3),
        }
        print(json.dumps(out, ensure_ascii=False, indent=2))
        (ROOT / "results" / "adaptive_quiet_test.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
        return 0 if out["passed"] else 1
    finally:
        if bridge.poll() is None: bridge.terminate()
        if game.poll() is None:
            try:
                hwnd = ctypes.windll.user32.FindWindowW(None, "Engawa Target Game")
                if hwnd: ctypes.windll.user32.PostMessageW(hwnd, 0x0010, 0, 0)
                game.wait(timeout=3)
            except Exception:
                game.kill()


if __name__ == "__main__":
    raise SystemExit(main())
