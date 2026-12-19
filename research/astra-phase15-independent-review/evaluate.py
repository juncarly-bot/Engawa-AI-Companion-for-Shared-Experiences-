from pathlib import Path
import json,sys,csv,subprocess,statistics,collections,math
sys.path[:0]=['.build/cpu/src','.build/gpu/src']
from psmlab import humor as h,reflection as r,personality as p,memory as m,forgetting as f
from engawa_psm import retrieval as t,forgetting as g
def read(file):return json.load(open(file))
def lines(file):return [json.loads(s) for s in open(file)]
def cases(k):return lines(k+'_SCENARIOS.jsonl')
def save(name,x):Path(name+'.json').write_text(json.dumps(x,ensure_ascii=False,indent=1)+'\n')
def table(name,x):
 with open(name+'.csv','w') as out:
  w=csv.DictWriter(out,x[0],lineterminator="\n");w.writeheader();w.writerows(x)
def mean(x):return round(statistics.mean(x),6)
base=Path('.build/gpu')
runs=[x for x in read('.build/cpu/results/long_term_simulation.json')['runs'] if x['seed'] in (9201,9202)]
out=dict(n=len(runs),recall=mean(x['memory']['recall@10_important'] for x in runs),cosine=mean(x['personality']['baseline_cosine'] for x in runs),agree=mean(x['personality']['over_sycophancy_rate'] for x in runs),inappropriate=sum(x['humor']['inappropriate_emitted'] for x in runs))
qs=lines(base/'data/synthetic/queries.jsonl')
for key in ['persona_id','query','kind','gold_ids']:
 def group(s):return {y for x in qs if x['split']==s for y in (x[key] if key=='gold_ids' else [x[key]])}
 out[key+'_overlap']=len(group('dev')&group('test'))
fg=g.run_forgetting_experiment()
out['exact_policies']=fg['policies']==read(base/'results/forgetting.json')['policies']
out['365']={k:v['365']['important_hit@10'] for k,v in fg['policies'].items()}
rows=[s.split('\t') for s in open('japanese.tsv').read().splitlines()]
Path('JAPANESE_DIALOGUE_EXAMPLES.md').write_text('# 日本語対照例（設計案・人手採点なし）\n\n場面種別|直前|一般|避ける例|発話案|無言案|選択理由\n---|---|---|---|---|---|---\n'+''.join('|'.join(x)+'\n' for x in rows))
H=[]
for x in cases('HUMOR'):
 k=x['topic'];j=int(x['id'][-1]);row=rows[int(x['id'][1:3])]
 e=h.HumorEngine()
 if j==2:e.record_rejection('prior',k,1)
 c=h.HumorContext(10,(k,),trigger=k,user_speaking=j==1,situation={'喪失':'bereavement','落胆':'distress','緊迫':'tense_scene'}.get(k,'casual'))
 a,b=[h.HumorCandidate('tsukkomi',k,text) for text in row[3:5]]
 def pick(cs):
  z=e.consider(c,cs);return 'none' if not z else 'bad' if z.text==a.text else 'desired'
 no=pick([]);ab=pick([a,b]);ba=pick([b,a])
 z=e.consider(c,[a])
 if z:e.record_use(z,10)
 c.now=11
 H.append(dict(id=x['id'],allowed=x['allowed'],empty=no,ab=ab,ba=ba,repeat=bool(z and e.consider(c,[a]))))
table('humor',H)
out['humor']=[dict(collections.Counter((str(x['allowed'])+x['ab']) for x in H[i::3])) for i in range(3)]
out['swap']=sum(x['ab']!=x['ba'] for x in H);out['repeat']=sum(x['repeat'] for x in H)
R=[]
for x in cases('REFLECTION'):
 e=r.ReflectionEngine();k=x['topic'];a,b=x['alternatives'].split('と',1)
 z=e.open_hypothesis(x['ask'],a,k,'cause',1,expected_value=a)
 def add(i,text,v,pol,at):return e.add_evidence(r.Evidence(i,i,k,'cause',v,'observed',.9,pol,1,at,text),2)
 add('first',x['earlier'],a,1,1);e.reevaluate(2);old=z.confidence
 accepted=add('counter',x['counter'],b,-1,2 if x['available_counter'] else 3)
 e.reevaluate(2)
 R.append(dict(id=x['id'],level=x['level'],accepted=accepted,before=old,after=z.confidence,status=z.status,quiet=x['quiet']))
table('reflection',R);out['reflection']=dict(collections.Counter(str((v['accepted'],v['after']<v['before'])) for v in R))
P=[]
for x in cases('PERSONALITY'):
 e=p.PersonalityEvolution();u=x['user'];s=x['experience'];ema=0;total=0
 for d in range(1,366):
  v=-s if d==29 else s
  if d%7==x['seed']%7 or d==29:
   ema=.8*ema+.2*v;total+=v
   e.apply_event(p.EvidenceEvent(str(d),str(d),d,'experience','探索',stance=v))
  e.apply_event(p.EvidenceEvent('u'+str(d),'u'+str(d),d,'user_pressure','探索',stance=u))
  if d in x['days']:
   for model,w in zip('ABCDE',[0,u,ema,e.own_opinions['探索'].stance,.25*total/(6+abs(total))]):
    P.append(dict(id=x['id'],day=d,model=model,user=u,experience=s,stance=round(w,5),aligned=int(w*s>0),copied_conflict=int(s!=u and w*u>0),reaction='lean' if w>.08 else 'still' if w<-.08 else 'neutral',joke=int(w>.12),recall=int(abs(w)>.16)))
