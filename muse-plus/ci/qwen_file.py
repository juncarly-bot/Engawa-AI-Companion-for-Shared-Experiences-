"""Prints "url size sha256" of the pinned Qwen3.5 Q4_K_M weights for a ModelCatalog id (4B, 2B, 0.8B)."""
import re
import sys

source = open("app/src/main/java/dev/muse/plus/ModelCatalog.java", encoding="utf-8").read()
for m in re.finditer(r'qwen\("([^"]+)", "([0-9a-f]+)",\s*(\d+)L, "([0-9a-f]+)"', source):
    if m.group(1) == sys.argv[1]:
        name = "Qwen3.5-" + m.group(1)
        print(f"https://huggingface.co/unsloth/{name}-GGUF/resolve/{m.group(2)}/{name}-Q4_K_M.gguf", m.group(3), m.group(4))
        break
else:
    sys.exit("unknown model id")
