"""Existing-knowledge integration reference library (research/CPU, no paid API).

Offline extraction/distillation uses public resources (ConceptNet 5.7, ATOMIC2020, Japanese
WordNet, Wikidata, public pretrained models). On-device reference runtime lives in
``hierarchy`` (five knowledge layers + provenance), ``spoiler`` (work-progress firewall),
``hypotheses`` (prior-knowledge hypotheses + evidence revision) and ``compact`` (sharded
on-demand compressed knowledge base). See KNOWLEDGE_ARCHITECTURE.md.
"""
from .hierarchy import Layer, Provenance, KnowledgeItem, HierarchicalKnowledgeBase
from .spoiler import SpoilerFirewall, SpoilerLeakError
from .hypotheses import Hypothesis, HypothesisEngine, IntegratedReasoner, Answer
from .compact import CompactKB, build_sharded_kb

__all__ = [
    "Layer", "Provenance", "KnowledgeItem", "HierarchicalKnowledgeBase",
    "SpoilerFirewall", "SpoilerLeakError", "Hypothesis", "HypothesisEngine",
    "IntegratedReasoner", "Answer", "CompactKB", "build_sharded_kb",
]
