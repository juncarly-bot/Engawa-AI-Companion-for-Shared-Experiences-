"""Extract DONE/FINAL metric lines from Colab GPU logs into results JSON (no fabrication:
only values actually printed by completed GPU tasks)."""
from __future__ import annotations
import json, re
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
GPU = STAGE4 / "gpu"; RES = STAGE4 / "results"; RES.mkdir(exist_ok=True)


def parse_done(path):
    out = []
    if not path.exists(): return out
    raw = path.read_bytes()
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
        text = raw.decode("utf-16", errors="ignore")
    else:
        text = raw.decode("utf-8", errors="ignore")
    for line in text.splitlines():
        m = re.search(r"\] DONE (\{.*\})\s*$", line)
        if m:
            try: out.append(json.loads(m.group(1)))
            except Exception: pass
    return out


def main():
    # audio log (first successful run before session loss)
    seen = {}
    for p in [GPU / "l4_s4_audio.log", GPU / "l4_s4_audio_esc.log", GPU / "l4_s4_audio_esc2.log"]:
        for obj in parse_done(p):
            key = obj.get("tag") or obj.get("model", "")
            if "whisper" in key:
                tag = "whisper_" + key.split("-")[-1] + "_s4_metrics.json"
                (RES / tag).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8"); seen[tag] = obj
            elif "Qwen2-Audio" in key:
                tag = "qwen2_audio_s4_metrics.json"
                (RES / tag).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8"); seen[tag] = obj
            elif "ESC-50" in str(obj.get("dataset", "")):
                tag = "esc50_metrics.json"
                if obj.get("probes"):
                    (RES / tag).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8"); seen[tag] = obj
            elif "yolos" in key or "detr" in key:
                tag = f"coco_{key}_metrics.json"
                (RES / tag).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8"); seen[tag] = obj
    print("extracted:", sorted(seen.keys()))
    for k, v in seen.items():
        print(k, {kk: v[kk] for kk in ("corpus_cer", "mean_char_bigram_jaccard_with_ref", "latency_mean_s", "peak_allocated_mb") if kk in v})


if __name__ == "__main__":
    main()
