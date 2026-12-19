#!/usr/bin/env python3
"""Build character-animation-engine/demos/phase2/runner.html from template + embedded Stage 2 WebP assets."""
from __future__ import annotations

import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent
STAGE2_HTML = ROOT.parent / "research" / "character-visual-consistency-lab" / "stage2" / "Engawa-Stage2.html"
TEMPLATE = ROOT / "demo_runner_template.html"
ENGINE = ROOT / "engine.js"
LEGACY_ENGINE = ROOT / "legacy" / "engine_v1.js"
OUT = ROOT / "demos" / "phase2" / "runner.html"


def main() -> None:
    stage2 = STAGE2_HTML.read_text(encoding="utf-8")
    pairs = re.findall(r'"?([a-z_]+)"?\s*:\s*"(data:image/webp;base64,[A-Za-z0-9+/=]+)"', stage2)
    pack = {k: v for k, v in pairs}
    if len(pack) < 27:
        raise RuntimeError(f"Expected 27 Stage 2 assets, found {len(pack)}")
    template = TEMPLATE.read_text(encoding="utf-8")
    engine = ENGINE.read_text(encoding="utf-8").replace("</script>", "<\\/script>")
    legacy = LEGACY_ENGINE.read_text(encoding="utf-8").replace("</script>", "<\\/script>")
    out = template.replace("__PACK_JSON__", json.dumps(pack, ensure_ascii=False))
    out = out.replace("__ENGINE_JS__", engine)
    out = out.replace("__LEGACY_JS__", legacy)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(out, encoding="utf-8")
    print(f"Built {OUT}: {len(pack)} assets, {OUT.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
