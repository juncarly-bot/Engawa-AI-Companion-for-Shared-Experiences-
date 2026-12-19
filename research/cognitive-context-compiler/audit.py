import csv,collections
bad=collections.defaultdict(dict); seen=collections.Counter()
for x in csv.reader(open('.build/input'),delimiter='\t'):
 if x[0]=='Q':i=x[1];now,cap=map(int,x[2:4]);continue
 reason='available' if int(x[3])>now else 'media' if int(x[2])>cap else x[6] if x[6]!='valid' else 'expired' if 0<int(x[11])<now else ''
 if reason:bad[i][x[1]]=reason;seen[reason]+=1
leaks=collections.Counter()
for i,m,c,u,t,s,f in csv.reader(open('.build/out'),delimiter='\t'):
 for k in s.split(','):
  if k in bad[i]:leaks[m,bad[i][k]]+=1
with open('exclusions.csv','w') as f:
 print('reason,excludedRows,selectedAcrossRuns',file=f)
 for k,v in seen.items():print(k,v,sum(leaks[m,k] for m in 'ABCDEFGH'),file=f,sep=',')
assert not sum(leaks.values())
