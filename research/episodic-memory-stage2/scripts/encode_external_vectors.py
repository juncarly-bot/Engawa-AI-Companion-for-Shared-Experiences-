#!/usr/bin/env python3
"""Optional offline external-embedding encoder (CPU only, no paid API, no GPU).

Encodes LoCoMo conversations (text + provided image caption) and questions with the MIT-licensed
minishlab/potion-multilingual-128M static embedding model (Model2Vec, 256-dim, ~512MB model file, downloaded to a
temporary model directory, never committed). Output is a temporary TSV consumed by FileEmbeddingProvider:
  query:<question>\t<base64 float32 little-endian>
  doc:<sourceRef>\t<base64 float32 little-endian>

Requires (evaluation only, not library dependencies): pip install model2vec huggingface_hub numpy.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path

MODEL_ID = "minishlab/potion-multilingual-128M"
REVISION = "73908c3438cf03b6a01bcb9611d62b23d0726f08"
MODEL_SHA256 = "14b5eb39cb4ce5666da8ad1f3dc6be4346e9b2d601c073302fa0a31bf7943397"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True, help="locomo10.jsonl prepared by prepare_locomo.py")
    ap.add_argument("--out", required=True)
    ap.add_argument("--model-dir", default=os.path.join(os.environ.get("TEMP", "/tmp"), "opencode", "m2v_model"))
    ap.add_argument("--batch", type=int, default=512)
    args = ap.parse_args()

    import numpy as np
    from huggingface_hub import snapshot_download
    from model2vec import StaticModel

    model_dir = Path(args.model_dir)
    model_file = model_dir / "model.safetensors"
    if not model_file.exists() or sha256(model_file) != MODEL_SHA256:
        print("downloading pinned static model to temporary directory ...", flush=True)
        snapshot_download(
            MODEL_ID,
            revision=REVISION,
            local_dir=str(model_dir),
            allow_patterns=["config.json", "model.safetensors", "tokenizer.json", "tokenizer_config.json", "special_tokens_map.json", "modules.json", "vocab.txt"],
        )
    if sha256(model_file) != MODEL_SHA256:
        raise RuntimeError("model.safetensors SHA-256 mismatch")
    model = StaticModel.from_pretrained(str(model_dir))

    rows = [json.loads(l) for l in open(args.data, encoding="utf-8") if l.strip()]
    keys: list[str] = []
    seen = set()
    texts: list[str] = []
    for row in rows:
        for s in row.get("sessions", []):
            sid = s.get("session_id", "")
            for t in s.get("turns", []):
                key = "doc:" + sid + "|" + t.get("dia_id", "") + "|" + t.get("speaker", "")
                txt = (t.get("text", "") or "").strip()
                cap = (t.get("caption", "") or "").strip()
                if cap:
                    txt = txt + " [shared image caption: " + cap + "]"
                if key not in seen:
                    seen.add(key)
                    keys.append(key)
                    texts.append(txt)
        for q in row.get("qa", []):
            qtext = q.get("question", "")
            key = "query:" + qtext
            if key not in seen:
                seen.add(key)
                keys.append(key)
                texts.append(qtext)

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    n = 0
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        for i in range(0, len(texts), args.batch):
            batch = texts[i : i + args.batch]
            vecs = model.encode(batch, batch_size=len(batch), show_progress_bar=False)
            norms = np.linalg.norm(vecs, axis=1, keepdims=True)
            norms[norms < 1e-12] = 1.0
            vecs = (vecs / norms).astype("<f4")
            for key, v in zip(keys[i : i + len(batch)], vecs):
                f.write(key + "\t" + base64.b64encode(v.tobytes()).decode("ascii") + "\n")
                n += 1
    print(json.dumps({"model": MODEL_ID, "revision": REVISION, "model_sha256": MODEL_SHA256, "dim": int(vecs.shape[1]), "vectors": n, "out": str(out)}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
