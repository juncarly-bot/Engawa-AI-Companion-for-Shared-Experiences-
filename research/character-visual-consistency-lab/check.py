import threading,os,json,base64
from http.server import SimpleHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
from playwright.sync_api import sync_playwright
class Server(SimpleHTTPRequestHandler):
 def __init__(self,*a,**kw):super().__init__(*a,directory='../..',**kw)
 def log_message(self,*a):pass
server=ThreadingHTTPServer(('127.0.0.1',0),Server)
threading.Thread(target=server.serve_forever,daemon=True).start()
with sync_playwright() as p:
 b=p.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 page=b.new_page()
 page.on('pageerror',lambda e:print(e))
 page.goto('http://127.0.0.1:%d/research/character-visual-consistency-lab/proof.html'%server.server_port)
 page.wait_for_function('()=>!document.querySelector("button").disabled',timeout=5000)
 for name,code in [('detail',"""()=>{
 let a=document.createElement('canvas');a.width=960;a.height=520;let c=a.getContext('2d')
 names.forEach((s,i)=>c.drawImage(compose(s).out.canvas,238,175,150,95,i%3*320,Math.floor(i/3)*172,300,170))
 return a.toDataURL()}""")]:
  Path('.build/'+name+'.png').write_bytes(base64.b64decode(page.evaluate(code).split(',')[1]))
 page.add_script_tag(path="boards.js")
 for fn in ["catalog","compare"]:
  Path(fn+".png").write_bytes(base64.b64decode(page.evaluate(fn+"()").split(",")[1]))
 res=page.evaluate("examine()")
 res["costs"]=page.evaluate("costs()")
 print(res)
 Path("proof_metrics.json").write_text(json.dumps(res,indent=2))
 assert all(not any(r[k] for k in ("body","err","blink","fringeErr")) for r in res["cases"])
 b.close()
server.shutdown()
