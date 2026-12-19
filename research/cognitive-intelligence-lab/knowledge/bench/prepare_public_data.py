#!/usr/bin/env python3
"""Reproducible download/preparation of public external resources (temp cache only; never committed).

Default cache mirrors the scripts' defaults under %LOCALAPPDATA%/Temp/opencode:
  kdata/conceptnet_parquet/     ConceptNet 5.7 HF parquet mirror, revision pinned
  kdata/atomic/                ATOMIC2020 v4 CSVs (official tgz, SHA-256 checked)
  kdata/wnja/wnja/wnja-2.1.xml  Japanese WordNet 2.1 (official tar.xz, SHA-256 checked)
  kdata/csqa_validation.parquet CommonsenseQA validation (HF revision pinned, SHA-256 checked)
  kdata/wikiann_en_validation_200.json  WikiANN en validation rows 0-199 (HF datasets-server; license unknown)
  kdata/potion8m/               minishlab/potion-base-8M (MIT, revision pinned, SHA-256 checked)
  m2v_model/                    minishlab/potion-multilingual-128M (MIT, revision pinned, SHA-256 checked)
Optional (evaluated via HuggingFace transformers/fastcoref cache automatically):
  dslim/distilbert-NER (Apache-2.0), biu-nlp/f-coref (MIT).
"""
from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import io
import json
import os
import sys
import tarfile
import time
from pathlib import Path

import requests

CONCEPTNET_REV = "075e1c601ff242f9760ca85cf68b5ec41963d4e6"
CSQA_REV = "94630fe30dad47192a8546eb75f094926d47e155"
POTION8_REV = "bf8b056651a2c21b8d2565580b8569da283cab23"
POTIONM_REV = "73908c3438cf03b6a01bcb9611d62b23d0726f08"
ATOMIC_URL = "https://homes.cs.washington.edu/~msap/atomic/data/atomic_data.tgz"
ATOMIC_SHA = "f22779944e6613044d530875dd9592a333be2e3cb83d25493b36bba7c59b2ba9"
WNJA_URL = "https://github.com/bond-lab/wnja/releases/download/v2.1/wnja-2.1.tar.xz"
WNJA_SHA = "e6f141db243a78c729f5ef29a0dd2bdf434087dae170ad49b01034f19d9ff584"
CSQA_SHA = "bdbd9bf9cc4d2349b24901038b2ab2f58e10e4e507ad2fd425dca55cd3cb6660"
POTION8_MODEL_SHA = "f65d0f325faadc1e121c319e2faa41170d3fa07d8c89abd48ca5358d9a223de2"
POTIONM_MODEL_SHA = "14b5eb39cb4ce5666da8ad1f3dc6be4346e9b2d601c073302fa0a31bf7943397"


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def download(url: str, out: Path, expected_sha: str | None = None, timeout: int = 120) -> None:
    if out.exists() and out.stat().st_size > 0:
        if expected_sha is None or sha256(out) == expected_sha:
            return
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(out.suffix + ".part")
    with requests.get(url, stream=True, timeout=timeout) as r:
        r.raise_for_status()
        with open(tmp, "wb") as f:
            for c in r.iter_content(1 << 20):
                if c:
                    f.write(c)
    if expected_sha is not None:
        got = sha256(tmp)
        if got != expected_sha:
            tmp.unlink(missing_ok=True)
            raise RuntimeError(f"sha256 mismatch for {url}: {got} != {expected_sha}")
    tmp.replace(out)


