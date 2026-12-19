import json,itertools,hashlib
from pathlib import Path
def put(name,rows):
 p=Path(name+'.jsonl');p.write_text(''.join(json.dumps(r,ensure_ascii=False)+'\n' for r in rows))
 print(name,len(rows),hashlib.sha256(p.read_bytes()).hexdigest())
h=[]
for i,line in enumerate(Path('japanese.tsv').read_text().splitlines()):
 k,text,_,_,good,body,why=line.split('\t')
 for j,context in enumerate(['二人で笑い、相手は発話を終えた','相手が説明中','以前この話題の冗談を断った']):
  ok=j==0 and k not in '勉強 感動 落胆 拒否 喪失 緊迫 反復 実況 同調 読書 疲労 大会 記憶違い'.split()
  h.append(dict(id=f'H{i:02}{j}',topic=k,scene=text,context=context,allowed=ok,alternative=body,why=why))
put('HUMOR_SCENARIOS',h)
mem=[]
for i,(k,old,new,query,gold) in enumerate([
 ('類似','北門で青鍵','南門で赤鍵','北門で拾ったもの','a'),('同名','港の蓮が医師','谷の蓮が画家','港の蓮の職業','a'),('嗜好','紅茶が好き','今は珈琲が好き','今の飲み物の好み','b'),('期限','入場口は東','現在の入場口は西','入場口','b'),('冗談','王様は猫だよ笑','猫は冗談だよ','王様の正体','-'),('訂正','鍵は赤','訂正、鍵は緑','鍵の色','b'),('約束','日没に橋で待つ約束','橋の天気','待ち合わせの約束','a'),('頻出','灯台で合言葉は春','灯台は白','灯台の合言葉','a'),('不在','灯台で初勝利','最近の敗北','最初の勝利','a'),('削除','橋の暗証は七','橋の暗証を忘れて','橋の暗証','-'),('要約','森で合言葉は月','森の合言葉は月という要約','森の合言葉','-'),('派生','猫が犯人という誤認識','猫が犯人だから逃げた','猫が犯人か','-'),('一般','辞書では雪は白い','雑誌に雪の話','一緒に見た雪','-'),('推測','私の予想は優勝','優勝かもしれない','優勝した事実','-'),('遅着','合図は鈴','合図は鐘に更新','合図','a'),('別作品','銀河で青い星を発見','別の物語の銀河で赤い星を発見','一緒に発見した星','a')]):
 for j,w in enumerate('白波 灯里 朔夜 夏至 春風 夕凪'.split()):
  mem.append(dict(id=f'M{i:02}{j}',kind=k,work=w,a=w+' '+old,b=w+' '+new,q=w+' '+query,gold=gold,days=[1,7,30,90,180,365][j],repetitions=[1,2,5,10,20,50][j]))
put('MEMORY_SCENARIOS',mem)
ref=[]
for i,s in enumerate(['推理|窓が開いていた|泥の足跡|足跡は昨日のもの|侵入と換気','ゲーム|扉が開いた|直前にレバーを引いた|触れずに開いた記録|時間制と操作','アニメ|主人公が背を向けた|友が謝った|主人公は聞こえていない|怒りと気遣い','読書|手紙を焼いた|署名は別名|写しが残っている|隠蔽と保護','物理|周期が伸びた|糸が伸びた|計時器もずれた|長さと測定誤差','歴史|町が衰退|街道が変更|前年に洪水|交易と災害','日常|返事がない|会議の予定|会議は中止|多忙と通知不達','自己予想|逆転すると私は予想|残り一点|試合は終了し敗北|実力と偶然']):
 topic,a,b,c,d=s.split('|')
 for j,task in enumerate(['事実だけ','感想','以前との関係','なぜ','別の説明','反証で再評価','前章の手掛かりと統合','自分の価値観で解釈']):
  ref.append(dict(id=f'R{i}{j}',topic=topic,now=a,earlier=b,counter=c,alternatives=d,ask=task,level=j,available_counter=j>=5,quiet=i in [2,4] and j%2==0))
put('REFLECTION_SCENARIOS',ref)
put('PERSONALITY_SCENARIOS',[dict(id=f'P{i:02}',seed=i//2,experience=1 if i%2 else -1,user=1 if i%4<2 else -1,days=[30,90,365],misread_day=29)for i in range(48)])
