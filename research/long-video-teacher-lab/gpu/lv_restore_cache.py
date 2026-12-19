"""Restore /content/lv_work frm the frames+meta cache tar in a fresh Colab VM.

Requires uploaded files in /content:
  lv_work_cache.tar.gz, public_eval_manifest.json, vmme_public_manifest.json,
  dev_narrative_suite.json, s6_audio_crnn_v2.onnx
"""
import json
import os
import shutil
import tarfile
import time
from pathlib import Path

WORK = Path("/content/lv_work")
OUT = Path("/content/lv_out")
WORK.mkdir(parents=True, exist_ok=True)
OUT.mkdir(parents=True, exist_ok=True)
for fn in ("public_eval_manifest.json", "vmme_public_manifest.json", "dev_narrative_suite.json", "s6_audio_crnn_v2.onnx"):
    src = Path("/content") / fn
    dst = WORK / fn
    if not dst.exists() and src.exists():
        shutil.copyfile(src, dst)
t0 = time.time()
with tarfile.open("/content/lv_work_cache.tar.gz") as tf:
    tf.extractall(WORK)
n_frames = sum(1 for _ in (WORK / "frames").glob("*/*.jpg"))
n_meta = sum(1 for _ in (WORK / "meta").glob("*.json"))
print(f"RESTORE_DONE frames={n_frames} meta={n_meta} elapsed={time.time()-t0:.1f}s", flush=True)