def prepare(work: Path, include_heavy: bool = True) -> None:
    tmp = work
    kdata = tmp / "kdata"
    # --- ATOMIC2020
    atgz = kdata / "atomic_data.tgz"
    download(ATOMIC_URL, atgz, ATOMIC_SHA)
    adir = kdata / "atomic"
    if not (adir / "v4_atomic_trn.csv").exists():
        adir.mkdir(parents=True, exist_ok=True)
        with tarfile.open(atgz, "r:gz") as tf:
            for m in tf.getmembers():
                if m.isfile():
                    tf.extract(m, adir)
    print("atomic ready", flush=True)
    # --- Japanese WordNet 2.1
    warc = kdata / "wnja-2.1.tar.xz"
    download(WNJA_URL, warc, WNJA_SHA)
    wdir = kdata / "wnja"
    if not (wdir / "wnja" / "wnja-2.1.xml").exists():
        wdir.mkdir(parents=True, exist_ok=True)
        with tarfile.open(warc, "r:xz") as tf:
            tf.extractall(wdir)
    print("wnja ready", flush=True)
    # --- CommonsenseQA validation
    csqa = kdata / "csqa_validation.parquet"
    download(f"https://huggingface.co/datasets/tau/commonsense_qa/resolve/{CSQA_REV}/data/validation-00000-of-00001.parquet",
             csqa, CSQA_SHA)
    print("csqa ready", flush=True)
    # --- WikiANN 200 validation rows
    wk = kdata / "wikiann_en_validation_200.json"
    if not wk.exists():
        rows, meta = [], None
        for off in (0, 100):
            r = requests.get("https://datasets-server.huggingface.co/rows", timeout=60,
                             params={"dataset": "unimelb-nlp/wikiann", "config": "en", "split": "validation",
                                     "offset": off, "length": 100})
            r.raise_for_status(); d = r.json(); meta = d; rows.extend(d["rows"])
        wk.write_text(json.dumps({"source": "unimelb-nlp/wikiann", "config": "en", "split": "validation",
                                  "rows": rows, "features": meta["features"]}, ensure_ascii=False), encoding="utf-8")
    print("wikiann ready", flush=True)
    # --- potion-base-8M and potion-multilingual-128M
    for base, rev, out, model_sha in [
        ("minishlab/potion-base-8M", POTION8_REV, kdata / "potion8m", POTION8_MODEL_SHA),
        ("minishlab/potion-multilingual-128M", POTIONM_REV, tmp / "m2v_model", POTIONM_MODEL_SHA),
    ]:
        files = ["config.json", "model.safetensors", "modules.json", "special_tokens_map.json",
                 "tokenizer.json", "tokenizer_config.json", "vocab.txt"]
        for fn in files:
            url = f"https://huggingface.co/{base}/resolve/{rev}/{fn}"
            r = requests.head(url, allow_redirects=True, timeout=30)
            if r.status_code != 200:
                continue
            download(url, out / fn, model_sha if fn == "model.safetensors" else None)
        print("model ready", base, flush=True)
    # --- ConceptNet parquet shards
    cdir = kdata / "conceptnet_parquet"
    cdir.mkdir(parents=True, exist_ok=True)
    names = [f"train-{i:05d}-of-00023.parquet" for i in range(23)]
    if include_heavy:
        def dl_one(name: str) -> str:
            url = f"https://huggingface.co/datasets/conceptnet5/conceptnet5/resolve/{CONCEPTNET_REV}/conceptnet5/{name}"
            download(url, cdir / name)
            return name
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
            for i, name in enumerate(ex.map(dl_one, names)):
                if i % 5 == 4:
                    print("conceptnet shard", name, flush=True)
    print("conceptnet ready", len(list(cdir.glob('*.parquet'))), "files", flush=True)
    print("NOTE: dslim/distilbert-NER and biu-nlp/f-coref weights are downloaded on first evaluation use by "
          "transformers/fastcoref into the temp HF cache (set HF_HOME temp); they are never committed.", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=os.path.join(os.environ.get("LOCALAPPDATA", ""), "Temp", "opencode"))
    ap.add_argument("--skip-conceptnet", action="store_true")
    args = ap.parse_args()
    t0 = time.time()
    prepare(Path(args.work), include_heavy=not args.skip_conceptnet)
    print("done in", round(time.time() - t0, 1), "s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
