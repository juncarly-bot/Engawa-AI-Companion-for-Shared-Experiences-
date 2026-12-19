import hashlib, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

def sha256(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def main():
    out = ROOT / "SHA256SUMS.txt"
    skip_names = {"SHA256SUMS.txt"}
    files = []
    for p in sorted(ROOT.rglob("*")):
        if not p.is_file():
            continue
        if "__pycache__" in p.parts or ".git" in p.parts:
            continue
        if p.name in skip_names:
            continue
        files.append(p)
    lines = []
    for p in files:
        rel = p.relative_to(ROOT).as_posix()
        lines.append(f"{sha256(p)}  {rel}")
    out.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"wrote {out} files={len(lines)}")

if __name__ == "__main__":
    main()
