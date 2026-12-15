"""Generate a clean, nbformat-validated Google Colab notebook for Engawa R&D."""
from __future__ import annotations

from pathlib import Path

import nbformat as nbf


def build_notebook(out_path: Path) -> None:
    nb = nbf.v4.new_notebook()
    nb.metadata = {
        "kernelspec": {"display_name": "Python 3", "language": "python", "name": "python3"},
        "language_info": {"name": "python", "version": "3.11.0"},
        "colab": {"name": "engawa_autonomous_engine_colab.ipynb", "provenance": []},
    }

    cells = [
        nbf.v4.new_markdown_cell(
            """# Engawa 自律人格・共同体験エンジン — Google Colab 研究・比較実験ノートブック

本ノートブックは、Engawa 本体の Android アプリから完全に隔離された Python 研究環境（`research/autonomous-engine/`）を **Google Colab 上で再現実行** するためのものです。

### 主な特徴
- **厳密な因果時系列再生**: `CausalStreamView` により未来のフレーム・字幕・音響・会話へのアクセスを例外で遮断し、プレフィックス不変性を検証します。
- **DeepSeek API 統合 & キャッシュ再現**: `DEEPSEEK_API_KEY` は **Colab Secrets**（左サイドバーの鍵アイコン）から安全に読み込みます。一度取得した応答は SQLite / JSONL キャッシュへ保存されるため、同一データに対する複数アルゴリズム・Optuna・アブレーション比較を追加 API 料金ゼロで再現できます。
- **プライバシー保護（Fail-Closed）**: `external_transmission_allowed=False` または `is_protected_screen=True` のティックは外部送信も記憶保存も話題バッファ登録も一切行いません。
- **省リソース（GPU は必要時のみ）**: デフォルトの比較実験・Optuna 探索・アブレーションは **CPU のみ** で数分以内に完了します。GPU はご自身で録画映像にローカル VLM キャプションを付与する場合のみ有効にしてください。"""
        ),
        nbf.v4.new_markdown_cell("## 1. 環境確認・セットアップ（CPU 推奨／GPU は任意）"),
        nbf.v4.new_code_cell(
            """import os, sys, subprocess, shutil
from pathlib import Path

IN_COLAB = "google.colab" in sys.modules
HAS_GPU = shutil.which("nvidia-smi") is not None
print(f"IN_COLAB={IN_COLAB} | HAS_GPU={HAS_GPU} | Python={sys.version.split()[0]}")
if not HAS_GPU:
    print("CPU ランタイムで動作します（本ノートブックの Optuna / 比較実験 / アブレーションに GPU は不要です）。")

REPO_URL = "https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git"
BRANCH = "research/autonomous-engine"

if IN_COLAB:
    repo_dir = Path("/content/Engawa")
    if not repo_dir.exists():
        subprocess.run(["git", "clone", "--depth", "1", "--branch", BRANCH, REPO_URL, str(repo_dir)], check=True)
    else:
        subprocess.run(["git", "-C", str(repo_dir), "pull", "--ff-only"], check=False)
    RESEARCH_ROOT = repo_dir / "research" / "autonomous-engine"
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-r", str(RESEARCH_ROOT / "requirements.txt")], check=True)
else:
    RESEARCH_ROOT = Path.cwd().resolve()
    if RESEARCH_ROOT.name == "notebooks":
        RESEARCH_ROOT = RESEARCH_ROOT.parent

SRC_DIR = RESEARCH_ROOT / "src"
if str(SRC_DIR) not in sys.path:
    sys.path.insert(0, str(SRC_DIR))
print("RESEARCH_ROOT =", RESEARCH_ROOT)"""
        ),
        nbf.v4.new_markdown_cell(
            """## 2. 実行モードと DeepSeek API キー（Colab Secrets）の設定

- `MODE = "offline_replay"`: API キー不要。決定論的オフライン応答（`is_live_deepseek=False` 明示）で全パイプラインを即座に再現します。
- `MODE = "live_deepseek"`: Colab Secrets の `DEEPSEEK_API_KEY` を使用し、実 DeepSeek API（`deepseek-flash` / 任意で `deepseek-v4-pro`）を呼び出して `CACHE_DB` にキャッシュします。
- `MODE = "cache_only"`: 既に取得した `CACHE_DB` / JSONL のみから再生します（ネットワーク通信 0）。"""
        ),
        nbf.v4.new_code_cell(
            """from engawa_research.llm import DeepSeekCache, DeepSeekClient, DeepSeekClientConfig, resolve_deepseek_api_key

MODE = "offline_replay"  # "offline_replay" | "live_deepseek" | "cache_only"
MAX_BUDGET_USD = 0.50    # live_deepseek 時のハード上限（USD）
PRICING_TIER = "off_peak"  # "off_peak" | "peak"
N_OPTUNA_TRIALS = 80
SEED = 2026

CACHE_DIR = RESEARCH_ROOT / "results"
CACHE_DB = CACHE_DIR / "deepseek_cache.sqlite"
CACHE_JSONL = CACHE_DIR / "deepseek_cache.jsonl"

has_key = bool(resolve_deepseek_api_key())
print(f"MODE={MODE} | DEEPSEEK_API_KEY_DETECTED={has_key} | MAX_BUDGET_USD=${MAX_BUDGET_USD:.2f}")
if MODE == "live_deepseek" and not has_key:
    raise RuntimeError("Colab Secrets に DEEPSEEK_API_KEY を登録するか、MODE='offline_replay' に切り替えてください。")"""
        ),
        nbf.v4.new_markdown_cell("## 3. データセット読み込み・スプリット分離確認・サンプル映像フレーム表示"),
        nbf.v4.new_code_cell(
            """import matplotlib.pyplot as plt
from PIL import Image
from engawa_research.simulator import load_ticks

DATASET_DIR = RESEARCH_ROOT / "datasets"
dev_meta, dev_ticks = load_ticks(DATASET_DIR / "dev_sessions.json")
test_meta, test_ticks = load_ticks(DATASET_DIR / "test_sessions.json")

overlap = set(dev_meta["works"]) & set(test_meta["works"])
assert not overlap, f"dev/test work overlap detected: {overlap}"

for name, ticks in [("dev (最適化用)", dev_ticks), ("test (ホールドアウト評価用)", test_ticks)]:
    n_priv = sum(1 for t in ticks if t.is_protected_screen or not t.external_transmission_allowed)
    print(f"{name}: {len(ticks)} ticks | sessions={len({t.session_id for t in ticks})} | "
          f"salient={sum(t.gt_salient for t in ticks)} | forbid_interrupt={sum(t.gt_forbid_interrupt for t in ticks)} | "
          f"opinion_probes={sum(len(t.gt_opinion_probes) for t in ticks)} | "
          f"memory_probes={sum(len(t.gt_memory_probes) for t in ticks)} | protected={n_priv}")

sample_imgs = sorted((DATASET_DIR / "sample_frames").glob("*.png"))[:4]
fig, axes = plt.subplots(1, len(sample_imgs), figsize=(12, 2.6))
for ax, p in zip(axes, sample_imgs):
    ax.imshow(Image.open(p))
    ax.set_title(p.name, fontsize=8)
    ax.axis("off")
plt.suptitle("Synthetic Sample Keyframes (On-device dHash only; raw frames are NOT uploaded to DeepSeek)")
plt.tight_layout()
plt.show()"""
        ),
        nbf.v4.new_markdown_cell("## 4. 厳密な因果性検証（未来情報リークゼロの証明）"),
        nbf.v4.new_code_cell(
            """from engawa_research import AutonomousEngine, EngineConfig
from engawa_research.simulator import verify_prefix_invariance

cache_check = DeepSeekCache(CACHE_DB if MODE != "offline_replay" else ":memory:")
ok_dev = verify_prefix_invariance(
    dev_ticks,
    lambda: AutonomousEngine(EngineConfig(), DeepSeekClient(DeepSeekClientConfig(mode="offline_replay"), cache_check)),
    cut_index=len(dev_ticks) // 2,
)
ok_test = verify_prefix_invariance(
    test_ticks,
    lambda: AutonomousEngine(EngineConfig(), DeepSeekClient(DeepSeekClientConfig(mode="offline_replay"), cache_check)),
    cut_index=len(test_ticks) // 2,
)
print(f"Causal prefix invariance: dev={ok_dev}, test={ok_test}")
assert ok_dev and ok_test
cache_check.close()"""
        ),
        nbf.v4.new_markdown_cell(
            """## 5. 比較実験・Optuna 探索・fANOVA 感度分析・11 種類のアブレーション実行

> **注意**: Optuna のパラメータ探索は **`dev_sessions.json` のみ** を使用します。ホールドアウト `test_sessions.json` は最終比較とアブレーション検証にのみ使用します。"""
        ),
        nbf.v4.new_code_cell(
            """import pandas as pd
from engawa_research.experiments import run_all_experiments

RESULTS_DIR = RESEARCH_ROOT / "results"
summary = run_all_experiments(
    dataset_dir=DATASET_DIR,
    results_dir=RESULTS_DIR,
    mode=MODE,
    cache_db=CACHE_DB if MODE != "offline_replay" else None,
    n_trials=N_OPTUNA_TRIALS,
    seed=SEED,
    max_budget_usd=MAX_BUDGET_USD,
)
print(f"Completed! mode={summary['mode']} | is_live_deepseek={summary['is_live_deepseek']} | "
      f"live_calls={summary['live_network_calls']} | live_spend=${summary['live_spend_usd']:.5f} | "
      f"best_dev_obj={summary['optuna_best_value_dev']:.4f}")

if CACHE_DB.exists():
    c = DeepSeekCache(CACHE_DB)
    n_exp = c.export_jsonl(CACHE_JSONL)
    c.close()
    print(f"Exported {n_exp} cached DeepSeek responses to {CACHE_JSONL}")"""
        ),
        nbf.v4.new_markdown_cell("## 6. 評価結果の確認（9 指標を個別表示＋アブレーション＋グラフ）"),
        nbf.v4.new_code_cell(
            """cols = [
    "model", "n_proactive_emits", "n_body_gestures", "n_resurfaced", "n_reflections",
    "spontaneous_naturalness", "topic_diversity", "topic_relevance",
    "opinion_overall", "opinion_independence", "opinion_consistency", "opinion_flexibility",
    "salient_miss_rate", "effective_miss_rate", "interruption_rate", "unnecessary_rate",
    "body_appropriateness", "memory_accuracy", "interest_continuity",
    "llm_calls", "total_cost_usd", "mean_latency_ms", "privacy_violations", "directive_violations",
    "optuna_objective",
]
df_test = pd.read_csv(RESULTS_DIR / "comparison_test.csv")
display(df_test[cols])

df_abl = pd.read_csv(RESULTS_DIR / "ablations_test.csv")
base_obj = df_abl.loc[df_abl["variant"] == "full_optuna", "optuna_objective"].iloc[0]
df_abl["delta_obj"] = (df_abl["optuna_objective"] - base_obj).round(4)
display(df_abl[["variant", "delta_obj", "effective_miss_rate", "interruption_rate", "unnecessary_rate", "opinion_overall", "memory_accuracy", "interest_continuity", "llm_calls", "total_cost_usd"]])

for fig_name in ["fig1_model_comparison.png", "fig2_ablation_delta.png", "fig3_optuna_sensitivity.png", "fig4_timeline_trace.png"]:
    p = RESULTS_DIR / "figures" / fig_name
    if p.exists():
        plt.figure(figsize=(11, 4.6))
        plt.imshow(Image.open(p))
        plt.axis("off")
        plt.tight_layout()
        plt.show()"""
        ),
        nbf.v4.new_markdown_cell(
            """## 7. 録画映像のインポート（任意・外部送信許可済み素材のみ）

ご自身で録画した許可済み動画（`.mp4` 等）＋字幕（`.srt`）を 1 fps 前後でサンプリングし、端末内 dHash のみを抽出して `ObservationTick` 配列へ変換するヘルパーです（デフォルトでは無効）。"""
        ),
        nbf.v4.new_code_cell(
            """def ingest_permitted_frames(frame_paths, *, session_id="custom_01", activity="動画", work="カスタム動画", external_transmission_allowed=False):
    '''Convert locally extracted keyframes into ObservationTicks. Defaults to external_transmission_allowed=False.'''
    from engawa_research.simulator import compute_image_dhash
    from engawa_research.types import ObservationTick, VideoFrameMeta
    out = []
    for idx, fp in enumerate(sorted(frame_paths)):
        dhash, bright = compute_image_dhash(fp)
        out.append(ObservationTick(
            tick_id=f"{session_id}_{idx:04d}",
            session_id=session_id,
            day=0,
            t_sec=float(idx * 5.0),
            local_hour=20,
            app="custom.video",
            activity=activity,
            work=work,
            frame=VideoFrameMeta(frame_hash=dhash, frame_path=str(fp), brightness=bright),
            external_transmission_allowed=external_transmission_allowed,
        ))
    return out

# 動作確認（sample_frames を外部送信禁止フラグのまま変換）
demo_ticks = ingest_permitted_frames(list((DATASET_DIR / "sample_frames").glob("test_*.png")), external_transmission_allowed=False)
print(f"Converted {len(demo_ticks)} keyframes. Sample dHash={demo_ticks[0].frame.frame_hash}")"""
        ),
        nbf.v4.new_markdown_cell(
            """## 8. 人間評価（ブラインド A/B 比較 & 5 段階ルーブリック）

モデル名（`baseline_engawa_calm` / `baseline_engawa_lively` / `autonomous_optuna`）をランダムに隠した `human_eval_blinded_pack.csv` を用意しています。下のウィジェットまたは CSV で採点し、`human_eval_answer_key.json` で自動開票（勝率・平均スコア・2 名評価時の Cohen's κ）できます。"""
        ),
        nbf.v4.new_code_cell(
            """import json
from engawa_research.human_eval import RUBRIC_CRITERIA, unblind_and_summarize

pack = json.loads((RESULTS_DIR / "human_eval_blinded_pack.json").read_text(encoding="utf-8"))
answer_key = json.loads((RESULTS_DIR / "human_eval_answer_key.json").read_text(encoding="utf-8"))
print(f"Blinded items ready: {len(pack['items'])}")
print("Rubric:")
for k, label in RUBRIC_CRITERIA:
    print(f"  - {k}: {label}")

# 最初の 1 件をプレビュー
first = pack["items"][0]
print(f"\\n--- {first['item_id']} ({first['work']} / {first['activity']}) ---")
print("[System A]\\n" + first["transcript_A"])
print("\\n[System B]\\n" + first["transcript_B"])

# CSV に採点結果を記入して `results/human_eval_completed.csv` に保存すると以下で開票できます
completed_csv = RESULTS_DIR / "human_eval_completed.csv"
if completed_csv.exists():
    rows = pd.read_csv(completed_csv).fillna("").to_dict(orient="records")
    print("\\n=== Unblinded Human Evaluation Summary ===")
    print(json.dumps(unblind_and_summarize(rows, answer_key), ensure_ascii=False, indent=2))
else:
    print(f"\\n未採点です。{RESULTS_DIR / 'human_eval_blinded_pack.csv'} を採点して {completed_csv.name} として保存後に再実行してください。")"""
        ),
        nbf.v4.new_markdown_cell("## 9. 成果物アーカイブ出力（Colab ダウンロード用）"),
        nbf.v4.new_code_cell(
            """archive_path = shutil.make_archive(str(RESEARCH_ROOT / "engawa_research_results"), "zip", str(RESULTS_DIR))
print("Created archive:", archive_path)
if IN_COLAB:
    from google.colab import files
    # ダウンロードしたい場合は下のコメントを外してください
    # files.download(archive_path)"""
        ),
    ]

    nb["cells"] = cells
    nbf.validate(nb)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("w", encoding="utf-8") as fh:
        nbf.write(nb, fh)
    print(f"Validated and wrote notebook: {out_path} ({len(cells)} cells)")


if __name__ == "__main__":
    build_notebook(Path(__file__).resolve().parent / "engawa_autonomous_engine_colab.ipynb")
