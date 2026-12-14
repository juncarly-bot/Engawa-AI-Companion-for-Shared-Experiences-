"""Summarize UI samples from the isolated reader only. Never equate display count with quality."""
import re
import sys
from pathlib import Path

raw = Path(sys.argv[1]).read_text(encoding="utf8")
film, marker, tail = raw.partition("FILM\n")[2].partition("COMMAND\n")
if not marker:
    raise SystemExit("incomplete ten-minute walk")
last = ""
count = 0
for row in film.splitlines():
    ms, _, ui = row.partition(" ")
    match = re.search(r"(?:^|\|)(?:質問|驚き|思い出|相づち|感想|独り言|発言) ([^|]+)", ui)
    if not match:
        last = ""
        continue
    if last == match[1]:
        continue
    last = match[1]
    count += 1
    print(f"{int(ms)/1000:.1f}s scene {int(ms)//60000+1} {last}")
print(f"{count} bubble onsets. Inspect grounding, originality and repeats manually.")
print(tail.partition("TRACE")[0][:800])
