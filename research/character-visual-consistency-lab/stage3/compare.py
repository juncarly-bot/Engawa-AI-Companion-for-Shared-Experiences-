from pathlib import Path
import base64,csv
from playwright.sync_api import sync_playwright
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 p=b.new_page()
 p.evaluate("""()=>{window.c=document.createElement('canvas');c.width=992;c.height=1240;window.g=c.getContext('2d');g.fillStyle='#212537';g.fillRect(0,0,992,1240);g.font='bold 18px sans-serif';g.fillStyle='#ffd3da';['原画','Stage 1','Stage 2','Stage 3'].forEach((s,i)=>g.fillText(s,120+i*217,35))}""")
 for i,n in enumerate('curious angry confused pout smug blink talk_small talk_large'.split()):
  for j,mode in enumerate(('original','s1','s2','proof')):
   a=Path('.build/'+n+'.'+mode).read_bytes()
   raw=b''.join(a[(y*512+220)*4:(y*512+400)*4] for y in range(160,280))
   p.evaluate("""([i,j,n,b])=>{let img=new ImageData(Uint8ClampedArray.from(atob(b),x=>x.charCodeAt(0)),180,120)
   g.putImageData(img,116+j*217,54+i*145);g.fillText(n,7,118+i*145)}""",[i,j,n,base64.b64encode(raw).decode()])
 p.evaluate("""()=>g.fillText('東北イタコ © SSS LLC　非公式・非商用研究　 /　 原寸 512 px 座標の部分比較',25,1220)""")
 Path('texture.png').write_bytes(base64.b64decode(p.evaluate('c.toDataURL()').split(',')[1]))
 b.close()
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 p=b.new_page()
 p.evaluate("""()=>{window.c=document.createElement('canvas');c.width=960;c.height=944;window.g=c.getContext('2d');g.fillStyle='#212537';g.fillRect(0,0,960,944);g.font='bold 15px sans-serif';g.fillStyle='#ffd3da'}""")
 for i,path in enumerate(sorted(Path('.build').glob('*.proof'))):
  a=path.read_bytes()
  raw=b''.join(a[(y*512+220)*4:(y*512+400)*4] for y in range(160,280))
  p.evaluate("""([i,n,b])=>{let img=new ImageData(Uint8ClampedArray.from(atob(b),x=>x.charCodeAt(0)),180,120)
  let x=6+(i%5)*192,y=8+Math.floor(i/5)*150;g.putImageData(img,x,y);g.fillText(n,x,y+139)}""",[i,path.stem,base64.b64encode(raw).decode()])
 p.evaluate("""()=>g.fillText('Stage 3   /   東北イタコ © SSS LLC　非公式・非商用研究',15,927)""")
 Path('registered.png').write_bytes(base64.b64decode(p.evaluate('c.toDataURL()').split(',')[1]))
 b.close()
