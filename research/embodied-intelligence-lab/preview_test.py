from playwright.sync_api import sync_playwright
from http.server import ThreadingHTTPServer,SimpleHTTPRequestHandler
import threading,shutil
server=ThreadingHTTPServer(('127.0.0.1',0),SimpleHTTPRequestHandler)
threading.Thread(target=server.serve_forever,daemon=True).start()
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path=shutil.which('chromium'),args=['--disable-gpu'])
 p=b.new_page()
 errors=[]
 p.on('pageerror',lambda exc:errors.append(str(exc)))
 p.goto('http://127.0.0.1:%d/preview.html'%server.server_port)
 assert p.locator('#scene option').count()==30
 p.select_option('#scene','1')
 p.evaluate('t=6300')
 p.get_by_text("victory_comeback",exact=False).first.wait_for(timeout=3000)
 p.click('#blind')
 assert p.is_hidden('#m0') and p.is_visible('#judge')
 p.click('#play')
 p.wait_for_timeout(400);assert p.evaluate("t")>100
 p.click('#blind')
 p.evaluate("scenes.forEach(s=>['A','B','C','D'].forEach(m=>{m0.value=m; for(t=0;t<24000;t+=500)draw(panels[0],0,s)}));t=0")
 assert not errors,errors
 print('preview OK')
 b.close()
server.shutdown()
