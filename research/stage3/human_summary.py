"""Join private keys with voluntary human responses, never AI-generated proxies."""
import sys,json,statistics,collections
def combine(pairs):
    scores=collections.defaultdict(list); votes=collections.Counter();seen=set();raters=set()
    for key,rows in pairs:
        for x in rows:
            if x['type']!='human' or not x['rater'].strip():raise ValueError('not human')
            item=key[x['id']]
            token=(x['rater'],item['scene_id'])
            if token in seen:raise ValueError('repeat response')
            seen.add(token);raters.add(x['rater'])
            if x['vote'] not in ('A','B','同等','判断不能'):raise ValueError('vote')
            arms=item['arms']
            votes[arms['AB'.index(x['vote'])] if x['vote'] in ('A','B') else x['vote']]+=1
            if len(x['ratings'])!=10 or len({v[0] for v in x['ratings']})!=10:raise ValueError('items')
            for d,a,b in x['ratings']:
                for arm,y in zip(arms,(a,b),strict=True):
                    if y is None:continue
                    if type(y)!=int or not 1<=y<=5:raise ValueError('scale')
                    scores[(arm,d)].append(y)
    return dict(raters=len(raters),pairs=len(seen),votes=votes,
                ratings=[dict(arm=k[0],dimension=k[1],n=len(v),mean=statistics.mean(v)) for k,v in scores.items()])
if __name__=='__main__':
    if len(sys.argv)<3 or len(sys.argv)%2==0:raise SystemExit('key1 ratings1 [key2 ratings2 ...]')
    print(json.dumps(combine((json.load(open(a)),json.load(open(b))) for a,b in zip(sys.argv[1::2],sys.argv[2::2])),ensure_ascii=False,indent=2))
