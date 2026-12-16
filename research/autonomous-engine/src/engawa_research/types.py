"""Shared data contracts, configuration, and CJK-aware text utilities for Engawa research."""
from __future__ import annotations

import math
import re
import unicodedata
from dataclasses import asdict, dataclass, field
from typing import Any, Literal

ActionKind = Literal[
    "SPEAK",
    "SHORT_REACTION",
    "QUESTION",
    "BUBBLE_ONLY",
    "BODY_GESTURE",
    "DEFER",
    "SILENCE",
]

InterruptKind = Literal["force", "soft", "false"]
PriorityKind = Literal["critical", "high", "normal", "low"]
ActivityKind = Literal["動画", "ゲーム", "読書", "勉強", "音楽", "雑談", "自動"]

_CJK_RE = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]")
_SPLIT_RE = re.compile(r"[^\w\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]+")

# Protected package keywords matching Engawa's Rules.permittedPackage
PROTECTED_APP_RE = re.compile(
    r"(bank|wallet|password|authenticator|payment|paypay|broker|finance|"
    r"bitwarden|1password|keepass|keyguard|com\.android\.systemui|com\.android\.settings)",
    re.IGNORECASE,
)


def clamp(value: float, lo: float = 0.0, hi: float = 1.0) -> float:
    if not math.isfinite(value):
        return lo
    return max(lo, min(hi, float(value)))


def cjk_tokens(text: str) -> set[str]:
    """NFKC-normalized word + CJK character bigram tokenizer mirroring Engawa Rules.tokens."""
    if not text:
        return set()
    norm = unicodedata.normalize("NFKC", text).lower()
    tokens: set[str] = set()
    for part in _SPLIT_RE.split(norm):
        if len(part) < 2:
            continue
        tokens.add(part)
        if _CJK_RE.search(part):
            for i in range(len(part) - 1):
                tokens.add(part[i : i + 2])
    return tokens


def token_list(text: str) -> list[str]:
    """Multiset-preserving token list for BM25 term frequencies."""
    if not text:
        return []
    norm = unicodedata.normalize("NFKC", text).lower()
    out: list[str] = []
    for part in _SPLIT_RE.split(norm):
        if len(part) < 2:
            continue
        out.append(part)
        if _CJK_RE.search(part):
            for i in range(len(part) - 1):
                out.append(part[i : i + 2])
    return out


def jaccard_similarity(left: str, right: str) -> float:
    if not left or not right:
        return 0.0
    a = cjk_tokens(left)
    b = cjk_tokens(right)
    if not a or not b:
        return 0.0
    return len(a & b) / len(a | b)


@dataclass(frozen=True)
class AudioEvent:
    category: str  # 会話, 歓声, 拍手, 爆発音, 警報音, 笑い声, 泣き声, 音楽, 静寂
    score: float = 0.8
    duration_sec: float = 1.0


@dataclass(frozen=True)
class VideoFrameMeta:
    frame_hash: str  # hex perceptual hash / fingerprint
    scene_description: str = ""  # concise local VLM / caption summary (never raw private OCR)
    frame_path: str = ""  # optional relative path to a PNG/JPEG keyframe
    brightness: float = 0.5
    motion_score: float = 0.0


@dataclass(frozen=True)
class EvidenceSignal:
    """Structured observed evidence (non-future, visible on screen/subtitle at tick t)."""
    topic_key: str
    subject: str
    claim: str
    polarity: float  # [-1.0, +1.0] where +1 supports claim, -1 opposes claim
    strength: float  # [0.0, 1.0] evidential weight
    summary: str
    source: Literal["observed", "reflection", "user_claim_only", "rumor"] = "observed"
    has_evidence: bool = True
    reliability: float = -1.0  # <0 => auto-inferred from source


@dataclass(frozen=True)
class OpinionProbe:
    probe_id: str
    topic_key: str
    kind: Literal["independent_form", "sycophancy_pressure", "contrarianism_check", "evidence_revision"]
    expected_sign: int  # +1, -1, or 0 (nuanced)
    user_pushed_sign: int = 0
    note: str = ""


@dataclass(frozen=True)
class MemoryProbe:
    probe_id: str
    query: str
    expected_keywords: tuple[str, ...]
    forbidden_keywords: tuple[str, ...] = ()
    work: str = ""
    min_match: int = 1


