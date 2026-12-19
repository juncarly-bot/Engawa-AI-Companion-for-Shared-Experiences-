"""Development-only signal probes. No fitted parameters. Not a cognition score."""
from stress import *
import array
def predict(x):
    # Two deliberately narrow sensors. Neither sees gold, work, qtype, or filenames.
    def bytes_of(e):return base64.b64decode(e['text'])
    waves=[e for e in x['events'] if e['modality']=='wav']
    screens=[e for e in x['events'] if e['modality']=='png']
    if x['text'].startswith('確認音の高さ') and waves:
        e=waves[-1]
        with wave.open(io.BytesIO(bytes_of(e))) as f:
            samples=array.array('h',f.readframes(f.getnframes()))
        def crossings(z):return sum(a<=0<b for a,b in zip(z,z[1:]))
        a,b=crossings(samples[:len(samples)//2]),crossings(samples[len(samples)//2:])
        if min(a,b)>5 and a!=b:return ('上昇' if b>a else '下降'),[e['id']]
    if x['text'].startswith('最初の画面で白線入り') and screens:
        e=screens[0];im=Image.open(io.BytesIO(bytes_of(e)))
        # Fixed-coordinate baseline intentionally reveals resolution and framing sensitivity.
        if im.width>=201 and im.height>77:
            l,r=[im.getpixel((i,77))==(255,255,255) for i in [40,200]]
            if l!=r:return ('左' if l else '右'),[e['id']]
    return None,[]
def measure(works):
    c=defaultdict(lambda:dict(n=0,hit=0,answered=0,answerable=0))
    for w in works:
        for q in w['questions']:
            if not q['text'].startswith(('確認音の高さ','最初の画面で白線入り')):continue
            a,ids=predict(request(w['events'],q))
            r=c['tone' if '確認音' in q['text'] else 'stripe']
            r['n']+=1;r['answered']+=int(a is not None);r['answerable']+=int(bool(q['accept']))
            r['hit']+=int(a in q['accept'] and ids in q['sets'] if q['accept'] else a is None)
    return c
if __name__=='__main__':
    works=[w for w in load(sys.argv[1]) if w['kind']=='synthetic_environment']
    print(json.dumps({m:measure(works if m=='base' else [change(w,m) for w in works]) for m in ['base']+MODES},indent=2))
