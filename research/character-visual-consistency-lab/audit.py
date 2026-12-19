"""Read-only raster measurements. Coordinates at original resolution."""
from pathlib import Path
from PIL import Image
import numpy as np, csv,json,hashlib
from scipy.ndimage import label,find_objects
A=Path('../../engawa/app/src/main/assets/engawa')
def read(p):return np.array(Image.open(A/p).convert('RGBA'))
base=read('webp512/expressions/idle.webp')
def rect(mask,dx=0,dy=0):
 y,x=np.where(mask)
 if not len(y):return '-'
 return ':'.join(map(str,[x.min()+dx,y.min()+dy,x.max()+dx+1,y.max()+dy+1]))
def roi(im,x,y,X,Y):
 r,g,b,a=im[y:Y,x:X].astype(int).transpose(2,0,1)
 dark=(r<110)&(g<90)&(b<120)&(a>=200)
 iris=(r>g+36)&(b>g+12)&(r>b+5)&(a>=200)
 ids,n=label(iris)
 if not n:return [rect(dark,x,y),'-',0,'-',0]
 cluster=ids==np.argmax(np.bincount(ids.ravel())[1:])+1
 color=np.median(im[y:Y,x:X,:3][cluster],axis=0).astype(int)
 white=(r>240)&(g>224)&(b>228)&(a>200)
 yy,xx=np.where(cluster)
 return [rect(dark,x,y),rect(cluster,x,y),int(cluster.sum()),'#%02x%02x%02x'%tuple(color),int(white[yy.min():yy.max()+1,xx.min():xx.max()+1].sum())]
def diff(im,other):
 return np.max(np.abs(im.astype('int16')-other.astype('int16')),axis=2)>24
def composite(im):
 return np.round(im[:,:,:3]*(im[:,:,3:]/255)+128*(1-im[:,:,3:]/255)).astype('uint8')
B=composite(base);cache={}
with open('assets.csv','w') as f:
 w=csv.writer(f,lineterminator='\n')
 w.writerow('path bytes sha256 size alphaBox solidBox footCenterX bottomY deltaAnchorX deltaAnchorY softPx edgePx inkPx nonFaceDiff24 underChinDiff24 faceProbe'.split()+[s+k for s in ('left','right') for k in ('Ink','Pink','Area','RGB','Light')]+['browL','browR','mouthInk','hairZoneDiff24'])
 for p in sorted(A.rglob('*.webp')):
  name=str(p.relative_to(A));im=read(name);a=im[:,:,3];solid=a>=128
  assert im.shape==(512,512,4)
  y,x=np.where(solid if solid.any() else a>0);bottom=int(y.max())+1;cx=round(float(np.median(x[y>=bottom-8])),1)
  flat=composite(im);cache[name]=flat
  d=diff(flat,B);hair=int(d[139:203,278:304].sum());under=int(d[280:].sum());d[155:280,221:387]=False
  row=[name,p.stat().st_size,hashlib.sha256(p.read_bytes()).hexdigest(),'512x512',rect(a>0),rect(solid),cx,bottom,cx-256,bottom-486,int(((a>0)&(a<255)).sum()),int(solid[[0,-1]].sum()+solid[:,[0,-1]].sum()),int(((flat.max(axis=2)<110)&solid).sum()),int(d.sum()),under,'frontal' if '/expressions/' in name else 'unregistered']
  w.writerow(row+roi(im,246,208,302,246)+roi(im,322,204,372,242)+[roi(im,*box)[0]for box in [(266,177,297,208),(312,177,350,204),(286,245,339,269)]]+[hair])
assert len(cache)==159
catalog=json.load(open('../embodied-intelligence-lab/ANIMATION_CATALOG.json'))
assert len(set(z['id'] for z in catalog))==53 and sum(len(z['frames']) for z in catalog)==190
with open('cuts.csv','w') as f:
 w=csv.writer(f,lineterminator='\n');w.writerow('pack id index previous next durationMs changedPx24 below280Px24 meanAbs'.split())
 for z in catalog:
  prev='webp512/expressions/idle.webp'
  for i,fr in enumerate(z['frames']):
   name=fr['path'];u,v=cache[prev],cache[name];d=diff(u,v)
   w.writerow([z['pack'],z['id'],i,prev,name,fr['ms'],int(d.sum()),int(d[280:].sum()),round(float(abs(u.astype('int16')-v).mean()),3)])
   prev=name
