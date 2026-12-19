import os, glob
BASE = "/content/psm_teacher"
for f in sorted(glob.glob(os.path.join(BASE, "*.log"))):
    print("== log", os.path.basename(f), os.path.getsize(f), flush=True)
    print(open(f, encoding="utf-8", errors="replace").read()[-1600:], flush=True)
for f in sorted(glob.glob(os.path.join(BASE, "outputs", "*.json"))):
    print("== output", os.path.basename(f), os.path.getsize(f), flush=True)
