"""Download licensed raw sources into data_raw/ (git-ignored). See LICENSE_AUDIT.md."""
from __future__ import annotations
import hashlib, os, re, sys, io
from pathlib import Path
import requests

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "data_raw"
OUT.mkdir(exist_ok=True)

FILES = {
    "TOS-JP.srt": "https://download.blender.org/demo/movies/ToS/subtitles/TOS-JP.srt",
    "TOS-en.srt": "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt",
    "tos_copyright.txt": "https://download.blender.org/demo/movies/ToS/copyright.txt",
    "fleurs_ja_test.tsv": "https://huggingface.co/datasets/google/fleurs/resolve/main/data/ja_jp/test.tsv",
}
AOZORA = {
    "kokoro": "https://www.aozora.gr.jp/cards/000148/files/773_14560.html",
    "botchan": "https://www.aozora.gr.jp/cards/000148/files/752_14964.html",
}


def main():
    for name, url in FILES.items():
        p = OUT / name
        if p.exists():
            print("exists", name, p.stat().st_size)
            continue
        r = requests.get(url, timeout=120)
        r.raise_for_status()
        p.write_bytes(r.content)
        print("saved", name, len(r.content), hashlib.sha256(r.content).hexdigest()[:16])
    for name, url in AOZORA.items():
        p = OUT / f"{name}.txt"
        if p.exists():
            print("exists", name, p.stat().st_size); continue
        raw = requests.get(url, timeout=120).content
        try:
            html = raw.decode("cp932")
        except Exception:
            html = raw.decode("shift_jis", errors="replace")
        start = html.find('class="main_text"')
        end = html.find('class="bibliographical_information"')
        body = html[start:end if end > start else len(html)]
        body = re.sub(r"<br\s*/?>", "\n", body)
        body = re.sub(r"<rt>.*?</rt>|<rp>.*?</rp>", "", body, flags=re.S)
        body = re.sub(r"<[^>]+>", "", body)
        body = body.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        body = re.sub(r"[ \t\u3000]+", " ", body)
        body = re.sub(r"\n\s*\n+", "\n", body).strip()
        p.write_text(body, encoding="utf-8")
        print("saved", name, len(body), hashlib.sha256(body.encode()).hexdigest()[:16])


if __name__ == "__main__":
    main()
