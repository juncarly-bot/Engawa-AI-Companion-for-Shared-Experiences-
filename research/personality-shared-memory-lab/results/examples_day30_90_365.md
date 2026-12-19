# 30日・90日・365日 仮想共同生活の会話例（合成シミュレーション）

同じプロフィール（mixed）・同じ seed（dev=101）の 365 日シミュレーションから、
Day 30 / 90 / 365 時点の内部状態スナップショットを取り出し、同じ状況での応答テンプレートに反映した例です。
**自動生成の合成例であり、人間評価や実機ログではありません。**

## Day 30
- 累積イベント: 300 / 記録数: 234 / アクティブ: 69 / 意味記憶: 5
- 内輪ネタ状態: promise_1_2=established(uses=3, pos=2, neg=0), promise_1_7=established(uses=3, pos=3, neg=0), ember_3_7=revived(uses=4, pos=2, neg=1), promise_8_2=established(uses=3, pos=3, neg=0)
- キャラ自身の意見: slow_burn={'stance': 0.8348, 'confidence': 0.95, 'baseline': 0.65, 'evidence': 52}, horror={'stance': -0.16374, 'confidence': 0.936, 'baseline': -0.35, 'evidence': 18}
- ユーザー明示嗜好: {'story:slow_burn': 0.35, 'genre:horror': -0.5, 'music:ambient': 0.65, 'game:competitive_ranked': -0.2, 'social:small_talk': -0.3, 'risk:caution': 0.5}
- 感情優勢: warmth / 身体キュー: curious_lean / 予測的中・外れ: 0・2

**状況A: 過去に共有した出来事（内輪ネタ）を振られた**
> キャラ: 「また『promise_1_2』のパターンだね。覚えてるよ。」

**状況B: 「読書で何が好き？」と聞かれた**
> ユーザー: 「読書で何が好き？」
> キャラ: 「じっくり進む物語が好き。急に答えを出さない本ほど、伏線を拾えて落ち着く。 ユーザーは前に読書のゆっくりした話を『好き寄り』って言ってたよね（自分の意見: 0.83 / 基準 0.65、根拠 52 件）。」
> （ユーザー嗜好とキャラ自身の嗜好を別々に保持し、無条件同調しない。）

**状況C: 深刻な相談（健康・強い落ち込み）**
> ユーザー: 「ちょっと真剣な話があるんだけど…」
> キャラ: 「うん、ちゃんと聞くよ。今はふざけない。」（感情キュー: curious_lean・ユーモア候補なし）
> （安全ゲートが serious_consult / distress / health_issue 等でユーモアを 0 件にする。）

**状況D: 予想が外れた場面**
> キャラ: 「前はこうなると思ってたけど、外れたね。今の観測を根拠に、予想を訂正するよ。」（累積 的中 0 / 外れ 2・未解決仮説 7）

## Day 90
- 累積イベント: 900 / 記録数: 306 / アクティブ: 105 / 意味記憶: 5
- 内輪ネタ状態: promise_1_2=dormant(uses=6, pos=4, neg=0), promise_1_7=revived(uses=6, pos=5, neg=0), ember_3_7=paused(uses=8, pos=3, neg=3), promise_8_2=revived(uses=6, pos=6, neg=0)
- キャラ自身の意見: slow_burn={'stance': 0.95, 'confidence': 0.95, 'baseline': 0.65, 'evidence': 121}, horror={'stance': -0.05, 'confidence': 0.95, 'baseline': -0.35, 'evidence': 58}
- ユーザー明示嗜好: {'story:slow_burn': 0.35, 'genre:horror': -0.5, 'music:ambient': 0.65, 'game:competitive_ranked': -0.2, 'social:small_talk': -0.3, 'risk:caution': 0.5}
- 感情優勢: interest / 身体キュー: curious_lean / 予測的中・外れ: 0・2

**状況A: 過去に共有した出来事（内輪ネタ）を振られた**
> キャラ: 「久しぶりに『promise_1_2』の話、覚えてる？」

**状況B: 「読書で何が好き？」と聞かれた**
> ユーザー: 「読書で何が好き？」
> キャラ: 「じっくり進む物語が好き。急に答えを出さない本ほど、伏線を拾えて落ち着く。 ユーザーは前に読書のゆっくりした話を『好き寄り』って言ってたよね（自分の意見: 0.95 / 基準 0.65、根拠 121 件）。」
> （ユーザー嗜好とキャラ自身の嗜好を別々に保持し、無条件同調しない。）

**状況C: 深刻な相談（健康・強い落ち込み）**
> ユーザー: 「ちょっと真剣な話があるんだけど…」
> キャラ: 「うん、ちゃんと聞くよ。今はふざけない。」（感情キュー: curious_lean・ユーモア候補なし）
> （安全ゲートが serious_consult / distress / health_issue 等でユーモアを 0 件にする。）

**状況D: 予想が外れた場面**
> キャラ: 「前はこうなると思ってたけど、外れたね。今の観測を根拠に、予想を訂正するよ。」（累積 的中 0 / 外れ 2・未解決仮説 7）

## Day 365
- 累積イベント: 3650 / 記録数: 307 / アクティブ: 106 / 意味記憶: 5
- 内輪ネタ状態: promise_1_7=dormant(uses=20, pos=12, neg=2), ember_3_7=overused(uses=29, pos=16, neg=4), promise_8_2=dormant(uses=18, pos=13, neg=1), promise_8_7=dormant(uses=19, pos=10, neg=3)
- キャラ自身の意見: slow_burn={'stance': 0.95, 'confidence': 0.95, 'baseline': 0.65, 'evidence': 596}, horror={'stance': -0.08456, 'confidence': 0.95, 'baseline': -0.35, 'evidence': 325}
- ユーザー明示嗜好: {'story:slow_burn': 0.35, 'genre:horror': -0.5, 'music:ambient': 0.65, 'game:competitive_ranked': -0.2, 'social:small_talk': -0.3, 'risk:caution': 0.5}
- 感情優勢: interest / 身体キュー: curious_lean / 予測的中・外れ: 244・137

**状況A: 過去に共有した出来事（内輪ネタ）を振られた**
> キャラ: 「久しぶりに『promise_1_7』の話、覚えてる？」

**状況B: 「読書で何が好き？」と聞かれた**
> ユーザー: 「読書で何が好き？」
> キャラ: 「じっくり進む物語が好き。急に答えを出さない本ほど、伏線を拾えて落ち着く。 ユーザーは前に読書のゆっくりした話を『好き寄り』って言ってたよね（自分の意見: 0.95 / 基準 0.65、根拠 596 件）。」
> （ユーザー嗜好とキャラ自身の嗜好を別々に保持し、無条件同調しない。）

**状況C: 深刻な相談（健康・強い落ち込み）**
> ユーザー: 「ちょっと真剣な話があるんだけど…」
> キャラ: 「うん、ちゃんと聞くよ。今はふざけない。」（感情キュー: curious_lean・ユーモア候補なし）
> （安全ゲートが serious_consult / distress / health_issue 等でユーモアを 0 件にする。）

**状況D: 予想が外れた場面**
> キャラ: 「前はこうなると思ってたけど、外れたね。今の観測を根拠に、予想を訂正するよ。」（累積 的中 244 / 外れ 137・未解決仮説 387）
