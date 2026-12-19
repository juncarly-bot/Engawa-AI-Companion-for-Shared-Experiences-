from pathlib import Path
import json,base64,hashlib,csv
A=Path('../../../engawa/app/src/main/assets/engawa')
assets=list(csv.DictReader(open('../assets.csv')))
assert len(assets)==159
for e in assets:assert hashlib.sha256((A/e['path']).read_bytes()).hexdigest()==e['sha256']
pack={p.stem:'data:image/webp;base64,'+base64.b64encode(p.read_bytes()).decode()for p in (A/'webp512/expressions').glob('*.webp')}
assert len(pack)==27
html=Path('index.html').read_text().replace('<script src="pack.js"></script>','<script>const pack='+json.dumps(pack,sort_keys=True)+'</script>').replace('<script src="portrait.js"></script>','<script>'+Path('portrait.js').read_text()+'</script>').replace('</html>','<details><summary>利用条件</summary><pre>'+(A/'LICENSE.md').read_text()+'</pre></details></html>')
Path('Engawa-Stage2.html').write_text(html)
# Include Stage 1 in the local blind-review section, namespaced to avoid global collisions.
old=Path('../compose.js').read_text().replace('const src={},','const src=art,')
html=html.replace('</html>','<details id="survey"><summary>匿名評価を開始</summary><button onclick="survey()">10枚を無作為に配置</button></details><script>'+old+'\n'+Path('review.js').read_text()+'</script></html>')
Path('Engawa-Stage2.html').write_text(html)
