"""Self-contained HTML/SVG visualization for WorldModelEngine snapshots (stdlib only, no CDN/JS deps)."""
from __future__ import annotations

import html
import json
import math
from typing import Any

TYPE_COLORS = {
    "person": "#e07a5f", "object": "#4c956c", "place": "#3d7ea6", "organization": "#8e6bbf",
    "event": "#9aa0a6", "concept": "#c9a227", "entity": "#9c8f7a",
}
REL_COLORS = {
    "located_at": "#3d7ea6", "owns": "#4c956c", "moves_to": "#3d7ea6", "member_of": "#8e6bbf",
    "cooperates_with": "#3a9d5d", "conflicts_with": "#d1495b", "talks_to": "#e0a458", "near": "#d4a373",
    "state_change": "#9c8f7a", "causal_candidate": "#c1121f", "indirect_causal_candidate": "#e07a5f",
    "before": "#bbbbbb", "agent": "#a8a8a8", "patient": "#8f8f8f", "confounded_by": "#d1495b",
}
STATUS_COLORS = {
    "confirmed_fact": "#2d6a4f", "observed": "#40916c", "inferred": "#3a86ff", "predicted": "#8338ec",
    "unresolved": "#b08968", "misrecognition": "#d00000", "retracted": "#6c757d",
}
STATUS_JA = {"confirmed_fact": "確定事実", "observed": "観測", "inferred": "推測", "predicted": "予測",
             "unresolved": "未解決", "misrecognition": "誤認", "retracted": "撤回"}


def esc(x: Any) -> str:
    return html.escape(str(x), quote=True)


def _clamp(x: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, x))


def _rel_class(rtype: str) -> str:
    if rtype in ("causal_candidate", "indirect_causal_candidate", "confounded_by"):
        return "causal"
    if rtype in ("before", "agent", "patient"):
        return "eventrel"
    return "state"


def _timeline_svg(snap: dict[str, Any], width: int = 1180, height: int = 200) -> str:
    events = snap.get("events", [])
    now = max(1, int(snap.get("now_ms", 1)))
    max_t = max([now] + [int(e.get("available_ms", 0)) for e in events])
    pad_l, pad_r, pad_t, pad_b = 50, 30, 24, 36
    w, h = width - pad_l - pad_r, height - pad_t - pad_b
    key_types = {"foreshadow_hint": "#8338ec", "payoff": "#c1121f", "issue": "#b08968", "resolution": "#2d6a4f",
                 "prediction": "#3a86ff", "prediction_revision": "#3a86ff", "causal_goal": "#e07a5f",
                 "causal_claim": "#e07a5f", "causal_evidence": "#e07a5f", "retraction": "#6c757d", "confirmation": "#40916c"}
    parts = [f'<svg viewBox="0 0 {width} {height}" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="event timeline" class="svg">']
    parts.append(f'<rect x="0" y="0" width="{width}" height="{height}" fill="#fffdf8"/>')
    parts.append(f'<line x1="{pad_l}" y1="{pad_t + h + 8}" x2="{pad_l + w}" y2="{pad_t + h + 8}" stroke="#d9d2c5" stroke-width="1"/>')
    for frac in (0.0, 0.25, 0.5, 0.75, 1.0):
        x = pad_l + w * frac
        parts.append(f'<line x1="{x:.1f}" y1="{pad_t + h + 4}" x2="{x:.1f}" y2="{pad_t + h + 12}" stroke="#9a9385"/>')
        parts.append(f'<text x="{x:.1f}" y="{pad_t + h + 28}" font-size="11" text-anchor="middle" fill="#6b6457">{int(max_t * frac / 1000)}s</text>')
    for i, e in enumerate(events):
        t = int(e.get("available_ms", 0))
        x = pad_l + w * _clamp(t / max_t)
        et = e.get("event_type", "other")
        col = key_types.get(et, "#b8b2a6")
        y = pad_t + 16 + (i * 37 % max(1, h - 30))
        r = 5 if et in key_types else 3
        tip = f"{e.get('event_id')} | {et} | media={e.get('media_ms')} avail={e.get('available_ms')} | {e.get('text', '')[:120]}"
        parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" fill="{col}" fill-opacity="0.82" stroke="#fff" stroke-width="0.8"><title>{esc(tip)}</title></circle>')
    xnow = pad_l + w * _clamp(int(snap.get("now_ms", 0)) / max_t)
    parts.append(f'<line x1="{xnow:.1f}" y1="{pad_t - 8}" x2="{xnow:.1f}" y2="{pad_t + h + 8}" stroke="#c1121f" stroke-width="2" stroke-dasharray="5 4"/>')
    parts.append(f'<text x="{xnow - 6:.1f}" y="{pad_t - 10}" font-size="11" text-anchor="end" fill="#c1121f">now={snap.get("now_ms")}ms</text>')
    parts.append(f'<text x="{pad_l}" y="{pad_t - 10}" font-size="11" fill="#6b6457">events visible at now={len(events)} (key types coloured, hover for details)</text>')
    parts.append("</svg>")
    return "".join(parts)


