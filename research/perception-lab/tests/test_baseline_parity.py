"""Parity unit tests verifying Python baseline matches Engawa Java logic."""
import sys
from pathlib import Path
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
from baseline_engawa import (
    EngawaAcousticEvents,
    EngawaEventDetector,
    EngawaM1Baseline,
    EngawaSoundWindow,
    difference_hash,
    hamming64,
    m1_cue,
)


def test_dhash_monotonic_gradient():
    # Horizontal gradient left->right brightens => a < b everywhere => hash == 0
    grad = np.tile(np.linspace(0, 255, 90, dtype=np.uint8), (80, 1))
    img = np.stack([grad, grad, grad], axis=-1)
    assert difference_hash(img) == 0
    # Reversed gradient => a > b everywhere => all 64 bits set
    img_rev = img[:, ::-1, :].copy()
    assert difference_hash(img_rev) == (1 << 64) - 1
    assert hamming64(difference_hash(img), difference_hash(img_rev)) == 64


def test_event_detector_outcome_and_hud_numbers():
    ed = EngawaEventDetector()
    e0 = ed.frame(0, "com.game.test", "HP 100 SCORE 10", 0x0)
    assert any(e.kind == "APP_ENTER" for e in e0)
    e1 = ed.frame(1000, "com.game.test", "HP 100 SCORE 25", 0x0)
    assert any(e.kind == "NUMBER_CHANGE" and "10→25" in e.summary for e in e1)
    e2 = ed.frame(2000, "com.game.test", "STAGE CLEAR 勝利!", 0xFFFFFFFFFFFFFFFF)
    kinds = {e.kind for e in e2}
    assert "SCENE_CHANGE" in kinds and "OUTCOME" in kinds


def test_sound_window_spike_and_silence():
    sw = EngawaSoundWindow()
    quiet = np.zeros(4000, dtype=np.int16)
    c0 = sw.analyze(quiet)
    assert not c0.busy and not c0.salient
    mid = (np.sin(np.linspace(0, 40 * np.pi, 4000)) * 600).astype(np.int16)
    c1 = sw.analyze(mid)
    assert c1.busy and not c1.salient
    loud = (np.sin(np.linspace(0, 40 * np.pi, 4000)) * 20000).astype(np.int16)
    c2 = sw.analyze(loud)
    assert c2.busy and c2.salient and c2.db - c1.db > 12.0


def test_yamnet_acoustic_events_ema_and_thresholds():
    ae = EngawaAcousticEvents()
    scores = np.zeros(521, dtype=np.float32)
    scores[13] = 0.40  # Laughter (soft threshold 0.38)
    hits1 = ae.accept(scores, 1000)
    assert len(hits1) == 1 and hits1[0].category == "笑い声" and not hits1[0].strong
    # Continuous EMA >= 0.29 and duration > 975 makes it strong
    hits2 = ae.accept(scores, 2000)
    assert len(hits2) == 1 and hits2[0].duration_ms == 1975 and hits2[0].strong


def test_m1_hud_oscillation_damping():
    m1 = EngawaM1Baseline()
    r1 = m1.step(1.0, "HP: 80 MP: 40 SCORE: 100", 0x1111, [])
    r2 = m1.step(2.0, "HP: 79 MP: 40 SCORE: 101", 0x1111, [])
    assert r2["hud_oscillation"] is True
    assert r2["importance"] < r1["importance"]
    r3 = m1.step(3.0, "VICTORY! 勝利!", 0xFFFF, ["歓声"])
    assert r3["hud_oscillation"] is False and r3["outcome"] is True and r3["cue"] == "win"


if __name__ == "__main__":
    test_dhash_monotonic_gradient()
    test_event_detector_outcome_and_hud_numbers()
    test_sound_window_spike_and_silence()
    test_yamnet_acoustic_events_ema_and_thresholds()
    test_m1_hud_oscillation_damping()
    print("ALL BASELINE PARITY TESTS PASSED!")
