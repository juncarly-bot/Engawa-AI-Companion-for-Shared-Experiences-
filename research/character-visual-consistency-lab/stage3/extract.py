from pathlib import Path
import base64,hashlib,json
from playwright.sync_api import sync_playwright
stage=Path('../stage2/Engawa-Stage2.html')
A=Path('../../../engawa/app/src/main/assets/engawa/webp512/expressions')
B=Path('.build')
B.mkdir(exist_ok=True)
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 page=b.new_page()
 page.set_content(stage.read_text())
 page.wait_for_selector('canvas',timeout=5000)
 pack=page.evaluate('pack')
 assert len(pack)==27
 for n,p in sorted(pack.items()):
  data=base64.b64decode(p.split(',')[1])
  assert (A/(n+'.webp')).read_bytes()==data
  modes=['original','s2']
  if page.evaluate('n=>names.includes(n)',n):modes.append('s1')
  for mode in modes:
   data=page.evaluate("""([n,m])=>{
   let c=canvas()
   c.drawImage(m==='original'?art[n]:m==='s1'?compose(n).out.canvas:face(n).canvas,0,0)
   const bytes=c.getImageData(0,0,512,512).data
   let chunks=[]
   for(let i=0;i<bytes.length;i+=8192)chunks.push(String.fromCharCode(...bytes.subarray(i,i+8192)))
   return btoa(chunks.join(''))
   }""",[n,mode])
   (B/(n+'.'+mode)).write_bytes(base64.b64decode(data))
 print('Stage 2 HTML matches all',len(pack),'original WebPs')
 b.close()
