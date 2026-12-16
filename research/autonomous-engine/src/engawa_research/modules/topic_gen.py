"""M6 (v2): Semantic association & autonomous topic generation.

Upgrades from v1:
  - Dense semantic embedding retrieval discovers non-trivial cross-session thematic bridges
    even when exact entity/topic strings do not overlap.
  - Explicit M5 (Autonomous Interest) x M6 (Association) synergy: weights associations and
    original questions by effective interest (strength * (1 - satiation)) and active goals.
"""
from __future__ import annotations

from ..embeddings import SemanticEmbedder, get_default_embedder
from ..types import (
    AutonomousGoal,
    EngineConfig,
    InterestNode,
    MemoryNode,
    OpinionRecord,
    PerceptionPacket,
    ThoughtCandidate,
    clamp,
)


class TopicGeneratorModule:
    """M6 (v2): Synthesizes grounded semantic associations, original questions, and opinion hooks."""

    def __init__(self, config: EngineConfig, embedder: SemanticEmbedder | None = None) -> None:
        self.config = config
        self.embedder = embedder or get_default_embedder()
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
        active_goals: list[AutonomousGoal] | None = None,
    ) -> list[ThoughtCandidate]:
        if (
            not self.config.enable_topic_generation
            or packet.privacy_blocked
            or packet.is_hud_oscillation
            or not packet.is_meaningful
        ):
            return []

        candidates: list[ThoughtCandidate] = []
        active_keys = set(packet.entities) | set(packet.topics)
        interest_map = {n.topic: n for n in top_interests}
        goal_topics = {g.topic for g in (active_goals or []) if g.status == "ACTIVE"}

        obs_emb = self.embedder.encode_one(
            f"{packet.work} {' '.join(packet.topics)} {' '.join(packet.entities)} {packet.observation_text[:160]}"
        )

        # 1. Semantic + entity cross-session associative bridge (non-trivial links!)
        best_mem: tuple[float, MemoryNode, str, bool, float] | None = None
        for mem in recalled_memories:
            if mem.session_id == session_id and packet.t_sec - mem.t_sec < 120.0:
                continue
            mem_keys = set(mem.entities) | set(mem.topics)
            shared = active_keys & mem_keys
            mem_emb = self.embedder.encode_one(
                f"{mem.work} {' '.join(mem.topics)} {' '.join(mem.entities)} {mem.text[:160]}"
            )
            sem_sim = max(0.0, self.embedder.cosine(obs_emb, mem_emb))
            if not shared and sem_sim < self.config.semantic_assoc_min_sim:
                continue
            cross = mem.session_id != session_id
            # Prefer non-trivial thematic bridges (moderate-high semantic similarity across sessions/works)
            non_trivial_bonus = 0.16 if (cross and not shared and sem_sim >= self.config.semantic_assoc_min_sim) else 0.0
            # M5 x M6 synergy: boost when bridged topic matches an active, unsatiated interest or goal
            syn_boost = 0.0
            bridge_keys = shared or mem_keys or active_keys
            for bk in bridge_keys:
                inode = interest_map.get(bk)
                if inode is not None:
                    eff = inode.strength * (1.0 - 0.55 * inode.satiation)
                    syn_boost = max(syn_boost, self.config.m5_m6_synergy_weight * eff)
                if bk in goal_topics:
                    syn_boost = max(syn_boost, self.config.m5_m6_synergy_weight * 0.9)

            anchor = sorted(shared)[0] if shared else (mem.topics[0] if mem.topics else (packet.topics[0] if packet.topics else (mem.work or "記憶")))
            rank_score = (0.45 * sem_sim) + (0.25 if shared else 0.0) + (0.20 if cross else 0.0) + non_trivial_bonus + syn_boost
            if best_mem is None or rank_score > best_mem[0]:
                best_mem = (rank_score, mem, anchor, cross, syn_boost)

        if best_mem is not None:
            _, mem, anchor, cross, syn_boost = best_mem
            snippet = mem.text[:24].rstrip("、。")
            if cross and not (active_keys & (set(mem.entities) | set(mem.topics))):
                text = f"以前の「{snippet}」とどこか響き合いますわね。今回の{anchor}も似た気配を感じますの。"
            elif cross:
                text = f"前にも「{snippet}」がありましたわよね。今回の{anchor}とつながる気がいたしますの。"
            else:
                text = f"先ほどの「{snippet}」を思い出すと、{anchor}の見え方が少し変わりますわね。"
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
                    urge=clamp((0.64 if cross else 0.50) + syn_boost),
                    memory_relevance=0.92 if cross else 0.74,
                    novelty=clamp((0.80 if cross else 0.60) + 0.4 * syn_boost),
                    timing=0.58,
                    information_gap=0.58 if open_question else clamp(0.36 + 0.5 * syn_boost),
                    expected_impact=clamp((0.74 if cross else 0.54) + syn_boost),
                    urgency=0.36,
                    coherence=0.88,
                    entities=[anchor],
                    memory_ids=[mem.node_id],
                )
            )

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
                        urge=clamp(0.46 + 0.36 * op.confidence),
                        memory_relevance=0.62,
                        novelty=0.72,
                        timing=0.52,
                        information_gap=0.40,
                        expected_impact=0.75,
                        urgency=0.38,
                        coherence=0.86,
                        entities=[op.subject],
                        opinion_topic=op.topic_key,
                        memory_ids=list(op.evidence_ids[:2]),
                    )
                )
                break

        # 3. Persistent unsatiated interest & original curiosity question (M5 x M6 synergy)
        for intr in top_interests:
            eff_strength = intr.strength * (1.0 - 0.55 * intr.satiation)
            if intr.topic in active_keys and eff_strength >= 0.46 and not intr.seeded:
                has_goal = intr.topic in goal_topics
                if open_question or intr.info_gap >= 0.35 or has_goal:
                    text = f"{intr.topic}の続き、どうしてこうなったのでしょうね？前の流れと照らして気になりますわ。"
                    intent = "question"
                    anim = "interesting"
                else:
                    text = f"ずっと追っていた{intr.topic}、今の展開でまた面白い表情が見えてきましたわね。"
                    intent = "association"
                    anim = "curious_lean"
                syn_bonus = self.config.m5_m6_synergy_weight * eff_strength
                candidates.append(
                    ThoughtCandidate(
                        thought_id=self._new_id(),
                        source="association",
                        topic_key=f"intr:{intr.topic}",
                        text=text,
                        intent=intent,
                        emotion="curious",
                        animation_hint=anim,
                        interrupt="false",
                        priority="normal" if has_goal else "low",
                        urge=clamp(0.42 + 0.36 * eff_strength + syn_bonus),
                        memory_relevance=0.62 if has_goal else 0.54,
                        novelty=clamp(0.68 * (1.0 - 0.35 * intr.satiation)),
                        timing=0.48,
                        information_gap=clamp(intr.info_gap + (0.20 if has_goal else 0.0)),
                        expected_impact=clamp(0.58 + syn_bonus),
                        urgency=0.32 if has_goal else 0.25,
                        coherence=0.84,
                        entities=[intr.topic],
                    )
                )
                break

        return candidates