def _scene_svg(snap: dict[str, Any], width: int = 1180, height: int = 560) -> tuple[str, dict[str, int]]:
    scene = snap.get("scene_graph", {})
    nodes = {n["id"]: n for n in scene.get("nodes", [])}
    rels = scene.get("relations", [])
    causal_edges = snap.get("causal", {}).get("edges", [])
    causal_event_nodes = set()
    for e in causal_edges:
        for k in ("cause_id", "effect_id"):
            if str(e.get(k, "")).startswith("event:"):
                causal_event_nodes.add(str(e[k]))
    # choose visible nodes: all non-event nodes + events involved in causal edges (limit 14 most recent)
    non_event = [n for n in nodes.values() if n["type"] != "event"]
    ev_nodes = [n for n in nodes.values() if n["type"] == "event"]
    ev_nodes.sort(key=lambda n: (-n.get("last_event_ms", 0), n["id"]))
    chosen = non_event + [n for n in ev_nodes if n["id"] in causal_event_nodes][:10] + [n for n in ev_nodes if n["id"] not in causal_event_nodes][:6]
    cid = {n["id"] for n in chosen}
    # filter relations
    rels = [r for r in rels if r["src"] in cid and r["dst"] in cid]
    seen = set(); fre = []
    for r in rels:
        k = (r["type"], r["src"], r["dst"])
        if k not in seen:
            seen.add(k); fre.append(r)
    rels = fre[:160]
    # layout: group by type columns, circular within column
    groups: dict[str, list[dict[str, Any]]] = {}
    for n in chosen:
        groups.setdefault(n["type"], []).append(n)
    order = ["person", "place", "object", "organization", "concept", "entity", "event"]
    cols = [g for g in order if g in groups]
    pos: dict[str, tuple[float, float]] = {}
    margin_l, margin_r, margin_t, margin_b = 30, 30, 30, 30
    col_w = (width - margin_l - margin_r) / max(1, len(cols))
    for ci, g in enumerate(cols):
        arr = sorted(groups[g], key=lambda n: (-n.get("mention_count", 0), n["name"]))
        k = len(arr)
        cx = margin_l + col_w * (ci + 0.5)
        for i, n in enumerate(arr):
            if k == 1:
                cy = height / 2
            else:
                rad = min(col_w * 0.36, (height - margin_t - margin_b) * 0.42)
                ang = 2 * math.pi * i / k - math.pi / 2
                cx_i = cx + rad * math.cos(ang) * 0.9
                cy = height / 2 + rad * math.sin(ang)
                pos[n["id"]] = (cx_i, cy)
                continue
            pos[n["id"]] = (cx, cy)
    parts = [f'<svg viewBox="0 0 {width} {height}" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="dynamic scene graph" class="svg" id="scene-svg">']
    parts.append(f'<rect x="0" y="0" width="{width}" height="{height}" fill="#fffdf8"/>')
    for ci, g in enumerate(cols):
        x = margin_l + col_w * ci + 6
        parts.append(f'<text x="{x:.1f}" y="18" font-size="12" font-weight="600" fill="#5f584c">{esc(g)} ({len(groups[g])})</text>')
    for r in rels:
        x1, y1 = pos[r["src"]]; x2, y2 = pos[r["dst"]]
        col = REL_COLORS.get(r["type"], "#999999")
        cls = _rel_class(r["type"])
        dash = ' stroke-dasharray="5 4"' if cls == "causal" or r.get("status") in ("candidate", "refuted") else ""
        wdt = 2.2 if cls == "causal" else 1.2
        op = _clamp(0.35 + 0.55 * float(r.get("confidence", 0.5)), 0.3, 0.95)
        tip = f"{r['type']} ({r.get('label_ja', '')}) {r['src']} -> {r['dst']} | status={r.get('status')} conf={r.get('confidence')} | {r.get('evidence_event_ids', [])[:4]}"
        # curve for readability
        mx, my = (x1 + x2) / 2, (y1 + y2) / 2 - 18
        parts.append(f'<path d="M{x1:.1f},{y1:.1f} Q{mx:.1f},{my:.1f} {x2:.1f},{y2:.1f}" fill="none" stroke="{col}" stroke-width="{wdt}" stroke-opacity="{op:.2f}" class="rel rel-{cls}" data-type="{esc(r["type"])}"{dash}><title>{esc(tip)}</title></path>')
    for n in chosen:
        x, y = pos[n["id"]]
        col = TYPE_COLORS.get(n["type"], "#999999")
        rad = 6 + min(10, math.log1p(n.get("mention_count", 1)) * 2.2)
        tip = f"{n['id']} | mentions={n.get('mention_count')} | evidence={n.get('evidence_event_ids', [])[:5]}"
        parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{rad:.1f}" fill="{col}" stroke="#fff" stroke-width="1.5"><title>{esc(tip)}</title></circle>')
        label = n["name"] if len(n["name"]) <= 12 else n["name"][:11] + "…"
        parts.append(f'<text x="{x:.1f}" y="{y + rad + 12:.1f}" font-size="10.5" text-anchor="middle" fill="#3b352c">{esc(label)}</text>')
    parts.append("</svg>")
    counts: dict[str, int] = {}
    for r in rels:
        counts[r["type"]] = counts.get(r["type"], 0) + 1
    return "".join(parts), counts


