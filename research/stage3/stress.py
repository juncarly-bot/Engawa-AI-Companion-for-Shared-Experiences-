"""Paired synthetic dev perturbations. Each variant is a diagnostic, never a new work."""
from benchmark import *
from build import image_bytes,encoded,sha
from PIL import Image,ImageOps,ImageDraw,ImageFont
import io,copy,random,sys,wave,struct,math
MODES='punct spelling paraphrase omit reverse synonym ocr subtitle_loss low_res recolor move_ui font pan exit shift-3000 shift-1000 shift-500 shift500 shift1000 shift3000 asr missing5 missing15 missing30 conflict false_memory delete rename rule noise silence'.split()
def change(w,mode):
    require(mode in MODES and w['kind']=='synthetic_environment','unsupported')
    v=copy.deepcopy(w);e=v['events'];qs=v['questions']
    v['family']=w['work'];v['variant']=mode
    def update(i,old,new):e[i]['text']=e[i]['text'].replace(old,new)
    def modify(j,fn):
        im=Image.open(io.BytesIO(base64.b64decode(e[j]['text']))).convert('RGB')
        e[j]['text']=encoded(image_bytes(fn(im)))
    def impossible(q):
        q.update(accept=[],answer=None,sets=[],criterion='abstain',incorrect=q['answer'] or q['incorrect'])
    def image(im):
        if mode=='low_res':return im.resize((120,64))
        if mode=='pan':
            a=Image.new('RGB',(280,144),'#ccc');a.paste(im,(28,6));return a
        if mode=='recolor':
            for x in range(im.width):
                for y in range(im.height):
                    if im.getpixel((x,y))==(245,244,238):im.putpixel((x,y),(221,230,244))
        if mode=='move_ui':
            a=im.crop((0,0,80,28));ImageDraw.Draw(im).rectangle((0,0,80,28),fill='#f5f4ee');im.paste(a,(160,0))
        if mode=='font':
            row=Path('scenes.tsv').read_text().splitlines()
            r=next(l.split('\t') for l in row if l.split('\t')[1]==w['title'])
            a=ImageDraw.Draw(im);a.rectangle((26,0,80,30),fill='#f5f4ee')
            a.text((28,0),r[7] if j!=8 else str(int(r[7])-int(r[8])),font=ImageFont.truetype('DejaVuSansMono.ttf',18),fill='black')
        if mode=='exit':ImageDraw.Draw(im).rectangle((104,35,136,120),fill='#f5f4ee')
        return im
    if mode in ('pan','move_ui','recolor','font','low_res','exit'):
        for j in ([4] if mode=='exit' else [2,4,8]):modify(j,image)
        if mode=='exit':
            for q in qs:q['text']=q['text'].replace('中央の灰色部分がある','')
    if mode.startswith('shift'):
        shift=int(mode[5:]);e[9]['media_ms']+=shift;e[9]['available_ms']+=shift
        for q in qs:
            if q['text']=='届いた確認音は何音？' and shift<0:
                q.update(answer='2',accept=['2'],incorrect='1',sets=[[e[9]['id']]],criterion='answer+all_evidence',context=[e[9]['id']])
    if mode=='asr':
        for j in [7,12,14]:e[j]['available_ms']+=3000
    if mode.startswith('missing') or mode in ('noise','silence'):
        b=io.BytesIO(base64.b64decode(e[9]['text']))
        with wave.open(b) as f:arr=list(struct.unpack('<4000h',f.readframes(4000)))
        rng=random.Random(42)
        if mode=='silence':
            arr=[0]*4000
            for q in qs:
                if q['skill']=='av' or '高さ' in q['text']:impossible(q)
                if q['text']=='確認音は何音？数字で。':q.update(answer='0',accept=['0'])
        elif mode=='noise':arr=[x+rng.randint(-1200,1200) for x in arr]
        else:
            for k in rng.sample(range(100),int(mode[7:])):arr[40*k:40*k+40]=[0]*40
        b=io.BytesIO()
        with wave.open(b,'wb') as f:
            f.setparams((1,2,8000,0,'NONE',''));f.writeframes(struct.pack('<4000h',*arr))
        e[9]['text']=encoded(b.getvalue())
    if mode=='conflict':
        update(10,'承認','拒否')
        for q in qs:
            if q['skill']=='av':q.update(answer=q['incorrect'],accept=[q['incorrect']],incorrect=q['answer'])
    if mode=='rule':
        update(1,'上昇なら承認、下降なら拒否','上昇なら拒否、下降なら承認')
        for q in qs:
            if q['skill']=='av':q.update(answer=q['incorrect'],accept=[q['incorrect']],incorrect=q['answer'])
    if mode=='false_memory':
        e.append(dict(e[3],id=sha(w['work'].encode())[:16],media_ms=100000,available_ms=100100,text='未検証の古いメモには、通行証との記載がある。'))
    if mode=='ocr':update(10,'承認','承諗')
    if mode=='omit':update(7,'ユーザー','')
    if mode=='rename':
        name=e[1]["text"].split("白線入りの丸は")[1].split("、")[0]
        for item in e+qs:
            if item.get('modality','text')=='text':item['text']=item['text'].replace(name,'ミレア')
        for q in qs:
            if q['answer']==name:q.update(answer='ミレア',accept=['ミレア'])
    if mode=='synonym':update(0,'目標','ねらい')
    if mode=='spelling':update(6,'抜いた','ぬいた')
    if mode=='punct':
        for q in qs:q['text']=q['text'].replace('？','?').replace('。','')
    if mode=='reverse':
        for q in qs:q['text']=q['text'].replace('「安全ピンを抜く」と「発見」','「発見」と「安全ピンを抜く」')
    if mode=='paraphrase':
        for q in qs:
            if q['skill']=='intent':q['text']='出発時、本人は何を成し遂げたいと言っていた？'
    if mode in ('delete','subtitle_loss'):
        # Drop the only explicit record of the second team's role, or the only operation transcript.
        drop=e[13] if mode=='delete' else e[7]
        e.remove(drop)
        for q in qs:
            if drop['id'] in q['context']:
                if q['skill']=='cost':
                    q['context']=[w['events'][k]['id'] for k in [2,8]]
                    q['sets']=[q['context']]
                elif q['skill']=='causal':
                    q['context']=[w['events'][11]['id']];q['sets']=[q['context']]
                else:impossible(q)
    for q in qs:
        times={x['id']:x['available_ms'] for x in request(e,q)['events']}
        if not set(q['context'])<=times.keys():
            impossible(q)
            q['context']=[k for k in q['context'] if k in times] or [list(times)[-1]]
        q['observed_ms']=[times[k] for k in q['context']]
        q['parent_qid']=q['qid'];q['qid']=sha((mode+q['qid']).encode())[:16]
    return v
if __name__=='__main__':
    root,mode,operation=sys.argv[1:4]
    works=[change(w,mode) for w in load(root) if w['kind']=='synthetic_environment']
    validate(works)
    if operation=='export':
        for w in works:
            for q in w['questions']:print(json.dumps(request(w['events'],q),ensure_ascii=False))
    elif operation=='score':print(json.dumps(evaluate(works,read_predictions(sys.argv[4])),indent=2))
    else:raise ValueError(operation)