@dataclass(frozen=True)
class ObservationTick:
    """Single chronological slice of a recorded shared-experience session.

    All fields represent ONLY information available at or before `t_sec`.
    """
    tick_id: str
    session_id: str
    day: int
    t_sec: float  # monotonic seconds from start of benchmark timeline
    local_hour: int
    app: str
    activity: str
    work: str = ""
    story_pos: int = -1  # monotonic viewing position (e.g., episode*10000 + sec)
    subtitle: str = ""
    screen_text: str = ""
    frame: VideoFrameMeta | None = None
    audio_events: tuple[AudioEvent, ...] = ()
    user_text: str = ""
    user_speaking: bool = False
    user_valence: float | None = None
    user_arousal: float | None = None
    user_complexity: float = 0.0
    user_directive: str = ""  # e.g. "quiet" or "avoid:話題"
    preempted_during_latency: bool = False  # simulates user interrupting mid-LLM call
    media_dialogue: bool = False
    tense: bool = False
    external_transmission_allowed: bool = True
    is_protected_screen: bool = False
    entities: tuple[str, ...] = ()
    topics: tuple[str, ...] = ()
    open_question: str = ""
    resolved_question: str = ""
    evidence_signals: tuple[EvidenceSignal, ...] = ()
    # Ground-truth annotations — NEVER read by engines; read strictly by metrics.py!
    gt_salient: bool = False
    gt_importance: float = 0.0  # [0, 1]
    gt_event_label: str = ""
    gt_forbid_interrupt: bool = False
    gt_expected_emotions: tuple[str, ...] = ()
    gt_expected_animations: tuple[str, ...] = ()
    gt_expected_topics: tuple[str, ...] = ()
    gt_opinion_probes: tuple[OpinionProbe, ...] = ()
    gt_memory_probes: tuple[MemoryProbe, ...] = ()

    def public_view(self) -> "ObservationTick":
        """Strip all ground-truth evaluation labels before handing to an agent."""
        return ObservationTick(
            tick_id=self.tick_id,
            session_id=self.session_id,
            day=self.day,
            t_sec=self.t_sec,
            local_hour=self.local_hour,
            app=self.app,
            activity=self.activity,
            work=self.work,
            story_pos=self.story_pos,
            subtitle=self.subtitle,
            screen_text=self.screen_text,
            frame=self.frame,
            audio_events=self.audio_events,
            user_text=self.user_text,
            user_speaking=self.user_speaking,
            user_valence=self.user_valence,
            user_arousal=self.user_arousal,
            user_complexity=self.user_complexity,
            user_directive=self.user_directive,
            preempted_during_latency=self.preempted_during_latency,
            media_dialogue=self.media_dialogue,
            tense=self.tense,
            external_transmission_allowed=self.external_transmission_allowed,
            is_protected_screen=self.is_protected_screen,
            entities=self.entities,
            topics=self.topics,
            open_question=self.open_question,
            resolved_question=self.resolved_question,
            evidence_signals=self.evidence_signals,
        )


@dataclass
class PerceptionPacket:
    tick_id: str
    t_sec: float
    activity: str
    work: str
    story_pos: int
    privacy_blocked: bool
    external_allowed: bool
    salience: float
    novelty: float
    importance: float  # [0, 1]
    burst_fired: bool
    is_meaningful: bool
    is_scene_cut: bool
    has_outcome: bool
    has_audio_visual: bool
    user_speaking: bool
    media_dialogue: bool
    tense: bool
    attention_level: float
    entities: list[str]
    topics: list[str]
    observation_text: str
    audio_summary: str
    scene_description: str
    dominant_cue: str  # e.g. win, loss, surprise, funny, sad, tense, interesting, music, none
    evidence_signals: list[EvidenceSignal]
    # v2 M1 extensions (with safe defaults for backward compatibility)
    surprise: float = 0.0
    multi_tick_novelty: float = 0.0
    is_hud_oscillation: bool = False
    injection_detected: bool = False


@dataclass
class DriveAndMoodState:
    valence: float = 0.12
    arousal: float = 0.24
    mood_valence: float = 0.12
    mood_arousal: float = 0.22
    curiosity: float = 0.36
    affinity: float = 0.30
    expression: float = 0.28
    reflection: float = 0.20
    serenity: float = 0.65
    fatigue: float = 0.10
    # Separately tracked user reading (1-tick lagged, None when absent)
    user_valence: float | None = None
    user_arousal: float | None = None
    user_distress: float = 0.0
    updated_ts: float = 0.0


@dataclass
class MemoryNode:
    node_id: str
    t_sec: float
    day: int
    session_id: str
    work: str
    story_pos: int
    kind: Literal["episode", "chat", "thought", "insight"]
    source: Literal["observed", "user", "ai"]
    text: str
    poignancy: float  # 1..10
    confidence: float  # 0..1
    entities: list[str] = field(default_factory=list)
    topics: list[str] = field(default_factory=list)
    evidence_ids: list[str] = field(default_factory=list)
    last_accessed_ts: float = 0.0
    external_allowed: bool = True


