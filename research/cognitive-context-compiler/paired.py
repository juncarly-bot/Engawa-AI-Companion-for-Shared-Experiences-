from score import labels,read
import csv
D={(i,m,int(c)):(int(u),set(s.split(','))-{''})for i,m,c,u,t,s,f in read('out')}
with open('paired.csv','w') as file:
 w=csv.writer(file,lineterminator='\n')
 w.writerow(['model','cap','lostVsA','gainedVsA','lostQuestions','sameOrBetterQuestions','meanSavingVsA_pct','savingOnBothComplete_pct','bothCompleteN'])
 for m in 'BCDEFGH':
  for cap in (256,512,1024,2048,4096):
   lost=gain=cnt=a=b=x=y=n=0
   for i,(_,_,gold) in labels.items():
    u,s=D[i,'A',cap];v,t=D[i,m,cap];a+=u;b+=v
    lost+=len((s&gold)-t);gain+=len((t&gold)-s)
    cnt+=bool((s&gold)-t)
    if gold and gold<=s&t:x+=u;y+=v;n+=1
   w.writerow([m,cap,lost,gain,cnt,sum(bool(z[2]) for z in labels.values())-cnt,round(100*(1-b/a),2),round(100*(1-y/x),2) if x else '',n])
with open('dynamic.csv','w') as f:
 print('level,cases,units,kept,required',file=f)
 auto=list(read('auto'))
 for level in '234':
  rows=[(int(u),set(ids.split(',')),labels[i][2])for i,l,u,ids in auto if l==level]
  print(level,len(rows),sum(u for u,s,g in rows),sum(len(s&g)for u,s,g in rows),sum(len(g)for u,s,g in rows),file=f,sep=',')
