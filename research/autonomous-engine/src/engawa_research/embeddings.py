"""Semantic embedding provider with GPU SentenceTransformer support and deterministic CJK fallback.

Supports two backends under one uniform L2-normalized dense vector API:
  1. `hashed_ngram` (default for fast CPU/unit tests): 256-dim signed feature-hashing over
     character bigrams/trigrams + word tokens + semantic concept clusters (zero latency, deterministic).
  2. `sentence_transformer` (GPU-accelerated on Colab Tesla T4/A100): batched multilingual
     dense embeddings via `sentence-transformers` (e.g. `intfloat/multilingual-e5-small`),
     automatically L2-normalized and cached by text string for fast repeated retrieval.
"""
from __future__ import annotations

import hashlib
import math
import re
import unicodedata
from typing import Iterable

import numpy as np

_SPLIT_RE = re.compile(r"[^\w\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]+")
_CJK_RE = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]")

# Lightweight bilingual concept anchors so even the deterministic fallback bridges
# non-identical thematic expressions (e.g., 紅茶/抹茶/湯気 -> tea_calm; 伏線/謎/手掛かり -> mystery).
_CONCEPT_CLUSTERS: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("concept:tea_calm", ("お茶", "紅茶", "抹茶", "緑茶", "珈琲", "コーヒー", "湯気", "一息", "休憩", "静か", "縁側")),
    ("concept:mystery_clue", ("伏線", "謎", "真犯人", "手掛かり", "鍵", "アリバイ", "秘密", "密会", "証言", "証拠", "時計", "暗号")),
    ("concept:game_battle", ("ボス", "撃破", "勝利", "敗北", "コンボ", "戦略", "布石", "防衛", "逆転", "クリア", "旗艦", "攻略")),
    ("concept:music_sound", ("音楽", "旋律", "ライブ", "演奏", "ピアノ", "ギター", "曲", "歌", "リズム", "夜会", "アコースティック")),
    ("concept:study_reading", ("勉強", "読書", "エッセイ", "本", "小説", "論文", "英語", "数学", "歴史", "哲学", "要約", "図書館")),
    ("concept:emotion_bond", ("ありがとう", "和解", "約束", "涙", "切ない", "感動", "救われ", "信頼", "仲間", "家族", "再会")),
    ("concept:sleep_health", ("睡眠", "夜更かし", "朝型", "夜型", "寝", "体調", "休息", "一夜漬け", "早起き")),
    ("concept:cooking_food", ("料理", "カレー", "焦げ", "レシピ", "味", "チョコ", "食材", "ご飯", "菓子")),
)


def _hashed_ngram_embed(text: str, dim: int = 256) -> np.ndarray:
    vec = np.zeros(dim, dtype=np.float32)
    if not text or not text.strip():
        return vec
    norm = unicodedata.normalize("NFKC", text).lower()
    feats: list[tuple[str, float]] = []
    for part in _SPLIT_RE.split(norm):
        if len(part) < 2:
            continue
        feats.append((f"w:{part}", 1.35))
        if _CJK_RE.search(part):
            for i in range(len(part) - 1):
                feats.append((f"b:{part[i:i+2]}", 1.0))
            for i in range(len(part) - 2):
                feats.append((f"t:{part[i:i+3]}", 1.15))
    for cname, kws in _CONCEPT_CLUSTERS:
        hits = sum(1 for kw in kws if kw in norm)
        if hits:
            cw = 2.6 * min(3, hits)
            for slot in range(4):
                feats.append((f"{cname}:{slot}", cw))

    for feat, weight in feats:
        h = hashlib.blake2b(feat.encode("utf-8"), digest_size=8).digest()
        val = int.from_bytes(h, "little")
        idx = val % dim
        sign = 1.0 if ((val >> 16) & 1) == 0 else -1.0
        vec[idx] += sign * weight

    nrm = float(np.linalg.norm(vec))
    if nrm > 1e-8:
        vec /= nrm
    return vec


