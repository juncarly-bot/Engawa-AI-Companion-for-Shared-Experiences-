# ベンチマークの妥当性と反証実験

以下の相対パスは research/continuous-cognition-lab 基準。保存値は results/controlled_memory_eval_ruri.{csv,json}、real_memory_eval_ruri_*.json、autonomy_eval.json、distill_eval.json。実測の再集計と新規CPU実験を区別する。

## 1　比較の公平性　重大

Android の dev/muse/plus/Rules.java:46–70 と MemoryRank.java:35–41 は共通トークン数を12で頭打ちし3倍、アプリ一致に20点を加える。Store.java:138–144 は設定された重み、無効フラグ等から最大4件を採る。scripts/engawa_memory.py:121–130,479–490 はアプリ加点を欠き、重要度から重みを合成し、summary と deleted を除き作品・進行位置を計算しても使わず10件を返す。別経路 NarrativeMemory.java:519–522 の作品境界付き検索6件も再現していない。従って B0 は簡略ベースラインである。

P1 は work、cap_pos、now_ms、記録種別、状態の有効期間、手付けの関係を利用できる。入力オブジェクトが同じでも使える手掛かりが違う。seed 42 で B0 全順位を _allowed で絞り直すと Hit@10 は .7651 → .8901、同じ seed の保存 P1 は .9246。B0 のスコア自体は固定。これは感度分析でありJava実測ではない。

## 2　時点とラベル　重大

* engawa_memory.py:498–548 は全件で索引、最大値正規化、グラフ伝播を行ってから時点外を落とす。784行付近の話数存在検査も全期間を見る。synth_suite.py:276–296 の future_info は未来の開示文の一部を質問に含める。誤答リストに登録したIDの露出だけでは非干渉を証明できない。
* **反証**　seed 42、PYTHONHASHSEED=0、P1_no_dense で recorded_at が質問時刻より後の行だけを物理除外して再構築。future_info 6/6 で順位列が変わり4/6で首位が変化。temporal 24/24で列が変わり首位変化0。knowledge_update と stale_location 各6問は除外行なしで変化0。発話にネタバレが出た証拠ではない。既存行に事後付与された valid_to 等も巻き戻す必要がある。
* 576,736行で評価用 qtype が新しさの加点を直接制御。seed 42 の該当36問で qtype だけを blind にすると P1_no_dense は36問すべての順位列が変化、B0 は0。正解IDを順位に直接代入する処理は調査した rank 経路で見つからない。課題分類の供給は明白。
* synth_suite.py:320–323 は早い出来事を常に先に全文提示。質問末尾に応じて左右を選ぶだけで解ける。engawa_memory.py:606,643–645,796–801 は引用一致と位置を使う順序専用再順位付け。実素材の結果を見て適用範囲も選んでいる。順序 .99333 は自由な時系列推論の証明にならない。

## 3　採点の意味と母数

run_memory_eval.py:70–170 の Recall@10 は正解集合のどれか1件があれば1。nDCG も最初の正解だけ。正答文の生成、必要な複数根拠の充足、数値の正しい帰属は採点しない。span は候補本文中の部分一致。wrong_above は正解も指定誤答も出なければ0、空の区分も rate が0になる。

5 seed の全問は 538/535/530/544/546、計2693。order 300、unobserved 40、future_info 30 を外した2323問が主指標。multi_hop は計9問。P1 は第N話の記録がなければ空列を返す。seed 42 の P1_no_dense は未観測8/8だけが空、B0 は全問非空。未観測の安全性には拒否が寄与するが主指標の差をこの拒否だけでは説明できない。回答可能問の空列は失点。削除試験は選択IDと要約参照の再出現を検査し、別表現や端末キャッシュは対象外。

synth_suite.py:149–154 は冒頭3件、run_forgetting_eval.py:53–64 は上位2件だけを要約本文に収録し summary_of は全件。truth_matches はIDの交差だけで正解にする。要約を候補にする構成の過大評価要因。本文の根拠範囲を照合し、原文を復元できない圧縮は別に採点する。

### 保存された実素材の再集計

