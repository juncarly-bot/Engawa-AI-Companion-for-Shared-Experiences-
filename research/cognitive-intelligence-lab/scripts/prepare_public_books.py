#!/usr/bin/env python3
"""Downloads two public-domain Aozora Bunko texts (Natsume Soseki; copyright expired), builds ~220-char chunks and
automatic unique-number / unique-katakana retrieval queries. Raw HTML and chunks are kept in the temporary --out
directory (never committed). Standard library only.
"""
from __future__ import annotations

import argparse
import hashlib
import html
import json
import re
import urllib.request
from collections import defaultdict
from pathlib import Path

BOOKS = [
    ("坊っちゃん", "https://www.aozora.gr.jp/cards/000148/files/752_14964.html", "b30b6f1cb8c8ab8ec71b4b37488ccc8450402d09090943500d121499b9a1eaa1"),
    ("こころ", "https://www.aozora.gr.jp/cards/000148/files/773_14560.html", "2f993b95343af9ca631d6fc8f050371d0d6df3423a4541669dee89430257b871"),
]
SEED = 4201
COUNTERS = "人個回話章円秒分年度匹枚本冊時歳台件つ割倍階点文字羽頭着杯"
KANJI_NUM = "零〇一二三四五六七八九十百千万億"


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def strip_aozora_html(raw: bytes) -> str:
    m = re.search(rb"charset=([A-Za-z0-9_\-]+)", raw[:4000], flags=re.I)
    enc = (m.group(1).decode("ascii", "ignore").lower() if m else "utf-8")
    if enc in ("shift_jis", "shift-jis", "sjis", "x-sjis", "windows-31j"):
        enc = "cp932"
    text = raw.decode(enc, "replace")
    text = re.sub(r"<rt>.*?</rt>", "", text, flags=re.S | re.I)
    text = re.sub(r"<rp>.*?</rp>", "", text, flags=re.S | re.I)
    text = re.sub(r'<span class="notes">.*?</span>', "", text, flags=re.S | re.I)
    text = re.sub(r"<div class=\"bibliographical_information\">.*?</div>", "", text, flags=re.S | re.I)
    text = re.sub(r"<br\s*/?>", "\n", text, flags=re.I)
    text = re.sub(r"</p>|</div>|</h[1-6]>", "\n", text, flags=re.I)
    text = re.sub(r"<[^>]+>", "", text)
    text = html.unescape(text).replace("\u3000", " ").replace("\r\n", "\n").replace("\r", "\n")
    lines = [ln.strip() for ln in text.split("\n")]
    # Aozora files separate header / body / footer with long dashed lines; keep the body section.
    sep = [i for i, ln in enumerate(lines) if re.fullmatch(r"-{10,}", ln)]
    if len(sep) >= 2:
        lines = lines[sep[0] + 1: sep[1]]
    body = "\n".join(ln for ln in lines if ln)
    return re.sub(r"\n{2,}", "\n", body).strip()


def chunk_text(text: str, target: int = 220) -> list[str]:
    paragraphs = [p.strip() for p in re.split(r"\n+", text) if p.strip()]
    chunks, buf = [], ""
    for p in paragraphs:
        if len(p) > target * 2:
            # split long paragraphs at sentence boundaries
            sentences = [s for s in re.split(r"(?<=[。！？])", p) if s]
            for s in sentences:
                if len(buf) + len(s) > target and buf:
                    chunks.append(buf.strip()); buf = ""
                buf += s
                if len(buf) >= target:
                    chunks.append(buf.strip()); buf = ""
            continue
        if len(buf) + len(p) > target and buf:
            chunks.append(buf.strip()); buf = ""
        buf += p
        if len(buf) >= target:
            chunks.append(buf.strip()); buf = ""
    if buf.strip():
        chunks.append(buf.strip())
    return chunks


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    manifest = []
    chunks = []
    for title, url, expected in BOOKS:
        raw_path = out / f"{title}.html"
        if not raw_path.exists() or sha256(raw_path.read_bytes()) != expected:
            print(f"downloading {title} ...", flush=True)
            req = urllib.request.Request(url, headers={"User-Agent": "engawa-episodic-research/1.0"})
            with urllib.request.urlopen(req, timeout=120) as r:
                raw_path.write_bytes(r.read())
        actual = sha256(raw_path.read_bytes())
        if actual != expected:
            raise RuntimeError(f"SHA-256 mismatch for {title}: {actual} != {expected}")
        text = strip_aozora_html(raw_path.read_bytes())
        parts = chunk_text(text)
        for p in parts:
            chunks.append({"id": len(chunks), "book": title, "text": p})
        manifest.append({"title": title, "url": url, "sha256": actual, "html_bytes": raw_path.stat().st_size,
                         "body_chars": len(text), "chunks": len(parts), "license": "public domain (author died 1916); Aozora Bunko card"})
        print(f"{title}: {len(text)} chars -> {len(parts)} chunks")
    with open(out / "aozora_chunks.jsonl", "w", encoding="utf-8", newline="\n") as f:
        for c in chunks:
            f.write(json.dumps(c, ensure_ascii=False) + "\n")

    # candidate expressions and the chunks they occur in
    num_re = re.compile(rf"(?:[{KANJI_NUM}]+|\d+)[{COUNTERS}]")
    kata_re = re.compile(r"[ァ-ヶー]{3,}")
    expr_chunks = defaultdict(set)
    for c in chunks:
        for m in set(num_re.findall(c["text"])):
            expr_chunks[("number", m)].add(c["id"])
        for m in set(kata_re.findall(c["text"])):
            expr_chunks[("katakana", m)].add(c["id"])
    queries = []
    for kind, limit in (("number", 120), ("katakana", 120)):
        cands = []
        for (k, expr), ids in expr_chunks.items():
            if k != kind or len(ids) != 1:
                continue
            if kind == "katakana" and len(expr) < 3:
                continue
            cid = next(iter(ids))
            if expr not in chunks[cid]["text"]:
                continue
            h = int(hashlib.sha256(f"{SEED}:{kind}:{expr}".encode()).hexdigest()[:8], 16)
            cands.append((h, expr, cid))
        cands.sort()
        for h, expr, cid in cands[:limit]:
            queries.append({"id": f"{kind}_{len(queries)}", "type": kind, "expr": expr,
                            "text": f"「{expr}」が書かれている場面は？", "gold_chunk_id": cid})
    with open(out / "aozora_queries.jsonl", "w", encoding="utf-8", newline="\n") as f:
        for q in queries:
            f.write(json.dumps(q, ensure_ascii=False) + "\n")
    counts = defaultdict(int)
    for q in queries:
        counts[q["type"]] += 1
    manifest_obj = {
        "dataset": "Aozora Bunko public-domain books (Natsume Soseki: Botchan, Kokoro)",
        "license_note": "Both works are in the public domain (author died 1916). Aozora Bunko card pages are cited; this is a self-audit, not legal advice.",
        "seed": SEED, "books": manifest, "chunks": len(chunks), "queries": dict(counts),
        "queries_total": len(queries),
    }
    (out / "aozora_manifest.json").write_text(json.dumps(manifest_obj, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(manifest_obj, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