def _bar(label: str, value: float, *, color: str = "#40916c", width: int = 180, text: str | None = None) -> str:
    w = max(0.0, min(1.0, value)) * width
    return (f'<div class="bar-row"><span class="bar-label">{esc(label)}</span>'
            f'<span class="bar"><span class="bar-fill" style="width:{w:.1f}px;background:{color}"></span></span>'
            f'<span class="bar-val">{esc(text if text is not None else f"{value:.2f}")}</span></div>')


def _reliability_svg(pairs: list[dict[str, Any]], title: str, width: int = 300, height: int = 220) -> str:
    pad = 36
    w, h = width - pad - 14, height - pad - 28
    parts = [f'<svg viewBox="0 0 {width} {height}" xmlns="http://www.w3.org/2000/svg" class="svg small">']
    parts.append(f'<rect x="0" y="0" width="{width}" height="{height}" fill="#fffdf8"/>')
    parts.append(f'<text x="{pad}" y="16" font-size="12" font-weight="600" fill="#3b352c">{esc(title)}</text>')
    parts.append(f'<line x1="{pad}" y1="{pad + h}" x2="{pad + w}" y2="{pad + h}" stroke="#bbb"/>')
    parts.append(f'<line x1="{pad}" y1="{pad}" x2="{pad}" y2="{pad + h}" stroke="#bbb"/>')
    parts.append(f'<line x1="{pad}" y1="{pad + h}" x2="{pad + w}" y2="{pad}" stroke="#ccc" stroke-dasharray="4 4"/>')
    pts = []
    for b in pairs:
        if b.get("count", 0) > 0:
            x = pad + w * b["mean_conf"]; y = pad + h * (1 - b["accuracy"])
            pts.append((x, y, b))
    if len(pts) > 1:
        parts.append('<polyline points="' + " ".join(f"{x:.1f},{y:.1f}" for x, y, _ in pts) + '" fill="none" stroke="#3d7ea6" stroke-width="2"/>')
    for x, y, b in pts:
        rr = 3 + min(6, math.sqrt(b["count"]))
        parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{rr:.1f}" fill="#3d7ea6" fill-opacity="0.75"><title>conf={b["mean_conf"]:.2f} acc={b["accuracy"]:.2f} n={b["count"]}</title></circle>')
    parts.append(f'<text x="{pad + w / 2}" y="{height - 6}" font-size="10" text-anchor="middle" fill="#6b6457">confidence → empirical accuracy</text>')
    parts.append("</svg>")
    return "".join(parts)


