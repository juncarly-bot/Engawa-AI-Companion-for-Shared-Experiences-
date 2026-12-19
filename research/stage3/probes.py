"""Run inside the disposable Stage 2 copy after compilation."""
import sys, tempfile,json,dataclasses
from pathlib import Path
sys.path.insert(0,str(Path('scripts').resolve()))
from run_stage2_controlled import M_v1,QueryInput,Record,run_java,find_json_jar,load_records_jsonl
d=Path('data/controlled_v2/seed42')
r=load_records_jsonl(d/'records.jsonl')
q=[QueryInput(**json.loads(x)) for x in (d/'queries.jsonl').read_text().splitlines()]
with tempfile.TemporaryDirectory() as folder:
    p=Path(folder)
    def run(records,queries):
        for file,rows in [('r',records),('q',queries)]:
            (p/file).write_text(''.join(json.dumps(dataclasses.asdict(x))+'\n' for x in rows))
        return run_java(p/'r',p/'q',p/'out',find_json_jar())
    original=run(r,q)
    six=run(r,[dataclasses.replace(x,top_k=6) for x in q])
    print('k6 difference',sum(six[x.id]!=original[x.id][:6] for x in q))
    r0=[Record(id='a',text='水門の点検が始まる',work='A',episode=1,pos=10,recorded_at=10),
        Record(id='b',text='灯台の当番が交代する',work='A',episode=1,pos=20,recorded_at=20)]
    x=QueryInput(id='x',text='水門の点検 灯台の当番',work='A',cap_pos=30,now_ms=50,top_k=10)
    initial=run(r0,[x])
    print('base',initial)
    for phrase in ('水門の点検','灯台の当番'):
        extra=[Record(id=str(i),text=phrase+'追加資料'+str(i),work='A',episode=2,pos=90+i,recorded_at=40) for i in range(12)]
        print('cap-only future',phrase,run(r0+extra,[x]))
    y=dataclasses.replace(x,text='第2話の水門の点検')
    later=Record(id='c',text='別の場所',work='A',episode=2,pos=100,recorded_at=200)
    print('episode gate',M_v1(r0).rank(y),M_v1(r0+[later]).rank(y))
