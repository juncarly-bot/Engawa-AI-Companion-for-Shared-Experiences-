import csv,json,sqlite3,collections,hashlib
from pathlib import Path
for line in open('FROZEN.txt'):
 key,n,h=line.split();data=Path(key+'.jsonl').read_bytes()
 assert hashlib.sha256(data).hexdigest()==h and len(data.splitlines())==int(n)
def src(path):return json.load(open('.build/gpu/results/'+path+'.json'))
d=src('locomo_eval');c=d['by_category'];n=sum(x['n'] for x in c.values())
result=dict(locomo_answerable=n,missing_metric=d['overall']['n']-n)
for key in ('lex_hit@10','sem_hit@10','hyb_hit@10'):
 hits=sum(round(x['n']*x[key]) for x in c.values())
 assert round(hits/d['overall']['n'],4)==d['overall'][key]
 result[key]=[hits,hits/n]
a=src('memory_retrieval')['methods']['F_distilled_reranker']['test_rows']
result['reranker']=[len(a),sum(not x['unanswerable'] for x in a),sum(x['evidence_hit@10'] for x in a if not x['unanswerable']),sum(x['abstained'] for x in a if x['unanswerable'])]
db=sqlite3.connect(':memory:')
db.execute('create table entries(id integer primary key,kind text)')
for i in range(1,502):
 db.execute("insert into entries values(?,'episode')",(i,))
 if i>=500:result['first_at_'+str(i)]=bool(db.execute("select 1 from (select * from entries where kind not in ('chat','log','feedback') order by id desc limit 500) where id=1").fetchone())
for key in ('humor','reflection','memory','PERSONALITY_DIVERGENCE_RESULTS'):
 x=list(csv.DictReader(open(key+'.csv')))
 if key=='humor':result['empty_abstain']=sum(i['empty']=='none' for i in x)
 if key=='reflection':result['status']=dict(collections.Counter(i['status'] for i in x))
 if key=='PERSONALITY_DIVERGENCE_RESULTS':
  result['behavior']={str(day)+k:[sum(int(i[f]) for i in x if i['day']==str(day) and i['model']==k) for f in ('joke','recall','copied_conflict')] for k in 'ABCDE' for day in (30,90,365)}
 if key=='memory':result['stage3_unsafe']=[i['id'] for i in x if i['gold']=='-' and i['stage3']!='-']
print(json.dumps(result,indent=1))
