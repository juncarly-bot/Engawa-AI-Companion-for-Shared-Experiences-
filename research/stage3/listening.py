"""Public bilingual listening diagnostic. Read selected members, never extract paths."""
from pathlib import Path
import io,sys,tarfile,wave,subprocess,datetime,json,urllib.request
from hashlib import sha256
URL='https://www.openslr.org/resources/12/test-clean.tar.gz'
CHAPTERS={'6930-76324':[0,2,3,5,7,12],'260-123286':[0,1,3,5,10,13],
          '5639-40744':[5,7,8,9,10,11],'6930-81414':[2,3,6,7,8,10],
          '260-123440':[1,5,6,8,11,13]}
def fetch(cache,register=False):
    p=Path(cache);p.mkdir(exist_ok=True,parents=True)
    wanted={f'{k}-{n:04}.flac' for k,l in CHAPTERS.items() for n in l}
    ledger=Path('audio_sources.json')
    old={} if register else json.loads(ledger.read_text())
    missing={i for i in wanted if not (p/i).exists()}
    if missing:
        archive=p/'test-clean.tar.gz'
        with (archive.open('rb') if archive.exists() else urllib.request.urlopen(URL,timeout=90)) as f:
            with tarfile.open(fileobj=f,mode='r|gz') as tar:
                for member in tar:
                    name=Path(member.name).name
                    if name in missing and member.isfile() and member.size<2000000:
                        data=tar.extractfile(member).read()
                        if not register and sha256(data).hexdigest()!=old[name]['sha256']:raise ValueError(name)
                        (p/name).write_bytes(data);missing.remove(name)
                        if not missing:break
    for name in sorted(wanted):
        f=p/name;h=sha256(f.read_bytes()).hexdigest()
        if register:
            old[name]=dict(sha256=h,acquired=datetime.datetime.fromtimestamp(f.stat().st_mtime,datetime.timezone.utc).isoformat(),
                source=URL,member='LibriSpeech/test-clean/'+'/'.join(name.split('-')[:2])+'/'+name,
                license='CC-BY-4.0',credit='LibriSpeech (c) 2014 by Vassil Panayotov',
                terms='https://creativecommons.org/licenses/by/4.0/',change='FLAC to PCM, excerpts and paired mix')
        elif old[name]['sha256']!=h:raise ValueError(name)
    if register:
        with ledger.open('x') as f:json.dump(old,f,indent=2)
def pcm(path):
    return subprocess.check_output(['ffmpeg','-v','error','-i',str(path),'-f','s16le','-ac','1','-ar','16000','pipe:1'])
def wav(b):
    z=io.BytesIO()
    with wave.open(z,'wb') as f:f.setparams((1,2,16000,0,'NONE',''));f.writeframes(b)
    return z.getvalue()
def listening(cache,Work):
    fetch(cache)
    w=Work('英語朗読を聴き分ける','recording_composite','英語朗読')
    t=0;raw=[]
    for chapter,nums in CHAPTERS.items():
        for n in nums:
            b=pcm(Path(cache)/f'{chapter}-{n:04}.flac');raw.append(b)
            w.event(t,wav(b),'wav',len(b)//32+100);t+=len(b)//32+500
    import array
    mix=array.array('h',((x+y)//2 for x,y in zip(array.array('h',raw[1]),array.array('h',raw[6]))))
    w.event(t,wav(mix.tobytes()),'wav',len(mix)//16+100)
    def ask(i,txt,ans,bad,indices=None,skill='speech'):
        w.ask(skill,txt,ans,bad,indices or [i],w.events[i]['available_ms'])
    ask(0,'冒頭で新発見をする名前を英語で。','Goliath','David')
    ask(1,'発言者として挙がった女性の名を英語で。','Cynthia','Alice')
    ask(2,'赤ちゃんは何人？','2|2人|two','3')
    ask(3,'何を壁に向けた？','写真|絵|肖像画|picture','鏡')
    ask(4,'呼びかけられた人の姓を英語で。','Sprague','Jones')
    ask(5,'午後にする予定の作業は？','掃除|大掃除|house cleaning','買い物')
    ask(6,'航海の日付。何月何日？','8月15日|August fifteenth','8月16日')
    ask(7,'非常に遠く見えるものは？','地平線|水平線|horizon','島')
    ask(8,'話しかけた相手の続柄は？','おじ|叔父|伯父|uncle','父')
    ask(9,'不満は速さと海の広さのどちら？','海の広さ|広さ','速さ')
    ask(10,'直前に述べた曜日から何日進んだ？','1日|1','2日',[6,10],'order')
    ask(11,'波の上に影を落とす乗り物は？','いかだ|筏|raft','汽船')
    ask(12,'敗れた側に残ったのは喜びと悲しみのどちら？','悲しみ','喜び')
    ask(13,'レオカディアがいたのは誰の部屋？英語で。','Rodolfo','Hans')
    ask(14,'自分がいるのはどこかと尋ねた？','ベッド|寝床|bed','庭')
    ask(15,'呼びかける順は父と母のどちらが先？','母|mother','父')
    ask(16,'償いとして求めるものは一つだけ？','はい|yes','いいえ')
    ask(17,'扉の鍵は内外どちらから掛かっていた？','外|外側|outside','内')
    ask(18,'遠くの声の一語を英語で。','onward','stop')
    ask(19,'静けさが描かれたのは朝か夜か？','夜|night','朝')
    ask(20,'池に現れた人体の部位は？','手|hand','足')
    ask(21,'見えなかった関節を英語で。','wrist','elbow')
    ask(22,'現れたものは手招きした？','いいえ|no','はい',[20,22])
    ask(23,'声と同時に言及した光の現象は？','閃光|光のひらめき|flash','日食')
    ask(24,'名前の直前の英単語は？','poor','dear')
    ask(25,'いつも通りだったのはいつ？','昨日|yesterday','明日')
    ask(26,'夜のうちに自分が変わったことは断言か疑問か？','疑問','断言')
    ask(27,'以前知っていたことを試すつもり？','はい|yes','いいえ')
    ask(28,'どの名前なら下に残る？英語で。','Mabel','Alice')
    ask(29,'疲れた理由は一人でいることか歩行か？','一人でいること|孤独','歩行')
    ask(6,'直前の断片から朗読者は変わった？','はい|yes','いいえ',[5,6],'voice_change')
    ask(30,'最後の音声に同時に流れる朗読は何本？','2本|2|two','1',skill='overlap')
    for j,txt,bad in [(0,'発見場所の正確な住所は？','ロンドン'),(3,'兄弟の正確な年齢は？','8歳'),(6,'何年の航海？','1900年'),
        (11,'乗り物の全長は何メートル？','3'),(17,'鍵を持っている人物は誰と確定した？','母'),(20,'池の水温は？','10度'),
        (25,'アリスの正確な誕生日は？','1月1日'),(30,'録音機材の製品名は？','マイクA')]:
        ask(j,txt,'',bad,skill='insufficient')
    return w
if __name__=='__main__':fetch(sys.argv[1],'--register' in sys.argv)
