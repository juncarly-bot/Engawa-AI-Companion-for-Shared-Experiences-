#!/usr/bin/env python3
"""Build standalone Engawa-Animation-Engine.html by embedding Stage 2 WebP assets + engine.js."""
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent
STAGE2_HTML = ROOT.parent / "research" / "character-visual-consistency-lab" / "stage2" / "Engawa-Stage2.html"
TEMPLATE = ROOT / "template.html"
ENGINE_JS = ROOT / "engine.js"
OUT_HTML = ROOT / "Engawa-Animation-Engine.html"


def extract_pack(html_text: str) -> dict:
    # Extract all data:image/webp;base64 entries from Stage 2 single-file HTML
    pairs = re.findall(r'"?([a-z_]+)"?\s*:\s*"(data:image/webp;base64,[A-Za-z0-9+/=]+)"', html_text)
    pack = {}
    for k, v in pairs:
        pack[k] = v
    if len(pack) < 20:
        raise RuntimeError(f"Expected >=20 embedded WebP assets in Stage 2 HTML, found {len(pack)}")
    return pack


def main():
    stage2_text = STAGE2_HTML.read_text(encoding="utf-8")
    pack = extract_pack(stage2_text)
    template = TEMPLATE.read_text(encoding="utf-8")
    engine_js = ENGINE_JS.read_text(encoding="utf-8")

    out = template.replace("__PACK_JSON__", json.dumps(pack, ensure_ascii=False))
    out = out.replace("__ENGINE_JS__", engine_js)
    OUT_HTML.write_text(out, encoding="utf-8")
    print(f"Built {OUT_HTML.name}: {len(pack)} embedded WebP assets, {OUT_HTML.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
