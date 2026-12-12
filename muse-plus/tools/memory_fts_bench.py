#!/usr/bin/env python3
"""Host comparison of SQLite full-text options for Engawa memories (retrieval only, no LLM).

Same synthetic memories as NarrativeBench.loadAndLatency: "<人物>が<場所>で<形容><物>を<動詞> 記録<i>".
Compared at 1k / 10k / 100k rows:
  like     LIKE '%term%' on each query term (what plain SQL can do without FTS)
  fts4     FTS4 over pre-tokenized character bigrams, ranked with BM25 from matchinfo('pcnalx')
  fts5     FTS5 over the same tokens with the built-in bm25()
Android's framework SQLite ships FTS3/FTS4; FTS5 availability is checked separately on the device
(StoreTest.ftsCapabilities). Run: python3 tools/memory_fts_bench.py
"""
import math
import os
import random
import sqlite3
import statistics
import struct
import tempfile
import time
import unicodedata

PEOPLE = ["アキラ", "ミナ", "ユウキ", "ソラ", "カイ", "リコ", "ハル", "レン"]
PLACES = ["井戸", "塔", "港", "森", "城", "市場", "神殿", "洞窟"]
ADJ = ["青い", "古い", "赤い", "銀の", "小さな", "黒い"]
NOUNS = ["鍵", "手紙", "剣", "船", "地図", "指輪", "本", "箱", "仮面", "笛"]
VERBS = ["隠した", "見つけた", "壊した", "渡した", "盗んだ", "埋めた"]


def east(ch):
    name = unicodedata.name(ch, "")
    return any(k in name for k in ("CJK", "HIRAGANA", "KATAKANA", "HANGUL")) or ch == "ー"


def terms(text):
    """Same rule as MemoryIndex.terms: CJK bigrams, Latin/digit words."""
    text = unicodedata.normalize("NFKC", text).lower()
    out, latin, cjk = [], "", ""
    def flush_cjk():
        nonlocal cjk
        if len(cjk) == 1:
            out.append(cjk)
        out.extend(cjk[i:i + 2] for i in range(len(cjk) - 1))
        cjk = ""
    for ch in text:
        if east(ch):
            if latin:
                out.append(latin); latin = ""
            cjk += ch
        elif ch.isalnum():
            if cjk:
                flush_cjk()
            latin += ch
        else:
            if latin:
                out.append(latin); latin = ""
            if cjk:
                flush_cjk()
    if latin:
        out.append(latin)
    if cjk:
        flush_cjk()
    return out


def fts_query(q):
    return " OR ".join('"%s"' % t for t in dict.fromkeys(terms(q)))


def bm25_fts4(blob, k1=1.2, b=0.75):
    # matchinfo('pcnalx'): p phrases, c columns, n rows, a avg length, l doc length, x 3 ints per phrase/column
    ints = struct.unpack("@%di" % (len(blob) // 4), blob)
    p, c, n = ints[0], ints[1], ints[2]
    avg = ints[3]
    length = ints[3 + c]
    x = ints[3 + 2 * c:]
    score = 0.0
    for i in range(p):
        hits, _, docs = x[3 * i], x[3 * i + 1], x[3 * i + 2]
        if hits == 0:
            continue
        idf = math.log(1 + (n - docs + 0.5) / (docs + 0.5))
        score += idf * hits * (k1 + 1) / (hits + k1 * (1 - b + b * length / max(1, avg)))
    return score


def run(n):
    rnd = random.Random(n)
    texts = []
    for i in range(n):
        texts.append("%sが%sで%s%sを%s 記録%d" % (rnd.choice(PEOPLE), rnd.choice(PLACES), rnd.choice(ADJ),
                                               rnd.choice(NOUNS), rnd.choice(VERBS), i))
    queries = []
    for _ in range(200):
        t = rnd.randrange(n)
        queries.append((t, texts[t].replace("が", " ").replace("で", " ").replace("を", " ")))
    rows = []
    for mode in ("like", "fts4", "fts5"):
        path = tempfile.mktemp(suffix=".db")
        db = sqlite3.connect(path)
        db.create_function("bm25f4", 1, bm25_fts4)
        start = time.perf_counter()
        if mode == "like":
            db.execute("CREATE TABLE m(id INTEGER PRIMARY KEY, body TEXT)")
            db.executemany("INSERT INTO m VALUES(?,?)", [(i + 1, t) for i, t in enumerate(texts)])
        else:
            db.execute("CREATE VIRTUAL TABLE m USING %s(body)" % mode)
            db.executemany("INSERT INTO m(rowid, body) VALUES(?,?)", [(i + 1, " ".join(terms(t))) for i, t in enumerate(texts)])
        db.commit()
        insert = (time.perf_counter() - start) * 1000
        lat, hit = [], 0
        for target, q in queries:
            s = time.perf_counter()
            if mode == "like":
                words = [w for w in q.split() if w][:4]
                sql = "SELECT id FROM m WHERE " + " AND ".join("body LIKE ?" for _ in words) + " LIMIT 4"
                ids = [r[0] for r in db.execute(sql, ["%" + w + "%" for w in words])]
            elif mode == "fts4":
                ids = [r[0] for r in db.execute(
                    "SELECT rowid FROM m WHERE m MATCH ? ORDER BY bm25f4(matchinfo(m,'pcnalx')) DESC LIMIT 4", (fts_query(q),))]
            else:
                ids = [r[0] for r in db.execute("SELECT rowid FROM m WHERE m MATCH ? ORDER BY bm25(m) LIMIT 4", (fts_query(q),))]
            lat.append((time.perf_counter() - s) * 1000)
            hit += (target + 1) in ids
        db.close()
        size = os.path.getsize(path)
        os.remove(path)
        lat.sort()
        rows.append("| %d | %s | %.0f | %.2f | %.2f | %.2f | %.1f |" % (
            n, mode, insert, statistics.median(lat), lat[189], hit / 200, size / 1048576))
    return rows


if __name__ == "__main__":
    print("SQLite", sqlite3.sqlite_version)
    print("| rows | method | insert ms | p50 ms | p95 ms | hit@4 | DB MB |")
    print("|---:|---|---:|---:|---:|---:|---:|")
    for n in (1000, 10000, 100000):
        for line in run(n):
            print(line)
