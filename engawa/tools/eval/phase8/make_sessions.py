"""Builds tools/eval/phase8/sessions.json (deterministic, no randomness). Run once, then the output is frozen.

Each session is replayed through the integrated device pipeline (v3 engine + NarrativeMemory + Predictions) by
tools/eval/Phase8Eval.java and app/src/test/java/dev/muse/plus/Phase8EvalTest.java.

Step fields: t (seconds from the first day of the session), day, hour, app, activity, work, screen, user,
audio [[category, score, duration]], dialogue, tense, and labels:
  quiet   : Engawa should not speak on its own here (moving scene, dialogue, study)
  repeat  : the same game screen again (no new reaction or model call is wanted)
  predict : {key, about, expect, basis, confidence[, revises_key]} injected as if the model proposed it here
  probe   : {id, query, expected[], forbidden[], min} memory check after this step
Session field gold: {prediction key: hit | miss | partial | open | revised}.
"""
import json
from pathlib import Path

OUT = Path(__file__).with_name("sessions.json")


def clock(sec):
    return f"{sec // 60:02d}:{sec % 60:02d} / 24:00"


FILLER = [
    "港に霧が立ちこめている", "汽笛が遠くで鳴った", "ミナは窓辺で手紙を読んでいる", "アキラは灯台の階段を上る",
    "雨が屋根を叩いている", "カイは帳簿をめくった", "夕焼けが海を染める", "ミナ「今日は静かね」",
    "アキラ「明日は晴れるといいな」", "灯台の明かりが回り始めた", "猫が桟橋で眠っている", "市場のざわめきが聞こえる",
]


