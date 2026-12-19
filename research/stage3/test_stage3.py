import unittest,tempfile,os
from stress import *
from blind import pack
from leakage import scan
def sample():
    return vars(__import__('build').story(1,Path('scenes.tsv').read_text().splitlines()[1].split('\t')))
def work():
    x=sample();x.update(work='one',split='dev',title=x['name']);return x
class Test(unittest.TestCase):
    def test_perfect_and_refusal(self):
        w=work();validate([w])
        p={q['qid']:dict(qid=q['qid'],answer=q['answer'],ids=q['sets'][0] if q['sets'] else []) for q in w['questions']}
        self.assertEqual(evaluate([w],p)[w['kind']]['overall']['success'],1)
        for y in p.values():y.update(answer=None,ids=[])
        r=evaluate([w],p)[w['kind']]['overall']
        self.assertEqual((r['success'],r['coverage'],r['conditional']),(.2,0,None))
        with self.assertRaises(ValueError):evaluate([w],{})
        list(p.values())[0].update(answer='a',ids=['forged'])
        with self.assertRaises(ValueError):evaluate([w],p)
    def test_wrong_holder(self):
        w=work()
        q=w['questions'][-9]
        bad=w['events'][0]['id']
        q['forbid']=[bad]
        validate([w])
        p={x['qid']:dict(qid=x['qid'],answer=x['answer'],ids=list(x['sets'][0]) if x['sets'] else []) for x in w['questions']}
        p[q['qid']]['ids'].append(bad)
        self.assertEqual(evaluate([w],p)[w['kind']]['overall']['success'],39/40)
    def test_split(self):
        w=work();z=dict(w,split='test')
        self.assertIn(('cross','work'),scan([w,z]))
        with self.assertRaises(ValueError):scan([w],strict=True)
    def test_prefix(self):
        w=work();q=w['questions'][0];a=request(w['events'],q)
        self.assertEqual(len(a['events']),1)
        self.assertFalse(set(a)&{'sets','skill','accept','work','incorrect'})
        w['events'][-1]['text']='changed'
        self.assertEqual(a,request(w['events'],q))
    def test_stress(self):
        w=work()
        for mode in MODES:
            v=change(w,mode);self.assertEqual(validate([v]),40)
            self.assertEqual(v['split'],w['split'])
            self.assertTrue(v['events']!=w['events'] or [q['text'] for q in v['questions']]!=[q['text'] for q in w['questions']],mode)
    def test_blind(self):
        a,k=pack(json.loads(Path('demo.json').read_text()))
        self.assertNotIn('policy1',str(a))
        self.assertEqual(set(k),{x['id'] for x in a})
    def test_freeze(self):
        from freeze import receipt
        with tempfile.TemporaryDirectory() as p:
            for n in ('run.sh','config.json','requirements.lock'):(Path(p)/n).write_text('v1')
            a=receipt(p);(Path(p)/'run.sh').write_text('v2')
            self.assertNotEqual(a,receipt(p))
    def test_paired(self):
        from paired import compare
        rows=[dict(kind='dummy',genre=i//4,work=i,candidate=.875,java=.75) for i in range(32)]
        self.assertEqual(compare(rows,True)['interval'],[.125,.125])
        with self.assertRaises(ValueError):compare(rows[:4],True)
if __name__=='__main__':unittest.main()
