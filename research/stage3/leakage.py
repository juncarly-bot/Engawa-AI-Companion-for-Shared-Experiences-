"""Compare content, parent, people and layout identities. Run only in audit storage."""
from benchmark import *
import io,re,wave,sys,itertools
from PIL import Image
def tokens(t):
    t=re.sub(r'[\W_]+','',norm(t))
    return {t[i:i+5] for i in range(max(1,len(t)-4))}
def fingerprint(e):
    if e['modality']=='text':return tokens(e['text'])
    b=io.BytesIO(base64.b64decode(e['text']))
    if e['modality']=='png':
        z=list(Image.open(b).convert('L').resize((9,8)).get_flattened_data())
        return {i for i in range(72) if i%9<8 and z[i]>z[i+1]}
    with wave.open(b) as f:
        return {hashlib.sha256(f.readframes(800)).hexdigest() for _ in range((f.getnframes()+799)//800)}
def scan(works,strict=False):
    findings=[];cache=defaultdict(list);owners={}
    for w in works:
        for field in ('work','family','people','layout','series','genre','source_hash'):
            v=w.get(field)
            if strict:require(v,'missing '+field)
            if not v:continue
            for item in v if isinstance(v,list) else [v]:
                key=(field,norm(item))
                if owners.setdefault(key,w['split'])!=w['split']:findings.append(('cross',field))
        for e in w['events']+[dict(text=q['text'],modality='question') for q in w['questions']]:
            mode=e['modality'];v=tokens(e['text']) if mode=='question' else fingerprint(e)
            for other,group,u in cache[mode]:
                if other==w['work'] and group==w['split']:continue
                same=len(v^u)<=6 if mode=='png' else len(v&u)/max(1,len(v|u))>=.8
                if same:findings.append(('within' if w['split']==group else 'cross',mode))
            cache[mode].append((w['work'],w['split'],v))
    return findings
if __name__=='__main__':
    from collections import Counter
    z=scan(load(sys.argv[1]));print(Counter(z))
    if any(k=='cross' for k,m in z):sys.exit(1)
