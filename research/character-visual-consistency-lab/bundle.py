"""Build a single static proofing page from the project's licensed local package."""
import base64,json
from pathlib import Path
root=Path('../../engawa/app/src/main/assets/engawa')
data={}
for n in 'idle curious angry blink confused pout smug talk_large talk_small blush_cheeks tear_drops'.split():
 path=root/('expansion/layers' if n in ('tear_drops','blush_cheeks') else 'webp512/expressions')/(n+'.webp')
 data[n]='data:image/webp;base64,'+base64.b64encode(path.read_bytes()).decode()
js=Path('compose.js').read_text()
js=js[:js.index('im.src=root')]+'im.src=pack[n]'+js[js.index(';await im.decode()'):]
page=Path('proof.html').read_text().replace('<script src=compose.js></script>','<details><summary>利用条件</summary><pre style="white-space:pre-wrap">'+(root/'LICENSE.md').read_text()+'</pre></details><script>const pack='+json.dumps(data)+'\n'+js+'</script>')
Path('Engawa-proof.html').write_text(page)
