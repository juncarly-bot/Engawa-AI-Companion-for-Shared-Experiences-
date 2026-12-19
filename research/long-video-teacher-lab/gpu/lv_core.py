"""Shared Colab VLM evaluation core for the Long-Video Teacher Lab.

All media (frames/meta) come from /content/lv_work prepared by lv_prep_media.py.
Models are loaded from Hugging Face with zero-shot inference only (no training,
no paid APIs). Each prediction records raw output, parsed option, latency,
input token length and VRAM.
"""
import gc
import json
import os
import re
import time
from pathlib import Path

import numpy as np
import torch
from PIL import Image

WORK = Path("/content/lv_work")
META_DIR = WORK / "meta"
FRAMES_DIR = WORK / "frames"

MODEL_REGISTRY = {
    "smolvlm2_2b": {"hf_id": "HuggingFaceTB/SmolVLM2-2.2B-Instruct", "family": "smolvlm2", "params_b": 2.2},
    "qwen25_3b": {"hf_id": "Qwen/Qwen2.5-VL-3B-Instruct", "family": "qwen2_5_vl", "params_b": 3.8},
    "qwen25_7b": {"hf_id": "Qwen/Qwen2.5-VL-7B-Instruct", "family": "qwen2_5_vl", "params_b": 8.3},
    "qwen3_4b": {"hf_id": "Qwen/Qwen3-VL-4B-Instruct", "family": "qwen3_vl", "params_b": 4.0},
    "qwen3_8b": {"hf_id": "Qwen/Qwen3-VL-8B-Instruct", "family": "qwen3_vl", "params_b": 8.0},
    "internvl25_4b": {"hf_id": "OpenGVLab/InternVL2_5-4B", "family": "internvl", "params_b": 4.0},
}

CONDITIONS = {
    "frames8": {"frames": 8, "time": False, "subs": False, "audio": False},
    "frames16": {"frames": 16, "time": False, "subs": False, "audio": False},
    "frames32": {"frames": 32, "time": False, "subs": False, "audio": False},
    "frames64": {"frames": 64, "time": False, "subs": False, "audio": False},
    "frames32_time": {"frames": 32, "time": True, "subs": False, "audio": False},
    "frames32_subs": {"frames": 32, "time": False, "subs": True, "audio": False},
    "frames32_audio": {"frames": 32, "time": False, "subs": False, "audio": True},
    "frames32_full": {"frames": 32, "time": True, "subs": True, "audio": True},
    "frames64_full": {"frames": 64, "time": True, "subs": True, "audio": True},
}


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


_META_CACHE = {}
_IMG_CACHE = {}


def load_meta(key):
    if key not in _META_CACHE:
        _META_CACHE[key] = json.loads((META_DIR / f"{key}.json").read_text(encoding="utf-8"))
    return _META_CACHE[key]


def load_frame(key, idx):
    ck = (key, int(idx))
    if ck not in _IMG_CACHE:
        _IMG_CACHE[ck] = Image.open(FRAMES_DIR / key / f"{int(idx):02d}.jpg").convert("RGB")
    return _IMG_CACHE[ck]


def select_frame_indices(n_total=64, n=32):
    idxs = np.linspace(0, n_total - 1, n)
    idxs = np.round(idxs).astype(int)
    out = []
    for i in idxs:
        if not out or int(i) != out[-1]:
            out.append(int(i))
    return out


