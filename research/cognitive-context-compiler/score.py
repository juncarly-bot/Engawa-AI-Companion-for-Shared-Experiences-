import csv,collections,math
def read(p):return csv.reader(open('.build/'+p),delimiter='\t')
labels={i:(ds,split,set(g.split(','))-{'-'}) for i,ds,split,g in read('labels')}
groups=collections.defaultdict(list)
for i,m,c,u,t,s,f in read('out'):
 ds,split,g=labels[i]
 ids=set(s.split(','))-{''};full=set(f.split(','))-{''}
 for name in ('all',ds+'_'+split):
  groups[name,m,int(c)].append((g,ids,full,int(u),int(t)))
head='source model limit cases positive required kept completeText recallPct fullTextPct extraPct multiN multiAllPct avgUnits p95ms assumedUSDper1000'.split()
def pct(a,b):return round(a*100/b,2) if b else ''
with open('MODEL_COMPARISON.csv','w') as a,open('ABLATION_RESULTS.csv','w') as b,open('BY_SOURCE.csv','w') as d:
 ma,ab,by=[csv.writer(z,lineterminator='\n') for z in [a,b,d]]
 for w in ma,ab,by:w.writerow(head)
 for (name,m,c),v in sorted(groups.items()):
  n=len(v);pos=[z for z in v if z[0]];mult=[z for z in v if len(z[0])>1]
  gold=sum(len(g) for g,*_ in pos);k=sum(len(g&s) for g,s,*_ in pos);full=sum(len(g&f) for g,s,f,*_ in pos)
  total=sum(len(s) for g,s,*_ in pos);units=sum(x[3] for x in v)/n
  row=[name,m,c,n,len(pos),gold,k,full,pct(k,gold),pct(full,gold),pct(total-k,total),len(mult),pct(sum(g<=s for g,s,*_ in mult),len(mult)),round(units,2),round(sorted(x[-1] for x in v)[math.ceil(.95*n)-1]/1e6,4),round(units*.3/1000,5)]
  if name=='all':
   ma.writerow(row)
   if m in "CDEFGH":ab.writerow(row)
  else:by.writerow(row)
