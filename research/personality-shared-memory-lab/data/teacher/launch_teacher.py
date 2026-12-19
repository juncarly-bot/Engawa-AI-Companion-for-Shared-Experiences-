import os, subprocess, sys, time
BASE = "/content/psm_teacher"
os.makedirs(BASE, exist_ok=True)
models = os.environ.get("PSM_MODELS", "Qwen/Qwen3-0.6B").split(",")
tag = os.environ.get("PSM_TAG", "run")
log_path = os.path.join(BASE, f"{tag}.log")
env = dict(os.environ)
env["TOKENIZERS_PARALLELISM"] = "false"
# recommended CPU thread count; avoid over-subscription
subprocess.Popen(["python3", os.path.join(BASE, "teacher_runner_incremental.py")] + models,
                 stdout=open(log_path, "w", encoding="utf-8"), stderr=subprocess.STDOUT,
                 stdin=subprocess.DEVNULL, env=env, start_new_session=True)
print("LAUNCHED", tag, models, log_path, flush=True)