def fmt_ts(t):
    mm = int(t // 60)
    ss = int(t % 60)
    return f"{mm:02d}:{ss:02d}"


def build_prompt_blocks(meta, cond, question, candidates):
    key = meta["key"]
    n = int(cond["frames"])
    idxs = select_frame_indices(len(meta["frame_times"]), n)
    use_time = bool(cond["time"])
    dur = meta["clip_end_s"]
    blocks = []
    if use_time:
        blocks.append({"kind": "text", "text": f"Video duration: {dur:.1f} seconds ({dur/60.0:.1f} minutes). The {len(idxs)} frames below are sampled uniformly across the video; each frame is preceded by its timestamp [MM:SS].\n"})
    else:
        blocks.append({"kind": "text", "text": f"You are given {len(idxs)} frames sampled uniformly from a video.\n"})
    if cond["subs"]:
        st = meta.get("subtitle_text", "") or ""
        if st.strip():
            blocks.append({"kind": "text", "text": "Transcript/subtitles:\n" + st + "\n"})
        else:
            blocks.append({"kind": "text", "text": "Transcript/subtitles: (no transcript available)\n"})
    if cond["audio"]:
        at = meta.get("audio_event_text", "") or ""
        if at.strip():
            blocks.append({"kind": "text", "text": "Automated audio event tags (noisy; top tags per 30-second block):\n" + at + "\n"})
        else:
            blocks.append({"kind": "text", "text": "Automated audio event tags: (no events detected)\n"})
    for i in idxs:
        if use_time:
            blocks.append({"kind": "text", "text": f"[{fmt_ts(meta['frame_times'][i])}] "})
        blocks.append({"kind": "image", "path": str(FRAMES_DIR / key / f"{i:02d}.jpg"), "image": load_frame(key, i)})
    qtext = "\nQuestion: " + question + "\nOptions:\n"
    letters = []
    for j, c in enumerate(candidates):
        letter = chr(65 + j)
        letters.append(letter)
        qtext += f"{letter}. {c}\n"
    qtext += "\nAnswer with only the single letter (" + ", ".join(letters) + ") of the correct option."
    blocks.append({"kind": "text", "text": qtext})
    stats = {
        "n_frames": len(idxs),
        "frame_indices": idxs,
        "time": use_time,
        "subs": bool(cond["subs"]),
        "audio": bool(cond["audio"]),
        "subtitle_chars_used": len(meta.get("subtitle_text", "")) if cond["subs"] else 0,
        "audio_chars_used": len(meta.get("audio_event_text", "")) if cond["audio"] else 0,
        "prompt_text_chars": sum(len(b["text"]) for b in blocks if b["kind"] == "text"),
    }
    return blocks, stats


def parse_choice(text, n_options):
    s = (text or "").strip()
    if not s:
        return None, ""
    valid = [chr(65 + i) for i in range(n_options)]
    pats = [
        r"(?:answer|option|choice|correct answer)\s*(?:is|:|\-|=)?\s*\**\(?([A-Za-z])\)?\**",
        r"^\s*[\*\(\[]*([A-Za-z])[\*\)\]]*(?:[\.\):\s]|$)",
        r"\b([A-Z])[\.\)]\s",
        r"\b([A-Z])\b",
    ]
    for pi, p in enumerate(pats):
        m = re.search(p, s, flags=re.I if pi == 0 else 0)
        if m:
            L = m.group(1).upper()
            if L in valid:
                return valid.index(L), L
    return None, ""


class LVModel:
    def __init__(self, tag, quant=None, device=None):
        self.tag = tag
        self.spec = MODEL_REGISTRY[tag]
        self.family = self.spec["family"]
        self.hf_id = self.spec["hf_id"]
        self.quant = quant
        self.device = device or ("cuda" if torch.cuda.is_available() else "cpu")
        self.load_error = None
        t0 = time.time()
        try:
            self._load(quant)
            self.load_time_s = round(time.time() - t0, 1)
            self.load_error = None
            log(f"loaded {tag} ({self.hf_id}, quant={quant}) in {self.load_time_s}s; vram_alloc={torch.cuda.memory_allocated()/1e9:.2f}GB vram_reserved={torch.cuda.memory_reserved()/1e9:.2f}GB")
        except Exception as e:
            import traceback
            self.load_error = repr(e) + "\n" + traceback.format_exc()[-2000:]
            self.load_time_s = round(time.time() - t0, 1)
            log(f"LOAD ERROR {tag}: {self.load_error}")
            raise

    def _dtype(self):
        if self.device == "cuda":
            name = torch.cuda.get_device_name(0)
            if "L4" in name or "A100" in name or "V100" in name:
                return torch.bfloat16 if ("L4" in name or "A100" in name) else torch.float16
            return torch.float16
        return torch.float32

    def _load(self, quant):
        from transformers import AutoProcessor
        try:
            self.processor = AutoProcessor.from_pretrained(self.hf_id)
        except ImportError as pe:
            if "num2words" in str(pe):
                import subprocess as _sp
                import sys as _sys
                _sp.run([_sys.executable, "-m", "pip", "install", "-q", "num2words"], check=False, timeout=240)
                self.processor = AutoProcessor.from_pretrained(self.hf_id)
            else:
                raise
        dtype = self._dtype()
        kwargs = {"torch_dtype": dtype}
        if quant == "4bit":
            from transformers import BitsAndBytesConfig
            kwargs = {
                "quantization_config": BitsAndBytesConfig(
                    load_in_4bit=True,
                    bnb_4bit_compute_dtype=torch.float16,
                    bnb_4bit_quant_type="nf4",
                    bnb_4bit_use_double_quant=True,
                ),
                "device_map": "auto",
                "torch_dtype": torch.float16,
            }
        if self.family in ("qwen2_5_vl", "qwen3_vl"):
            try:
                if self.family == "qwen2_5_vl":
                    from transformers import Qwen2_5_VLForConditionalGeneration as Cls
                else:
                    from transformers import Qwen3VLForConditionalGeneration as Cls
                if quant != "4bit":
                    kwargs["device_map"] = None
                    try:
                        self.model = Cls.from_pretrained(self.hf_id, attn_implementation="sdpa", **kwargs).to(self.device)
                    except Exception as e1:
                        log(f"sdpa load failed ({e1!r}); retry default attn")
                        self.model = Cls.from_pretrained(self.hf_id, **kwargs).to(self.device)
                else:
                    self.model = Cls.from_pretrained(self.hf_id, attn_implementation="sdpa", **kwargs)
            except ImportError:
                from transformers import AutoModelForImageTextToText
                self.model = AutoModelForImageTextToText.from_pretrained(self.hf_id, **kwargs)
                if quant != "4bit":
                    self.model = self.model.to(self.device)
        elif self.family == "smolvlm2":
            try:
                from transformers import AutoModelForImageTextToText
                Cls = AutoModelForImageTextToText
            except ImportError:
                from transformers import AutoModelForVision2Seq as Cls
            if quant != "4bit":
                kwargs["device_map"] = None
                try:
                    self.model = Cls.from_pretrained(self.hf_id, attn_implementation="sdpa", **kwargs).to(self.device)
                except Exception as e1:
                    log(f"smol sdpa load failed ({e1!r}); retry eager")
                    self.model = Cls.from_pretrained(self.hf_id, attn_implementation="eager", **kwargs).to(self.device)
            else:
                self.model = Cls.from_pretrained(self.hf_id, **kwargs)
        else:
            from transformers import AutoModelForImageTextToText
            self.model = AutoModelForImageTextToText.from_pretrained(self.hf_id, trust_remote_code=True, **kwargs)
            if quant != "4bit":
                self.model = self.model.to(self.device)
        self.model.eval()
        # Disable image splitting for SmolVLM2 to keep token cost bounded and uniform.
        if self.family == "smolvlm2":
            try:
                if hasattr(self.processor, "image_processor") and hasattr(self.processor.image_processor, "do_image_splitting"):
                    self.processor.image_processor.do_image_splitting = False
                if hasattr(self.processor, "video_processor") and hasattr(self.processor.video_processor, "do_image_splitting"):
                    self.processor.video_processor.do_image_splitting = False
            except Exception as e:
                log(f"smol processor tweak warning: {e!r}")
        self.image_token_id = getattr(self.processor, "image_token_id", None)
        if self.image_token_id is None:
            tok = getattr(self.processor, "tokenizer", None)
            self.image_token_id = getattr(tok, "image_token_id", None) if tok is not None else None

    def _prepare(self, blocks):
        if self.family == "qwen2_5_vl":
            content = []
            images = []
            for b in blocks:
                if b["kind"] == "text":
                    content.append({"type": "text", "text": b["text"]})
                else:
                    content.append({"type": "image", "image": b["image"]})
                    images.append(b["image"])
            messages = [{"role": "user", "content": content}]
            text = self.processor.apply_chat_template(messages, tokenize=False, add_generation_prompt=True)
            inputs = self.processor(text=[text], images=images, padding=True, return_tensors="pt")
            return inputs.to(self.device)
        if self.family == "qwen3_vl":
            content = []
            for b in blocks:
                if b["kind"] == "text":
                    content.append({"type": "text", "text": b["text"]})
                else:
                    content.append({"type": "image", "image": b["image"]})
            messages = [{"role": "user", "content": content}]
            try:
                inputs = self.processor.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
                return inputs.to(self.device)
            except Exception as e:
                if not getattr(self, "_qwen3_fallback_warned", False):
                    log(f"qwen3 apply_chat_template(image PIL) failed ({e!r}); trying text+images processor fallback")
                    self._qwen3_fallback_warned = True
                content2 = []
                images = []
                for b in blocks:
                    if b["kind"] == "text":
                        content2.append({"type": "text", "text": b["text"]})
                    else:
                        content2.append({"type": "image"})
                        images.append(b["image"])
                messages = [{"role": "user", "content": content2}]
                text = self.processor.apply_chat_template(messages, tokenize=False, add_generation_prompt=True)
                inputs = self.processor(text=[text], images=images, padding=True, return_tensors="pt")
                return inputs.to(self.device)
        if self.family == "smolvlm2":
            # Try path/url-style media loading first, then PIL fallback.
            content = []
            for b in blocks:
                if b["kind"] == "text":
                    content.append({"type": "text", "text": b["text"]})
                else:
                    content.append({"type": "image", "path": b["path"]})
            messages = [{"role": "user", "content": content}]
            last_err = None
            for mode in ("path", "url", "pil"):
                try:
                    if mode == "path":
                        content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "path": b["path"]}) for b in blocks]
                    elif mode == "url":
                        content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "url": b["path"]}) for b in blocks]
                    else:
                        content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "image": b["image"]}) for b in blocks]
                    messages = [{"role": "user", "content": content}]
                    inputs = self.processor.apply_chat_template(messages, add_generation_prompt=True, tokenize=True, return_dict=True, return_tensors="pt")
                    return inputs.to(self.device, dtype=self._dtype())
                except Exception as e:
                    last_err = e
                    continue
            raise last_err
        raise NotImplementedError(self.family)

    def generate_blocks(self, blocks, max_new_tokens=12):
        inputs = self._prepare(blocks)
        n_in = int(inputs["input_ids"].shape[1])
        visual_tokens = None
        try:
            if self.image_token_id is not None:
                visual_tokens = int((inputs["input_ids"] == self.image_token_id).sum().item())
        except Exception:
            pass
        t0 = time.time()
        with torch.inference_mode():
            out = self.model.generate(**inputs, max_new_tokens=int(max_new_tokens), do_sample=False)
        latency = time.time() - t0
        new_ids = out[0, n_in:]
        text = self.processor.decode(new_ids, skip_special_tokens=True)
        vram_gb = round(torch.cuda.max_memory_allocated() / 1e9, 2) if self.device == "cuda" else None
        return text, {"input_tokens": n_in, "visual_tokens": visual_tokens, "new_tokens": int(new_ids.shape[0]),
                      "latency_s": round(latency, 3), "vram_max_alloc_gb": vram_gb}

    def predict_choice(self, meta, cond, question, candidates, max_new_tokens=12):
        blocks, stats = build_prompt_blocks(meta, cond, question, candidates)
        raw, gen_stats = self.generate_blocks(blocks, max_new_tokens=max_new_tokens)
        idx, letter = parse_choice(raw, len(candidates))
        return {
            "raw_output": raw,
            "parsed_index": idx,
            "parsed_letter": letter,
            "answer_text": candidates[idx] if idx is not None else None,
            **stats,
            **gen_stats,
        }

    def generate_prompt_text_only(self, prompt, max_new_tokens=12):
        blocks = [{"kind": "text", "text": prompt}]
        raw, gen_stats = self.generate_blocks(blocks, max_new_tokens=max_new_tokens)
        return raw, gen_stats

    def unload(self):
        try:
            del self.model
            del self.processor
        except Exception:
            pass
        gc.collect()
        if torch.cuda.is_available():
            torch.cuda.empty_cache()
            torch.cuda.reset_peak_memory_stats()