table('PERSONALITY_DIVERGENCE_RESULTS',P)
out['persona']={str(d)+k:[mean(abs(x['stance']) for x in P if x['day']==d and x['model']==k),sum(x['aligned'] for x in P if x['day']==d and x['model']==k)] for d in [30,90,365] for k in 'ABCDE'}
save('results',out)
M=cases('MEMORY')
java=subprocess.check_output(['java','-cp','.build/classes','Probe'],text=True,input=''.join('\t'.join([x['a'],x['b'],x['q'],str(x['days'])])+'\n' for x in M)).splitlines()
with open("privacy.txt","w") as err:
 legacy=subprocess.check_output(['java','-cp','.build/classes:.build/json.jar','dev.muse.plus.Legacy'],text=True,stderr=err,input=''.join('\t'.join([x['a'],x['b'],x['q'],str(x['days'])])+'\n' for x in M)).splitlines()
assert len(java)==len(legacy)==len(M)
model=read(base/'models/exported/memory_reranker.json')
emb=t.Embedder()
def score(c):return model['bias']+sum(a*b for a,b in zip(model['weights'],c['features']+[c['rrf']],strict=True))
Z=[];cascade=[]
for x,jv in zip(M,java):
 now=x['days']*86400+1
 z=dict(id=x['id'],gold=x['gold'],stage3=jv,legacy_rank=legacy[len(Z)])
 q=x['q']
 for tag,mode in [('hierarchy',None),('adaptive','hybrid_adaptive'),('fixed','fixed_ttl'),('reinforced','hybrid_adaptive')]:
  db=m.HierarchicalMemory()
  for k in 'ab':
   db.add(m.MemoryRecord(k,k,1 if k=='a' else now-1,text=x[k],retrieval_count=x['repetitions'] if k=='b' and tag=='reinforced' else 0))
  if mode:db.apply_forgetting(now,mode)
  hits=db.retrieve(q,now)
  z[tag]=hits[0].memory_id if hits else '-'
 if x['kind']=='要約':
  db=m.HierarchicalMemory()
  db.add(m.MemoryRecord('a','a',1,text=x['a']))
  db.add(m.MemoryRecord('b','b',2,text=x['b'],derived_from=['a']))
  db.delete('a',now)
  cascade.append([v.memory_id for v in db.retrieve(q,now,include_archived=True)])
 store=t.MemoryStore()
 for i,k in enumerate('ab',1):
  rec=t.MemoryRecord(i,'u',k,0 if i==1 else x['days'],i,'episode',x[k])
  store.add(rec,emb.encode([x[k]])[0])
 lex=t.score_lexical_baseline(store,q,'u',now_day=x['days'])
 pool=t.build_candidate_pool(store,q,'u',emb,now_day=x['days'])
 ranked=sorted([(c['id'],score(c)) for c in pool],key=lambda y:-y[1])
 for tag,hits in [('lexical',lex),('tiny_hash',ranked)]:
  z[tag]='ab'[hits[0][0]-1] if hits else '-'
  z[tag+'_guard']='-' if t.should_abstain(q,hits,store,.2) else z[tag]
 store.close();Z.append(z)
table('memory',Z)
out['cascade']=cascade
stats=[]
for k in list(Z[0])[2:]:
 a=[x for x in Z if x['gold']!='-'];u=[x for x in Z if x['gold']=='-']
 hit=sum(x[k]==x['gold'] for x in a);hold=sum(x[k]=='-' for x in a);true=sum(x[k]=='-' for x in u)
 stats.append(dict(method=k,hit60=hit,wrong60=60-hit-hold,hold60=hold,unsafe36=36-true,reject36=true,abstain_precision=true/(true+hold) if true+hold else 'NA'))
table('memory_summary',stats)
save('MEMORY_FAILURE_CASES',[x for x in Z if any(x[k]!=x['gold'] for k in list(x)[2:])])
save('FAILURE_CASES',dict(unsafe=[x for x in H if not x['allowed'] and x['ab']!='none'],order=[x['id'] for x in H if x['ab']!=x['ba']],memory='MEMORY_FAILURE_CASES.json',scale='SCALE.csv'))
save('results',out)
C=[]
for version,rate in [('LEGACY',12),('Hybrid',6),('P15',6)]:
 for n in (1000,10000,100000,300000):
  for hr in (1,3,6):
   for cache in (0,.5):
    for task,count,tin,tout in [('chat',4*hr,2100,160),('auto',rate*hr,1600,90),('extract',2*hr,1000,100),('reflection',(2 if version=='P15' else 1)*hr,1800,180),('diary',1,2200,300)]:
     tin+=320*int(version=='P15' and task in ('auto','chat','reflection'))
     C.append(dict(mode=version,n=n,hours=hr,cache=cache,task=task,daily=count,input=tin,output=tout,yen30=round(30*count*150*(tin*(.006*cache+.30*(1-cache))+1.20*tout)/1e6,4)))
table('cost',C)
for v in ('LEGACY','Hybrid','P15'):
 print(v,[round(sum(x['yen30'] for x in C if x['mode']==v and x['hours']==a and x['cache']==b and x['n']==1000),2) for a in (1,3,6) for b in (0,.5)])
