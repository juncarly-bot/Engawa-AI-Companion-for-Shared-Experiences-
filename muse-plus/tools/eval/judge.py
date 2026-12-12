#!/usr/bin/env python3
"""Blind pairwise judgement of remarks (tools/eval turns JSON) with an OpenAI-compatible model.

For each scenario, the remarks of two configurations are shown as A and B in random order and rated
1-5 on 面白さ, 感情の豊かさ, 独自の意見, 過去との整合性, 意外性, 単調さの少なさ.
  JUDGE_URL=... JUDGE_MODEL=... JUDGE_KEY=... judge.py turns.json calm lively-memory > judge.md
A model judge is a rough proxy for people; the remarks themselves are in the eval reports.
"""
import json
import os
import random
import sys
import time
import urllib.request

CRITERIA = ["面白さ", "感情の豊かさ", "独自の意見", "過去との整合性", "意外性", "単調さの少なさ"]


def ask(prompt):
    body = json.dumps({"model": os.environ["JUDGE_MODEL"], "temperature": 0, "max_tokens": 400,
                       "messages": [{"role": "user", "content": prompt}]}).encode()
    req = urllib.request.Request(os.environ["JUDGE_URL"].rstrip("/") + "/chat/completions", body,
                                 {"Content-Type": "application/json",
                                  "Authorization": "Bearer " + os.environ.get("JUDGE_KEY", "")})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                return json.load(r)["choices"][0]["message"]["content"]
        except Exception as error:  # rate limits and transient errors
            if attempt == 4:
                return "error: " + str(error)
            time.sleep(20 * (attempt + 1))


def transcript(turns, scenario, config):
    lines = []
    for t in turns:
        if t["scenario"] != scenario or t["config"] != config:
            continue
        said = "「%s」" % t["text"] if t["bubble"] else "（無言%s）" % ("・" + t["emotion"] if t["emotion"] else "")
        lines.append("画面: %s\n反応: %s" % (t["screen"][:80], said))
    return "\n".join(lines)


def main():
    turns = json.load(open(sys.argv[1], encoding="utf-8"))
    a_cfg, b_cfg = sys.argv[2], sys.argv[3]
    configs = {t["config"] for t in turns}
    if a_cfg not in configs or b_cfg not in configs:
        print("比較対象の構成がありません: " + ", ".join(sorted(configs)))
        return
    rng = random.Random(7)
    totals = {a_cfg: [0] * 6, b_cfg: [0] * 6}
    n = 0
    print("| シナリオ | 構成 | " + " | ".join(CRITERIA) + " |\n|---|---|" + "---:|" * 6)
    for scenario in sorted({t["scenario"] for t in turns}):
        pair = [a_cfg, b_cfg]
        rng.shuffle(pair)
        prompt = ("あなたは視聴体験の評価者です。同じ画面の流れに対する2人のAIコンパニオン（A と B）の反応を比べ、"
                  "それぞれ1〜5点で採点してください。基準: " + "、".join(CRITERIA) +
                  "。過去との整合性は、以前の画面の内容と矛盾せず適切に結びつけているか。無言が多いだけでは単調さの少なさは高くならない。"
                  'JSONのみ {"A":[6つの整数],"B":[6つの整数],"comment":"一文"}\n\n=== A ===\n'
                  + transcript(turns, scenario, pair[0]) + "\n\n=== B ===\n" + transcript(turns, scenario, pair[1]))
        raw = ask(prompt)
        try:
            data = json.loads(raw[raw.index("{"):raw.rindex("}") + 1])
            scores = {pair[0]: data["A"], pair[1]: data["B"]}
        except Exception:
            print("| %s | 解析失敗 | %s |" % (scenario, raw[:80].replace("\n", " ")))
            continue
        n += 1
        for cfg in (a_cfg, b_cfg):
            totals[cfg] = [x + y for x, y in zip(totals[cfg], scores[cfg])]
            print("| %s | %s | %s |" % (scenario, cfg, " | ".join(str(v) for v in scores[cfg])))
        print("|  | 講評 | %s |" % data.get("comment", "").replace("|", "/"))
    for cfg in (a_cfg, b_cfg):
        if n:
            print("| 平均 | %s | %s |" % (cfg, " | ".join("%.1f" % (v / n) for v in totals[cfg])))


main()
