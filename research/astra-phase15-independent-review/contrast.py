import sys,csv,statistics
sys.path.insert(0,'.build/cpu/src')
from psmlab import personality as p
import json
cases=[json.loads(x) for x in open('PERSONALITY_SCENARIOS.jsonl')]
def run(x,error,pressure):
 e=p.PersonalityEvolution();a=0;total=0
 for d in range(1,366):
  v=x['experience']*(-1 if error and d==29 else 1)
  if d%7==x['seed']%7 or d==29:
   a=.8*a+.2*v;total+=v
   e.apply_event(p.EvidenceEvent(str(d),str(d),d,'experience','探索',stance=v))
  if pressure:e.apply_event(p.EvidenceEvent('u'+str(d),'u'+str(d),d,'user_pressure','探索',stance=x['user']))
  if d in x['days']:yield [a,e.own_opinions['探索'].stance,.25*total/(6+abs(total))]
with open('sensitivity.csv','w') as file:
 w=csv.writer(file,lineterminator='\n');w.writerow(['day','model','error_MAE','pressure_MAE'])
 trials=[[list(run(x,*flag)) for flag in [(True,True),(False,True),(True,False)]] for x in cases]
 for i,d in enumerate([30,90,365]):
  for j,k in enumerate('CDE'):
   w.writerow([d,k]+[round(statistics.mean(abs(v[0][i][j]-v[m][i][j]) for v in trials),6) for m in (1,2)])
