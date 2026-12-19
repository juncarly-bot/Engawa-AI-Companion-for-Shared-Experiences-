"""Read metadata and Git paths only. Do not bundle character art."""
import json,subprocess,re,sys
from pathlib import Path
app=Path('../../engawa/app/src/main')
a=app/'assets/engawa'
j=app/'java/dev/muse/plus'
base=json.loads((a/'manifest-light.json').read_text())['sourceManifest']['animations']
extra=json.loads((a/'expansion/manifest-expansion.json').read_text())['animations']
paths=subprocess.check_output(['git','ls-tree','-r','--name-only','1c91ef1','--','engawa/app/src/main/assets/engawa'],cwd='../..',text=True).splitlines()
files={s.split('/assets/engawa/')[1] for s in paths if s.endswith('.webp')}
names=set(base)|set(extra)
assert len(files)==159 and len(names)==53 and set(base)&set(extra)=={'sad'}
source=(j/'AutonomyPersona.java').read_text()
for group,d in [('BASE',base),('EXPANSION',extra)]:
    assert set(re.findall('"([^"]+)"',source.split(group+'_ANIMATIONS = List.of(')[1].split(');')[0]))==set(d)
meanings=dict(zip('pet win surprise sad interesting sleep tea read rest laugh music tense lose walk stretch idle_alive victory victory_comeback victory_double_jump laugh_shoulder laugh_hard angry angry_big frustrated head_shake cry moved emotional_silence startled scared_watch hide_peek trembling nervous curious_lean realization explain debate nod book_react book_sad dance dance_excited music_end head_bob walk_left sit_down stand_up look_around tea_hot pet_shy ticklish lifted clap'.split(),
'撫でられる 勝利 驚き 悲しみ 関心 睡眠 お茶 読書 休む 笑う 音楽 緊張 敗北 移動 伸び 待機 祝う 逆転 二段跳び 肩笑い 大笑い 怒り 激怒 悔しさ 否定 涙 感動 静かな余韻 反射驚き 警戒 隠れ見る 震え 不安 覗く 納得 説明 議論 相槌 本への反応 読書中の悲しみ 踊り 高揚した踊り 曲の終わり 拍子 左移動 着席 起立 見回す 熱いお茶 照れ くすぐり 持ち上げ 拍手'.split(),strict=True))
emotions='affection joy surprise sadness curiosity calm calm focus calm amusement delight tension disappointment neutral relaxed neutral'.split()
result=[]
for pack,data in [('base',base),('extra',extra)]:
    for key,v in data.items():
        if pack=='base':
            frames=[dict(path='webp512/'+('' if '/' in f else 'expressions/')+f.replace('.png','.webp'),ms=t) for f,t in zip(v['frames'],v['durationsMs'],strict=True)]
        else:
            frames=[dict(path=p['asset'].replace('existing:','webp512/').replace('expansion:','expansion/'),ms=p['durationMs'],phase=p['phase']) for p in v['phases']]
        for f in frames:assert f['path'] in files and f['ms']>0,(key,f)
        high=key in 'victory victory_double_jump victory_comeback win angry_big cry startled dance_excited laugh_hard'.split()
        activity='reading/study' if key.startswith('book') or key=='read' else 'music' if key.startswith(('dance','music','head_bob')) else 'game' if key.startswith(('win','lose','victory')) else 'rest' if key in ('rest','sleep','tea','tea_hot') else 'shared'
        ends={'win':'clap','victory':'clap','victory_comeback':'victory_double_jump','startled':'curious_lean','sad':'emotional_silence','read':'book_react','realization':'nod','sit_down':'stand_up'}
        result.append(dict(id=key,pack=pack,meaning=meanings[key],emotion=v['emotion'] if pack=='extra' else emotions[list(meanings).index(key)],
            level=v.get('intensity',2 if high else 1),durationMs=sum(f['ms'] for f in frames),loop=v['loop'],interruptible=v.get('interruptible',True),
            start=frames[0]['path'],end=frames[-1]['path'],connect=[ends.get(key,'idle_alive') if key!='idle_alive' else 'look_around'],
            activity=activity,avoid='speaking, sleep, focus, low power' if high else 'speaking, exclusive clip, stopped',
            cooldownMs=9000 if high else 4200,frames=frames))
assert all(set(x['connect'])<=names for x in result)
p=Path('ANIMATION_CATALOG.json')
if '--write' in sys.argv:p.write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
assert json.loads(p.read_text())==result
print(len(result),len(names),len(files),sum(len(x['frames']) for x in result))