class SemanticEmbedder:
    """Cached dense text embedder supporting GPU SentenceTransformer or fast deterministic fallback."""

    def __init__(
        self,
        backend: str = "hashed_ngram",
        model_name: str = "intfloat/multilingual-e5-small",
        dim: int = 256,
        device: str | None = None,
    ) -> None:
        self.backend = backend
        self.model_name = model_name
        self.dim = dim
        self._cache: dict[str, np.ndarray] = {}
        self._st_model = None
        if backend == "sentence_transformer":
            self._init_sentence_transformer(model_name, device)

    def _init_sentence_transformer(self, model_name: str, device: str | None) -> None:
        try:
            import torch
            from sentence_transformers import SentenceTransformer

            dev = device or ("cuda" if torch.cuda.is_available() else "cpu")
            self._st_model = SentenceTransformer(model_name, device=dev)
            dim_fn = getattr(self._st_model, "get_embedding_dimension", None) or getattr(
                self._st_model, "get_sentence_embedding_dimension", None
            )
            self.dim = int((dim_fn() if dim_fn else None) or 384)
            self.backend = "sentence_transformer"
        except Exception:
            # Graceful fallback to deterministic backend if offline or model unavailable
            self._st_model = None
            self.backend = "hashed_ngram"

    def encode_one(self, text: str) -> np.ndarray:
        key = (text or "").strip()
        if not key:
            return np.zeros(self.dim, dtype=np.float32)
        cached = self._cache.get(key)
        if cached is not None:
            return cached
        if self._st_model is not None:
            prefix = f"passage: {key}" if "e5" in self.model_name.lower() else key
            emb = self._st_model.encode(
                [prefix],
                convert_to_numpy=True,
                normalize_embeddings=True,
                show_progress_bar=False,
            )[0].astype(np.float32)
        else:
            emb = _hashed_ngram_embed(key, dim=self.dim)
        self._cache[key] = emb
        return emb

    def encode_batch(self, texts: Iterable[str], batch_size: int = 128) -> np.ndarray:
        text_list = [(t or "").strip() for t in texts]
        if not text_list:
            return np.zeros((0, self.dim), dtype=np.float32)
        missing = list(dict.fromkeys(t for t in text_list if t and t not in self._cache))
        if missing:
            if self._st_model is not None:
                is_e5 = "e5" in self.model_name.lower()
                inp = [f"passage: {t}" if is_e5 else t for t in missing]
                embs = self._st_model.encode(
                    inp,
                    batch_size=batch_size,
                    convert_to_numpy=True,
                    normalize_embeddings=True,
                    show_progress_bar=False,
                ).astype(np.float32)
                for t, e in zip(missing, embs):
                    self._cache[t] = e
            else:
                for t in missing:
                    self._cache[t] = _hashed_ngram_embed(t, dim=self.dim)
        out = np.zeros((len(text_list), self.dim), dtype=np.float32)
        for i, t in enumerate(text_list):
            if t:
                out[i] = self._cache[t]
        return out

    def cosine(self, a: str | np.ndarray, b: str | np.ndarray) -> float:
        va = self.encode_one(a) if isinstance(a, str) else a
        vb = self.encode_one(b) if isinstance(b, str) else b
        if va.size == 0 or vb.size == 0:
            return 0.0
        val = float(np.dot(va, vb))
        if not math.isfinite(val):
            return 0.0
        # Calibrate anisotropic E5 cosine cone (~[0.80, 1.0] -> [0.0, 1.0]) so thresholds remain meaningful
        if self.backend == "sentence_transformer" and "e5" in self.model_name.lower():
            return max(0.0, min(1.0, (val - 0.80) / 0.20))
        return max(-1.0, min(1.0, val))


_DEFAULT_EMBEDDER: SemanticEmbedder | None = None


def get_default_embedder() -> SemanticEmbedder:
    global _DEFAULT_EMBEDDER
    if _DEFAULT_EMBEDDER is None:
        _DEFAULT_EMBEDDER = SemanticEmbedder(backend="hashed_ngram", dim=256)
    return _DEFAULT_EMBEDDER
