"""Record public benchmark/dataset license metadata and our evaluation scope.

No raw public datasets are committed to the repository. Large external datasets are
stored only in temporary directories during evaluation.
"""
from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "results"
OUT.mkdir(parents=True, exist_ok=True)

audit = {
    "audited_at": "2026-12-20",
    "datasets": [
        {
            "name": "LongMemEval (cleaned)",
            "source": "https://github.com/xiaowu0162/LongMemEval ; https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned",
            "license": "MIT (repository and HF cleaned dataset metadata)",
            "files": [
                {"path": "longmemeval_s_cleaned.json", "bytes": 277383467},
                {"path": "longmemeval_m_cleaned.json", "bytes": 2737100077},
                {"path": "longmemeval_oracle.json", "bytes": 15388478}
            ],
            "committed_raw": False,
            "our_run": "not_executed_in_this_lab_due_size_and_time; prior Engawa Stage3 results audited (session@10 .844, evidence@10 .780, reject recall .300, over-abstention .130; already viewed public benchmark, not unseen)",
            "notes": "Stage 3 previously used 500-question S cleaned subset. This lab does not claim a new independent public score."
        },
        {
            "name": "LoCoMo",
            "source": "https://github.com/snap-research/LoCoMo ; https://huggingface.co/datasets/mteb/LoCoMo",
            "license": "CC BY-NC 4.0 (LICENSE.txt in snap-research/LoCoMo; HF mteb/LoCoMo cc-by-nc-4.0)",
            "files": [{"path": "data/locomo10.json", "bytes": 2805274}, {"path": "data/msc_personas_all.json", "bytes": 3055126}],
            "committed_raw": False,
            "our_run": "retrieval-only evaluation on all 10 conversations / 1,986 questions (1,977 with evidence in corpus); raw data kept in temp outside repository",
            "notes": "English public dialogues; non-commercial research license. Categories 1-4 answerable; category 5 adversarial/unanswerable excluded from evidence-hit aggregate. No answer generation or human evaluation."
        },
        {
            "name": "PersonaMem v2 / v3",
            "source": "https://github.com/bowen-upenn/PersonaMem ; https://huggingface.co/datasets/bowen-upenn/PersonaMem-v2 (v2 CC-BY-4.0), PersonaMem-v3 (CC-BY-NC-4.0)",
            "license": "Code MIT; data license differs by version: v1 MIT, v2 CC-BY-4.0, v3 CC-BY-NC-4.0",
            "files": [{"path": "benchmark/text (HF dir)", "bytes": None}, {"path": "data/raw_data (HF dir)", "bytes": None}],
            "committed_raw": False,
            "our_run": "not_executed; protocol/evaluation design referenced only",
            "notes": "Dynamic personalization benchmark; v3 non-commercial. Check version-specific license before any redistribution."
        },
    ],
    "libraries_models": [
        {"name": "model2vec (minishlab/potion-multilingual-128M)", "license": "MIT", "usage": "CPU multilingual static embedding baseline; 512 MB safetensors not suitable for APK bundle; not committed"},
        {"name": "scikit-learn 1.10.0", "license": "BSD-3-Clause", "usage": "research CPU training of tiny linear/GBDT/MLP baselines"},
        {"name": "numpy 2.5.5", "license": "BSD-3-Clause", "usage": "numerical arrays"},
        {"name": "Qwen/Qwen3-0.6B", "license": "Apache-2.0", "usage": "CPU public model pilot (teacher surrogate); weights not committed"},
        {"name": "Qwen/Qwen3-1.7B", "license": "Apache-2.0", "usage": "CPU public model pilot (planned/running); weights not committed"},
        {"name": "Qwen/Qwen3-14B, Qwen/Qwen3-32B", "license": "Apache-2.0", "usage": "A100 teacher candidates; blocked by allocation/CPU constraint"},
        {"name": "Gemma 3 models", "license": "Gemma Terms of Use (gated)", "usage": "A100 teacher candidate; not downloaded in CPU fallback; requires license acceptance"},
        {"name": "SQLite FTS5 (Python stdlib sqlite3)", "license": "Public domain (SQLite)", "usage": "lexical BM25 baseline and persistence test"},
    ],
    "paid_api_calls": 0,
    "note": "Metadata verified 2026-12-20 via GitHub/HuggingFace APIs. No raw public dataset is redistributed in this branch."
}
(OUT / "public_data_audit.json").write_text(json.dumps(audit, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
print("wrote public_data_audit.json")
