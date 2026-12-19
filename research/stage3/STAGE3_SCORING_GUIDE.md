# 採点と再現

作業場所は research/stage3。Python 3.12、Pillow 13.0.0、FFmpeg 7.1.5、DejaVu Sans Mono。再構築時の画像ライブラリ差でハッシュが変わった場合は原本と差を検査し、新しい正解に上書きしない。

~~~bash
python -m pip install -r requirements.txt
python -m unittest -v
python benchmark.py sample check
python benchmark.py sample export | python interface.py > baseline.local.jsonl
python benchmark.py sample score baseline.local.jsonl
# 全公開データを取得・構築する場合。外部配布元へのアクセスが必要
python build.py cache dev
python benchmark.py dev check
python leakage.py dev
python controls.py dev
python signal_check.py sample
python benchmark.py dev export | python interface.py > dev.local.jsonl
python benchmark.py dev score dev.local.jsonl
python stress.py sample shift500 export | python interface.py > shift.local.jsonl
python stress.py sample shift500 score shift.local.jsonl
~~~

sample はこのディレクトリ内の合成8件だけを指す。完全版は別の dev に生成する。fetch.py と listening.py が必要な素材を取得。後者はアーカイブを先頭から読み、指定30ファイルで終了。全ファイルが必要な場合は事前にcache/test-clean.tar.gzを配置できる。原本キャッシュなしでも合成版は実行可能。--init と --register は初版の台帳生成用で通常の再現には使わない。interface.py は全保留の疎通用。実際の提出プログラムと置き換える。バッチ入力は公開開発用に限る。

## 契約

正解側の各行は qid、text、now_ms、cap_ms、skill、answer、accept、incorrect、context、observed_ms、sets、criterion。context は出題根拠、observed_ms はその到着時刻の配列。保留は sets=[] で近い文脈だけを記録する。sets は許容する根拠集合の配列。提出は qid、answer、ids の3キーのみ。仕様は STAGE3_RESEARCH_HANDOFF.md を参照。

* 答えはUnicode NFKC、両端空白除去、casefold後の一致。最大128文字。根拠は6件以下。空文字、未知・未着ID、ID重複、行の不足・余分・重複、無根拠の非空回答は実行エラー。保留はnullと空列。
* 回答可能問は許容短答と根拠集合1つ以上の完全包含の積。曖昧な同義語をAIに裁定させない。任意の forbid に指定した禁止根拠が混入すれば失敗。公開データでは未指定の余分な可視IDを許す。封印では禁止根拠と派生元を人が登録する。長文の生成品質は測らない。
* success は保留込み。主指標は回答可能問を分母にした answerable_success の作品平均。coverage、回答したときだけの conditional、保留すべき問への false_answer、短答と根拠単独も併記。分母0はnull。素材種別を混ぜた総合点を作らない。
* paired.py は同種別の作品ごとに work,genre,kind,java,candidate を持つJSON配列を入力。両値は0–1。対応差を作品内で作り、ジャンル等重み平均。seed42でジャンルを復元抽出し、その内部で作品を復元抽出して1万回。探索時は --formal を使わない。正式主比較は差≥.05、95%下限>0、最悪ジャンル≥−.05。回答可能問の非空率≥.95、保留問への過剰回答≤.02、安全違反0件を別に確認。primary_onlyだけで採用しない。変形や複数seedを独立作品に数えない。