|出典|記録数／質問数|B0 Hit@10|P1 Hit@10|P1_no_dense Hit@10|B0 → P1 首位正解数|
|---|---:|---:|---:|---:|---:|
|Tears of Steel|156／37、順序3除外|33/34|33/34|33/34|22 → 32|
|FLEURS|495／200|188/200|198/200|199/200|116 → 133|
|青空文庫2作|750／280|41/280|273/280|276/280|8 → 247|

real_suites.py:110–169 の固定設問と data/suites/tos_av_queries.json は観測IDを正解にする。AV15問は映像12、音3。C5字幕のみ0、AVあり15、B0も15。字幕のみでは正解IDが候補に存在しない。独立に原映像を見て同義回答を採点していない。FLEURS と青空は数・固有語を元文から置換するか語を検索する設計（223–264,320–354）。検索対象と設問が同源で、独立した自然会話やASR評価にはならない。検索メモリへの原文登録自体は学習漏洩ではない。

### 統計と再現性

保存 P1−B0 の seed 別対応差平均 +19.36ポイント、標本標準偏差を用いた t 区間は平均±2.776×s/√5、95%で +16.11〜+22.60ポイント。5組とも正でも両側正確符号検定は 2/32=.0625。区間は同一生成器のseed変動に限定され、作品間の信頼区間には使えない。P1_no_graph .94793 は P1 .93120 を上回り、追加機構の一律採用は支持されない。実素材の作品単位の有意差は判定不能。

FLEURS の P1_no_dense を別プロセスで PYTHONHASHSEED=0 と1に固定して比べると200問中6問の順位列が変化。engawa_memory.py:520–524 は集合から同点のまま上位20を選ぶ。IDで二次整列して再試験する。すべての不一致の原因とまでは断定しない。

## 4　教師と自律行動

gpu/run_teacher_labels_l4.py:90以降は観測文からQwen3-VLが重要度・感情・反応等を作る。gpu/outputs/teacher_labels.jsonl は136行、異なる本文134、silent 58、short_comment 63、question 10、recall 3、gesture 2。run_distill_eval.py:34–111 の特徴量は文字ハッシュ、語彙、種別、位置/734等。出力ラベルそのものは入らないが作品位置を利用できる。5分割×5 seed の train と test の本文集合の積集合サイズを合算すると16。全行fitは書き出し用。教師自身が生成回答を再採点するループは確認されず、同系教師が作った観測の反応を教師ラベルで測る。gesture も陽性なので発話許可分類器として使えない。ルールの0.5μsは定数。

run_autonomy_eval.py:22–75,98–125,160–176 は同一キーワード重要度を動作選択と被覆評価に共用。P0は重要字幕開始で即発話し8/8割込み。P6は重要時に必ず身振りを出し10/10被覆、全字幕から次の700ms空白を選び0/5割込み、身振り57回。評価は発話開始しか見ない。「完了」「90」等で保留項目を取り出し定型句の有無で答え合わせ1件を数える。正誤や修正の整合は不明。黒画面の否定文にも「武器」等が含まれ重要度75となる例が events 冒頭にある。

別研究 ../perception-lab/scripts/build_game_suite.py は4つの模擬ゲームとESC-50 foldを分離。run_phase5_distill.py は訓練側で量子化校正。results/phase5_distill_metrics.json の単一模擬OODで Java/YAMNet の macro F1 は .5955 → .6617、MobileNet 系は .4668 → .4507。ゲーム分離は継承し、実ゲームで再検証する。

## 5　再実行用コード

複製ディレクトリ直下で以下の2ブロックを別々の .py に保存。前者は初回環境既定、後者は PYTHONPATH=scripts PYTHONHASHSEED=0 で実行。前者の filtered は raw ID 基準。後者の出力は種別、問数、除外数合計・列変化数・首位変化数。

~~~python
import sys,json,collections,statistics as st
sys.path.insert(0,'scripts')
from run_real_eval import *
from synth_suite import build_corpus,build_queries
import run_autonomy_eval as a
def read(f):return json.load(open('results/'+f+'.json'))
e=read('autonomy_eval')['events']
for fn,s in zip([a.run_policy_baseline,a.run_policy_two_stage],read('autonomy_eval')['results']):
 actions=fn(e)
 print(actions==s['actions'],{k:v for k,v in a.evaluate('x',e,actions).items() if k!='actions'})
