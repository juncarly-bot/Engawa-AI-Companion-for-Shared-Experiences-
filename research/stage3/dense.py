"""Run from pristine Stage 2 directory. Supply local ruri-v3-30m directory."""
import sys, json
from pathlib import Path
sys.path.insert(0,str(Path('scripts').resolve()))
from run_stage2_controlled import Embedder, M_v1, P1V2, QueryInput, load_records_jsonl
model=Embedder(sys.argv[1], device='cpu')
for seed in (42,101,202,303,404):
    d=Path('data/controlled_v2')/f'seed{seed}'
    r=load_records_jsonl(d/'records.jsonl')
    q=[QueryInput(**json.loads(x)) for x in (d/'queries.jsonl').read_text().splitlines()]
    model([x.text for x in q],role='query')
    for name,cls in [('M_v1_dense',M_v1),('P1_v2_no_decay_dense',P1V2)]:
        m=cls(r,embedder=model,use_dense=True)
        for x in q:
            print(json.dumps(dict(seed=seed,system=name,qid=x.id,top10=m.rank(x,10))))
