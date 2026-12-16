"""Section 8: Interactive Colab Chronological Viewer & Blinded Human Evaluation Dashboard.

Displays every required per-tick field for human evaluation:
  1. User utterance
  2. On-screen event
  3. Engawa internal state summary
  4. Formed topic candidates (and multi-candidate non-verbal expression candidates)
  5. Actual utterance
  6. Reason for silence / non-speech decision
  7. Selected animation (from 53-animation catalog)
  8. Recalled past memories
  9. Model used (hidden behind randomized Blind IDs A/B/C/D/E/F in Blind mode!)
 10. Real measured API cost (USD) and response latency (ms)
"""
from __future__ import annotations

import csv
import hashlib
import html
import json
import random
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

RES_ROOT = Path(__file__).resolve().parents[2]
P7_DIR = RES_ROOT / "results" / "phase7"
RATINGS_CSV = P7_DIR / "human_blind_ratings.csv"
DRIVE_RATINGS_CSV = Path("/content/drive/MyDrive/engawa_research_backup/live_checkpoints/phase7/human_blind_ratings.csv")

AVAILABLE_SPLITS = [
    ("showcase_fixed", "Showcase (19 scenes: film/game/study/reunion/injection)"),
    ("short_test", "Short Test (71 ticks)"),
    ("val_3week", "3-Week Shared Life (174 ticks)"),
    ("test_90day", "90-Day Shared Life (574 ticks)"),
]


def _blind_mapping(models: list[str], seed_key: str) -> dict[str, str]:
    """Deterministic per-(split, tick) blind labels Model A..F so order doesn't leak identity."""
    h = int(hashlib.sha256(seed_key.encode("utf-8")).hexdigest()[:8], 16)
    rng = random.Random(h)
    shuffled = list(models)
    rng.shuffle(shuffled)
    letters = ["Model A", "Model B", "Model C", "Model D", "Model E", "Model F", "Model G"]
    return {m: letters[i] for i, m in enumerate(shuffled)}


def _esc(val: Any) -> str:
    return html.escape(str(val if val is not None else ""))


