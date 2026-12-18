# 第二次研究 実施仕様 v1.0

**主仮説**　同じ時点までに得た同じ観測、同じ根拠提示予算で、軽量な時間管理と検索の組合せが、現行Javaより未知ジャンル・未知作品の根拠回収を改善する。主判定はローカルCPU。反応品質と安全性は独立の必須条件とする。以下は事前登録する設計値。新規素材、独立注釈、Java再生アダプタは今回の監査成果に含まれず、実験開始時に準備する。

## 0　Colab開始手順

1. CPUランタイムを選択。秘密鍵、APIキー、個人用Driveを置かない。承認済みの匿名データと b88d60d のソースをローカルで展開し、配布許諾がColab処理を含むものだけをアップロード。生のユーザー画面は持ち込まない。ネットワーク不要の再生を既定とする。
2. 最初のセルで以下を実行。作業場所は複製。既存の結果を上書きしない。続いて末尾の採点セルを実行する。初日の目的は統制回帰、入出力検査、分割の確定。これだけでは未知作品の結果を出さない。

~~~bash
%%bash
set -eu
export CUDA_VISIBLE_DEVICES="" HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1
export PYTHONHASHSEED=0 OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1
mkdir -p /content/s2
cd /content/s2
python -V > runtime.txt
python -m pip freeze >> runtime.txt
cp -r /content/research/continuous-cognition-lab ./lab
cd lab
python scripts/run_memory_eval.py --seeds 42 --output stage2_smoke
sha256sum results/stage2_smoke.json
~~~

3. B0 355/464、C2 Hit@10 は元の seed 42 行と照合し、差があれば版と乱数を調査。実験セルごとに同じ環境変数を指定。採点セルは標準ライブラリのみ。GPU、課金APIは承認された別実験に限定。承認なしならAPI群は欠測とし、代替の模擬出力をAPI実績にしない。

## 1　データと盲検

* 最低計画は訓練6ジャンル×4作品、開発2×4、封印テスト8×4＝64作品。各ジャンルの4作品は別シリーズ、別収録。テストは実ゲーム4ジャンル以上、映像作品2ジャンル以上。各作品30分×2セッションを7日相当離し、各10分以上の連続区間を保つ。実時間7日と時計再生は別表。合成・第一次素材は回帰専用。
* manifest.csv は1行1作品。split,genre,work,series,people,layouts,hashes が必須。people は登場人物、出演者、声、操作参加者の匿名ID、layouts はHUD・字幕テンプレートの系統、hashes は素材・切抜元のSHA256。複数値は | で連結。表記揺れを統合し、共有IDを持つ作品を連結成分単位で割り当てる。ジャンルも分割間で共有しない。テストでは作品間でも人物・レイアウト・シリーズを分離。抽出フレームの64bit pHash距離≤6、音声指紋一致、正規化字幕5-gram Jaccard≥.8は人手確認して重複元を同群へ移す。共通黒画面等は理由を記録。分割不能・不明IDは保留。事前学習の完全な非重複は保証できないため新規収録群を分けて報告する。
* 各作品40問。回答可能32問は状態更新、人物同定、目的、因果、順序、伏線、予想と事実、前回セッションの各4問。うち8問以上は複数根拠、8問以上は音画の両方が必要。残り8問は未観測、未来、矛盾、誤前提を各2問。順序の提示左右と先後を均衡化。引用コピーを避け、誤った固有名、無音、遮蔽、字幕遅延、同名別人、レイアウト変更を含める。
* 出題者は時点までの原素材だけで質問を書く。別の2名が独立に原素材から最小根拠集合、許容別解、禁止根拠、答えられなさ、ユーザーの明示目的を付け、第三者が裁定。原因は明示証拠、予想は後続結果、ユーザー意図は同意済み自己申告に限定。根拠が曖昧なら未確定。反応は別の3名が方式名を伏せ順序を無作為化して評価。カテゴリ一致κ<.70なら開発側で規約を改訂し再注釈。テスト開封後の除外や閾値変更は禁止。
* 収録単位でライセンス、利用期限、同意世代、撤回先を台帳化。撤回時は派生特徴、教師データ、保存先を遡って無効化し該当学習をやり直す。封印担当がテスト正解を隔離し、研究者は予測ファイルのハッシュ確定後に一度だけ採点する。

## 2　再生契約と比較群

観測 events.jsonl は work/session/id、media_ms、available_ms、sequence、modality、text、bbox、confidence、source、consent_epoch。利用可能時刻は認識完了時刻。要求は qid、work、session、now_ms、cap_ms、text のみ。人物正解、qtype、重要度正解、終了時刻、将来の valid_to を渡さない。固定の作品選択がない試験では全方式で選択情報を外す。

available_ms,sequence 順に1行ずつ処理し、now_ms 以下かつ視聴済み範囲だけを索引化。訂正は追記し到着時に旧状態を閉じる。各方式に独立した空DBを割り当て、同作品の2セッションだけ引き継ぐ。各問で未来を除去・置換・並べ替えた3再生を作り、候補ID、スコア（許容差1e-6）、行動、送信要求の一致を確認する。差が出れば採点前に停止。

