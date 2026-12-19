import numpy as np,csv,json
from pathlib import Path
B=Path('.build')
def load(n,k):return np.fromfile(B/(n+'.'+k),dtype=np.uint8).reshape(512,512,4).astype(float)
def stats(a):
 z=a[201:240,249:373,:3]
 # texture frequency and hot spot contrast within the two fixed eye ROIs
 g=z[:,:,1]
 grad=np.hypot(*np.gradient(g))
 lap=np.abs(4*g[1:-1,1:-1]-g[:-2,1:-1]-g[2:,1:-1]-g[1:-1,:-2]-g[1:-1,2:])
 red=(z[:,:,0]-g>38)&(z[:,:,2]-g>10)
 return np.array([grad.mean(),lap.mean(),np.percentile(grad,95),red.sum(),g[red].std() if red.any() else 0,((g>215)&(z[:,:,2]>216)).sum()])
def feat(a):
 z=a[181:264,249:373,:3]
 return np.array([[np.mean(k[:,:,1]<78),np.mean(k[:,:,0]-k[:,:,1]>48)] for r in np.array_split(z,10) for k in np.array_split(r,15,axis=1)]).flatten()
def compare(a,b):
 x=a[201:240,249:373,1];y=b[201:240,249:373,1]
 return np.corrcoef(x.flatten(),y.flatten())[0,1]
base=load('idle','original')
ids=[x['id']for x in csv.DictReader(open('regions.csv'))]
assert len(set(ids))==27
with open('quality.csv','w') as fp:
 w=csv.writer(fp,lineterminator='\n')
 w.writerow('id version eyeGradient laplacian p95edge pinkArea pinkStd brightArea eyeCorr outerChanged below266Changed'.split())
 for n in ids:
  a=load(n,'original')
  for mode in ('original','s1','s2','proof'):
   if not (B/(n+'.'+mode)).exists():continue
   b=load(n,mode)
   d=np.any(base!=b,axis=2);below=int(d[266:].sum());d[153:266,226:390]=False
   if mode=='proof':
    assert not d.any() and not below
    if n.startswith('talk_'):
     d=np.any(load('idle','proof')!=b,axis=2);d[241:266,294:335]=False;assert not d.any()
   w.writerow([n,mode,*np.round(stats(b),3),round(compare(a,b),4),int(d.sum()),below])
common='curious angry confused pout smug blink talk_small talk_large'.split()
with open('summary.csv','w') as fp:
 w=csv.writer(fp,lineterminator='\n')
 w.writerow('version n meanEyeCorr meanAbsGradientError meanAbsLaplacianError meanAbsPinkAreaError meanPairDistance'.split())
 for mode in ('original','s1','s2','proof'):
  a=[load(n,'original') for n in common];b=[load(n,mode)for n in common]
  corr=np.mean([compare(x,y)for x,y in zip(a,b)])
  loss=np.mean([abs(stats(x)-stats(y))for x,y in zip(a,b)],axis=0)
  features=[feat(x)for x in b[:5]]
  pairs=[np.linalg.norm(f-g)for i,f in enumerate(features)for g in features[:i]]
  assert np.isfinite(pairs).all()
  w.writerow([mode,len(b),*np.round([corr,loss[0],loss[1],loss[3],np.mean(pairs)],4)])
# Read existing measurements only. No motion is rendered.
old=json.loads(Path('../../embodied-intelligence-lab/preview-data.js').read_text()[13:].strip().rstrip(';'))
with open('trace_audit.csv','w') as fp:
 w=csv.writer(fp,lineterminator='\n');w.writerow('model samples pathChanges poseSamples blinkSamples mouthSamples blinkAndMouth previousPathWithin200ms'.split())
 for m in 'ABCD':
  counts=np.zeros(7,dtype=int)
  for scene in old:
   frames=scene[m]['frames']
   for i,row in enumerate(frames):
    prev=frames[i-1] if i else row
    assert row[0]==i*100
    counts+=[1,prev[2]!=row[2],not row[2].startswith('expressions/'),bool(row[10]),row[11]>0,row[10] and row[11]>0,i>=2 and frames[i-2][2]==row[2]!=prev[2]]
  w.writerow([m,*counts])
