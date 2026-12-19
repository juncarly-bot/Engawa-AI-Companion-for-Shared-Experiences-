"""Private comparison after scoring. Input rows are per-work answerable success scores."""
import json,statistics as st,random,sys,collections,math
def compare(rows,formal=False):
    g=collections.defaultdict(list);seen=set();rng=random.Random(42)
    if not rows or len({x['kind'] for x in rows})!=1:raise ValueError('one evidence stratum per run')
    for x in rows:
        if x['work'] in seen or not (0<=x['candidate']<=1 and 0<=x['java']<=1):raise ValueError('invalid work')
        seen.add(x['work']);g[x['genre']].append(x['candidate']-x['java'])
    if formal and (len(g)<8 or min(map(len,g.values()))<4):raise ValueError('insufficient independent groups')
    clusters=list(g.values());means=list(map(st.mean,clusters))
    b=sorted(st.mean(st.mean(rng.choices(c,k=len(c))) for c in rng.choices(clusters,k=len(g))) for _ in range(10000))
    return dict(works=len(seen),genres=len(g),difference=st.mean(means),interval=[b[249],b[9749]],
                worst_genre=min(means),primary_only=bool(formal and st.mean(means)>=.05 and min(means)>=-.05 and b[249]>0))
if __name__=='__main__':print(json.dumps(compare(json.load(open(sys.argv[1])),'--formal' in sys.argv)))
