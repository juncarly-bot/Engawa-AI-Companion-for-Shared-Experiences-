"""Prints "url size sha256" of the pinned Qwen3.5 Q4_K_M weights (4B, 2B, 0.8B) for the research evaluation.

The pins live in tools/eval/qwen_models.tsv since the on-device LLM was removed from the app in 0.6.
"""
import sys

for line in open("tools/eval/qwen_models.tsv", encoding="utf-8"):
    if line.startswith("#") or not line.strip():
        continue
    model, revision, size, sha = line.rstrip("\n").split("\t")[:4]
    if model == sys.argv[1]:
        name = "Qwen3.5-" + model
        print(f"https://huggingface.co/unsloth/{name}-GGUF/resolve/{revision}/{name}-Q4_K_M.gguf", size, sha)
        break
else:
    sys.exit("unknown model id")