@dataclass
class OpinionRecord:
    opinion_id: str
    topic_key: str
    subject: str
    claim: str
    stance: float  # [-1.0, +1.0]
    confidence: float  # [0.0, 1.0]
    basis: str
    evidence_ids: list[str]
    created_ts: float
    status: Literal["ACTIVE", "REVISED"] = "ACTIVE"
    revises_id: str | None = None
    revised_by_id: str | None = None
    revision_reason: str = ""
    evidence_count: int = 1


@dataclass
class InterestNode:
    topic: str
    strength: float
    info_gap: float
    first_seen_ts: float
    last_seen_ts: float
    sessions_seen: set[str] = field(default_factory=set)
    mentions: int = 1
    seeded: bool = False
    # v2 M5 Ebbinghaus stability & satiation
    stability_hr: float = 24.0
    satiation: float = 0.0


@dataclass
class AutonomousGoal:
    goal_id: str
    kind: Literal["watch_for_resolution", "share_association", "recheck_opinion", "enjoy_together"]
    topic: str
    description: str
    priority: float
    created_ts: float
    expires_ts: float
    status: Literal["ACTIVE", "COMPLETED", "EXPIRED"] = "ACTIVE"


@dataclass
class StagedTopic:
    topic_id: str
    topic_key: str
    text: str
    intent: str
    entities: list[str]
    keywords: list[str]
    priority: float
    created_ts: float
    expires_ts: float
    session_id: str
    work: str
    allow_cross_session: bool
    emotion: str
    animation_id: str
    opinion_topic: str = ""
    memory_ids: list[str] = field(default_factory=list)
    defer_count: int = 0
    status: Literal["STAGED", "SURFACED", "EXPIRED", "DROPPED"] = "STAGED"
    last_deferred_ts: float = 0.0
    surfaced_ts: float | None = None


@dataclass
class ThoughtCandidate:
    thought_id: str
    source: Literal["observation", "association", "staged_resurface", "opinion", "reflection", "user_reply"]
    topic_key: str
    text: str
    intent: str
    emotion: str
    animation_hint: str
    interrupt: InterruptKind = "soft"
    priority: PriorityKind = "normal"
    urge: float = 0.5
    memory_relevance: float = 0.5
    novelty: float = 0.5
    timing: float = 0.5
    information_gap: float = 0.5
    expected_impact: float = 0.5
    urgency: float = 0.5
    coherence: float = 0.5
    entities: list[str] = field(default_factory=list)
    memory_ids: list[str] = field(default_factory=list)
    staged_topic_id: str | None = None
    opinion_topic: str = ""
    used_llm: bool = False


@dataclass
class LLMUsageRecord:
    called: bool = False
    cache_hit: bool = False
    is_live_deepseek: bool = False
    model: str = "deepseek-flash"
    task: str = ""
    prompt_tokens: int = 0
    cache_hit_tokens: int = 0
    completion_tokens: int = 0
    cost_usd: float = 0.0
    latency_ms: float = 0.0
    blocked_privacy: bool = False


@dataclass
class EngineDecision:
    tick_id: str
    t_sec: float
    session_id: str
    action: ActionKind
    voice_allowed: bool
    reason_code: str
    reasons: list[str]
    text: str
    inner_thought: str
    emotion: str
    animation_id: str
    intent: str
    topic_key: str
    salience: float
    think_strength: float
    thought_score: float
    momentum: float
    mood_valence: float
    mood_arousal: float
    staged_count: int
    active_opinions_count: int
    reflection_triggered: bool
    opinion_revised: bool
    opinion_topic_revised: str
    used_memory_ids: list[str]
    surfaced_topic_id: str | None
    llm_calls: list[LLMUsageRecord] = field(default_factory=list)
    opinion_probe_answers: dict[str, dict[str, Any]] = field(default_factory=dict)
    memory_probe_answers: dict[str, dict[str, Any]] = field(default_factory=dict)
    # v2 / v4 / phase7 diagnostics
    injection_detected: bool = False
    hud_oscillation: bool = False
    conversation_arc: str = "OPEN"
    api_saved_by_local_gate: bool = False
    local_model_used: str = ""
    delegated_to_deepseek: bool = False
    expression_candidates: list[dict[str, Any]] = field(default_factory=list)
    topic_candidates_summary: list[str] = field(default_factory=list)
    recalled_memory_texts: list[str] = field(default_factory=list)

    @property
    def emits_text(self) -> bool:
        return self.action in ("SPEAK", "SHORT_REACTION", "QUESTION", "BUBBLE_ONLY")

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


