"""Checks that the restored research engine (research/autonomous-engine, Phase 7 daa7c0f file mirror) still produces the
Android parity fixture: re-exported offline runs must equal the committed ones (floats within 1.5e-4), and the adopted
configuration must be byte-identical to the app asset. Usage: research-parity.py <fresh.json.gz> <committed.json.gz> <research_config> <asset_config>"""
import gzip, json, sys, hashlib

fresh, committed, rcfg, acfg = sys.argv[1:5]
a = json.load(gzip.open(fresh)); b = json.load(gzip.open(committed))
ok = True
r1, r2 = open(rcfg, "rb").read(), open(acfg, "rb").read()
print("config sha256 research", hashlib.sha256(r1).hexdigest(), "asset", hashlib.sha256(r2).hexdigest())
if r1 != r2:
    print("MISMATCH config"); ok = False
diffs = []

def cmp(x, y, path):
    if isinstance(x, float) or isinstance(y, float):
        if not (isinstance(x, (int, float)) and isinstance(y, (int, float))) or abs(x - y) > 1.5e-4:
            diffs.append(path)
        return
    if type(x) != type(y):
        diffs.append(path); return
    if isinstance(x, dict):
        if set(x) != set(y): diffs.append(path + " keys"); return
        for k in x: cmp(x[k], y[k], path + "." + k)
    elif isinstance(x, list):
        if len(x) != len(y): diffs.append(path + " len"); return
        for i, (p, q) in enumerate(zip(x, y)): cmp(p, q, f"{path}[{i}]")
    elif x != y:
        diffs.append(path)

for key in ("config", "prefix", "vectors"):
    cmp(a[key], b[key], key)
fresh_runs = {(r["dataset"], r["client"]): r for r in a["runs"]}
ticks = 0
for r in b["runs"]:
    if r["client"] != "offline_replay":
        continue
    f = fresh_runs.get((r["dataset"], r["client"]))
    if f is None:
        diffs.append("missing " + r["dataset"]); continue
    cmp(f["ticks"], r["ticks"], r["dataset"])
    ticks += len(r["ticks"])
print(f"compared {ticks} offline ticks; differences: {len(diffs)}")
for d in diffs[:20]: print("  ", d)
sys.exit(0 if ok and not diffs else 1)
