from run_memory_eval import *
from collections import Counter
from dataclasses import replace
import re
for seed in [42,101,202,303,404]:
 r,m=build_corpus(seed);qs=build_queries(r,m,seed);p=P1IntegratedSystem(r,None,use_forgetting=False);b=B0System(r,None);c=Counter()
 for q in qs:
  if q.qtype=='order':
   c['order']+=1
   for k,x in [('orig',q),('punct',replace(q,text=re.sub('「(.)',r'「\1、',q.text))),('short',replace(q,text=re.sub('「([^」]+)」',lambda a:'「'+a[1][:8]+'」',q.text)))]:
    c[k]+=int(any(i in q.correct for i in p.rank(x,10)[:1]))
  if q.qtype in ['knowledge_update','stale_location','temporal','prediction_fact']:
   a=p.rank(q,10);c['total']+=1;c['empty']+=not a;c['miss']+=not any(i in q.correct for i in a);c['changed']+=a!=p.rank(replace(q,qtype='unknown'),10)
  if q.qtype=='future_info':
   c['future']+=1;c['raw']+=any(i in q.wrong for i in b.rank(q,10))
   c['masked']+=any(i in q.wrong for i in [i for i in b.rank(q,len(r)) if b.records[i].recorded_at<=q.now_ms and (b.records[i].work!=q.work or b.records[i].pos<=q.cap_pos)][:10])
 print(seed,dict(c),flush=True)
from run_real_eval import load_suite,make_system
r,qs,_=load_suite('tos')
for n in ['P1_no_av','P1_integrated','B0_baseline']:
 p=make_system(n,r,None)
 for l in [qs,[q for q in qs if q.meta.get('av_only')]]:
  d,_=evaluate_system(p,l,{a.id:a for a in r});print(n,len(l),d['recall@5'],d['order_n'],d['prediction_fact_n'])
