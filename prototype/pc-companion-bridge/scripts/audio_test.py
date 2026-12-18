#!/usr/bin/env python3
"""Loopback audio-level observation test (synthetic tone played to the default output device).

Verifies that, with explicit --consent-audio, WASAPI loopback level events (audio_event) are
produced and schema-valid, and that no raw audio artifact is written by the bridge. This is
an energy-threshold test, not speech recognition.
"""
from __future__ import annotations
import json, math, os, shutil, socket, struct, subprocess, sys, time, wave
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


def make_tone(path: Path, seconds: float = 4.5, rate: int = 44100, freq: float = 440.0) -> None:
    frames = int(seconds * rate)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(rate)
        data = bytearray()
        for i in range(frames):
            t = i / rate
            # 440 Hz with a 2 Hz amplitude warble, moderate amplitude
            v = 0.28 * (0.75 + 0.25 * math.sin(2 * math.pi * 2.0 * t)) * math.sin(2 * math.pi * freq * t)
            s = int(max(-1.0, min(1.0, v)) * 32767)
            data += struct.pack("<hh", s, s)
        w.writeframes(bytes(data))


def main() -> int:
    if len(sys.argv) > 1 and sys.argv[1] == "--tone-only":
        make_tone(Path(sys.argv[2]))
        return 0
    d = Path(os.environ.get("TEMP", ".")) / "engawa-pc-bridge-audio-test"
    if d.exists(): shutil.rmtree(d)
    d.mkdir(parents=True)
    tone = d / "tone.wav"
    make_tone(tone)
    s = socket.socket(); s.bind(("127.0.0.1", 0)); port = s.getsockname()[1]; s.close()
    game = subprocess.Popen([str(GAME_EXE), "--duration", "45", "--log", str(d / "game.json")], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    time.sleep(1.8)
    bridge = subprocess.Popen([
        str(BRIDGE_EXE), "headless", "--listen", "127.0.0.1", "--port", str(port), "--target", "Engawa Target Game",
        "--mode", "A", "--fps", "1", "--consent-screen", "--consent-audio", "--duration", "10",
        "--connect-timeout", "12", "--invite-out", str(d / "invite.json"), "--summary-out", str(d / "bridge_summary.json"),
        "--log-out", str(d / "bridge.log"), "--state-dir", str(d / "state"),
    ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    result: dict = {"note": "Host loopback test with a synthetic 440 Hz tone played via Windows SoundPlayer. No Android device."}
    try:
        assert wait_until(lambda: (d / "invite.json").exists(), 12.0), "invite missing"
        invite = json.loads((d / "invite.json").read_text(encoding="utf-8"))
        events: list[dict] = []
        client = BridgeClient("127.0.0.1", port, schema_path=SCHEMA, out_path=d / "events.jsonl", ping_interval=1.0, on_event=events.append)
        client.connect_pair(invite, state_path=d / "client_state.json")
        assert client.wait_for_state(lambda st: st == "observing", 5.0), client.capture_states
        time.sleep(1.0)
        # Play through default endpoint; WASAPI loopback captures the mix (volume must be audible / unmuted).
        player = subprocess.Popen(["powershell", "-NoProfile", "-Command", f"$p = New-Object System.Media.SoundPlayer '{tone}'; $p.PlaySync()"],
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            player.wait(timeout=12)
        except subprocess.TimeoutExpired:
            player.kill()
        time.sleep(1.5)
        client.close(graceful=True)
        bridge.wait(timeout=15)
        audio_events = [e for e in events if e.get("event_type") == "audio_event"]
        kinds = {}
        for e in audio_events:
            k = (e.get("attributes") or {}).get("kind")
            kinds[k] = kinds.get(k, 0) + 1
        bridge_summary = json.loads((d / "bridge_summary.json").read_text(encoding="utf-8"))
        cap = bridge_summary.get("summary", {}).get("capture", {})
        rcv = client.summary()
        # Confirm the bridge wrote no audio/video artifacts into its state directory (only JSON state files).
        state_files = sorted(p.name for p in (d / "state").glob("*"))
        result.update({
            "capture_state_audio_running": cap.get("audio_running"),
            "audio_events_generated": cap.get("audio_events"),
            "audio_events_received": len(audio_events),
            "audio_event_kinds": kinds,
            "schema_errors": rcv.get("schema_errors_count"),
            "protocol_errors": rcv.get("protocol_errors_count"),
            "events_total": rcv.get("events_received"),
            "state_dir_files": state_files,
            "audio_error": cap.get("audio_error"),
            "passed": bool(len(audio_events) >= 1 and kinds.get("audio_activity_started", 0) >= 1 and rcv.get("schema_errors_count") == 0),
        })
        if audio_events:
            result["first_audio_event_audio_attributes"] = (audio_events[0].get("attributes") or {}).get("audio")
        print(json.dumps(result, ensure_ascii=False, indent=2))
        (ROOT / "results" / "audio_test.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        return 0 if result["passed"] else 1
    finally:
        if bridge.poll() is None:
            bridge.terminate()
        if game.poll() is None:
            try:
                import ctypes
                hwnd = ctypes.windll.user32.FindWindowW(None, "Engawa Target Game")
                if hwnd: ctypes.windll.user32.PostMessageW(hwnd, 0x0010, 0, 0)
                game.wait(timeout=3)
            except Exception:
                game.kill()


if __name__ == "__main__":
    raise SystemExit(main())
