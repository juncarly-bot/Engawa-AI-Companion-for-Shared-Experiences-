"""Summarize UI samples from the isolated reader only. Never equate display count with quality."""
import re
import sys
from statistics import mean, median
from pathlib import Path

raw = Path(sys.argv[-1]).read_text(encoding="utf8")
film, marker, tail = raw.partition("FILM\n")[2].partition("COMMAND\n")
if not marker:
    raise SystemExit("incomplete ten-minute walk")
last = ""
count = 0
first_seen = {}
lengths = []
for row in film.splitlines():
    ms, _, ui = row.partition(" ")
    match = re.search(r"(?:^|\|)(?:予想|質問|驚き|思い出|相づち|感想|独り言|発言) ([^|]+)", ui)
    if not match:
        last = ""
        continue
    if last == match[1]:
        continue
    last = match[1]
    count += 1
    first_seen.setdefault(int(ms)//60000, int(ms)%60000)
    lengths.append(len(last))
    if "--rapid" in sys.argv:
        print(f"{int(ms)/1000:.2f}s rapid {last}")
        continue
    print(f"{int(ms)/1000:.1f}s scene {int(ms)//60000+1} {last}")
print(f"{count} bubble onsets. Inspect grounding, originality and repeats manually.")
if first_seen and "--rapid" not in sys.argv:
    print(f"First visible onset per occupied minute: {len(first_seen)} scenes, median {median(first_seen.values())/1000:.2f}s, "
          f"max {max(first_seen.values())/1000:.2f}s, mean {mean(lengths):.1f} characters. Check scene attribution manually.")
if "--rapid" not in sys.argv and not 6 <= count <= 10:
    print("::warning::Outside provisional range of 6–10 visible remarks. Assess quality manually.")
command, _, trace = tail.partition("TRACE")
print(command[:800])
# Scrollable diagnostics overlap between pages. Collapse identical displayed records.
records = dict.fromkeys(re.findall(r"\d\d:\d\d:\d\d  dev\.muse\.fixture 結果: [^|\n]+", trace))
for record in records:
    if " ms" in record:
        print(record.split(" 判定:")[0], record.rsplit("処理 ", 1)[-1])
if not records:
    print("::warning::No decision trace captured. Check for an obscured control.")

# Trace is bounded and sampled through the UI. Do not extrapolate to missing rows.


timed = [(row, int(m[1])) for row in records
         if (m := re.search(r"処理 (\d+) ms", row)) and int(m[1]) > 0 and "AI 提案:" in row]
if timed:
    durations = sorted(t for _, t in timed)
    discarded = sum("応答を破棄" in row or "判定を破棄" in row for row, _ in timed)
    print(f"Visible timed AI trace only: {len(timed)} entries, median {median(durations)} ms, "
          f"max {max(durations)} ms, stale/invalid {discarded}/{len(timed)}. "
          "Processing time excludes display delay. Evaluate scene accuracy against screenshots.")
if "BUDGET " in trace:
    if match := re.search(r"Vision observation responses \d+", trace): print(match[0])
    print("Device estimate:", trace.rsplit("BUDGET ", 1)[1][:500])