def render_tick_html(
    split_name: str,
    timelines: dict[str, list[dict[str, Any]]],
    tick_idx: int,
    blind_mode: bool = True,
) -> tuple[str, dict[str, str]]:
    """Render side-by-side HTML cards for one chronological tick across all models."""
    models = list(timelines.keys())
    if not models:
        return "<p>No timelines found.</p>", {}
    ref = timelines[models[0]][tick_idx]
    bmap = _blind_mapping(models, f"{split_name}:{tick_idx}")

    # In blind mode, display in alphabetical order of Blind ID (Model A -> Model F)
    if blind_mode:
        ordered_models = sorted(models, key=lambda m: bmap[m])
    else:
        ordered_models = models

    header_html = f"""
    <div style="border:2px solid #2b4c7e; border-radius:10px; padding:12px 16px; margin-bottom:12px; background:#f4f7fb; font-family:sans-serif;">
      <div style="font-size:15px; font-weight:700; color:#1c355e;">
        [{_esc(split_name)}] Tick #{tick_idx} / {len(timelines[models[0]]) - 1}
        &nbsp;|&nbsp; ID: <code>{_esc(ref.get('tick_id'))}</code>
        &nbsp;|&nbsp; Day {_esc(ref.get('day'))} {_esc(ref.get('time_str', ''))}
        &nbsp;|&nbsp; Activity: <b>{_esc(ref.get('activity'))}</b>
        &nbsp;|&nbsp; Mode: <span style="color:{'#b02a37' if blind_mode else '#198754'};">{'BLIND (Model Names Hidden)' if blind_mode else 'UNBLIND (Revealed)'}</span>
      </div>
      <div style="margin-top:8px; font-size:13.5px; line-height:1.5;">
        <div><b>画面上の出来事 (Screen Event):</b> {_esc(ref.get('screen_event') or '(画面変化なし)')}</div>
        <div><b>ユーザーの発言 (User Utterance):</b> <span style="color:#0b5ed7;">{_esc(ref.get('user_text') or '(発話なし / 黙って視聴・作業中)')}</span></div>
      </div>
    </div>
    """

    cards = []
    for m in ordered_models:
        row = timelines[m][tick_idx]
        title = bmap[m] if blind_mode else f"{m} ({bmap[m]})"
        act = str(row.get("action", "SILENCE"))
        badge_bg = {
            "SPEAK": "#198754",
            "SHORT_REACTION": "#0dcaf0",
            "BODY_GESTURE": "#6f42c1",
            "SILENCE": "#6c757d",
        }.get(act, "#495057")

        speech = row.get("actual_speech") or ""
        silent_reason = row.get("silent_reason") or "-"
        anim = row.get("animation_id") or "idle_alive"
        state_sum = row.get("internal_state_summary") or "-"
        topics = row.get("topic_candidates") or []
        exprs = row.get("expression_candidates") or []
        mems = row.get("recalled_memories") or []
        cost = float(row.get("api_cost_usd", 0.0) or 0.0)
        lat = float(row.get("latency_ms", 0.0) or 0.0)
        model_used_str = "(Hidden in Blind Mode)" if blind_mode else _esc(row.get("model_used") or m)

        topics_html = (
            "<ul style='margin:2px 0 4px 18px; padding:0;'>"
            + "".join(f"<li>{_esc(t)}</li>" for t in topics[:4])
            + "</ul>"
            if topics
            else "<span style='color:#6c757d;'>(なし)</span>"
        )
        exprs_html = (
            "<ul style='margin:2px 0 4px 18px; padding:0;'>"
            + "".join(
                f"<li><code>{_esc(e.get('kind'))}</code> → {_esc(e.get('animation_id'))} (score={e.get('score', 0):.2f}): {_esc(e.get('rationale', ''))}</li>"
                if isinstance(e, dict)
                else f"<li>{_esc(e)}</li>"
                for e in exprs[:3]
            )
            + "</ul>"
            if exprs
            else "<span style='color:#6c757d;'>(なし)</span>"
        )
        mems_html = (
            "<ul style='margin:2px 0 4px 18px; padding:0;'>"
            + "".join(f"<li>{_esc(mem)}</li>" for mem in mems[:4])
            + "</ul>"
            if mems
            else "<span style='color:#6c757d;'>(想起記憶なし)</span>"
        )

        speech_box = (
            f"<div style='background:#e9f7ef; border-left:4px solid #198754; padding:8px 10px; margin:6px 0; font-size:14px;'><b>実際の発話:</b> {_esc(speech)}</div>"
            if speech
            else f"<div style='background:#f8f9fa; border-left:4px solid #6c757d; padding:6px 10px; margin:6px 0; font-size:13px; color:#495057;'><b>発話なし（判断理由）:</b> {_esc(silent_reason)}</div>"
        )

        card = f"""
        <div style="border:1px solid #ced4da; border-radius:8px; padding:10px 12px; background:#ffffff; font-family:sans-serif; font-size:12.5px; line-height:1.45;">
          <div style="display:flex; justify-content:space-between; align-items:center; border-bottom:1px solid #e9ecef; padding-bottom:6px; margin-bottom:6px;">
            <span style="font-size:14px; font-weight:700; color:#212529;">{_esc(title)}</span>
            <span style="background:{badge_bg}; color:white; padding:2px 8px; border-radius:12px; font-size:11.5px; font-weight:600;">{_esc(act)} / anim: {_esc(anim)}</span>
          </div>
          {speech_box}
          <div><b>内部状態の要約:</b> <code>{_esc(state_sum)}</code></div>
          <div><b>形成した話題候補:</b> {topics_html}</div>
          <div><b>非言語表現候補:</b> {exprs_html}</div>
          <div><b>関連する過去の記憶:</b> {mems_html}</div>
          <div style="margin-top:6px; padding-top:5px; border-top:1px dashed #dee2e6; color:#495057; font-size:11.8px;">
            <b>使用モデル:</b> {model_used_str} &nbsp;|&nbsp;
            <b>API費用:</b> ${cost:.6f} &nbsp;|&nbsp;
            <b>応答遅延:</b> {lat:.0f} ms
          </div>
        </div>
        """
        cards.append(card)

    grid = f"""
    {header_html}
    <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(430px, 1fr)); gap:10px;">
      {''.join(cards)}
    </div>
    """
    return grid, bmap


