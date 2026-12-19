import json,csv,collections
from pathlib import Path
rows=json.loads(Path('preview-data.js').read_text()[13:].strip().rstrip(';'))
with open('activity.csv','w') as f:
 w=csv.writer(f,lineterminator='\n')
 w.writerow(['activity','model','seconds','starts','perMinute','maxAngleStep100ms','maxStrengthStep100ms','pathChanges'])
 for key in sorted({s['activity'] for s in rows}):
  for model in 'ABCD':
   groups=[s[model] for s in rows if s['activity']==key]
   pairs=[(a,b) for g in groups for a,b in zip(g['frames'],g['frames'][1:])]
   sec=len(groups)*24
   starts=sum(g['starts'] for g in groups)
   w.writerow([key,model,sec,starts,round(60*starts/sec,2),*(round(max(abs(a[j]-b[j]) for a,b in pairs),3) for j in (3,8)),sum(a[2]!=b[2] for a,b in pairs)])
with open('probes.csv') as f:
 data=list(csv.DictReader(f))
 for m in 'ABCD':
  cases=[r for r in data if r['model']==m and r['expected'] not in ('mouth','user','empty')]
  print(m,len(cases),[sum(r['matched']=='true' and int(r['delayMs'])<=d for r in cases) for d in [500,1000,2000,7500]])
