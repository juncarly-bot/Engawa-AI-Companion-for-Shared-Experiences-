"""Colab environment + model compatibility probe (zero-shot, 4 synthetic frames).

Installs missing CPU-side helpers, prints package versions, then tries each model
listed in /content/lv_probe_job.json (default: smolvlm2_2b, qwen25_3b, qwen3_4b)
on a trivial 4-image multiple-choice question. Saves /content/lv_out/probe_report.json.
"""
import json
import subprocess
import sys
import time
from pathlib import Path

OUT = Path("/content/lv_out"); OUT.mkdir(exist_ok=True)
log_lines = []


def log(m):
    s = f"[{time.strftime('%H:%M:%S')}] {m}"
    print(s, flush=True)
    log_lines.append(s)


def pip_install(pkgs):
    t0 = time.time()
    r = subprocess.run([sys.executable, "-m", "pip", "install", "-q", *pkgs], capture_output=True, text=True, timeout=600)
    log(f"pip install {pkgs} rc={r.returncode} elapsed={time.time()-t0:.1f}s")
    if r.returncode != 0:
        log("pip stderr tail: " + (r.stderr or "")[-800:])


def main():
    log("python " + sys.version.replace("\n", " "))
    try:
        import torch
        log(f"torch {torch.__version__} cuda_available={torch.cuda.is_available()} device={torch.cuda.get_device_name(0) if torch.cuda.is_available() else 'cpu'}")
        if torch.cuda.is_available():
            log(f"cuda capability {torch.cuda.get_device_capability(0)} mem={torch.cuda.get_device_properties(0).total_memory/1e9:.1f}GB")
    except Exception as e:
        log(f"torch import error {e!r}")
    try:
        import transformers
        log(f"transformers {transformers.__version__}")
    except Exception as e:
        log(f"transformers import error {e!r}")
        pip_install(["transformers", "accelerate"])
    # Ensure optional helpers
    for mod, pkg in [("qwen_vl_utils", "qwen-vl-utils"), ("decord", "decord"), ("onnxruntime", "onnxruntime"), ("librosa", "librosa"), ("soundfile", "soundfile"), ("huggingface_hub", None)]:
        try:
            __import__(mod)
            log(f"import {mod} OK")
        except Exception as e:
            log(f"import {mod} missing ({e!r})")
            if pkg:
                pip_install([pkg])
    # Upgrade transformers if qwen3_vl class missing
    try:
        import transformers
        if not hasattr(transformers, "Qwen3VLForConditionalGeneration"):
            log("Qwen3VLForConditionalGeneration missing -> upgrading transformers")
            pip_install(["-U", "transformers", "accelerate"])
    except Exception as e:
        log(f"transformers qwen3 check error {e!r}")

    from PIL import Image, ImageDraw
    frames = []
    colors = [("red", (220, 30, 30)), ("green", (30, 170, 60)), ("blue", (30, 60, 220)), ("yellow", (230, 210, 30))]
    for i, (name, rgb) in enumerate(colors):
        im = Image.new("RGB", (448, 252), rgb)
        d = ImageDraw.Draw(im)
        d.text((20, 20), f"frame {i+1} {name}", fill=(255, 255, 255))
        frames.append(im)
    # re-import core after installs
    sys.path.insert(0, "/content")
    from lv_core import LVModel, parse_choice
    job_path = Path("/content/lv_probe_job.json")
    job = json.loads(job_path.read_text(encoding="utf-8")) if job_path.exists() else {"models": ["smolvlm2_2b", "qwen25_3b", "qwen3_4b"]}
    report = {"schema": "engawa-long-video-probe-v1", "ts": time.strftime("%Y-%m-%d %H:%M:%S"), "models": {}, "packages": {}}
    try:
        import transformers, torch
        report["packages"] = {"torch": torch.__version__, "transformers": transformers.__version__,
                              "gpu": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu"}
    except Exception:
        pass
    blocks = [{"kind": "text", "text": "You are given 4 frames sampled from a video. The frames are red, green, blue, yellow in order.\n"}]
    # re-create blocks using synthetic images not tied to files: use qwen-compatible direct test via separate simple call
    for tag in job["models"]:
        info = {"tag": tag}
        try:
            t0 = time.time()
            model = LVModel(tag, quant=job.get("quant"))
            info["load_time_s"] = model.load_time_s
            info["family"] = model.family
            # Build a trivial synthetic question using PIL frames directly (no files needed for qwen; smolvlm2 needs paths so write temp)
            tmpdir = Path("/content/lv_work/probe_frames"); tmpdir.mkdir(parents=True, exist_ok=True)
            paths = []
            for i, im in enumerate(frames):
                p = tmpdir / f"{i}.jpg"; im.save(p); paths.append(str(p))
            test_blocks = [{"kind": "text", "text": "You are given 4 frames in order.\n"}]
            for i, im in enumerate(frames):
                test_blocks.append({"kind": "image", "path": paths[i], "image": im})
            test_blocks.append({"kind": "text", "text": "\nQuestion: What color is the first frame?\nOptions:\nA. red\nB. green\nC. blue\nD. yellow\n\nAnswer with only the single letter (A, B, C, or D) of the correct option."})
            raw, stats = model.generate_blocks(test_blocks, max_new_tokens=12)
            info["raw_output"] = raw
            info["stats"] = stats
            info["parsed"] = parse_choice(raw, 4)
            info["loaded_ok"] = True
            model.unload()
            del model
            import gc as _gc
            _gc.collect()
        except Exception as e:
            import traceback
            info["loaded_ok"] = False
            info["error"] = repr(e)
            info["traceback"] = traceback.format_exc()[-2500:]
            log(f"probe {tag} FAILED: {info['error']}")
            try:
                import torch, gc
                gc.collect()
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
            except Exception:
                pass
        report["models"][tag] = info
        log(f"probe {tag}: {json.dumps({k: v for k, v in info.items() if k != 'traceback'}, ensure_ascii=False)[:500]}")
        (OUT / "probe_report.json").write_text(json.dumps({**report, "log": log_lines}, ensure_ascii=False, indent=2), encoding="utf-8")
    log("PROBE_DONE")


if __name__ == "__main__":
    main()