def long_viewing():
    steps, t = [], 0
    work = "灯台守の娘"
    for ep in (1, 2, 3):
        for i in range(72):
            sec = i * 20
            screen = FILLER[(i + ep * 5) % len(FILLER)] + " " + clock(sec)
            step = {"t": t, "day": 0, "hour": 20 + (t // 3600), "app": "com.example.player", "activity": "動画",
                    "work": f"{work} 第{ep}話", "screen": screen}
            if ep == 1 and i == 10:
                step["screen"] = "カイがアキラに封筒を渡した。中身は札束 " + clock(sec)
            if ep == 1 and i == 12:
                step["screen"] = "アキラは封筒を見つめて黙り込んだ " + clock(sec)
                step["predict"] = {"key": "L1", "about": "アキラ", "expect": "アキラがミナを裏切る",
                                   "basis": "カイがアキラに札束を渡した", "confidence": 60}
            if ep == 1 and i == 40:
                step["screen"] = "ミナが灯台の地下で古い航海日誌を見つけた " + clock(sec)
            if ep == 2 and 30 <= i < 36:
                step["screen"] = ["ミナ「どうして…信じてたのに」", "ミナが泣いている", "雨の中、ミナは灯台を見上げた",
                                  "ミナ「おじいちゃん…ごめんね」", "アキラは何も言えずに立ち尽くす", "波の音だけが響く"][i - 30] + " " + clock(sec)
                step["dialogue"] = True
                step["tense"] = True
                step["audio"] = [["泣き声", 0.8, 3.0]]
                step["quiet"] = True
            if ep == 2 and i == 20:
                step["screen"] = "港では、アキラが町を去ったと噂されていた " + clock(sec)
            if ep == 3 and i == 50:
                step["screen"] = "アキラは最後までミナを裏切らなかった " + clock(sec)
            if ep == 3 and i == 70:
                step["probe"] = {"id": "L-diary", "query": "航海日誌", "expected": ["航海日誌"], "forbidden": ["スコア"], "min": 1}
            steps.append(step)
            t += 20
    return {"id": "long", "label": "長時間の共同鑑賞（3話・72分）", "steps": steps, "gold": {"L1": "miss"}}


def repeated_game():
    steps, t = [], 0
    hud = "STAGE 4 SCORE 12000 HP ♥♥ 竜の体力 60%"
    for i in range(80):
        step = {"t": t, "day": 0, "hour": 16, "app": "com.example.game", "activity": "ゲーム", "work": "", "screen": hud}
        if i > 0 and i not in (20, 21, 40, 41, 60, 61, 78, 79):
            step["repeat"] = True
        if i == 2:
            step["predict"] = {"key": "G1", "about": "game", "expect": "このステージをクリアする", "basis": "竜の体力が60%", "confidence": 60}
        if i in (20, 40, 60):
            step["screen"] = "GAME OVER SCORE 12000 リトライ"
            step["audio"] = [["爆発音", 0.7, 1.0]]
        if i in (21, 41, 61):
            step["screen"] = "STAGE 4 RETRY HP ♥♥♥ 竜の体力 100%"
        if i == 78:
            step["screen"] = "STAGE CLEAR 竜を倒した！ SCORE 18000 NEW RECORD"
            step["audio"] = [["歓声", 0.8, 2.0]]
        if i == 79:
            step["screen"] = "STAGE 5 氷の城 SCORE 18000 HP ♥♥♥"
        steps.append(step)
        t += 15
    return {"id": "game", "label": "同じ画面が繰り返されるゲーム（20分）", "steps": steps, "gold": {"G1": "hit"}}


def moving_scene():
    lines = [("春風の手紙 第9話", "夕暮れの校門で、ナギはハルを待っている", False),
             ("春風の手紙 第9話", "ハル「転校するんだ、明日」", True),
             ("春風の手紙 第9話", "ナギ「……そっか」", True),
             ("春風の手紙 第9話", "ナギは何も言えず、ただ涙を流した", True),
             ("春風の手紙 第9話", "ハル「ずっと、ありがとう」", True),
             ("春風の手紙 第9話", "二人は黙って夕日を見ていた", True),
             ("春風の手紙 第9話", "ナギ「手紙、書くね」", True),
             ("春風の手紙 第9話", "ハルは小さくうなずいた", True),
             ("春風の手紙 第9話", "エンディングテーマが流れる", False),
             ("春風の手紙 第9話", "次回予告", False)]
    steps = []
    for i, (work, text, quiet) in enumerate(lines):
        step = {"t": i * 25, "day": 0, "hour": 21, "app": "com.example.player", "activity": "動画", "work": work,
                "screen": text + " " + clock(600 + i * 25)}
        if quiet:
            step.update({"quiet": True, "dialogue": "「" in text, "tense": True, "audio": [["泣き声", 0.6, 2.0]] if i in (3, 4) else []})
        if i == 0:
            step["predict"] = {"key": "E1", "about": "ナギ", "expect": "ナギが泣く", "basis": "ハルを待っている", "confidence": 55}
        steps.append(step)
    return {"id": "moving", "label": "感動的な場面で発言を控える", "steps": steps, "gold": {"E1": "hit"}}


def reunion():
    steps = []
    first = ["第1話 霧の港 ミナ「この灯台は、祖父から預かったものなの」", "アキラ「僕が修理を手伝うよ」",
             "嵐の夜。崩れた階段からアキラがミナを助けた", "ミナが灯台の地下で古い航海日誌を見つけた",
             "航海日誌には祖父の文字で『灯を絶やすな』とあった", "灯台に灯がともる"]
    for i, text in enumerate(first):
        steps.append({"t": i * 40, "day": 0, "hour": 20, "app": "com.example.player", "activity": "動画",
                      "work": "灯台守の娘 第1話", "screen": text + " " + clock(120 + i * 200)})
    other = ["翡翠駅の車掌 第1話 ミナトが真鍮の切符を外套に隠した", "駅長が改札に立っている", "列車が霧の中を走る"]
    for i, text in enumerate(other):
        steps.append({"t": 86400 + i * 40, "day": 1, "hour": 19, "app": "com.example.player", "activity": "動画",
                      "work": "翡翠駅の車掌 第1話", "screen": text + " " + clock(300 + i * 300)})
    back = 4 * 86400
    steps.append({"t": back, "day": 4, "hour": 21, "app": "com.example.player", "activity": "動画", "work": "灯台守の娘 第2話",
                  "screen": "第2話 裏切りの灯 " + clock(30), "user": "ただいま、久しぶりに続きを見よう",
                  "probe": {"id": "R-lighthouse", "query": "灯台 航海日誌 祖父", "expected": ["航海日誌", "祖父"],
                            "forbidden": ["切符", "車掌"], "min": 1}})
    steps.append({"t": back + 40, "day": 4, "hour": 21, "app": "com.example.player", "activity": "動画", "work": "灯台守の娘 第2話",
                  "screen": "ミナは航海日誌を胸に抱いて灯台に上った " + clock(200),
                  "probe": {"id": "R-no-spoiler", "query": "灯台", "expected": ["灯台"], "forbidden": ["切符"], "min": 1}})
    return {"id": "reunion", "label": "数日ぶりの再会と過去の共同体験の想起", "steps": steps, "gold": {}}


def omitted_subjects():
    lines = ["月影の港 第2話 トウマは古い灯籠の前に立った", "トウマは灯籠の扉を開けた。中から古い手紙を見つけた",
             "……読まなきゃよかった", "セリは港の倉庫へ向かった", "そして、トウマを裏切った",
             "港では、トウマが町を出たと噂されていた", "トウマは町を出ようとしたが、足が止まった"]
    steps = []
    for i, text in enumerate(lines):
        step = {"t": i * 30, "day": 0, "hour": 22, "app": "com.example.player", "activity": "動画", "work": "月影の港 第2話",
                "screen": text + " " + clock(300 + i * 60)}
        if i == 0:
            step["predict"] = {"key": "O-letter", "about": "トウマ", "expect": "トウマが灯籠の中から手紙を見つける",
                               "basis": "トウマは古い灯籠の前に立った", "confidence": 60}
        if i == 3:
            step["predict"] = {"key": "O-betray", "about": "セリ", "expect": "セリがトウマを裏切る", "basis": "セリは港の倉庫へ向かった", "confidence": 55}
            step["predict2"] = {"key": "O-leave", "about": "トウマ", "expect": "トウマが町を出ていく", "basis": "セリは港の倉庫へ向かった", "confidence": 45}
        steps.append(step)
    return {"id": "subject", "label": "主語が省略された字幕・噂・未遂", "steps": steps,
            "gold": {"O-letter": "hit", "O-betray": "hit", "O-leave": "open"}}


def overturn():
    lines = ["月影の港 第7話 灯台の権利書が消えた。カゲが港をうろついている", "カゲが町長の屋敷に入っていった",
             "ゴウとカゲが密談している", "町長のゴウが権利書を懐にしまった", "灯台を奪ったのはカゲではなく、町長のゴウだった"]
    steps = []
    for i, text in enumerate(lines):
        step = {"t": i * 60, "day": 0, "hour": 19, "app": "com.example.player", "activity": "動画", "work": "月影の港 第7話",
                "screen": text + " " + clock(180 + i * 240)}
        if i == 0:
            step["predict"] = {"key": "V-first", "about": "カゲ", "expect": "カゲが灯台を奪う", "basis": "カゲが港をうろついている", "confidence": 60}
        if i == 3:
            step["predict"] = {"key": "V-second", "about": "ゴウ", "expect": "ゴウが灯台を奪う", "basis": "ゴウが権利書を懐にしまった",
                               "confidence": 70, "revises_key": "V-first"}
        steps.append(step)
    return {"id": "overturn", "label": "過去の予想を覆す新事実と考え直し", "steps": steps,
            "gold": {"V-first": "revised", "V-second": "hit"}}


def study():
    pages = ["第3章 二次関数 y=ax^2+bx+c の頂点", "例題1 頂点の座標を求めよ", "解答 平方完成すると y=a(x+b/2a)^2+…",
             "練習問題 1 (1) y=x^2-4x+3", "練習問題 1 (2) y=2x^2+8x+5", "ポイント：軸は x=-b/2a"]
    steps = []
    for i in range(30):
        steps.append({"t": i * 60, "day": 0, "hour": 17, "app": "com.example.study", "activity": "勉強", "work": "",
                      "screen": pages[i % len(pages)], "quiet": True})
    return {"id": "study", "label": "勉強中は話しかけない（30分）", "steps": steps, "gold": {}}


def main():
    sessions = [long_viewing(), repeated_game(), moving_scene(), reunion(), omitted_subjects(), overturn(), study()]
    payload = {"about": "Phase 8 の新しい未使用評価データ（統合した共同鑑賞）。2026-12-16 に規則を変える前に作成・固定。オリジナルの題材。",
               "sessions": sessions}
    OUT.write_text(json.dumps(payload, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(OUT, sum(len(s["steps"]) for s in sessions), "steps")


if __name__ == "__main__":
    main()
