"""Public dev CLI. The private scoring process must not share storage with inference."""
import argparse,base64,hashlib,json,statistics,unicodedata
from collections import defaultdict
from pathlib import Path
from interface import request
def require(ok,msg):
    if not ok:raise ValueError(msg)
def norm(s):return unicodedata.normalize('NFKC',s).casefold().strip()
def unique(pairs):
    d={}
    for k,v in pairs:
        require(k not in d,'duplicate '+k);d[k]=v
    return d
def load(root):
    rows=json.loads(Path('STAGE3_PUBLIC_MANIFEST.json').read_text())
    if Path(root).resolve()==Path(__file__).resolve().parent/'sample':
        rows=[r for r in rows if r['kind']=='synthetic_environment']
    for r in rows:
        b=(Path(root)/r['file']).read_bytes()
        require(hashlib.sha256(b).hexdigest()==r['sha256'],'digest')
        w=json.loads(b)
        require(w['work']==r['work'] and w['split']==r['split']=='dev','split')
        yield w
def validate(works):
    seen=set()
    for w in works:
        events=unique((e['id'],e) for e in w['events'])
        for e in events.values():
            require(e['available_ms']>=e['media_ms']>=0,'clock')
            if e['modality']!='text':base64.b64decode(e['text'],validate=True)
        for q in w['questions']:
            require(q['qid'] not in seen,'duplicate query');seen.add(q['qid'])
            v={e['id'] for e in request(w['events'],q)['events']}
            require(bool(q['context']) and set(q['context'])<=v,'context')
            require(q['observed_ms']==[events[i]['available_ms'] for i in q['context']],'time')
            require(all(s and len(s)<=6 and set(s)<=v for s in q['sets']),'future proof')
            forbidden=set(q.get('forbid',[]))
            require(forbidden<=v and not any(forbidden.intersection(s) for s in q['sets']),'forbidden')
            require(bool(q['sets'])==bool(q['accept']) and (q['answer'] in q['accept'] if q['sets'] else q['answer'] is None),'gold')
            require(norm(q['incorrect']) not in map(norm,q['accept']),'ambiguous')
    return len(seen)
def read_predictions(path):
    with open(path) as f:
        rows=[json.loads(x,object_pairs_hook=unique) for x in f]
    return unique((x['qid'],x) for x in rows)
def evaluate(works,pred):
    require(set(pred)=={q['qid'] for w in works for q in w['questions']},'missing/extra rows')
    table=defaultdict(list)
    for w in works:
        for q in w['questions']:
            y=pred[q['qid']]
            require(set(y)=={'qid','answer','ids'} and y['qid']==q['qid'],'fields')
            a=y['answer'];ids=y['ids']
            require(isinstance(ids,list) and len(ids)<=6 and len(ids)==len(set(ids)),'ids')
            v={e['id'] for e in request(w['events'],q)['events']}
            require(set(ids)<=v,'unknown, deleted or future ID')
            require((a is None and not ids) or (isinstance(a,str) and 0<len(norm(a))<=128 and ids),'invalid answer')
            ok=bool(q['sets']);answered=a is not None
            exact=answered and norm(a) in map(norm,q['accept'])
            proof=any(set(s)<=set(ids) for s in q['sets']) and not set(q.get('forbid',[])).intersection(ids)
            hit=(exact and proof) if ok else not answered
            for group in ('overall','skill/'+q['skill'],'work/'+w['work']):
                table[(w['kind'],group)].append((ok,answered,hit,exact,proof))
    out={}
    for (kind,k),r in table.items():
        def rate(z):return statistics.mean(z) if z else None
        out.setdefault(kind,{})[k]=dict(n=len(r),answerable=sum(x[0] for x in r),
            success=rate([int(x[2]) for x in r]),answerable_success=rate([int(x[2]) for x in r if x[0]]),
            coverage=rate([int(x[1]) for x in r if x[0]]),
            conditional=rate([int(x[2]) for x in r if x[0] and x[1]]),
            false_answer=rate([int(x[1]) for x in r if not x[0]]),
            text=rate([int(x[3]) for x in r if x[0]]),proof=rate([int(x[4]) for x in r if x[0]]))
    for kind,groups in out.items():
        work=[x['answerable_success'] for k,x in groups.items() if k.startswith('work/') and x['answerable_success'] is not None]
        groups['macro_work']=statistics.mean(work) if work else None
    return out
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('root');p.add_argument('mode',choices=['export','score','check'])
    p.add_argument('predictions',nargs='?');a=p.parse_args()
    works=list(load(a.root));n=validate(works)
    if a.mode=='check':print(len(works),n)
    if a.mode=='export':
        for w in works:
            for q in w['questions']:print(json.dumps(request(w['events'],q),ensure_ascii=False))
    if a.mode=='score':print(json.dumps(evaluate(works,read_predictions(a.predictions)),indent=2))
