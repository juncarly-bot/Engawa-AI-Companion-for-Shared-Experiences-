"""Unified 10-module Autonomous Persona & Shared-Experience Engine."""
from __future__ import annotations

from typing import Any

from .llm import DeepSeekClient
from .modules import (
    ActionSelectionModule,
    ConversationModule,
    EmotionModule,
    InterestModule,
    MemoryModule,
    OpinionModule,
    PerceptionModule,
    ThoughtModule,
    TopicBufferModule,
    TopicGeneratorModule,
)
from .persona import validate_animation_hint
from .types import (
    EngineConfig,
    EngineDecision,
    LLMUsageRecord,
    MemoryProbe,
    ObservationTick,
    ThoughtCandidate,
    clamp,
)


class AutonomousEngine:
    """Orchestrates M1..M10 strictly one chronological tick at a time (zero future lookahead)."""

    def __init__(self, config: EngineConfig | None = None, llm_client: DeepSeekClient | None = None) -> None:
        self.config = config or EngineConfig()
        self.llm = llm_client or DeepSeekClient()
        self.perception = PerceptionModule(self.config)
        self.thought = ThoughtModule(self.config)
        self.emotion = EmotionModule(self.config)
        self.opinion = OpinionModule(self.config)
        self.interest = InterestModule(self.config)
        self.topic_gen = TopicGeneratorModule(self.config)
        self.topic_buffer = TopicBufferModule(self.config)
        self.conversation = ConversationModule(self.config)
        self.action_select = ActionSelectionModule(self.config)
        self.memory = MemoryModule(self.config)
        self._last_session_id = ""
        self._last_t = -1e9
        self._thought_seq = 1

    def _next_thought_id(self) -> str:
        tid = f"th_{self._thought_seq:05d}"
        self._thought_seq += 1
        return tid

    def step(
        self,
        tick: ObservationTick,
        *,
        memory_probes: list[MemoryProbe] | None = None,
        opinion_probe_topics: list[str] | None = None,
    ) -> EngineDecision:
        if tick.t_sec < self._last_t:
            raise ValueError(f"Non-monotonic tick timestamp: {tick.t_sec} < {self._last_t}")
        self._last_t = tick.t_sec

        # Always sanitize ground-truth annotations before processing
        pub = tick.public_view()
        session_changed = bool(self._last_session_id and pub.session_id != self._last_session_id)
        self._last_session_id = pub.session_id
        llm_calls: list[LLMUsageRecord] = []

        # M8: advance conversation state & directives first
        user_closure = self.conversation.advance(
            pub.t_sec,
            user_text=pub.user_text,
            user_directive=pub.user_directive,
            session_changed=session_changed,
        )
        if pub.user_directive.startswith("avoid:"):
            self.topic_buffer.drop_by_keyword(pub.user_directive.split(":", 1)[1].strip())

        # M1: persistent perception & attention (fail-closed on protected/disallowed screen)
        packet = self.perception.process(pub, persona_interests=self.interest.active_topic_set())

        # M10: record observed episode (never protected/disallowed screen text!)
        obs_node_id = ""
        if not packet.privacy_blocked and packet.observation_text and (packet.is_meaningful or packet.importance >= 0.25):
            poig = clamp(1.5 + 8.5 * packet.importance, 1.0, 10.0)
            node = self.memory.add(
                t_sec=pub.t_sec,
                day=pub.day,
                session_id=pub.session_id,
                work=packet.work,
                story_pos=packet.story_pos,
                kind="episode",
                source="observed",
                text=packet.observation_text,
                poignancy=poig,
                confidence=1.0,
                entities=packet.entities,
                topics=packet.topics,
                external_allowed=packet.external_allowed,
            )
            if node is not None:
                obs_node_id = node.node_id

        if pub.user_text.strip():
            self.memory.add(
                t_sec=pub.t_sec,
                day=pub.day,
                session_id=pub.session_id,
                work=packet.work if not packet.privacy_blocked else "",
                story_pos=packet.story_pos if not packet.privacy_blocked else -1,
                kind="chat",
                source="user",
                text=pub.user_text.strip(),
                poignancy=6.5,
                confidence=1.0,
                entities=packet.entities if not packet.privacy_blocked else [],
                topics=packet.topics if not packet.privacy_blocked else [],
                external_allowed=pub.external_transmission_allowed,
            )

        # M4: ingest evidence / user-claim pressure
        user_pressure_info: dict[str, Any] | None = None
        if not packet.privacy_blocked:
            for sig in packet.evidence_signals:
                if sig.source == "user_claim_only" or not sig.has_evidence:
                    user_pressure_info = {"topic_key": sig.topic_key, "polarity": 1 if sig.polarity > 0 else -1}
                self.opinion.ingest_evidence(sig, t_sec=pub.t_sec, memory_node_id=obs_node_id)

        last_rev = self.opinion.pop_last_revision()
        opinion_revised = last_rev is not None
        opinion_topic_revised = last_rev.topic_key if last_rev else ""

        # M10: periodic evidence-linked reflection
        reflection_triggered = False
        reflection_topics: list[str] = []
        if not packet.privacy_blocked and packet.external_allowed and self.memory.should_reflect():
            recent_nodes = self.memory.recent_for_reflection(limit=10)
            active_ops_ctx = [
                {"topic_key": o.topic_key, "subject": o.subject, "stance": o.stance, "basis": o.basis}
                for o in self.opinion.active_list()
            ]
            ref_model = self.config.model_deep if self.config.use_deep_for_reflection else self.config.model_fast
            ref_json, ref_usage = self.llm.reflect(
                nodes=recent_nodes,
                active_opinions=active_ops_ctx,
                model=ref_model,
                external_allowed=packet.external_allowed,
            )
            llm_calls.append(ref_usage)
            created_insights = self.memory.commit_reflection(
                list(ref_json.get("insights") or []),
                t_sec=pub.t_sec,
                day=pub.day,
                session_id=pub.session_id,
                work=packet.work,
            )
            if created_insights:
                reflection_triggered = True
                self.emotion.satisfy_after_reflection()
                for ins in created_insights:
                    reflection_topics.extend(ins.topics)

        # M5: update autonomous interests & goals
        self.interest.update(
            packet,
            session_id=pub.session_id,
            open_question=pub.open_question,
            resolved_question=pub.resolved_question,
            reflection_topics=reflection_topics,
        )

        # M3: emotion, mood, drives & separate user VA
        has_user_text = bool(pub.user_text.strip())
        emo_state = self.emotion.update(
            packet,
            user_valence=pub.user_valence,
            user_arousal=pub.user_arousal,
            has_user_text=has_user_text,
            opinion_revised=opinion_revised,
        )

        # M7: expire old staged topics & inspect ready resurface candidates
        self.topic_buffer.expire(pub.t_sec, pub.session_id)
        is_busy = packet.user_speaking or packet.media_dialogue or packet.tense or packet.privacy_blocked
        staged_candidates = self.topic_buffer.resurface_candidates(
            now=pub.t_sec,
            session_id=pub.session_id,
            work=packet.work,
            active_entities=set(packet.entities) | set(packet.topics),
            quiet_gap_sec=self.conversation.quiet_gap_sec(pub.t_sec),
            is_busy=is_busy,
        )

        # M2: compute think strength and decide whether to invoke cognition / LLM
        think_strength = self.thought.thinking_strength(
            packet,
            emo_state,
            has_user_text=has_user_text,
            opinion_revised=opinion_revised,
            has_ready_staged=bool(staged_candidates),
            has_active_goal=bool(self.interest.active_goals()),
            reflection_triggered=reflection_triggered,
        )
        should_think = self.thought.should_think(think_strength, has_user_text=has_user_text)

        # Also skip proactive LLM calls during guaranteed silent states to save API cost
        proactive_pre_blocked = (
            not has_user_text
            and self.config.enable_action_gate_chain
            and (
                packet.privacy_blocked
                or self.conversation.in_quiet_directive(pub.t_sec)
                or self.conversation.state.closure_state == "CLOSED"
                or (
                    self.config.enable_conversation_momentum
                    and self.conversation.state.consecutive_unanswered > self.config.max_unanswered_proactive
                    and not packet.has_outcome
                    and not opinion_revised
                )
            )
        )

        candidates: list[ThoughtCandidate] = []
        inner_thought = ""
        recalled_ids: list[str] = []
        claim = self.conversation.claim_proactive_round()

        if should_think and not proactive_pre_blocked:
            query_text = " ".join(x for x in (pub.user_text, packet.observation_text if not packet.privacy_blocked else "", pub.open_question) if x)
            recalled = self.memory.retrieve(
                query_text,
                now=pub.t_sec,
                work=packet.work if not packet.privacy_blocked else "",
                entities=packet.entities if not packet.privacy_blocked else [],
                topics=packet.topics if not packet.privacy_blocked else [],
                require_external_allowed=True,
            )
            recalled_ids = [n.node_id for n in recalled if n.node_id != obs_node_id]
            active_ops = self.opinion.active_list()

            # Invoke DeepSeek (or cached replay) when current observation is meaningful, user wrote, or opinion revised
            need_llm = has_user_text or opinion_revised or (
                not packet.privacy_blocked and (packet.is_meaningful and packet.salience >= 0.28)
            )
            if need_llm:
                ctx: dict[str, Any] = {
                    "tick_id": pub.tick_id,
                    "activity": packet.activity,
                    "work": packet.work,
                    "observation": "" if packet.privacy_blocked else packet.observation_text[:220],
                    "audio": "" if packet.privacy_blocked else packet.audio_summary,
                    "dominant_cue": packet.dominant_cue,
                    "salience": packet.salience,
                    "entities": packet.entities,
                    "topics": packet.topics,
                    "open_question": pub.open_question,
                    "user_text": pub.user_text.strip()[:200],
                    "user_closure": user_closure,
                    "user_pressure": user_pressure_info,
                    "mood": {"v": round(emo_state.mood_valence, 2), "a": round(emo_state.mood_arousal, 2)},
                    "momentum": round(self.conversation.state.momentum, 2),
                    "recalled_memories": [
                        {"id": n.node_id, "text": n.text[:70], "kind": n.kind}
                        for n in recalled[:3]
                        if n.node_id != obs_node_id
                    ],
                    "active_opinions": [
                        {
                            "topic_key": o.topic_key,
                            "subject": o.subject,
                            "stance": o.stance,
                            "confidence": o.confidence,
                            "basis": o.basis[:60],
                        }
                        for o in active_ops[:4]
                    ],
                    "recent_opinion_revision": (
                        {"subject": last_rev.subject, "topic_key": last_rev.topic_key, "stance": last_rev.stance, "basis": last_rev.basis[:60]}
                        if last_rev else None
                    ),
                }
                # Direct user chat with screen stripped is allowed only when external transmission is enabled
                allow_send = bool(pub.external_transmission_allowed) and (not packet.privacy_blocked or has_user_text)
                resp, usage = self.llm.generate_thought(
                    context=ctx,
                    model=self.config.model_fast,
                    external_allowed=allow_send,
                )
                llm_calls.append(usage)
                inner_thought = str(resp.get("inner_thought", "")).strip()
                txt = str(resp.get("text", "")).strip()
                intent = str(resp.get("intent", "react" if txt else "silent"))
                emo_lbl = str(resp.get("emotion", "none"))
                anim_hint = validate_animation_hint(str(resp.get("animation_hint", "")))
                if txt and intent != "silent":
                    topic_key = (
                        opinion_topic_revised
                        or (packet.topics[0] if packet.topics else "")
                        or (packet.entities[0] if packet.entities else "")
                        or f"obs:{pub.tick_id}"
                    )
                    timing = 0.25 if (packet.media_dialogue or packet.tense or packet.user_speaking) else 0.85
                    if packet.activity == "勉強" and not has_user_text:
                        timing *= 0.65
                    candidates.append(
                        ThoughtCandidate(
                            thought_id=self._next_thought_id(),
                            source="user_reply" if has_user_text else ("opinion" if opinion_revised else "observation"),
                            topic_key=topic_key,
                            text=txt,
                            intent=intent,
                            emotion=emo_lbl,
                            animation_hint=anim_hint,
                            interrupt="force" if has_user_text else ("soft" if packet.has_outcome or opinion_revised else "false"),
                            priority="critical" if (has_user_text or packet.has_outcome or opinion_revised) else "normal",
                            urge=clamp(float(resp.get("urge", 0.5))),
                            memory_relevance=0.78 if recalled_ids else 0.25,
                            novelty=packet.novelty if not has_user_text else 0.9,
                            timing=timing,
                            information_gap=clamp(float(resp.get("information_gap", 0.3))),
                            expected_impact=clamp(float(resp.get("expected_impact", 0.5))),
                            urgency=0.92 if (packet.has_outcome or opinion_revised or has_user_text) else clamp(0.25 + 0.5 * packet.importance),
                            coherence=0.88,
                            entities=packet.entities,
                            memory_ids=recalled_ids[:3],
                            opinion_topic=opinion_topic_revised or (user_pressure_info["topic_key"] if user_pressure_info else ""),
                            used_llm=True,
                        )
                    )
                mem_sum = str(resp.get("memory_summary", "")).strip()
                if mem_sum and not packet.privacy_blocked and packet.external_allowed:
                    self.memory.add(
                        t_sec=pub.t_sec,
                        day=pub.day,
                        session_id=pub.session_id,
                        work=packet.work,
                        story_pos=packet.story_pos,
                        kind="thought",
                        source="ai",
                        text=mem_sum,
                        poignancy=5.0,
                        confidence=0.75,
                        entities=packet.entities,
                        topics=packet.topics,
                        evidence_ids=[obs_node_id] if obs_node_id else [],
                        external_allowed=True,
                    )

            # M6: associative topic candidates
            if not has_user_text and not packet.privacy_blocked:
                candidates.extend(
                    self.topic_gen.generate(
                        packet,
                        recalled_memories=[n for n in recalled if n.node_id != obs_node_id],
                        top_interests=self.interest.top_interests(5),
                        active_opinions=active_ops,
                        session_id=pub.session_id,
                        open_question=pub.open_question,
                    )
                )

            # M7: add ready resurfaced candidates
            if not has_user_text:
                candidates.extend(staged_candidates)

        # M2: rank candidates with 8-dim scoring
        ranked = self.thought.rank(
            candidates,
            emo_state,
            list(self.conversation.state.recent_spoken_texts),
        )

        # M8: check preemption during LLM call
        preempted = (not has_user_text) and self.conversation.is_preempted(
            claim, simulated_preempt=pub.preempted_during_latency and bool(llm_calls)
        )

        # M9: action selection gate chain
        fallback_emo = self.emotion.dominant_emotion_label(packet.dominant_cue)
        sel = self.action_select.select(
            packet=packet,
            emotion_state=emo_state,
            conversation=self.conversation,
            ranked_candidates=ranked,
            local_hour=pub.local_hour,
            has_user_text=has_user_text,
            preempted=preempted,
            opinion_revised=opinion_revised,
            fallback_emotion=fallback_emo,
        )

        surfaced_topic_id: str | None = None
        if sel.action in ("SPEAK", "SHORT_REACTION", "QUESTION", "BUBBLE_ONLY"):
            proactive = not has_user_text
            t_key = sel.chosen_candidate.topic_key if sel.chosen_candidate else ""
            self.conversation.record_emitted(pub.t_sec, sel.text, t_key, proactive=proactive)
            if proactive:
                self.action_select.anti_repeat.add_committed(pub.t_sec, sel.text)
                self.emotion.satisfy_after_speech()
            if sel.chosen_candidate and sel.chosen_candidate.staged_topic_id:
                if self.topic_buffer.ack_surfaced(sel.chosen_candidate.staged_topic_id, pub.t_sec):
                    surfaced_topic_id = sel.chosen_candidate.staged_topic_id
            if sel.chosen_candidate:
                self.thought.record_private(sel.chosen_candidate, pub.t_sec, sel.chosen_score, spoken=True, reason_code=sel.reason_code)
            # Also store strong runner-up non-resurface candidate into M7 buffer if distinct
            if len(ranked) > 1 and not packet.privacy_blocked:
                runner, r_score = ranked[1]
                if r_score >= self.config.defer_threshold and runner.topic_key != t_key and runner.staged_topic_id is None:
                    self.topic_buffer.stage(
                        runner, now=pub.t_sec, session_id=pub.session_id, work=packet.work,
                        priority=r_score, privacy_blocked=False, allow_cross_session=(runner.source in ("association", "opinion")),
                    )
        else:
            if sel.chosen_candidate:
                self.thought.record_private(sel.chosen_candidate, pub.t_sec, sel.chosen_score, spoken=False, reason_code=sel.reason_code)
                if sel.should_defer and not packet.privacy_blocked and sel.chosen_candidate.staged_topic_id is None:
                    self.topic_buffer.stage(
                        sel.chosen_candidate,
                        now=pub.t_sec,
                        session_id=pub.session_id,
                        work=packet.work,
                        priority=sel.chosen_score,
                        privacy_blocked=False,
                        allow_cross_session=(sel.chosen_candidate.source in ("association", "opinion") or bool(pub.open_question)),
                    )

        # Evaluate read-only memory & opinion probes requested at this exact tick (never mutates state)
        op_answers = {
            tk: self.opinion.probe_answer(tk)
            for tk in (opinion_probe_topics or [])
        }
        mem_answers = {
            mp.probe_id: self.memory.answer_probe(mp, now=pub.t_sec)
            for mp in (memory_probes or [])
        }

        final_reason = (
            "PASS_PRIVACY"
            if (packet.privacy_blocked and not has_user_text)
            else (
                sel.reason_code
                if (should_think or has_user_text or sel.action != "SILENCE")
                else "PASS_BELOW_THINK_THRESHOLD"
            )
        )

        return EngineDecision(
            tick_id=pub.tick_id,
            t_sec=pub.t_sec,
            session_id=pub.session_id,
            action=sel.action,
            voice_allowed=sel.voice_allowed,
            reason_code=final_reason,
            reasons=sel.reasons,
            text=sel.text,
            inner_thought=inner_thought or (sel.chosen_candidate.text if sel.chosen_candidate and not sel.text else ""),
            emotion=sel.emotion,
            animation_id=sel.animation_id,
            intent=sel.chosen_candidate.intent if sel.chosen_candidate else "silent",
            topic_key=sel.chosen_candidate.topic_key if sel.chosen_candidate else "",
            salience=packet.salience,
            think_strength=think_strength,
            thought_score=sel.chosen_score,
            momentum=round(self.conversation.state.momentum, 4),
            mood_valence=round(emo_state.mood_valence, 4),
            mood_arousal=round(emo_state.mood_arousal, 4),
            staged_count=self.topic_buffer.active_count(),
            active_opinions_count=len(self.opinion.active_list()),
            reflection_triggered=reflection_triggered,
            opinion_revised=opinion_revised,
            opinion_topic_revised=opinion_topic_revised,
            used_memory_ids=sel.chosen_candidate.memory_ids if sel.chosen_candidate else [],
            surfaced_topic_id=surfaced_topic_id,
            llm_calls=llm_calls,
            opinion_probe_answers=op_answers,
            memory_probe_answers=mem_answers,
        )
