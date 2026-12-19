"""Run from 33580f3 stage2 directory. No fitting, network or writes."""
from pathlib import Path
import sys, json, statistics as st, hashlib, collections, itertools, re
sys.path.insert(0,str(Path("scripts").resolve()))
from run_stage2_controlled import M_v1,load_records_jsonl,QueryInput
from run_stage2_distill import load_labels
from build_stage2_independent import frame_specs
def lines(f):
    return [json.loads(x) for x in Path(f).read_text().splitlines() if x.strip()]
def read(f):return json.loads(Path(f).read_text())
def index(f):return {x['id']:x for x in lines(f)}
d=Path('data/independent_v2')
for f,h in read('results/PRE_GPU_FREEZE.json')['files'].items():
    b=(d/f).read_bytes()
    print(f,next((n for n,v in [('raw',b),('crlf',b.replace(b'\n',b'\r\n'))] if hashlib.sha256(v).hexdigest()==h),'FAIL'))
qa=lines(d/'teacher_visual_qa_balanced.jsonl')
out=index('gpu/outputs/qa_results_balanced.jsonl')
spec=frame_specs()
labels=''.join(x['answer_label'] for x in qa)
print('positions',labels,'cyclic',sum(x=='ABCD'[i%4] for i,x in enumerate(labels)))
print('GPU',sum(out[x['id']]['pred_label']==x['answer_label'] for x in qa))
print('literal answer on slide',sum(x['options'][x['answer_index']] in str(spec[x['work_key']][x['t_ms']]) for x in qa))
a=index(d/'answers.jsonl')
print('independent',collections.Counter(x['qtype'] for x in a.values()),'no gold',sum(not x['correct'] for x in a.values()))
for name,rows in itertools.groupby(lines('results/stage2_independent_predictions.jsonl'),lambda x:x['system']):
    z=list(rows)
    if name not in ('Java_b88d60d_FULL','M_v1_lex','M_v1_dense'):continue
    rates=collections.defaultdict(list)
    for x in z:
        g=a[x['qid']]
        ids=x['budget_ids']
        key=g['meta']['variant'] if g['qtype']=='order' else 'other'
        ok=bool(ids and ids[0] in g['correct']) if key!='other' else set(g['correct'])<=set(ids) and not set(g['wrong'])&set(ids)
        assert ok==x['success']
        rates[key].append(int(ok))
    print(name,sum(x['success'] for x in z),sum(not x['budget_ids'] for x in z),{k:(sum(v),len(v)) for k,v in rates.items()})
delta=list(read('results/stage2_bootstrap.json')['comparisons']['Java_vs_M_v1_lex']['genre_deltas'].values())
b=sorted(sum(x)/6 for x in itertools.product(delta,repeat=6))
print('exact resampling',b[1166],b[45489])
rows,_=load_labels()
print(collections.Counter((r['source'],r['speak_or_silent']=='silent') for r in rows))
for scenario in ['on_time','delayed_drop_15pct']:
    z=[x for x in read('results/stage2_autonomy.json')['rows'] if x['policy']=='two_stage_online' and x['condition']==scenario]
    print(scenario,[(x['interruptions'],x['speech_n']) for x in z])
seeds=[42,101,202,303,404]
def base(s):return Path('data/controlled_v2')/f'seed{s}'
keys={s:index(base(s)/'answers.jsonl') for s in seeds}
train={x['text'] for s in seeds[:2] for x in lines(base(s)/'queries.jsonl')}
test={x['text'] for s in seeds[2:] for x in lines(base(s)/'queries.jsonl')}
print('exact dev/eval questions',len(train&test),len(test))
def report(pred):
    for system,group in pred.items():
        z=[];order=[];missing=[];errors=[]
        for seed,rows in zip(seeds,group,strict=True):
            assert [x['qid'] for x in rows]==list(keys[seed])
            hits=[]
            for x in rows:
                g=keys[seed][x['qid']];ids=x['top10']
                if g['qtype']=='order':order.append(int(bool(ids and ids[0] in g['correct'])))
                elif not g['correct']:missing.append(int(bool(ids)))
                else:
                    hits.append(int(bool(set(ids)&set(g['correct']))))
                    if not hits[-1]:errors.append(g['qtype'])
            z.append(st.mean(hits))
        print(system,round(st.mean(z),6),'held',round(st.mean(z[2:]),6),'order',sum(order),len(order),'no-answer nonempty',sum(missing),len(missing),'miss',collections.Counter(errors).most_common(3))
def groups(rows):
    p=collections.defaultdict(list)
    for k,g in itertools.groupby(rows,lambda x:x['system']):p[k].append(list(g))
    return p
report(groups(lines('results/stage2_controlled_predictions.jsonl')))
if len(sys.argv)>1:report(groups(lines(sys.argv[1])))
r=load_records_jsonl(base(42)/'records.jsonl')
m=M_v1(r); c=collections.Counter()
for x in lines(base(42)/'queries.jsonl'):
    q=QueryInput(**x)
    pre=[v for v in r if v.recorded_at<=q.now_ms and (v.work!=q.work or v.pos<=q.cap_pos)]
    if len(pre)<len(r):
        c['tested']+=1
        c['changed']+=m.rank(q)!=M_v1(pre).rank(q)
print('physical prefix',c)
latest=read(d/'MANIFEST.json')
fix=read('results/FREEZE_AMENDMENT.json')['amendments']
def winhash(p):
    return hashlib.sha256(p.read_bytes().replace(b'\r\n',b'\n').replace(b'\n',b'\r\n')).hexdigest()
print('amended',winhash(d/'MANIFEST.json')==fix[0]['new_manifest_sha256'],
      all(winhash(d/f)==h for f,h in latest['files'].items()),
      winhash(d/'teacher_visual_qa_balanced.jsonl')==fix[1]['new_sha256'])
if len(sys.argv)>2:
    replay=Path(sys.argv[2])
    for file in ['stage2_controlled_predictions.jsonl','stage2_independent_predictions.jsonl']:
        saved=lines(Path('results')/file)
        fresh=lines(replay/'results'/file)
        for system in ('Java_b88d60d_FULL','M_v1_lex','M_v1_dense','P1_v2_no_decay_dense'):
            z=[x for x in saved if x['system']==system]
            if not z:continue
            new=[x for x in (lines(sys.argv[1]) if 'dense' in system else fresh) if x['system']==system]
            assert [x['qid'] for x in z]==[x['qid'] for x in new]
            print(file,system,len(z),sum(x['top10']==y['top10'] for x,y in zip(z,new)))