def render_html(snap: dict[str, Any], *, title: str = "Engawa Dynamic World Snapshot", metrics: dict[str, Any] | None = None,
                calibration: dict[str, Any] | None = None) -> str:
    now = snap.get("now_ms", 0)
    events = snap.get("events", [])
    scene = snap.get("scene_graph", {})
    scene_svg, rel_counts = _scene_svg(snap)
    timeline_svg = _timeline_svg(snap)
    beliefs = snap.get("beliefs", {}).get("beliefs", {})
    revisions = snap.get("beliefs", {}).get("revisions", [])
    contradictions = snap.get("beliefs", {}).get("contradictions", [])
    causal = snap.get("causal", {})
    predictions = snap.get("predictions", {})
    foresight = snap.get("foresight", {})
    delib = snap.get("deliberation", [])
    # ---- belief cards ----
    belief_cards = []
    for var, b in sorted(beliefs.items()):
        if not b.get("evidence_ids"):
            continue
        st = b.get("status", "unresolved")
        hyps = "".join(f'<span class="chip">{esc(k)}: {v:.2f}</span>' for k, v in b.get("hypotheses", [])[:4] if k != "__unknown__")
        dup = b.get("duplicate_evidence_ids", [])
        belief_cards.append(
            f'<div class="card belief"><div class="card-head"><span class="var">{esc(var)}</span>'
            f'<span class="badge" style="background:{STATUS_COLORS.get(st, "#888")}">{esc(STATUS_JA.get(st, st))}</span></div>'
            f'<div class="value">{esc(b.get("value") if b.get("value") is not None else "（保留: " + str(b.get("reason", "")) + "）")}</div>'
            f'{_bar("confidence", float(b.get("confidence", 0.0)), color=STATUS_COLORS.get(st, "#888"))}'
            f'<div class="hyps">{hyps}</div>'
            f'<div class="meta">evidence={len(b.get("evidence_ids", []))} / independent={b.get("root_count", 0)} / duplicate={len(dup)}'
            f'{" / contested" if b.get("contested") else ""}</div></div>')
    # ---- causal table ----
    causal_rows = []
    for e in causal.get("edges", []):
        if e.get("status") == "unknown" and e.get("posterior", 0) < 0.1:
            continue
        interp = "主張なし（保留）"
        if e.get("status") in ("supported", "stated_goal") and e.get("posterior", 0) >= 0.72:
            interp = "因果候補として支持（確定事実ではない）"
        elif e.get("status") == "candidate":
            interp = "候補のみ（保留）"
        elif e.get("status") == "refuted":
            interp = "反証"
        causal_rows.append(
            f'<tr><td>{esc(e.get("cause_label"))}</td><td>→</td><td>{esc(e.get("effect_label"))}</td>'
            f'<td><span class="badge" style="background:{"#c1121f" if e.get("status") == "supported" else "#b08968" if e.get("status") == "candidate" else "#6c757d" if e.get("status") == "refuted" else "#40916c"}">{esc(e.get("status"))}</span></td>'
            f'<td>{_bar("", e.get("posterior", 0), color="#c1121f", width=100)}</td>'
            f'<td>{esc(interp)}</td><td>{esc(", ".join(e.get("confounded_by", [])))}</td>'
            f'<td>必要:{esc(e.get("necessary"))} / 十分:{esc(e.get("sufficient"))}</td><td class="mono">{esc(len(e.get("independent_evidence_ids", [])))}</td></tr>')
    # ---- forecasts / predictions ----
    fc_rows = []
    for pid, f in sorted(predictions.get("forecasts", {}).items()):
        fc_rows.append(f'<tr><td class="mono">{esc(pid)}</td><td>{esc(f.get("proposition"))}</td><td>{_bar("", f.get("probability", 0), color="#3a86ff", width=120)}</td>'
                       f'<td>{esc(f.get("revision_count"))}</td><td>{esc(len(f.get("independent_evidence_ids", [])))}</td><td>{esc(len(f.get("duplicate_evidence_ids", [])))}</td>'
                       f'<td>{"解決: " + str(f.get("actual")) if f.get("resolved") else "未解決"}</td></tr>')
    pred_rows = []
    for p in sorted(predictions.get("predictions", []), key=lambda x: (x.get("created_ms", 0), x.get("prediction_id", ""))):
        pred_rows.append(f'<tr><td class="mono">{esc(p.get("prediction_id"))}</td><td>{esc(p.get("predictor"))}</td><td>{esc(p.get("proposition"))}</td>'
                         f'<td>{p.get("probability", 0):.2f}</td><td>{esc(p.get("status"))}</td><td>{esc(p.get("actual"))}</td>'
                         f'<td>{"" if p.get("brier") is None else format(p.get("brier"), ".3f")}</td><td class="mono">{esc(p.get("supersedes") or "")}</td></tr>')
    err_rows = "".join(f'<li>{esc(m.get("predictor"))}: 「{esc(m.get("proposition"))}」 p={m.get("probability"):.2f} → {"当たり" if m.get("correct_direction") else "外れ"} (Brier {m.get("brier"):.3f})</li>'
                       for m in predictions.get("error_memory", []))
    # ---- foresight ----
    q_rows = []
    for q in foresight.get("questions", []):
        q_rows.append(f'<tr><td>{esc(q.get("kind"))}</td><td>{esc(q.get("text"))}</td><td>{esc(q.get("status"))}</td><td>{esc(q.get("resolution_text") or "")}</td><td>{esc(q.get("opened_ms"))}</td><td>{esc(q.get("resolved_ms") or "")}</td></tr>')
    # ---- deliberation ----
    delib_cards = []
    for c in delib:
        delib_cards.append(
            f'<div class="card delib"><div class="card-head"><span class="badge" style="background:#8e6bbf">{esc(c.get("type"))}</span>'
            f'<span class="mono small">{esc(c.get("target_key"))}</span></div>'
            f'<p class="speech">💬 {esc((c.get("conversation") or {}).get("text"))}</p>'
            f'<p class="nonverbal">🎭 {esc((c.get("nonverbal") or {}).get("type"))} (intensity {esc((c.get("nonverbal") or {}).get("intensity"))})</p>'
            f'<p class="memory">🗂 {esc((c.get("memory") or {}).get("summary"))} <span class="chip">importance {(c.get("memory") or {}).get("importance")}</span></p>'
            f'<div class="meta">evidence={esc(c.get("evidence_ids"))} / spoiler_safe={esc(c.get("spoiler_safe"))} / requires_confirmation={esc(c.get("requires_confirmation"))}</div></div>')
    # ---- revisions & contradictions ----
    rev_rows = "".join(f'<tr><td>{esc(r.get("at_ms"))}</td><td class="mono">{esc(r.get("variable"))}</td><td>{esc(r.get("prev_value"))} → {esc(r.get("new_value"))}</td><td>{esc(r.get("prev_status"))} → {esc(r.get("new_status"))}</td><td>{esc(r.get("revision_kind"))}</td><td class="mono">{esc(r.get("cause_event_id"))}</td></tr>' for r in revisions[-25:])
    ctr_rows = "".join(f'<tr><td>{esc(c.get("detected_ms"))}</td><td class="mono">{esc(c.get("variable"))}</td><td>{esc(c.get("existing_value"))} vs {esc(c.get("new_value"))}</td><td>{esc(c.get("resolution"))}</td><td class="mono">{esc(c.get("new_evidence_id"))}</td></tr>' for c in contradictions)
    # ---- metrics / calibration ----
    metrics_html = ""
    if calibration:
        state_rel = calibration.get("state_reliability", [])
        pred_rel = calibration.get("prediction_reliability", [])
        metrics_html = (
            '<section><h2>Calibration</h2><div class="row">'
            + _reliability_svg(state_rel, f"State confidence (ECE {calibration.get('state_ece', 0):.3f})")
            + _reliability_svg(pred_rel, f"Forecast probability (ECE {calibration.get('prediction_ece', 0):.3f}, Brier {calibration.get('prediction_brier', 0):.3f})")
            + '</div></section>')
    if metrics:
        rows = []
        for v, s in metrics.items():
            q = s.get("qa", {}); c = s.get("calibration", {}); f = s.get("forecast", {}); ca = s.get("causal", {}); r = s.get("retrieval", {}); co = s.get("contradiction", {}); d = s.get("deliberation", {}); fl = s.get("future_leak", {})
            rows.append(f'<tr><td><b>{esc(v)}</b></td><td>{q.get("accuracy")}</td><td>{c.get("state_ece")}</td><td>{f.get("brier")}</td><td>{c.get("prediction_ece")}</td><td>{ca.get("precision")}/{ca.get("recall")}</td><td>{r.get("recall@10")}</td><td>{co.get("detection_rate")}</td><td>{d.get("recall")}</td><td>{fl.get("leak_count")}</td></tr>')
        metrics_html += ('<section><h2>Variant comparison (synthetic test)</h2><table><thead><tr><th>variant</th><th>state acc</th><th>state ECE</th><th>Brier</th><th>pred ECE</th><th>causal P/R</th><th>foreshadow R@10</th><th>contradiction det.</th><th>delib recall</th><th>leaks</th></tr></thead><tbody>'
                         + "".join(rows) + "</tbody></table></section>")
    legend = "".join(f'<span class="legend-item"><span class="dot" style="background:{REL_COLORS.get(k, "#999")}"></span>{esc(k)}</span>' for k in sorted(rel_counts))
    nonverb_types = sorted({c.get("nonverbal", {}).get("type", "") for c in delib})
    html_doc = f"""<!DOCTYPE html>
<html lang="ja"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>{esc(title)}</title>
<style>
:root {{ --bg:#f7f2e8; --card:#fffdf8; --ink:#2f2a22; --muted:#6b6457; --line:#e3dccd; --accent:#8a4f2b; }}
* {{ box-sizing:border-box; }}
body {{ margin:0; font-family:"Yu Gothic UI","Meiryo","Noto Sans JP",system-ui,sans-serif; background:var(--bg); color:var(--ink); line-height:1.5; }}
header {{ padding:22px 28px 14px; background:linear-gradient(120deg,#f2e4cf,#f7f2e8); border-bottom:1px solid var(--line); }}
header h1 {{ margin:0 0 4px; font-size:22px; }}
header .sub {{ color:var(--muted); font-size:13px; }}
main {{ max-width:1280px; margin:0 auto; padding:18px 22px 48px; }}
section {{ background:var(--card); border:1px solid var(--line); border-radius:12px; padding:16px 18px; margin:16px 0; box-shadow:0 1px 2px rgba(60,40,20,.04); }}
h2 {{ margin:0 0 10px; font-size:17px; color:var(--accent); }}
h3 {{ font-size:14px; margin:14px 0 6px; }}
.svg {{ width:100%; height:auto; border-radius:8px; border:1px solid var(--line); background:#fffdf8; }}
.svg.small {{ max-width:360px; width:100%; }}
.grid {{ display:grid; grid-template-columns:repeat(auto-fill,minmax(280px,1fr)); gap:10px; }}
.row {{ display:flex; flex-wrap:wrap; gap:12px; }}
.card {{ border:1px solid var(--line); border-radius:10px; padding:10px 12px; background:#fffefb; }}
.card-head {{ display:flex; justify-content:space-between; align-items:center; gap:8px; flex-wrap:wrap; }}
.var {{ font-weight:600; font-size:13px; word-break:break-all; }}
.value {{ font-size:16px; font-weight:700; margin:6px 0 2px; }}
.badge {{ color:#fff; font-size:11px; padding:2px 8px; border-radius:999px; white-space:nowrap; }}
.chip {{ display:inline-block; font-size:11px; background:#f0e9dc; border-radius:999px; padding:1px 7px; margin:2px 4px 2px 0; }}
.meta {{ color:var(--muted); font-size:11px; margin-top:6px; word-break:break-all; }}
.mono {{ font-family:Consolas,"Courier New",monospace; font-size:11px; }}
.small {{ font-size:11px; }}
.bar-row {{ display:flex; align-items:center; gap:8px; font-size:12px; margin:3px 0; }}
.bar-label {{ width:72px; color:var(--muted); white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }}
.bar {{ display:inline-block; height:9px; background:#eee6d8; border-radius:6px; overflow:hidden; width:180px; flex:none; }}
.bar-fill {{ display:block; height:100%; }}
.bar-val {{ font-variant-numeric:tabular-nums; color:var(--muted); }}
table {{ width:100%; border-collapse:collapse; font-size:12px; }}
th,td {{ text-align:left; padding:5px 7px; border-bottom:1px solid var(--line); vertical-align:top; }}
th {{ background:#f7f0e3; position:sticky; top:0; }}
.table-wrap {{ overflow-x:auto; max-height:420px; overflow-y:auto; border:1px solid var(--line); border-radius:8px; }}
.legend {{ display:flex; flex-wrap:wrap; gap:8px; margin:8px 0 0; font-size:11px; color:var(--muted); }}
.legend-item {{ display:inline-flex; align-items:center; gap:4px; }}
.dot {{ width:10px; height:10px; border-radius:50%; display:inline-block; }}
.controls {{ display:flex; gap:14px; flex-wrap:wrap; font-size:12px; margin:6px 0; color:var(--muted); }}
.speech {{ margin:6px 0 3px; font-size:13.5px; }}
.nonverbal,.memory {{ margin:2px 0; font-size:12px; color:#4e463b; }}
.note {{ font-size:12px; color:var(--muted); }}
</style></head>
<body>
<header><h1>{esc(title)}</h1><div class="sub">variant=<b>{esc(snap.get("variant"))}</b> ・ now_ms=<b>{esc(now)}</b> ・ visible events=<b>{len(events)}</b> ・ nodes=<b>{len(scene.get("nodes", []))}</b> ・ relations=<b>{len(scene.get("relations", []))}</b> ・ generated by <code>tools/visualize.py</code> (self-contained HTML/SVG, no external resources)</div></header>
<main>
<section><h2>Event timeline (availability-filtered)</h2>{timeline_svg}<p class="note">紫=伏線/予測, 赤=回収/因果, 青=予測, 緑=確認/解決, 灰=通常観測。未来イベントは一切描画されません。</p></section>
<section><h2>Dynamic scene graph</h2>
<div class="controls"><label><input type="checkbox" class="rel-toggle" data-cls="state" checked> state relations</label>
<label><input type="checkbox" class="rel-toggle" data-cls="causal" checked> causal candidates</label>
<label><input type="checkbox" class="rel-toggle" data-cls="eventrel" checked> event relations (before/agent/patient)</label></div>
{scene_svg}
<div class="legend">{legend}</div>
<p class="note">State relations are derived from current belief episodes (<code>located_at / owns / moves_to / member_of / cooperates_with / conflicts_with / talks_to</code>); causal edges are candidates unless explicitly marked supported/stated_goal and never confirmed facts. Hover any node/edge for validity, evidence ids and confidence.</p></section>
<section><h2>Beliefs (current at now)</h2><div class="grid">{"".join(belief_cards) or "<p class=note>no belief evidence yet</p>"}</div></section>
<section><h2>Contradictions &amp; belief revisions</h2><div class="table-wrap"><table><thead><tr><th>detected</th><th>variable</th><th>existing vs new</th><th>resolution</th><th>new evidence</th></tr></thead><tbody>{ctr_rows or '<tr><td colspan="5">none</td></tr>'}</tbody></table></div>
<h3>Recent revisions ({len(revisions)} total)</h3><div class="table-wrap"><table><thead><tr><th>at_ms</th><th>variable</th><th>change</th><th>status</th><th>kind</th><th>cause</th></tr></thead><tbody>{rev_rows or '<tr><td colspan="6">none</td></tr>'}</tbody></table></div></section>
<section><h2>Causal candidates (temporal precedence is not causation)</h2><div class="table-wrap"><table><thead><tr><th>cause</th><th></th><th>effect</th><th>status</th><th>posterior</th><th>interpretation</th><th>confounded_by</th><th>conditions</th><th>roots</th></tr></thead><tbody>{"".join(causal_rows) or '<tr><td colspan="9">none</td></tr>'}</tbody></table></div></section>
<section><h2>Forecasts &amp; prediction ledger</h2>
<div class="table-wrap"><table><thead><tr><th>proposition</th><th>text</th><th>P</th><th>revisions</th><th>independent cues</th><th>duplicates dropped</th><th>outcome</th></tr></thead><tbody>{"".join(fc_rows) or '<tr><td colspan="7">none</td></tr>'}</tbody></table></div>
<h3>Stated predictions / revisions / hits &amp; misses</h3><div class="table-wrap"><table><thead><tr><th>id</th><th>predictor</th><th>proposition</th><th>p</th><th>status</th><th>actual</th><th>Brier</th><th>supersedes</th></tr></thead><tbody>{"".join(pred_rows) or '<tr><td colspan="8">none</td></tr>'}</tbody></table></div>
{("<h3>Error memory</h3><ul>" + err_rows + "</ul>") if err_rows else ""}</section>
<section><h2>Foreshadowing / open questions</h2><div class="table-wrap"><table><thead><tr><th>kind</th><th>question</th><th>status</th><th>resolution</th><th>opened</th><th>resolved</th></tr></thead><tbody>{"".join(q_rows) or '<tr><td colspan="6">none</td></tr>'}</tbody></table></div></section>
<section><h2>Spontaneous deliberation candidates <span class="note">({len(delib)} candidates; conversation / non-verbal / long-term memory channels; types: {esc(", ".join(nonverb_types))})</span></h2><div class="grid">{"".join(delib_cards) or "<p class=note>none at this time</p>"}</div></section>
{metrics_html}
</main>
<script>
document.querySelectorAll('.rel-toggle').forEach(function(cb){{
  cb.addEventListener('change', function(){{
    var cls = cb.getAttribute('data-cls');
    document.querySelectorAll('#scene-svg .rel-' + cls).forEach(function(el){{ el.style.display = cb.checked ? '' : 'none'; }});
  }});
}});
</script>
</body></html>
"""
    return html_doc
