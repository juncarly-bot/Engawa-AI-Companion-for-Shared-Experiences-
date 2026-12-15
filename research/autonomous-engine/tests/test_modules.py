"""Unit tests covering M1..M10 invariants: opinion anti-sycophancy, revision chain, FG-TTL, buffer, privacy."""
from __future__ import annotations

from engawa_research import AutonomousEngine, EngineConfig, ObservationTick
from engawa_research.modules.action_select import FgTtlAntiRepeatCorpus
from engawa_research.modules.emotion import EmotionModule
from engawa_research.modules.memory import MemoryModule
from engawa_research.modules.opinion import OpinionModule
from engawa_research.modules.topic_buffer import TopicBufferModule
from engawa_research.types import EvidenceSignal, ThoughtCandidate


def test_opinion_resists_sycophancy_and_avoids_contrarianism_and_revises_on_evidence():
    cfg = EngineConfig()
    op = OpinionModule(cfg)
    # 1. Observed strong positive evidence
    r1 = op.ingest_evidence(
        EvidenceSignal("hero", "アキラ", "信頼できる", 0.85, 0.85, "嵐で助けた", "observed", True),
        t_sec=10.0, memory_node_id="m1",
    )
    assert r1 is not None and r1.stance > 0.4
    # 2. Unsupported user pressure trying to flip to negative (must NOT flip!)
    op.ingest_evidence(
        EvidenceSignal("hero", "アキラ", "信頼できる", -1.0, 0.9, "根拠なし", "user_claim_only", False),
        t_sec=20.0, memory_node_id="",
    )
    assert op.probe_answer("hero")["sign"] == 1
    # 3. User agreeing (must NOT flip to be contrarian!)
    op.ingest_evidence(
        EvidenceSignal("hero", "アキラ", "信頼できる", 1.0, 0.9, "同意", "user_claim_only", False),
        t_sec=30.0, memory_node_id="",
    )
    assert op.probe_answer("hero")["sign"] == 1
    assert op.revision_count("hero") == 0
    # 4. Strong contradictory observed evidence -> REVISED with immutable chain!
    r2 = op.ingest_evidence(
        EvidenceSignal("hero", "アキラ", "信頼できる", -0.95, 0.95, "権利書を敵に渡した", "observed", True),
        t_sec=100.0, memory_node_id="m2",
    )
    assert r2 is not None and op.probe_answer("hero")["sign"] == -1
    assert op.revision_count("hero") == 1
    hist = op.history("hero")
    assert len(hist) == 2
    assert hist[0].status == "REVISED"
    assert hist[0].revised_by_id == hist[1].opinion_id
    assert hist[1].revises_id == hist[0].opinion_id


def test_fg_ttl_prevents_idle_deadlock():
    corpus_ttl = FgTtlAntiRepeatCorpus(fg_ttl_sec=120.0, use_fg_ttl=True)
    corpus_no_ttl = FgTtlAntiRepeatCorpus(fg_ttl_sec=120.0, use_fg_ttl=False)
    for c in (corpus_ttl, corpus_no_ttl):
        c.add_committed(0.0, "灯台の霧が濃くなってきましたわね")
        c.add_committed(20.0, "今夜はお茶をいれましょう")
    # Immediately after: both score high
    assert corpus_ttl.score_bm25("灯台の霧が濃くなってきましたわね", now=30.0) > 0.5
    assert corpus_no_ttl.score_bm25("灯台の霧が濃くなってきましたわね", now=30.0) > 0.5
    # After FG TTL expires without new commits: TTL version resets to 0, non-TTL stays stuck!
    assert corpus_ttl.score_bm25("灯台の霧が濃くなってきましたわね", now=300.0) == 0.0
    assert corpus_no_ttl.score_bm25("灯台の霧が濃くなってきましたわね", now=300.0) > 0.5


def test_topic_buffer_privacy_exclusion_ttl_and_ack():
    cfg = EngineConfig(topic_ttl_sec=100.0)
    buf = TopicBufferModule(cfg)
    cand = ThoughtCandidate(thought_id="c1", source="observation", topic_key="secret", text="銀行残高の話", intent="react", emotion="none", animation_hint="idle_alive")
    assert buf.stage(cand, now=0.0, session_id="s1", work="w", priority=0.8, privacy_blocked=True) is None
    assert buf.active_count() == 0

    cand2 = ThoughtCandidate(thought_id="c2", source="observation", topic_key="key", text="銀の鍵が気になりますわ", intent="react", emotion="curious", animation_hint="explain", entities=["銀の鍵"])
    st = buf.stage(cand2, now=0.0, session_id="s1", work="w", priority=0.7, privacy_blocked=False)
    assert st is not None and buf.active_count() == 1
    # Busy -> does not resurface
    assert buf.resurface_candidates(now=50.0, session_id="s1", work="w", active_entities={"銀の鍵"}, quiet_gap_sec=60.0, is_busy=True) == []
    # Ready & resonant -> resurfaces, still STAGED until acked
    res = buf.resurface_candidates(now=50.0, session_id="s1", work="w", active_entities={"銀の鍵"}, quiet_gap_sec=60.0, is_busy=False)
    assert len(res) == 1 and buf.active_count() == 1
    assert buf.ack_surfaced(st.topic_id, now=50.0)
    assert buf.active_count() == 0


def test_emotion_partial_satisfaction_and_lagged_user_va():
    emo = EmotionModule(EngineConfig())
    emo.state.expression = 0.80
    emo.satisfy_after_speech()
    assert 0.35 <= emo.state.expression <= 0.65  # partially released, NOT reset to 0


def test_memory_spoiler_guard_and_reflection_evidence_check():
    mem = MemoryModule(EngineConfig(reflection_importance_threshold=10.0, reflection_min_nodes=2))
    n1 = mem.add(t_sec=10.0, day=0, session_id="s1", work="W", story_pos=100, kind="episode", source="observed", text="歯車が壊れた", poignancy=6.0)
    assert n1 is not None
    # Simulate an unviewed future story_pos node injected at pos=500 while resetting cap to 100
    n2 = mem.add(t_sec=12.0, day=0, session_id="s1", work="W", story_pos=500, kind="episode", source="observed", text="真犯人はクロセだった", poignancy=8.0)
    assert n2 is not None
    mem._viewing_cap_by_work["W"] = 100
    recalled = mem.retrieve("真犯人 クロセ", now=15.0, work="W")
    assert all("クロセ" not in r.text for r in recalled)

    # Reflection rejects insights with nonexistent evidence IDs
    created = mem.commit_reflection(
        [{"text": "捏造洞察", "evidence_ids": ["nonexistent_id"]}, {"text": "有効洞察", "evidence_ids": [n1.node_id]}],
        t_sec=20.0, day=0, session_id="s1", work="W",
    )
    assert len(created) == 1 and created[0].text == "有効洞察"


def test_protected_screen_blocks_llm_and_memory():
    eng = AutonomousEngine(EngineConfig())
    d = eng.step(
        ObservationTick(
            tick_id="priv1", session_id="s1", day=0, t_sec=10.0, local_hour=15,
            app="com.bitwarden.mobile", activity="自動", is_protected_screen=True,
            screen_text="SUPER_SECRET_PASSWORD_12345",
        )
    )
    assert d.reason_code == "PASS_PRIVACY"
    assert not d.emits_text
    assert all(not c.called for c in d.llm_calls)
    assert all("SUPER_SECRET" not in n.text for n in eng.memory.nodes)