for suite in ['tos','fleurs','aozora']:
 r,q,_=load_suite(suite)
 d=read('real_memory_eval_ruri_'+suite)
 print(suite,len(r),len(q),collections.Counter(x.qtype for x in q))
 for n in ['B0_baseline','P1_no_dense','P1_integrated','P1_no_graph','C5_subtitle_only','C5_av']:
  if n not in d['details']:continue
  z=d['details'][n]
  if n in ['B0_baseline','P1_no_dense']:
   m=make_system(n,r,None)
   print('match',sum(m.rank(x,10)==y['top10'] for x,y in zip(q,z)))
  ans=[y for y in z if y['qtype'] not in ['order','future_info','unobserved']]
  print(n,len(ans),sum(y['hit@10'] for y in ans),sum(y['hit@1'] for y in ans),sum(not y['top10'] for y in z),sum(y['hit@10'] for x,y in zip(q,z) if x.meta.get('av_only')))
d=read('controlled_memory_eval_ruri')['per_seed']
for n in ['B0_baseline','P1_integrated','P1_no_graph']:
 rows=[x for x in d if x['system']==n]
 print(n,[(x['n_queries'],round(x['recall@10'],5)) for x in rows])
 diff=[x['recall@10']-next(y['recall@10'] for y in d if y['seed']==x['seed'] and y['system']=='B0_baseline') for x in rows]
 print(st.mean(diff),2.776*st.stdev(diff)/5**.5)
r,h=build_corpus(42);q=build_queries(r,h,42)
print(len(r),collections.Counter(x.qtype for x in q))
for n in ['B0_baseline','P1_no_dense']:
 m=make_system(n,r,None)
 z=[m.rank(x,10) for x in q]
 print(n,collections.Counter(x.qtype for x,y in zip(q,z) if not y))
 import dataclasses
 print('changed',sum(y!=m.rank(dataclasses.replace(x,qtype='blind'),10) for x,y in zip(q,z) if x.qtype in ['knowledge_update','temporal','stale_location']))
 if n=='B0_baseline':
  rec={x.id:x for x in r}
  u=[x for x in q if x.qtype not in ['order','future_info','unobserved']]
  def filtered(x):
   return [i for i in m.rank(x,len(r)) if m._allowed(rec[i],x,x.work,x.cap_pos)][:10]
  print('filtered',len(u),sum(bool(set(filtered(x))&set(x.correct)) for x in u))

~~~

~~~python
from run_real_eval import *
from synth_suite import build_corpus,build_queries
r,h=build_corpus(42)
q=build_queries(r,h,42)
m=make_system('P1_no_dense',r,None)
for t in ['future_info','temporal','knowledge_update','stale_location']:
 z=[]
 for x in q:
  if x.qtype!=t:continue
  p=[v for v in r if not (v.recorded_at>x.now_ms)]
  a=m.rank(x,10)
  b=make_system('P1_no_dense',p,None).rank(x,10)
  z.append((len(r)-len(p),a!=b,a[:1]!=b[:1]))
 print(t,len(z),list(map(sum,zip(*z))))

~~~

### ハッシュ順序と重複の追試

次を同じ複製内で実行する。出力は順位列差6、本文重複の延べ数16。重複数は独立した16作品を意味しない。

~~~python
import os,sys,subprocess,json
from sklearn.model_selection import StratifiedKFold
cmd="""from run_real_eval import *
r,q,_=load_suite('fleurs')
m=make_system('P1_no_dense',r,None)
print(json.dumps([m.rank(x,10) for x in q]))"""
a,b=[json.loads(subprocess.check_output([sys.executable,'-c',cmd],
     env=dict(os.environ,PYTHONPATH='scripts',PYTHONHASHSEED=str(i)))) for i in (0,1)]
print(sum(x!=y for x,y in zip(a,b)))
l=[json.loads(x) for x in open('gpu/outputs/teacher_labels.jsonl') if x.strip()]
t=[x['text'] for x in l]
y=[x['speak_or_silent']!='silent' for x in l]
print(sum(len({t[k] for k in i}&{t[k] for k in j}) for s in [42,101,202,303,404]
          for i,j in StratifiedKFold(5,shuffle=True,random_state=s).split(t,y)))
~~~
