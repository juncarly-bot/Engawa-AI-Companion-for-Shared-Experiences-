import json, collections, sys
p = sys.argv[1]
d = json.load(open(p, encoding='utf-8'))
rows = d['per_question']
Abs = [r for r in rows if r.get('abstention')]
Ans = [r for r in rows if not r.get('abstention')]
print('n', len(rows), 'abs', len(Abs), 'ans', len(Ans))
keys = sorted(set().union(*[r.get('verifier_features', {}).keys() for r in rows]))
for k in keys:
    vals = [r.get('verifier_features', {}).get(k) for r in rows]
    if vals and all(isinstance(v, (int, float)) for v in vals):
        a = sorted(float(r['verifier_features'].get(k, 0)) for r in Abs)
        b = sorted(float(r['verifier_features'].get(k, 0)) for r in Ans)
        if a and b:
            print(f'{k:24s} ABS med={a[len(a)//2]:.3f} p10={a[len(a)//10]:.3f} p90={a[9*len(a)//10]:.3f} | ANS med={b[len(b)//2]:.3f} p10={b[len(b)//10]:.3f} p90={b[9*len(b)//10]:.3f}')
conds = []
for k in keys:
    vals = [r.get('verifier_features', {}).get(k) for r in rows]
    if not vals or not all(isinstance(v, (int, float)) for v in vals):
        continue
    uniq = sorted(set(float(x) for x in vals))
    ths = uniq if len(uniq) <= 12 else [uniq[int((len(uniq) - 1) * q / 12)] for q in range(1, 12)]
    for th in ths:
        for le in [True, False]:
            mask = [1 if ((float(r['verifier_features'].get(k, 0)) <= th) if le else (float(r['verifier_features'].get(k, 0)) >= th)) else 0 for r in rows]
            if sum(mask) == 0:
                continue
            conds.append((f"{k}{'<=' if le else '>='}{th:.3f}", mask))
def sc(m):
    tp = sum(1 for i, x in enumerate(m) if x and rows[i].get('abstention'))
    fp = sum(1 for i, x in enumerate(m) if x and not rows[i].get('abstention'))
    return tp / max(1, len(Abs)), fp / max(1, len(Ans))
best = sorted([(sc(m)[0] - 20 * max(0, sc(m)[1] - 0.08), sc(m), n) for n, m in conds], reverse=True)
print('single', [(round(s[0], 2), round(s[1], 3), n) for _, s, n in best[:12]])
# pairs OR
seen = set()
uniq = []
for n, m in conds:
    key = tuple(m)
    if key not in seen:
        seen.add(key)
        uniq.append((n, m))
res = []
for i in range(len(uniq)):
    n1, m1 = uniq[i]
    for j in range(i + 1, len(uniq)):
        n2, m2 = uniq[j]
        m = [a | b for a, b in zip(m1, m2)]
        r, o = sc(m)
        if o <= 0.08 and r >= 0.4:
            res.append((r, o, n1, n2))
res.sort(reverse=True)
print('pairs', res[:15])
# print abstention reason distribution if config currently abstaining
print('current abstained ans', collections.Counter(r.get('abstain_reason', '') for r in Ans if r.get('abstained')))