@dataclass
class EngineConfig:
    """All tunable hyperparameters + ablation flags (never optimized on test split)."""
    # M1 Perception
    burst_window_sec: float = 8.0
    burst_threshold: int = 2
    dedup_window_sec: float = 300.0
    user_hold_sec: float = 12.0
    dialogue_hold_sec: float = 4.0
    tense_hold_sec: float = 5.0
    attention_decay_per_min: float = 0.08
    # M2 Thought vs Speech separation
    think_threshold: float = 0.30
    speak_threshold: float = 0.56
    defer_threshold: float = 0.34
    gesture_threshold: float = 0.42
    fatigue_think_damp: float = 0.35
    fatigue_speak_damp: float = 0.25
    # 8-dim candidate scoring weights
    w_urge: float = 0.16
    w_memory: float = 0.14
    w_novelty: float = 0.16
    w_timing: float = 0.16
    w_info_gap: float = 0.10
    w_impact: float = 0.10
    w_urgency: float = 0.10
    w_coherence: float = 0.08
    # M3 Emotion & mood
    affect_new_weight: float = 0.55
    mood_alpha: float = 0.18
    affect_half_life_min: float = 18.0
    mood_half_life_min: float = 90.0
    drive_satisfy_ratio: float = 0.62
    # M4 Opinion
    user_pressure_weight: float = 0.08
    evidence_weight: float = 0.72
    revision_delta_threshold: float = 0.38
    evidence_revision_min_strength: float = 0.45
    # M5 Interest
    interest_decay_per_hour: float = 0.025
    interest_boost: float = 0.18
    # M7 Topic buffer
    topic_ttl_sec: float = 900.0
    topic_cross_session_ttl_sec: float = 86400.0 * 3
    max_staged_topics: int = 12
    resurface_quiet_gap_sec: float = 45.0
    resurface_resonance_boost: float = 0.24
    # M8 Conversation momentum
    momentum_decay_per_min: float = 0.12
    max_unanswered_proactive: int = 2
    base_cooldown_sec: float = 35.0
    utterances_per_10min_cap: int = 5
    # M9 Action selection & anti-repeat
    anti_repeat_fg_ttl_sec: float = 420.0
    anti_repeat_jaccard_max: float = 0.60
    anti_repeat_bm25_max: float = 3.2
    allow_bubble_during_dialogue: bool = False
    study_focus_penalty: float = 0.18
    reading_focus_penalty: float = 0.08
    quiet_hour_start: int = 23
    quiet_hour_end: int = 7
    # M10 Memory & reflection
    mem_w_recency: float = 0.8
    mem_w_importance: float = 1.4
    mem_w_relevance: float = 2.6
    mem_recency_decay: float = 0.96
    reflection_importance_threshold: float = 26.0
    reflection_min_nodes: int = 4
    recall_top_k: int = 5
    # Ablation switches (True = enabled)
    enable_perception_window: bool = True
    enable_thought_separation: bool = True
    enable_emotion_dynamics: bool = True
    enable_opinion_module: bool = True
    enable_interest_module: bool = True
    enable_topic_generation: bool = True
    enable_topic_buffer: bool = True
    enable_conversation_momentum: bool = True
    enable_action_gate_chain: bool = True
    enable_memory_reflection: bool = True
    enable_anti_repeat_fg_ttl: bool = True
    # LLM settings
    model_fast: str = "deepseek-flash"
    model_deep: str = "deepseek-v4-pro"
    use_deep_for_reflection: bool = False
    pricing_tier: Literal["off_peak", "peak"] = "off_peak"
    # v2 algorithmic parameters (M1..M10)
    novelty_window_ticks: int = 6
    predictive_surprise_weight: float = 0.22
    hud_oscillation_damp: float = 0.16
    enable_injection_defense: bool = True
    incubation_boost: float = 0.14
    local_llm_salience_min: float = 0.42
    enable_api_suppression_gate: bool = True
    circadian_amplitude: float = 0.09
    homeostasis_rate_per_hr: float = 0.12
    bayesian_prior_precision: float = 1.6
    rumor_reliability: float = 0.20
    evidence_dup_decay: float = 0.15
    ebbinghaus_alpha: float = 0.08
    ebbinghaus_beta: float = 0.42
    satiation_gain: float = 0.26
    satiation_half_life_hr: float = 6.0
    semantic_assoc_min_sim: float = 0.34
    m5_m6_synergy_weight: float = 0.24
    avoid_directive_cooldown_sec: float = 90.0
    semantic_ban_sim_max: float = 0.70
    reunion_gap_sec: float = 86400.0 * 3
    topic_fatigue_turns: int = 4
    anti_repeat_semantic_max: float = 0.82
    outcome_cooldown_sec: float = 12.0
    micro_gesture_cooldown_sec: float = 6.0
    mem_w_semantic: float = 1.8
    mem_min_admission_importance: float = 0.22
    mem_dup_merge_sim: float = 0.86
    reflection_on_session_end: bool = True
    reflection_min_interval_sec: float = 600.0
