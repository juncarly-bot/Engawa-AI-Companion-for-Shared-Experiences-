"""Dev-only falsification controls. Never import these into an evaluated model."""
import json,sys,statistics,collections
from benchmark import load,validate,evaluate
from stress import MODES,change
from interface import request

def controls(root):
    works=list(load(root));validate(works)
    base=[w for w in works if w['kind']=='synthetic_environment']
    stability={}
    for mode in MODES:
        variants=[change(w,mode) for w in base]
        validate(variants)
        changed=label=0
        for w,v in zip(base,variants):
            for q,t in zip(w['questions'],v['questions']):
                assert t['parent_qid']==q['qid']
                a=request(w['events'],q);b=request(v['events'],t)
                changed+=a['events']!=b['events'] or a['text']!=b['text']
                label+=q['accept']!=t['accept']
        stability[mode]=dict(n=320,visible_change=changed,target_change=label)
    # Negative control: copy earlier template's short answer with no evidence.
    # Its joint score must be zero. This is a diagnostic of question overlap only.
    copy=[]
    for w in base:
        other={q['text']:q['answer'] for a in base if a!=w for q in a['questions']}
        for q in w['questions']:
            if q['accept']:copy.append(other.get(q['text']) in q['accept'])
    abstain={q['qid']:dict(qid=q['qid'],answer=None,ids=[]) for w in works for q in w['questions']}
    return dict(question_copy=dict(n=len(copy),text_hits=sum(copy)),
                refusal={k:r['overall'] for k,r in evaluate(works,abstain).items()},variants=stability)
if __name__=='__main__':print(json.dumps(controls(sys.argv[1]),indent=2))
