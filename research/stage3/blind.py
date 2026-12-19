"""Generate a blinded two-arm packet on an evaluator-only machine."""
import argparse,json,secrets
from pathlib import Path
def pack(rows):
    public=[];key={}
    for row in rows:
        candidates=list(row['candidates'].items())
        if len(candidates)!=2 or not all(isinstance(t,str) and t.strip() for _,t in candidates):raise ValueError('two candidates required')
        secrets.SystemRandom().shuffle(candidates)
        nonce=secrets.token_hex(12)
        public.append(dict(id=nonce,scene=row['scene'],choices=[x[1] for x in candidates]))
        key[nonce]=dict(scene_id=row['scene_id'],arms=[x[0] for x in candidates])
    secrets.SystemRandom().shuffle(public)
    return public,key
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('input');p.add_argument('packet');p.add_argument('key');a=p.parse_args()
    pub,key=pack(json.loads(Path(a.input).read_text()))
    for f,obj in [(a.key,key),(a.packet,pub)]:
        with open(f,'x') as h:json.dump(obj,h,ensure_ascii=False,indent=2)
