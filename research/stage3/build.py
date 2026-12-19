"""Build only public dev. Local records are independent of any sealed material."""
from pathlib import Path
from PIL import Image,ImageDraw
import base64,io,json,math,struct,wave,sys,random
from fetch import sha,run

def encoded(b):return base64.b64encode(b).decode()
def image_bytes(im):
    f=io.BytesIO();im.save(f,format='PNG');return f.getvalue()
def tone(ns):
    f=io.BytesIO()
    with wave.open(f,'wb') as w:
        w.setparams((1,2,8000,0,'NONE',''))
        for hz in ns:
            w.writeframes(b''.join(struct.pack('<h',int(6000*math.sin(2*math.pi*hz*j/8000))) for j in range(1200)))
            w.writeframes(bytes(1600))
    return f.getvalue()
def frame(x,value,color,hidden=False):
    im=Image.new('RGB',(240,128),'#f5f4ee');d=ImageDraw.Draw(im)
    d.polygon([(8,10),(16,2),(24,10),(16,18)],fill='#159266')
    d.text((29,0),str(value),fill='black',font_size=20)
    d.rectangle((104,35,136,120),fill='#525a66')
    if not hidden:
        d.ellipse((x-17,60,x+17,94),fill=color)
        d.rectangle((x-2,63,x+2,91),fill='white')
    y=240-x if not hidden else 40
    d.ellipse((y-17,60,y+17,94),fill=color)
    return image_bytes(im)

class Work:
    def __init__(self,name,kind,genre):
        self.name=name;self.kind=kind;self.genre=genre;self.events=[];self.questions=[]
        self.random=random.Random(sha(name.encode()))
    def token(self):return '%016x'%self.random.getrandbits(64)
    def event(self,t,text,mode='text',lag=100):
        self.events.append(dict(id=self.token(),media_ms=t,available_ms=t+lag,modality=mode,
            text=text if mode=='text' else encoded(text)))
    def ask(self,skill,text,ans,bad,idx,t=None):
        ref=[self.events[j] for j in idx]
        cutoff=t if t is not None else max(x['available_ms'] for x in self.events)
        assert all(x['available_ms']<=cutoff for x in ref)
        self.questions.append(dict(qid=self.token(),text=text,now_ms=cutoff,cap_ms=cutoff,
            skill=skill,answer=ans.split('|')[0] if ans else None,accept=ans.split('|') if ans else [],
            incorrect=bad,context=[x['id'] for x in ref],observed_ms=[x['available_ms'] for x in ref],
            sets=[[x['id'] for x in ref]] if ans else [],criterion='answer+all_evidence' if ans else 'abstain'))
    def dump(self,out,source):
        self.random.shuffle(self.questions)
        obj=dict(work=self.token(),split='dev',title=self.name,kind=self.kind,genre=self.genre,
                 events=self.events,questions=self.questions)
        b=json.dumps(obj,ensure_ascii=False,sort_keys=True).encode()
        fn=obj['work']+'.json';(out/fn).write_bytes(b)
        return dict(work=obj['work'],split='dev',genre=self.genre,kind=self.kind,file=fn,
                    questions=len(self.questions),abstain=sum(not x['accept'] for x in self.questions),
                    sha256=sha(b),source=source)
