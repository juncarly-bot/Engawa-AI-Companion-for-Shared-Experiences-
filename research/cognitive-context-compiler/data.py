import json,subprocess as sp,hashlib,datetime as dt,random,re
from pathlib import Path
B=Path('.build')
def get(rev,p):
 return sp.check_output(['git','show',rev+':research/'+p]).decode()
def lines(rev,p):return list(map(json.loads,get(rev,p).splitlines()))
out=open(B/'input','w')
labels=open(B/'labels','w')
def row(t,s,k='event',src='timeline',a=None,v='valid',link='',conf=.86,imp=.5,typ='fact',exp=0):
 return [t,t if a is None else a,k,src,v,link,conf,imp,typ,exp,s]
count=0
def emit(ds,q,events,gold,now,cap=None,split='dev',purpose='recall'):
 global count
 count+=1
 print(count,ds,split,','.join(map(str,gold)) or '-',file=labels,sep='\t')
 print('Q',count,now,cap if cap!=None else now,purpose,q.replace('\n',' ').replace('\t',' '),file=out,sep='\t')
 for i,r in enumerate(events):print('E',i,*[re.sub(r'\s+',' ',str(x)) for x in r],file=out,sep='\t')
def stamp(d):return int(dt.datetime.strptime(d[:10]+' '+d[-5:],'%Y/%m/%d %H:%M').replace(tzinfo=dt.timezone.utc).timestamp()*1000)
data=(B/'lme').read_bytes()
assert hashlib.sha256(data).hexdigest()=='821a2034d219ab45846873dd14c14f12cfe7776e73527a483f9dac095d38620c'
for ds,items in [('oracle',json.loads(data)),('cognitive',lines('6b18f76','cognitive-intelligence-lab/data/stage3/independent_dev.jsonl')[:30])]:
 for x in items:
  now=stamp(x['question_date']); events=[];gold=[]
  sessions=x.get('sessions') or [dict(date=d,turns=t) for d,t in zip(x['haystack_dates'],x['haystack_sessions'])]
  for session in sessions:
   t=stamp(session['date'])
   for turn in session['turns']:
    if turn.get('has_answer') and t<=now:gold.append(len(events))
    events.append(row(t,turn['content'],turn['role'],'memory'))
  emit(ds,x['question'],events,gold,now)
for x in lines('785f42f','episodic-memory-stage2/results/hold_comparison/hold_schema_suite.jsonl'):
 es=x['events'];now=x['now_ms']
 replaced={e['supersedes_event_id'] for e in es if e['available_ms']<=now and e['media_ms']<=x['cap_ms']}
 rows=[row(e['media_ms'],e['text'],e['event_type'],'memory',e['available_ms'],'invalid' if e['id'] in replaced or e['state'] in ('deleted','retracted','superseded') else 'valid','',e['confidence'],.5,'hypothesis' if e['state']!='observed' else 'fact',e.get('expires_at') or 0) for e in es]
 emit('memory',x['text'],rows,[i for i,e in enumerate(es) if e['id'] in x['correct']],now,x['cap_ms'])
for book in ['hashire_melos','kumo_no_ito','yabu_no_naka','chumon_no_oi_ryoriten']:
 x=json.loads(get('9d1a17d','dynamic-world-belief-lab/data/aozora/'+book+'.json'))
 es=x['events']
 for q in x['retrieval_items']:
  emit('aozora',q['query_text'],[row(e['media_ms'],e['text'],e['event_type'],'world',e['available_ms'],typ='hypothesis' if e['event_type'] in ('prediction','causal_claim') else 'fact') for e in es],[i for i,e in enumerate(es) if e['event_id']==q['gold_setup_event_id']],q['query_now_ms'],purpose='伏線')
for x in lines('251edd1','personality-conversation-lab/SCENARIOS/scenarios.jsonl')[:40]:
 es=[e for e in x['events'] if e.get('text')]
 if len(es)>1:emit('persona','直前の状況と今の発言は？',[row(e['t']*1000,e['text'],e['kind'],imp=e.get('importance') or .5) for e in es],[len(es)-2,len(es)-1],es[-1]['t']*1000)
n=0
for path in sp.check_output(['git','ls-tree','-r','--name-only','669436f','--','../long-video-teacher-lab/event_fixtures'],text=True).splitlines():
 if not path.endswith('.common.jsonl'):continue
 es=sorted(lines('669436f',path[3:]),key=lambda e:e['media_ms']);n+=len(es)
 # Teacher can see the entire film. Release only at end of the fixture.
 end=max(max(e['available_ms'],e['media_ms']) for e in es)
 emit('video','What happened at the end?',[row(e['media_ms'],e['attributes']['text'],e['event_type'],'teacher',end,typ='inference') for e in es],list(range(max(0,len(es)-2),len(es))),end)
assert n==215,n
for j,line in enumerate(Path('cases.tsv').read_text().splitlines()):
 split,work,p,q,a,b,d=line.split('\t')
 r=random.Random(90+j)
 es=[row(i*90000,r.choice(['時計が進んだ','窓辺に人がいる','字幕が切り替わった','外が暗くなった','声が聞こえた'])+str(i),r.choice(['OCR','ASR','visual','audio']),imp=r.random()) for i in range(40)]
 first=r.randrange(1,10)
 es[first]=row(first*90000,a,p,{'学習':'knowledge','共同':'memory','予想':'self','意見':'self'}.get(p,'world'),typ='hypothesis' if p=='予想' else 'fact')
 es+= [row(3570000,d,p),row(3580000,b,'observation','user' if p=='意見' else 'timeline',link=str(first) if j%3 else ''),row(3590000,'時計を確認した'),row(3591000,'誤認識','OCR',v='superseded'),row(3592000,'削除された記憶',v='deleted'),row(3593000,'未着字幕',a=3600100),row(3601000,'未来場面',a=3599000)]
 emit('new',q,es,[first,41],3600000,split=split,purpose=p)
print(count,'cases,',n,'video events')
