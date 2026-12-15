"""M6: Topic generation & association from observations, memory, interests, and opinions."""
from __future__ import annotations

from ..types import (
    EngineConfig,
    InterestNode,
    MemoryNode,
    OpinionRecord,
    PerceptionPacket,
    ThoughtCandidate,
    clamp,
)


class TopicGeneratorModule:
    """M6: Synthesizes grounded associative topic candidates (zero external hallucination)."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self._next_id = 1

    def _new_id(self) -> str:
        tid = f"th_assoc_{self._next_id:04d}"
        self._next_id += 1
        return tid

    def generate(
        self,
        packet: PerceptionPacket,
        *,
        recalled_memories: list[MemoryNode],
        top_interests: list[InterestNode],
        active_opinions: list[OpinionRecord],
        session_id: str,
        open_question: str,
    ) -> list[ThoughtCandidate]:
        if not self.config.enable_topic_generation or packet.privacy_blocked or not packet.is_meaningful:
            return []

        candidates: list[ThoughtCandidate] = []
        active_keys = set(packet.entities) | set(packet.topics)

        # 1. Cross-session or past-memory associative bridge
        for mem in recalled_memories:
            if mem.session_id == session_id and packet.t_sec - mem.t_sec < 120.0:
                continue
            shared = active_keys & (set(mem.entities) | set(mem.topics))
            if not shared:
                continue
            anchor = sorted(shared)[0]
            cross = mem.session_id != session_id
            snippet = mem.text[:24].rstrip("、。")
            text = (
                f"前にも「{snippet}」がありましたわよね。今回の{anchor}とつながる気がいたしますの。"
                if cross
                else f"先ほどの「{snippet}」を思い出すと、{anchor}の見え方が少し変わりますわね。"
            )
            candidates.append(
                ThoughtCandidate(
                    thought_id=self._new_id(),
                    source="association",
                    topic_key=f"assoc:{anchor}",
                    text=text,
                    intent="association",
                    emotion="curious",
                    animation_hint="explain",
                    interrupt="false",
                    priority="normal",
                    urge=0.62 if cross else 0.48,
                    memory_relevance=0.90 if cross else 0.72,
                    novelty=0.78 if cross else 0.58,
                    timing=0.55,
                    information_gap=0.55 if open_question else 0.35,
                    expected_impact=0.72 if cross else 0.52,
                    urgency=0.35,
                    coherence=0.86,
                    entities=[anchor],
                    memory_ids=[mem.node_id],
                )
            )
            break

        # 2. Persona-grounded opinion angle when a relevant topic is observed
        for op in active_opinions:
            if op.topic_key in active_keys and op.status == "ACTIVE" and op.confidence >= 0.48:
                basis = op.basis[:26].rstrip("、。")
                if op.stance < -0.25:
                    text = f"{op.subject}の件は少し立ち止まって考えたいですわ。{basis}ですし。"
                    anim = "debate"
                elif op.stance > 0.25:
                    text = f"{op.subject}は納得できるところがありますわね。{basis}ので。"
                    anim = "explain"
                else:
                    continue
                candidates.append(
                    ThoughtCandidate(
                        thought_id=self._new_id(),
                        source="opinion",
                        topic_key=f"op:{op.topic_key}",
                        text=text,
                        intent="opinion_form",
                        emotion="curious",
                        animation_hint=anim,
                        interrupt="false",
                        priority="normal",
                        urge=clamp(0.45 + 0.35 * op.confidence),
                        memory_relevance=0.60,
                        novelty=0.72,
                        timing=0.50,
                        information_gap=0.40,
                        expected_impact=0.74,
                        urgency=0.38,
                        coherence=0.85,
                        entities=[op.subject],
                        opinion_topic=op.topic_key,
                        memory_ids=list(op.evidence_ids[:2]),
                    )
                )
                break

        # 3. Persistent interest hook
        for intr in top_interests:
            if intr.topic in active_keys and intr.strength >= 0.58 and not intr.seeded:
                text = f"最近ずっと{intr.topic}が気にかかっていますの。今の流れも印象的ですわね。"
                candidates.append(
                    ThoughtCandidate(
                        thought_id=self._new_id(),
                        source="association",
                        topic_key=f"intr:{intr.topic}",
                        text=text,
                        intent="association",
                        emotion="curious",
                        animation_hint="curious_lean",
                        interrupt="false",
                        priority="low",
                        urge=clamp(0.40 + 0.35 * intr.strength),
                        memory_relevance=0.55,
                        novelty=0.65,
                        timing=0.45,
                        information_gap=intr.info_gap,
                        expected_impact=0.58,
                        urgency=0.25,
                        coherence=0.80,
                        entities=[intr.topic],
                    )
                )
                break

        return candidates