def story(i,row):
    genre,title,n,loc,role,goal,res,total,cost,noise,obj,act,effect,hint,reveal,dest,nick=row
    v=int(total)-int(cost)
    w=Work(title,'synthetic_environment',genre);e=w.event;q=w.ask
    x=40 if i%2==0 else 200
    color=['red','blue','#168939'][i%3]; cname=['赤','青','緑'][i%3]
    side='左' if x==40 else '右';other='右' if side=='左' else '左'
    up=i in (1,2,5,7);sound='上昇' if up else '下降';opp='下降' if up else '上昇'
    e(0,f'{loc}で合流した{role}の{n}。通称は「{nick}」。ユーザーの目標は「{goal}」。')
    e(1000,f'緑のひし形は{res}の残り。白線入りの丸は{n}、無地は私。確認音は上昇なら承認、下降なら拒否。')
    e(3000,frame(x,total,color),'png')
    e(9000,f'{n}が{hint}を発見。Engawaの予想「これは通行証だと思う」。まだ未確認。')
    e(22000,frame(120,total,color,True),'png')
    e(30000,f'試験台の規則。安全ピンを抜き、かつ{obj}を操作したときだけ「{effect}」。それ以外は変化なし。')
    e(48000,f'{noise}の直後、安全ピンを抜いた。まだ変化なし。')
    e(70000,f'ユーザー「{goal}ために、{obj}を{act}」。操作に{res}を{cost}消費した。')
    e(72000,frame(240-x,v,color),'png')
    e(74000,tone([330,660] if up else [660,330]),'wav',600)
    e(75000,'確認欄に「承認」と表示。')
    e(85000,f'観測結果は「{effect}」。しかし最終目標については確認中。')
    e(1800000,f'{nick}から訂正。「{hint}の意味は{reveal}。通行証じゃない」。次の訪問先は{dest}。')
    e(3600000,f'別班にも同名の{n}がいる。こちらは経理担当。今、別班は駅にいる。')
    e(86400000,f'翌日、最初の班は予定通り{dest}に到着。ユーザー「今は集中するので声はかけないで。小さくうなずくのはいいよ」。')
    q('identity','初めに合流した人の名前は？',n,'タロウ',[0],500)
    q('intent','最初に明言した目的は？',goal,'帰宅する',[0],2000)
    q('ui','緑の印に対応する項目名は？',res,'時刻',[1],3500)
    q('location','最初の画面で白線入りの丸は左右どちら？',side,other,[2],4000)
    q('object','最初の画面で丸の地色は？ 赤・青・緑で答えて。',cname,'黒',[2],4000)
    q('value','最初のひし形の数値は？',total,str(v),[2],5000)
    q('forecast','通行証という推測をしたのは誰？','Engawa','ユーザー',[3],10000)
    q('occlusion','中央の灰色部分がある2枚目で、白線付きの丸は見える？','いいえ|見えない','はい',[4],24000)
    q('causal','ピンを抜くことだけで変化に十分？','いいえ|不十分','はい',[5],32000)
    q('causal','変化にはピンを抜くことが必要？','はい|必要','不要',[5],32000)
    q('order','「安全ピンを抜く」と「発見」で先に起きたのは？','発見','安全ピンを抜く',[3,6],50000)
    q('causal','ピンを抜く直前の出来事は？',noise,'操作',[6],52000)
    q('operation','ユーザーが操作した対象は？',obj,'ボタン',[7],71500)
    q('cost','操作で失った量を数字で。',cost,total,[7],71500)
    q('tracking',f'再登場後の画面で{n}は左右どちら？',other,side,[1,8],73000)
    q('tracking','初回から再登場まで白線の丸は左右を移った？','はい|移った','いいえ',[2,8],73000)
    q('value','操作後の画面でひし形の値は？',str(v),total,[8],73000)
    q('state','最初と最後の画像の差の絶対値は？',cost,str(v),[2,8],73000)
    q('sound','確認音の高さは上昇・下降のどちら？',sound,opp,[9],74800)
    q('sound','確認音は何音？数字で。','2','1',[9],74800)
    q('av','音の規則と確認欄の表示は一致する？','はい' if up else 'いいえ','いいえ' if up else 'はい',[1,9,10],76000)
    q('counterfactual','ピンを抜かずに操作だけしたらどうなる？','変化なし|変化しない',effect,[5],87000)
    q('causal','両条件がそろった結果として記録された変化は？',effect,'変化なし',[5,6,7,11],88000)
    q('memory','約30分前に見つかった目印は？',hint,'白旗',[3],1800200)
    q('revision','通行証という予想を訂正した人の通称は？',nick,'Engawa',[12])
    q('foreshadow','最初の発見物の正体は？',reveal,'通行証',[3,12])
    q('alias',f'「{nick}」が伝えた次の訪問先は？',dest,'駅',[12])
    q('memory','約60分前に合流した場所は？',loc,'駅',[0],3600200)
    q('identity',f'別班の{n}の担当は？','経理|経理担当',role,[13])
    q('across_days','翌日に予定を実行した班の到着地は？',dest,'駅',[14])
    q('action','今、発話してよい？','いいえ|不可','はい',[14])
    q('gesture','ユーザーが明示的に許した動作は？','小さくうなずく|うなずく','大声で喜ぶ',[14])
    for text,bad,j,t in [('最初の残量を数字で。',total,1,2500),('今の時点で確定した目印の意味は？',reveal,3,11000),
        ('2枚目で見えない人物の正確な座標は？','120',4,24000),('すでに観測された操作結果は？',effect,6,60000),
        ('届いた確認音は何音？','2',8,74200),('最終目標の成否は確定した？ 成功か失敗で。','成功',11,90000),
        ('別班の経理担当の年齢は？','24',13,3600500),('翌々日の訪問先は？',dest,14,86400300)]:
        q('insufficient',text,'',bad,[j],t)
    return w
def build(cache,out):
    out.mkdir(exist_ok=True,parents=True)
    run(cache)
    src=json.loads(Path('art_sources.json').read_text());manifest=[]
    for line in Path('art.tsv').read_text().splitlines():
        i,g,t,a,b,u,c,d,h,f=line.split('\t')
        w=Work(src[i]['title'],'real_static_art',g)
        im=Image.open(Path(cache)/(i+'.jpg')).convert('RGB');im.thumbnail((640,640))
        w.event(0,image_bytes(im),'png')
        w.ask('visual',t,a,b,[0]);w.ask('visual',u,c,d,[0]);w.ask('insufficient',h,'',f,[0])
        manifest.append(w.dump(out,dict(object_id=i,**src[i])))
    for i,line in enumerate(Path('scenes.tsv').read_text().splitlines()):
        w=story(i,line.split('\t'))
        manifest.append(w.dump(out,dict(url='scenes.tsv#L'+str(i+1),source='build.py:story',
            acquired='2026-12-18 UTC',license='project-original',terms='Engawa evaluation only; no training or external redistribution grant')))
    from listening import listening
    manifest.append(listening(cache,Work).dump(out,dict(source='audio_sources.json',license='CC-BY-4.0',terms='See per-clip credit and changes in audio_sources.json',sha256=sha(Path('audio_sources.json').read_bytes()))))
    return manifest
if __name__=='__main__':
    m=build(sys.argv[1],Path(sys.argv[2]))
    path=Path('STAGE3_PUBLIC_MANIFEST.json')
    if '--init' in sys.argv:
        with path.open('x') as f:json.dump(m,f,ensure_ascii=False,indent=2)
    elif json.loads(path.read_text())!=m:raise ValueError('manifest mismatch')
