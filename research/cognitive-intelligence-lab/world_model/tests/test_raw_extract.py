"""Unit tests for Stage 2 raw multimodal extraction and world-model integration."""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.raw_extract import RawEventExtractor, extract_events
from dwb.engine import WorldModelEngine
from dwb.schema import ObservationEvent


class RawExtractorTests(unittest.TestCase):
    def test_subtitle_speaker_first_person(self):
        obs = [{"id": "o1", "modality": "subtitle", "speaker": "Mio", "text": "[00:05] Mio: I went to the harbor."}]
        evs = extract_events(obs, source_prefix="t")["events"]
        locs = [e for e in evs if e.event_type == "location"]
        self.assertEqual(len(locs), 1)
        self.assertEqual(locs[0].attrs["person"], "Mio")
        self.assertEqual(locs[0].attrs["place"], "harbor")

    def test_pronoun_resolution_and_ambiguity(self):
        obs = [
            {"id": "o1", "modality": "text", "text": "Mio went to the harbor."},
            {"id": "o2", "modality": "text", "text": "Taro went to the library."},
            {"id": "o3", "modality": "text", "text": "She picked up a brass compass."},
        ]
        res = extract_events(obs, source_prefix="t")
        poss = [e for e in res["events"] if e.event_type == "possession"]
        self.assertEqual(len(poss), 1)
        self.assertEqual(poss[0].attrs["owner"], "Taro")  # most recent mention
        self.assertTrue(any(p["ambiguous"] for p in res["pronoun_log"]))
        # single-candidate pronoun is unambiguous
        res2 = extract_events(obs[:1] + [{"id": "o3", "modality": "text", "text": "She picked up a brass compass."}], source_prefix="t2")
        self.assertFalse(any(p["ambiguous"] for p in res2["pronoun_log"]))

    def test_modality_confidence_and_asr_cleaning(self):
        base = {"id": "o1", "speaker": "Mio", "text": "um, uh, I I went to the harbor."}
        sub = extract_events([{**base, "modality": "subtitle"}], source_prefix="c1")["events"]
        asr = extract_events([{**base, "modality": "asr"}], source_prefix="c2")["events"]
        loc_sub = next(e for e in sub if e.event_type == "location")
        loc_asr = next(e for e in asr if e.event_type == "location")
        self.assertGreater(loc_sub.confidence, loc_asr.confidence)
        self.assertEqual(loc_asr.attrs["place"], "harbor")
        self.assertNotIn("um", loc_asr.text)

    def test_ocr_cleanup_and_forwarded_metadata(self):
        obs = [{"id": "o1", "modality": "ocr", "text": "[OCR] Taro is at the\nlibrary.", "time_ms": 5000,
                "available_ms": 7000, "expires_at": 9000, "source": "ocr:frame1", "confidence": 0.8}]
        evs = extract_events(obs, source_prefix="t")["events"]
        loc = next(e for e in evs if e.event_type == "location")
        self.assertEqual(loc.attrs["person"], "Taro")
        self.assertEqual(loc.attrs["place"], "library")
        self.assertEqual(loc.media_ms, 5000)
        self.assertEqual(loc.available_ms, 7000)
        self.assertEqual(loc.expires_at, 9000)
        self.assertLess(loc.confidence, 0.82)

    def test_japanese_patterns(self):
        obs = [
            {"id": "j1", "modality": "text", "text": "ミオは港に行った。"},
            {"id": "j2", "modality": "text", "text": "ミオは青い鍵を拾った。"},
            {"id": "j3", "modality": "text", "text": "ミオは嬉しい。"},
            {"id": "j4", "modality": "text", "text": "ミオはタロウに会った。"},
        ]
        evs = extract_events(obs, source_prefix="jp")["events"]
        types = {e.event_type for e in evs}
        self.assertTrue({"location", "possession", "emotion", "relation"}.issubset(types))
        loc = next(e for e in evs if e.event_type == "location")
        self.assertEqual(loc.attrs["place"], "港")
        poss = next(e for e in evs if e.event_type == "possession")
        self.assertEqual(poss.attrs["owner"], "ミオ")
        self.assertEqual(poss.attrs["object"], "青い鍵")

    def test_causal_vs_temporal_and_other_cues(self):
        obs = [
            {"id": "c1", "modality": "text", "text": "Mio missed the bus because the bridge was closed."},
            {"id": "c2", "modality": "text", "text": "The wind howled and then the lantern flickered."},
            {"id": "c3", "modality": "text", "text": "Taro will visit the harbor tomorrow."},
            {"id": "c4", "modality": "text", "text": "A strange clue was hidden near the key."},
            {"id": "c5", "modality": "text", "text": "The truth was revealed: the key belonged to the captain."},
        ]
        evs = extract_events(obs, source_prefix="cue")["events"]
        causal = [e for e in evs if e.event_type == "causal_claim"]
        self.assertEqual(len(causal), 1)
        self.assertIn("bridge", causal[0].attrs["cause"])
        self.assertEqual(len([e for e in evs if e.event_type == "prediction"]), 1)
        self.assertEqual(len([e for e in evs if e.event_type == "foreshadow_hint"]), 1)
        self.assertEqual(len([e for e in evs if e.event_type == "payoff"]), 1)
        trap_ids = {e.event_id for e in evs if (e.raw or {}).get("obs_id") == "c2"}
        self.assertFalse(any(e.event_type == "causal_claim" for e in evs if e.event_id in trap_ids))

    def test_engine_integration_update_and_abstain(self):
        obs = [
            {"id": "o1", "modality": "subtitle", "speaker": "Mio", "text": "Mio: I went to the harbor.", "time_ms": 1000},
            {"id": "o2", "modality": "text", "text": "Mio moved to the library.", "time_ms": 2000},
            {"id": "o3", "modality": "text", "text": "Taro gave a silver key to Mio.", "time_ms": 2000},
            {"id": "o4", "modality": "text", "text": "Taro felt worried.", "time_ms": 3000},
        ]
        res = extract_events(obs, source_prefix="eng")
        eng = WorldModelEngine("full")
        for e in sorted(res["events"], key=lambda x: (x.available_time, x.media_ms, x.event_id)):
            eng.ingest(e)
        ans_loc = eng.answer_question("Mioは今どこにいる？", ["harbor", "library", "market", "判断できない"], 5000)
        self.assertIn("library", ans_loc.text or "")
        ans_own = eng.answer_question("silver keyを持っているのは誰？", ["Mio", "Taro", "Hana", "判断できない"], 5000)
        self.assertIn("Mio", ans_own.text or "")
        ans_abs = eng.answer_question("Hanaは今どこにいる？", ["harbor", "library", "market", "判断できない"], 5000)
        self.assertTrue(ans_abs.abstained)


if __name__ == "__main__":
    unittest.main(verbosity=2)
