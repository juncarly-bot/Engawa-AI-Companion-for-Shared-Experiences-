"""Fetch allowlisted dev art only. Refuse changed assets, metadata rights or hashes."""
import hashlib,json,sys,urllib.request as http,datetime,time
from pathlib import Path
def sha(b):return hashlib.sha256(b).hexdigest()
def download(url):
    with http.urlopen(url,timeout=30) as r:
        if not r.url.startswith('https://images.metmuseum.org/'):raise ValueError('image host')
        return r.read()
def run(cache,register=False):
    p=Path(cache);p.mkdir(exist_ok=True,parents=True)
    ledger=Path('art_sources.json')
    old={} if register else json.loads(ledger.read_text())
    result={}
    for row in Path('art.tsv').read_text().splitlines():
        i=row.split()[0]
        url='https://collectionapi.metmuseum.org/public/collection/v1/objects/'+i
        meta=p/i;img=p/(i+'.jpg')
        if not meta.exists():
            meta.write_bytes(http.urlopen(url,timeout=30).read());time.sleep(.25)
        r=json.loads(meta.read_bytes())
        src=r['primaryImageSmall']
        if r['objectID']!=int(i) or r['isPublicDomain'] is not True or not src.startswith('https://images.metmuseum.org/'):
            raise ValueError('not approved')
        if not img.exists():img.write_bytes(download(src))
        h=sha(img.read_bytes())
        if register:
            result[i]=dict(url=src,source=url,sha256=h,license='CC0-1.0',title=r['title'],
              terms='https://www.metmuseum.org/about-the-met/policies-and-documents/open-access',
              acquired=datetime.datetime.fromtimestamp(img.stat().st_mtime,datetime.timezone.utc).isoformat())
        elif h!=old[i]['sha256'] or src!=old[i]['url']:raise ValueError('asset drift '+i)
    if register:
        with ledger.open('x') as f:json.dump(result,f,ensure_ascii=False,indent=2)
if __name__=='__main__':run(sys.argv[1],'--register' in sys.argv)
