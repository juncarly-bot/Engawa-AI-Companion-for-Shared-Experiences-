"""Generate deterministic parity vectors for exported tiny linear models and write
models/exported/parity_vectors.tsv (model, x csv, float score, int8 score)."""
from __future__ import annotations

import json
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MOD = ROOT / "models" / "exported"
rows = []
for jp in sorted(MOD.glob("*.json")):
    d = json.loads(jp.read_text(encoding="utf-8"))
    name = d["name"]; w = d["weights"]; b = float(d["bias"]); q = d["quantization"]["weights_int8"]; scale = float(d["quantization"]["scale"])
    n = len(w)
    for k in range(4):
        x = [round((((k + 1) * 37 + (i + 1) * 13) % 101) / 100.0, 4) for i in range(n)]
        sf = b + sum(a * wi for a, wi in zip(x, w))
        sq = b + sum(a * (qi * scale) for a, qi in zip(x, q))
        rows.append((name, x, sf, sq))
with (MOD / "parity_vectors.tsv").open("w", encoding="utf-8", newline="\n") as f:
    for name, x, sf, sq in rows:
        f.write(f"{name}\t{','.join(format(v,'.6g') for v in x)}\t{sf:.10f}\t{sq:.10f}\n")
print("wrote", len(rows), "parity vectors")