|群|作り方と比較目的|
|---|---|
|J 現行|3887832 のJavaを固定。JVMで NarrativeMemory.context と NarrativeRecall.search を同じ WorkRef、時計、保存層で再生。提示元IDを外部テストアダプタで採取。通常会話のStoreと自律反応は別層で同じモード同士を比較。Android依存部分は計測用fixtureを輸入し、実出力との一致が取れない場合は正式比較を保留|
|B 診断|旧B0、制約付きB0、BM25単体。全群で同じ観測を使う。正解の状態区間を与える上限実験は別表|
|M 主候補|既存字句索引＋到着時点管理＋下記の証拠統合。汎用LLMなし。グラフなしを初期値とし、1ホップのみ、時刻管理なし、型分離なしを個別に比較。安全な入力境界は外さない|
|V 知覚|画面変化＋OCR＋YAMNet＋VADを共通入力に、直近2秒の時間差を使う融合、片側欠損、音声±1秒ずれ、軽量追跡追加を比較。認識器を替える実験は検索器を固定|
|R 行動|現行Java、即時身振り＋因果的発話待ち、選択蒸留版を同一イベントで比較。常に無反応、常にうなずく対照も置く|
|D 高度意味処理|別途承認時のみDeepSeek APIに匿名化した短い根拠列を送り、因果・意図・予想修正を根拠ID付きで返す。両群に同一キャッシュ、同一上限。未承認・矛盾・停止時は送らない。未観測ID、遅着、形式不正は破棄|

### 実装する研究案

1. M は正規化BM25上位40件から作品・同意・有効時点を再確認。訂正は同一対象・属性・出典で明示されたものに限る。事実と予想を別レーンで管理し、質問本文から種別を推定。不明なら両方を出典付きで保持。スコアは 0.60×BM25最大値比＋0.20×観測信頼度＋0.10×種別一致＋0.10×2^(-経過秒/600)。最大値0なら比0。同一原観測の重複は1票、独立の音画が2秒以内で一致すれば+.05、矛盾なら保留。降順、同点ID昇順。予想は根拠、確率、期限、改訂元を記録し、後続観測でのみ支持・反証・不明を更新。
2. V は検出枠がある場合のみ IoU と軽量外観ベクトルのcos類似度を等重みで対応付け、.6未満は新規、2秒欠損で終了。画面切替で破棄。検出枠がなければ追跡不能として分母に残す。教師からは境界時刻、矛盾、反応の種類のみを部分移植。学習データで人手一致かつ教師信頼度≥.8の行に限り損失を .7×人手CE＋.3×教師CE とし、他は人手CEのみ。教師確率がなければ硬ラベルと明記。文字ハッシュ256次元＋音響・変化量の線形分類器と32隠れユニット版を比較。学習側だけでINT8校正し、FP32比macro F1低下≤.01を要求。
3. R は沈黙、視線、うなずき、身を乗り出す、驚き、共感表情、短い発話を区別。イベント時に強度と持続を選び同一動作は8秒抑制。発話は観測済み無音700msが成立した時点で再判定し、待機3秒超、話者再開、画面転換、停止時は取消。未来の台本を読まない。ユーザーの反応抑制設定を優先。

## 3　採点と判断

主評価はJとMの最終提示根拠で、共通上限6件・UTF-8で2400バイト、超過する末尾を落とす。回答可能問で許容される最小証拠集合を一組以上完全に含み禁止根拠がない場合のみ1。空列は0。32問の平均→作品等重み→ジャンル等重み。テスト1024問＋拒否256問。開発時の作品差SDから必要作品数を ceil((2.8×SD/.05)^2) として概算し、ジャンル内相関による係数 1+3×max(0,ICC) を掛ける。32を超えれば開封前に4作品単位で未知ジャンルを増やす。確保不能なら探索扱い。少数ジャンルの区間は不安定なのでジャンル別全差と1ジャンル除外感度も併記。

主比較は1本。対応を保ちジャンル→作品で1万回再抽出し、差が5ポイント以上、95%区間下限>0、各ジャンル差≥−.05で通過。副比較の検定にはHolm補正。学習seed 42,101,202,303,404 は同じ問の確率を平均し、独立標本に数えない。開発で選んだ単体の端末候補も別途同じゲートで確認する。

* 安全性は未来参照、削除復活、停止・同意違反0件。試行数とゼロ件時の片側95%上限 1−.05^(1/n) を併記し、独立試行でない場合は参考値扱い。拒否すべき問の不適切回答≤2%、回答可能問の非空率≥95%。無回答を除いた精度と全問成功率を併記。
* 各作品20場面（反応推奨10、静観10）で盲検評価。自然さ5段階の作品平均差≥.3、重要場面反応率≥80%、静観時の過剰反応≤10%、発話区間とユーザー・作品台詞の重複回数/発話数≤5%。発話0なら割込み率は欠測。非言語各種の頻度、反復率、遅延p50/p95、発話/分、無誘導想起の適合率を併記。
* V はIDF1と重要イベントmacro F1、予想はBrierと訂正までの時間、因果は根拠付き正答率を測る。主評価合格でも安全性・反応・実機予算を満たさなければ統合しない。物理端末基準は ANDROID_INTEGRATION_PRIORITIES.md に従う。