def launch_colab_dashboard(default_split: str = "showcase_fixed") -> None:
    """Launch interactive ipywidgets blinded viewer in Colab (graceful HTML fallback outside Jupyter)."""
    from IPython.display import HTML, clear_output, display
    import ipywidgets as widgets

    loaded: dict[str, dict[str, list[dict[str, Any]]]] = {}
    valid_opts = []
    for sp, label in AVAILABLE_SPLITS:
        p = P7_DIR / f"live_timelines_{sp}.json"
        if p.exists():
            loaded[sp] = json.loads(p.read_text(encoding="utf-8"))["timelines"]
            valid_opts.append((label, sp))
    if not valid_opts:
        display(HTML("<p style='color:red;'>No Phase 7 timeline JSON files found in results/phase7/.</p>"))
        return

    init_sp = default_split if default_split in loaded else valid_opts[0][1]
    split_dd = widgets.Dropdown(options=valid_opts, value=init_sp, description="Dataset:", layout=widgets.Layout(width="430px"))
    blind_cb = widgets.Checkbox(value=True, description="Blind Mode (モデル名を隠す)", indent=False)
    filter_cb = widgets.Checkbox(value=False, description="発話・注目イベントのみ表示", indent=False)

    def _indices_for(sp: str, only_active: bool) -> list[int]:
        tl = loaded[sp]
        first = next(iter(tl.values()))
        if not only_active:
            return list(range(len(first)))
        out = []
        for i in range(len(first)):
            if any(tl[m][i].get("actual_speech") or tl[m][i].get("action") == "BODY_GESTURE" for m in tl):
                out.append(i)
        return out or [0]

    idx_list = _indices_for(init_sp, False)
    tick_slider = widgets.IntSlider(value=0, min=0, max=max(0, len(idx_list) - 1), step=1, description="Scene:", layout=widgets.Layout(width="450px"))
    prev_btn = widgets.Button(description="◀ Prev", layout=widgets.Layout(width="80px"))
    next_btn = widgets.Button(description="Next ▶", layout=widgets.Layout(width="80px"))

    # Blind Human Evaluation rating widget
    winner_dd = widgets.Dropdown(
        options=["Model A", "Model B", "Model C", "Model D", "Model E", "Model F", "Tie / None"],
        value="Model A",
        description="Best:",
        layout=widgets.Layout(width="200px"),
    )
    note_txt = widgets.Text(value="", placeholder="感想メモ（自然さ・違和感・身体表現など）", description="Memo:", layout=widgets.Layout(width="420px"))
    save_btn = widgets.Button(description="評価を記録 (Save)", button_style="primary", layout=widgets.Layout(width="160px"))
    status_lbl = widgets.HTML(value="")
    out_area = widgets.Output()
    state: dict[str, Any] = {"indices": idx_list, "bmap": {}}

    def _render(_=None) -> None:
        sp = split_dd.value
        idxs = state["indices"]
        pos = min(tick_slider.value, len(idxs) - 1)
        tick_idx = idxs[pos]
        html_str, bmap = render_tick_html(sp, loaded[sp], tick_idx, blind_mode=blind_cb.value)
        state["bmap"] = bmap
        with out_area:
            clear_output(wait=True)
            display(HTML(html_str))

    def _on_split_or_filter(_=None) -> None:
        state["indices"] = _indices_for(split_dd.value, filter_cb.value)
        tick_slider.max = max(0, len(state["indices"]) - 1)
        tick_slider.value = 0
        _render()

    def _on_prev(_):
        if tick_slider.value > 0:
            tick_slider.value -= 1

    def _on_next(_):
        if tick_slider.value < tick_slider.max:
            tick_slider.value += 1

    def _on_save(_):
        sp = split_dd.value
        tick_idx = state["indices"][tick_slider.value]
        inv = {v: k for k, v in state["bmap"].items()}
        chosen_blind = winner_dd.value
        actual_model = inv.get(chosen_blind, chosen_blind)
        row = {
            "ts_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "split": sp,
            "tick_idx": tick_idx,
            "blind_mode": blind_cb.value,
            "chosen_label": chosen_blind,
            "resolved_model": actual_model,
            "memo": note_txt.value,
        }
        RATINGS_CSV.parent.mkdir(parents=True, exist_ok=True)
        write_hdr = not RATINGS_CSV.exists()
        with RATINGS_CSV.open("a", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=list(row.keys()))
            if write_hdr:
                w.writeheader()
            w.writerow(row)
        if DRIVE_RATINGS_CSV.parent.exists():
            import shutil
            shutil.copy2(RATINGS_CSV, DRIVE_RATINGS_CSV)
        status_lbl.value = f"<span style='color:#198754;'>Saved rating for {sp} tick #{tick_idx} ({chosen_blind}) → {RATINGS_CSV.name}</span>"
        note_txt.value = ""

    split_dd.observe(_on_split_or_filter, names="value")
    filter_cb.observe(_on_split_or_filter, names="value")
    blind_cb.observe(_render, names="value")
    tick_slider.observe(_render, names="value")
    prev_btn.on_click(_on_prev)
    next_btn.on_click(_on_next)
    save_btn.on_click(_on_save)

    controls = widgets.VBox([
        widgets.HBox([split_dd, blind_cb, filter_cb]),
        widgets.HBox([prev_btn, tick_slider, next_btn]),
        widgets.HBox([winner_dd, note_txt, save_btn, status_lbl]),
    ])
    display(controls, out_area)
    _render()


