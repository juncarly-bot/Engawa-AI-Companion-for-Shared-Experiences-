# 第二次研究　独立監査意見

**条件付き採用。検索の回帰試験には使える。未知作品・Androidでの優越性と自然な反応は未立証。** 研究者の学習プロセスから独立して凍結JSONL、Java、Python、保存順位、教師出力を突き合わせた。新規の学習、API、Colab、Android変更は行っていない。

## 対象と版

Gitの調査時点。基準は 33580f3f49411eda05adfb9d476798b6b2dcd220 の research/continuous-cognition-lab/stage2。以下の scripts、results、gpu、data はここからの相対位置。

|参照先|照合内容|
|---|---|
|main 448f320|旧画面制御と別置き自律エンジン。比較Javaをmainの端末結果と呼べない|
|feature/phase8-memory 7b798e6、research/perception-lab 3058970|物語記憶の系譜と先行の模擬ゲーム評価を区別|
|feature/perception-integration 6a40059|初回監査時の3887832から進行。MuseOverlayの呼出し、NarrativeMemory.context と検索部品の差分を再確認|
|research/continuous-cognition-lab b88d60d|統制生成器、埋め込みの日本語prefix、Recordの定義|
|audit/cognition-b88d60d-20261218 a193f37|audit/probe.py、PROBE.txt の過去時点、順序変形の問題提起|
|audit/cognition-stage2-b88d60d cfbade1|Javaの提示予算、分割、封印、事前ゲートの基準。今回の公開ブランチ起点|
|research/continuous-cognition-stage2 33580f3|上記Stage 2全系統。比較コードの実行は別展開した固定版|

## 15項目の判断

|項目|所見と根拠|
|---|---|
|1 JVM同等性|部分的。java/dev/muse/plus/Stage2JavaRecallHarness.java は未改変の NarrativeRecall.search と Options.FULL を使う。クエリのエンティティはロード済み全行から末尾名を部分一致。実際は engawa/app/src/main/java/dev/muse/plus/NarrativeMemory.java:511–537 で現在作品の名前解決、6件検索、longTail 再検索、used、render、coreや関係メモとトークン配分。MuseOverlay は画面文＋証拠、既定700トークンを渡す。ハーネスは10件、独立試験は後から6件2400バイト。seed42でk=6直指定と上位6件の差0でも全経路の同等性は成立しない|
|2 情報・時刻|同じJSONLの text/work/cap_pos/now_ms を供給。Javaは holder や entities を渡すが元の cause/outcome_of を同じ辺として使わない。Mは手付けの型、話者、作品、正確な時刻、信頼度、因果辺を利用可能。音画の正解記述を与える条件は上限試験|
|3 過去検索|壁時計によるJava逐次追加とM候補制限は改善。Mの全期間の話数存在検査で非干渉の反例が成立。Javaは到着済み・視聴範囲外の行で首位変化。詳細は失敗分析|
|4 統計・索引|stage2_memory.py:138–218,390–404 で文書単位のTF・長さ・ベクトルは全件事前生成、df・平均長・密ベクトル上位80のmin/maxは利用可能候補内。主方式に全件ANN探索はない。1-hopは全件で双方向リンク構築後、近傍の到着と位置を再検査。辺の判明時刻は追跡せず、capなしのmax_posも全体依存。Javaは NarrativeRecall:107–122 でスコア正規化後にallowedを適用|
|5 ラベル・ID|QueryInputにqtype・正解を直接渡す旧問題は改善。ord_..._paraphrase、skyline/q_core と e_core、エピソード・時刻付きファイル名、holder、valid_to は攻撃面。実際に正解IDを直接返すコードは未確認。閉鎖済みfactを最初から過去扱いするJava変換にも注意|
|6 生成器との一致|stage2_synth.py:44–82、build_stage2_independent.py:103–130 が同じ引用構文と6変種を供給。モデル側もかぎ括弧の2断片を抽出してBM25・位置比較。自然な語り直しとは異なる|
|7 重複|dev 42/101と残り3 seedに共通する完全一致質問244種。独立6素材内のduplicate_audit.json は重複質問22群、近似文10対、100画像中dHash距離≤6が370対。作品分割をまたぐ画像流出件数とは解釈できない。音声波形の独立性を測れる分割資料なし|
|8 保留|統制は正解あり・順序以外が分母。Mの未回答もここでは失敗。独立Mは230/272、10保留、回答時230/262。条件付き値だけを採らない|
|9 教師循環|gpu/stage2_qa_balanced_l4.py:44–51 は画像と問題・選択肢を渡し文字比較。直接の自己採点は確認せず。教師記述検索は最近傍時刻へのID置換、蒸留は同系教師との一致。人間による妥当性は未測定|
|10 区間|stage2_bootstrap.py の単位は作品で妥当。ただし1ジャンル1作品で分離不能。全列挙と符号検定を再現報告に掲載|
|11 配分|独立272問中126問が21組の順序変種。FLEURS 36問は両者全正解。平均はこの構成に依存|
|12 不明・欠落|独立272問で正解空集合は0。統制の保留対象70問でMは30問、Javaは70問に非空候補。候補提示と発話の違いに注意|
|13 未来字幕|run_stage2_autonomy.py:31–69,100–138,197–205 は既着の字幕に限定。100ms刻みで700msの既知の無音を待つ。長さは文字数×110msを1.5–6秒に制限。到着した時点で全文と推定終端を知り、全イベントから時計の範囲を作る。未来の台詞開始を直接探す旧方式は解消。ストリーミングASRの実証ではない|
|14 視覚|render_frame と frame_specs に正答文字が頻出。選択位置のみで30/30。画像の理解を識別できない|
|15 蒸留|run_stage2_distill.py:58–87,128–181。正規化重複を落とした後の通常CVは行単位。別にソース除外試験あり。手書き辞書と文字ハッシュ、発話/身振りの統合が分布変化に弱い。因果の特定は未了|

## 判定

信用できるのは固定入力での順位指標の改善、独立スイートでの引用順序処理、キャプション置換時の検索低下。信用できない外挿は汎用QA精度98%、未見実ゲームの理解、視覚推論100%、実機の割込み確率。次の実験では現在のJavaの最終提示と同一の根拠予算、独立収録、時点別に確定した状態、保留を含む真の未見試験が必要。第三次の公開開発データにも同じ基準を適用し、正式な封印成績は出していない。
