from playwright.sync_api import sync_playwright
from pathlib import Path
import base64,json
with sync_playwright() as pw:
 b=pw.chromium.launch(executable_path='/usr/bin/chromium',args=['--disable-gpu'])
 p=b.new_page()
 p.on('pageerror',lambda e:print(e))
 p.set_content(Path('Engawa-Stage2.html').read_text())
 p.wait_for_selector('canvas',timeout=5000)
 p.add_script_tag(content=Path('boards.js').read_text())
 for name in ('all','focus'):
  Path(name+'.png').write_bytes(base64.b64decode(p.evaluate('board("'+name+'")').split(',')[1]))
 p.add_script_tag(content=Path("qa.js").read_text())
 result=p.evaluate("qa()")
 print(result["checks"],result["stage1"],result["stage2"])
 Path("qa.json").write_text(json.dumps(result,indent=2))
 assert not any(result["checks"].values())
 p.evaluate("survey()")
 assert p.locator("fieldset").count()==10 and p.locator("fieldset select").count()==40
 b.close()