def export_static_blind_html(split_name: str = "showcase_fixed", out_path: Path | None = None) -> Path:
    """Export a self-contained offline HTML report with both Blind and Unblind sections for human review."""
    p = P7_DIR / f"live_timelines_{split_name}.json"
    timelines = json.loads(p.read_text(encoding="utf-8"))["timelines"]
    n_ticks = len(next(iter(timelines.values())))
    out = out_path or (P7_DIR / f"blind_review_{split_name}.html")

    sections = []
    answer_key_rows = []
    for i in range(n_ticks):
        block, bmap = render_tick_html(split_name, timelines, i, blind_mode=True)
        sections.append(f"<section style='margin-bottom:26px;'>{block}</section>")
        inv = {v: k for k, v in bmap.items()}
        key_str = " | ".join(f"{k}: {inv[k]}" for k in sorted(inv))
        answer_key_rows.append(f"<tr><td>#{i}</td><td>{_esc(key_str)}</td></tr>")

    doc = f"""<!DOCTYPE html>
<html lang="ja">
<head>
<meta charset="utf-8"/>
<title>Engawa Phase 7 Blind Human Evaluation — {_esc(split_name)}</title>
<style>
body {{ font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif; margin: 20px auto; max-width: 1500px; background: #fafbfc; color: #212529; }}
details summary {{ cursor: pointer; font-weight: 700; padding: 10px; background: #fff3cd; border: 1px solid #ffe69c; border-radius: 6px; }}
table {{ border-collapse: collapse; width: 100%; margin-top: 10px; font-size: 12px; }}
td, th {{ border: 1px solid #dee2e6; padding: 5px 8px; text-align: left; }}
</style>
</head>
<body>
<h1>Engawa Phase 7 ブラインド人間評価資料（{_esc(split_name)} / 全{n_ticks}場面）</h1>
<p>各場面でモデル名を <b>Model A〜F</b> にランダム匿名化しています。先入観なしに発話・沈黙判断・身体表現・記憶想起を比較し、評価後にページ最下部の「モデル対応表（Unblind Key）」を開いてください。</p>
{''.join(sections)}
<hr/>
<details>
  <summary>モデル対応表（Unblind Answer Key — 評価完了後に開く）</summary>
  <table><tr><th>Tick</th><th>Blind ID → Model Mapping</th></tr>{''.join(answer_key_rows)}</table>
</details>
</body>
</html>"""
    out.write_text(doc, encoding="utf-8")
    return out