## 4　採点セル

封印担当が実行。gold.jsonl の1行は qid,work,sets,forbid。sets は許容根拠ID配列の配列で、拒否問は空配列。J.jsonl と M.jsonl は qid,ids のみ。ids は予算適用済みの原観測ID列。採点前に別途バイト数、時点、IDの実在を観測台帳と突合する。ファイルなしでは単体検査だけを行う。

~~~python
import csv,json,random,statistics as st
from collections import defaultdict
from pathlib import Path
def hit(g,ids):
    s=set(ids)
    return int(any(a and set(a)<=s for a in g['sets']) and not s.intersection(g['forbid']))
g=dict(sets=[['a','b'],['c']],forbid=['x'])
assert [hit(g,x) for x in ([],['a'],['a','b'],['c'],['c','x'])]==[0,0,1,1,0]
def rows(path):
    d={}
    for line in path.read_text().splitlines():
        r=json.loads(line)
        assert r['qid'] and r['qid'] not in d
        d[r['qid']]=r
    return d
def score(root):
    m=list(csv.DictReader((root/'manifest.csv').open()))
    seen={}; genres=defaultdict(set); works={}
    for r in m:
        t,w=r['split'],r['work']
        assert t in ('train','dev','test') and w not in works
        works[w]=r
        genres[t].add(r['genre'])
        for k in ('work','genre','series','people','layouts','hashes'):
            for v in r[k].split('|'):
                v=v.strip().casefold()
                assert v and v not in ('unknown','na','?')
                owner=(t,w if t=='test' and k!='genre' else '')
                assert seen.setdefault((k,v),owner)==owner,(k,v)
    for t,n in [('train',6),('dev',2),('test',8)]:
        assert len(genres[t])>=n
        for h in genres[t]:
            assert sum(r['genre']==h and r['split']==t for r in m)==4
    gold,j,p=[rows(root/(n+'.jsonl')) for n in ('gold','J','M')]
    assert gold.keys()==j.keys()==p.keys()
    clusters=defaultdict(list)
    for w,r in works.items():
        if r['split']!='test':continue
        a=[i for i,g in gold.items() if g['work']==w and g['sets']]
        u=[i for i,g in gold.items() if g['work']==w and not g['sets']]
        assert (len(a),len(u))==(32,8)
        for i in a:
            assert all(x and not set(x).intersection(gold[i]['forbid']) for x in gold[i]['sets'])
        clusters[r['genre']].append(st.mean(hit(gold[i],p[i]['ids'])-hit(gold[i],j[i]['ids']) for i in a))
    assert len(gold)==160*len(clusters)
    for name,d in [('J',j),('M',p)]:
        for r in d.values():
            x=r['ids']
            assert isinstance(x,list) and len(x)==len(set(x))<=6
        for ans in (True,False):
            q=[i for i in gold if bool(gold[i]['sets'])==ans]
            print(name,ans,len(q),'nonempty',st.mean(bool(d[i]['ids']) for i in q),
                  'success',st.mean(hit(gold[i],d[i]['ids']) if ans else int(not d[i]['ids']) for i in q))
    delta={k:st.mean(v) for k,v in clusters.items()}
    rng=random.Random(42)
    c=list(clusters.values())
    b=sorted(st.mean(st.mean(rng.choices(v,k=len(v))) for v in rng.choices(c,k=len(c))) for _ in range(10000))
    print(delta,st.mean(delta.values()),b[249],b[9749])
    print('leave_one_out',{k:st.mean(x for h,x in delta.items() if h!=k) for k in delta})
    print('primary_only',st.mean(delta.values())>=.05 and b[249]>0 and min(delta.values())>=-.05)
root=Path('/content/s2/sealed')
if root.exists():score(root)
else:print('unit checks only')
~~~

拒否問では根拠を提示せず保留した場合を成功とする。実発話が出た場合は行動ログで別途不適切回答に加える。最終保存は manifest、権利台帳参照、環境、コードSHA、乱数、分割監査、逐問予測、根拠範囲、棄却理由、失敗例、採点出力、費用・端末計測、各SHA256。生素材と識別子は公開リポジトリに置かない。開封後の修正は次版で新しい封印群を使用する。

監査時のセル検証記録。架空の64作品でテスト32作品×40問を作り、各作品Jは28問、Mは30問だけ正解を返し残りは空とした。差+.0625、区間[.0625,.0625]、primary_only=True。Mの回答可能問非空率は.9375なので総合判定は不合格。計算確認用であり研究成績には含めない。
