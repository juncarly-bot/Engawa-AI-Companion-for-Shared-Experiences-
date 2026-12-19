#!/usr/bin/env python3
"""Flip the two Phase 14 characterization assertions in a throw-away copy of the runtime replay suite.

Usage:
  python -X utf8 apply_runtime_flip.py "<throwaway-copy>/evaluation/java/dev/muse/plus/FaultInjectionTest.java"

The read-only research/runtime-reliability-replay branch is never modified; copy
runner/, evaluation/ and fixtures/ into a temporary directory first, then apply this script and run
runner/run_replay_suite.py against the fixed product ref. This mirrors what the Phase 15 task did:
MEM-02 (PS-02) and MEM-03 (PS-03) desire empty recall/keys after the fix.
"""
from pathlib import Path
import sys


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    p = Path(sys.argv[1])
    s = p.read_text(encoding="utf-8")
    pairs = [
        (
            '''                // Characterization of confirmed defect PS-02 at Phase 14 (9b9745e): flip when product is fixed.
                assertFalse("PS-02 confirmed defect expected at 9b9745e: async episodic erase lost on process kill; "
                        + "if fixed, change this assertion to assertTrue(desired)", desired);
                assertTrue(after.hits.get(0).record.text.contains("replay-synthetic@example.invalid"));''',
            '''                // Phase 15 fix verification: desired behavior (empty recall after kill/restart) must now hold.
                assertTrue("PS-02 fixed: restart must not recall deleted memories; observed=" + observed, desired);
                assertTrue("no resurrected PII", after.hits.isEmpty());''',
        ),
        (
            '''            // Characterization of confirmed defect PS-03 at Phase 14 (9b9745e): flip when product is fixed.
            assertFalse("PS-03 confirmed defect expected at 9b9745e: stale saveNarrative resurrects deleted narrative state: "
                    + keys, desired);
            assertTrue("resurrected work graph", hasWork);
            assertTrue("resurrected bond", hasBond);
            assertTrue("resurrected predictions", hasPredictions);''',
            '''            // Phase 15 fix verification: desired behavior (empty narrative keys) must now hold.
            assertTrue("PS-03 fixed: stale saveNarrative must not resurrect deleted narrative state: " + keys, desired);
            assertFalse("no resurrected work graph", hasWork);
            assertFalse("no resurrected bond", hasBond);
            assertFalse("no resurrected predictions", hasPredictions);''',
        ),
    ]
    for old, new in pairs:
        if old not in s:
            raise SystemExit("expected characterization block not found (is this the 23bd0be evaluation file?)")
        s = s.replace(old, new, 1)
    p.write_text(s, encoding="utf-8")
    print("patched", p)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
