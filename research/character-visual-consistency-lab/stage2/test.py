from playwright.sync_api import sync_playwright
from pathlib import Path
import base64,json
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 p=b.new_page()
 p.on('pageerror',lambda e:print(e))
 p.set_content(Path('Engawa-Stage2.html').read_text())
 p.wait_for_selector('canvas',timeout=5000)
 p.add_script_tag(content=Path('../compose.js').read_text().replace('const src={},','const src=art,'))
 p.add_script_tag(content=Path('boards.js').read_text())
 for name in ('all','focus'):
  Path(name+'.png').write_bytes(base64.b64decode(p.evaluate('board("'+name+'")').split(',')[1]))
 b.close()
