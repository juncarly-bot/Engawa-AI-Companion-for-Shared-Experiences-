# Engawa

**日本語** | [Read in English](README.en.md)

ゲームで逆転した瞬間に、画面の片隅で一緒に喜ぶ。物語が進むと、前に立てた予想を思い出す。**Engawa は、スマートフォンでゲームや動画、読書、勉強を一緒に楽しむ Android 向け AI コンパニオンです。**

**開発中・Android 14 以降対応**  
公開試験版は **v0.5.1-preview** です。以下の機能紹介は開発版を対象としています。記憶と会話の改良を進めている [Phase 10](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/feature/phase10-integrated-companion) は、まだ一般公開していません。

## 一緒に見ているとき、どう動く？

- **ゲーム中**　画面に変化があると、キャラクターが身を乗り出したり、言葉より先に表情や動きで反応したりします。
- **動画の会話中**　登場人物が話している間はコメントを待ち、同じ反応の繰り返しを抑えます。
- **物語の続きで**　以前の予想と実際に見た出来事を分けて記録し、新しい手がかりが出ると答え合わせをします。

## 試してみる

| 目的 | 入手先 | 確認しておくこと |
| --- | --- | --- |
| 公開版を試す | [v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) | 旧デザイン・旧推論構成の試験版です。 |
| Phase 9 の動作を試す | [検証済みデバッグ APK の取得先](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50350908007) | **Artifacts** 欄の `Engawa-0.6.0-dev-bb00ac9-debug` を選びます。ログインが必要な場合や保存期限があります。 |
| ソースから開発する | [Phase 10 開発ブランチ](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/feature/phase10-integrated-companion) | [main の Android README](engawa/README.md) は旧構成向けです。 |

**インストール前に**　署名が違う APK は上書きできません。記憶や設定を退避できない場合は、現在のアプリをアンインストールしないでください。[署名手順](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)

**初めて使うときは**　観察対象は個別に許可し、共有してよい動画で、画面・再生音声の取得範囲とクラウド送信の設定を確認してください。銀行、パスワード管理、私的なメッセージは観察対象から外してください。DeepSeek API の利用には料金がかかる場合があります。

## 開発状況（2026 年 12 月 19 日）

**Phase 10 で変わること**

- **思い出を共有する**　チャット、人物・思い出タブ、共同鑑賞から同じ記憶を参照できるよう、[Android の SQLite に記憶を統合](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/105a24c)しました。旧データの移行と検索方式の切り替えにも対応しています。
- **話すタイミングを選ぶ**　[会話制御](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/f83b8e0)で質問や褒め言葉の繰り返しを抑えます。コメントを待つ間も、表情や動きで反応できます。
- **観察と保存の不具合を修正**　[機密アプリの除外、発話後の抑制解除、記憶削除後の ID 衝突、高頻度観察からの復帰](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/31b7473)を修正しました。

**検証状況**　[Phase 10 の CI（`f83b8e0`）](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50431047619) ではデバッグ APK のビルドと旧版からの更新試験が成功し、Android 15 の端末テストが失敗しました。実機での電池消費、発熱、会話の自然さは未確認です。

**Phase 9 の検証範囲**　[Android 15 エミュレーターの 31 分試験](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50355671134)では、認知エンジンが 620 回判断し、発言は 1 回、有料 API の呼び出しは 0 回でした。画面取得からキャラクター描画までの一連の動作や、日常の発言頻度・料金はこの試験では分かりません。

## 研究で分かったこと

以下は個別の研究結果です。公開 APK の性能評価には使えません。

- [Stage 7](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3c7b114/research/real-world-cognition-lab/stage7/FINAL_REPORT.md)　日本語音声に同じ強さの BGM を重ねた試験で、SenseVoice の文字誤り率は 7.86% でした。一方、合成した重要な画面変化の検出では、種類別の再現率の平均が 43.9% にとどまりました。
- [長編動画の理解](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/669436f/research/long-video-teacher-lab/FINAL_REPORT_JA.md)　45 問の比較で字幕が正答率を最大 17.8 ポイント引き上げました。誤りの多い音響タグを加えると成績が下がる条件もありました。
- [長期記憶](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/49727d0/research/episodic-memory-relationship/FINAL_REPORT.md)　公開英語会話の検索では、新方式の検索時間（p95）が 39.27 ms から 4.44 ms に短縮しました。一方、上位 10 件に根拠の発言が入る割合は 88.1% から 81.1% に下がり、情報不足の 30 問で保留できたのは 0 問でした。

<details>
<summary>キャラクターの表現・UI 設計・これまでの研究</summary>

## Engawa が目指すもの：一緒に見る、考える、感じる、覚えている

**会話の相手であるだけでなく、同じ体験に参加する存在。** Engawa は、ユーザーが許可したスマートフォンの画面・音響を手がかりに、ゲームやアニメ、動画視聴、読書、ネットサーフィン、勉強を一緒に楽しむことに特化した AI コンパニオンです。操作代行や汎用アシスタント機能の網羅よりも、共同体験の豊かさを優先します。

### 4つの設計上の強み

| | Engawa のアプローチ |
| --- | --- |
| **① 自発的な共同鑑賞** | ユーザーが質問しなくても、画面・音響の変化から話す、驚く、喜ぶ、静かに見守るといった行動を選択。毎回クラウドに問い合わせるのではなく、端末内の判断と必要時の DeepSeek を組み合わせる。 |
| **② 予想・考察・答え合わせ** | 物語の展開を予想し、観測した根拠から考え直し、答え合わせする。予想と確定事実を区別し、作品・話数ごとの文脈とネタバレ防止を重視する。 |
| **③ 共同体験で変化する人格** | 自律人格エンジン v3（M1〜M10）が気分、感情、意見、興味、目標、会話の流れ、記憶と内省を管理。共有した体験を後日の話題や意見形成に活かす。単に会話履歴を蓄積するだけではない設計。 |
| **④ 言葉だけに頼らない身体表現** | 発話と身体動作を独立させ、うなずき、驚き、喜び、落胆、読書、お茶などを状況に応じて選ぶ。何も話さない時間も共同体験の一部として扱う。 |

### もうひとりと過ごす日常

ゲームで勝った瞬間に一緒に喜ぶ。物語の伏線を予想し、後で答え合わせをする。読書中は静かにお茶を飲み、以前一緒に見た作品の話を思い出す。Engawa が目指すのは、そんな何気ない時間の積み重ねです。

## Perception Lab：画面と音から出来事を捉える（GPU研究完了）

A100 80GB上で、1,911件の評価サンプルを事前固定し、視覚・聴覚・時系列統合・蒸留を比較。作品や話者などの単位で学習・評価を分離しました。有料APIの新規使用は $0（GPU利用料を除く）。公開成果は [research/perception-lab](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/perception-lab) に保存しています。

| 評価項目 | 比較結果 | 解釈 |
| --- | --- | --- |
| 模擬ゲームの短時間イベント見逃し率 | 10秒固定 86.0% → 適応型Turbo 13.3% | 観察間隔の比較。実機の反応時間ではない |
| BGM中の発話区切り検出 | 20% → Silero VAD v5 100% | 15例の混合音声評価。端末内導入候補 |
| 非発話音の誤処理 | SenseVoiceの誤認識46.7%、Sileroゲートの誤通過6.7% | 指標は厳密には異なる。実機でASRと接続して検証する |
| 未知の模擬ゲームの認識 Macro-F1 | 音のみ0.358、視覚のみ0.469、両方0.536、時系列Cross-Attention 0.655 | 視聴覚と時間の統合が有効 |
| 軽量蒸留モデル | OOD 0.662 ± 0.028、15.6KB INT8候補 | 別レイアウトで0.336 ± 0.167。汎用性不足・非商用データ由来のため研究専用 |
| 画像だけの重要イベント認識 | Qwen3-VL-8B F1 0.947 | GPU教師の模擬ゲーム評価。Androidの達成値ではない |
| 効果音・感情の分類 | CLAP OOD F1 0.946、Qwen2-Audio OOD F1 0.864 | GPU教師の個別ベンチマーク。端末への直接搭載はしない |

Androidへの優先導入候補は Silero VAD、SenseVoice多言語自動認識、画面差分・OCRルールの改善、適応型Turbo（通常3秒、重要場面1.1〜1.5秒、静止時10〜20秒）、音声処理の並列化、視聴覚の矛盾時の保留、必要時のみDeepSeek Visionへの問い合わせです。感情推定を事実として扱わず、画像送信は同意と予算に従います。

**研究成果と製品性能は別です。** 商用ゲーム・YouTubeの長時間共同視聴、ブラウジングの継続理解、電池・発熱・遅延・API実費は実機で未検証。蒸留済みチェックポイントと制限素材は公開ブランチに含めていません。

[研究報告書](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/PERCEPTION_LAB_REPORT.md) · [Android統合仕様](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/ANDROID_PERCEPTION_HANDOFF.md) · [ライセンス監査](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/LICENSE_AUDIT.md) · [再現手順](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/REPRODUCE.md)

## 高頻度の共同鑑賞を、少ないクラウド問い合わせで

**適応型 Turbo（研究・統合前）** は、初期研究では通常1.2〜3.5秒間隔の観察を候補とし、端末内で重要な変化を選別します。身体反応・静観・クラウド思考を分けることで、観察回数とAPI回数を直結させず、必要な場面に計算資源を使う設計です。検出後1秒以内の身体反応は初期目標であり、観察待ちを含む実際の反応時間は未測定です。

| 初回の129.4分・69イベントの模擬比較 | 従来10秒 | 単純な高速観察 | 蒸留ゲート付きTurbo |
| --- | ---: | ---: | ---: |
| イベント検出率 | 58.0% | 92.7% | 87.0% |
| 短時間通知検出率 | 51.2% | 90.2% | 85.4% |
| API呼び出し/時 | 25.0 | 110.8 | 25.5 |
| 推定API費用/時 | $0.0103 | $0.0454 | $0.0105 |

初回実験では単純な高速観察比で約77%のAPI呼び出し削減を観測しましたが、後述する蒸留監査でデータ・特徴量の問題が判明しました。**この値は製品性能や未知作品での削減率を保証するものではありません。**

追加監査では、5条件・計6時間の模擬ストレス試験において、第1層フィルタと重要度ゲートの併用で誤反応率5.6〜6.3%を報告（高変化ゲーム・反復字幕でルール単独62.4〜68.8%）。適応型Turboを標準モードにする方向で、ゲートの独立評価と実機検証を進めます。

### 節約だけでなく、豊かな思考のためのAPI予算

3時間の模擬共同鑑賞で、重要イベントの思考・記憶カバー率は毎時25回の上限で39.5%、50回で79.6%、100回で91.8%（実際の呼び出し59.7回/時）と報告されました。標準上限60〜80回/時、節約25〜30回/時が候補です。発言頻度と内部思考頻度は別々に扱います。

1日3時間・30日、1ドル150円、59.7回/時、監査報告の単価$0.000415/回を仮定すると月約335円（キャッシュなしの想定単価$0.00085では約685円）。**推定であり、実際の請求・思考品質・電池消費を測った結果ではありません。** DeepSeekを現行の主力とし、他のクラウドAPIとの比較は将来の研究候補です。

## Animation Lab：言葉より先に伝わる感情

既存53行動を維持しつつ、GPUで全身スプライトを事前生成・加工する研究を実施。生成動画14本の候補のうち取得できた10本を5手法の比較を経て512×512・24fpsに変換しました。BiRefNet、外周領域による内部保護、オプティカルフロー、背景色除去を組み合わせた方式を候補としています。

| 追加監査の報告 | 結果 |
| --- | --- |
| 採用候補 | 9本 / 加工10本（残り4本の原本は未取得） |
| 候補の全フレーム検査 | 1,021フレーム、枠外欠け・浮遊ゴミ検出0 |
| 遷移評価 | 9×9＝81組、最低77.1 / 平均88.8（独自スコア） |
| 全10本のWebP q88容量 | 35.2MB |
| 不採用素材 | sad_01：原本のカメラズームによる見切れ |

自動検査は採用候補の選別であり、自然な演技・接続を保証しません。人間の目視確認、再生統合、実機RAM・電池測定が残っています。素材の再配布権確認前に公開APKや公開リポジトリへ収録しません。

## GPU研究と厳格な再評価

大型教師モデルの学習をGPUで行い、スマートフォンには軽量な判断だけを移す方針です。初回の高精度な蒸留結果は、追加監査で学習側と同じ合成定型文を共有する評価例224/645件（34.7%）と、Android第1層で未取得の5特徴量が判明したため、採用根拠から除外しました。独立OOD 100件・5 seedで再評価した結果は以下の通りです。

| タスク | 追加監査結果・方針 |
| --- | --- |
| 重要度 | 旧モデルOOD F1 0.310、厳格ルール0.711。新蒸留も単独置換には不足。補助利用を研究 |
| 行動振り分け | 新蒸留Macro-F1 0.636、厳格ルール0.648。ルール優先 |
| 感情・演技 | 新モデル0.403、厳格ルール0.652。不採用 |
| 記憶リランク | 7重み線形モデルがOOD 6/6でR@1 100%。小標本の採用候補、追加評価が必要 |
| 予想の答え合わせ | 現行Java判定を維持。蒸留単独置換は不採用 |

小型MLPのためのONNX Runtime導入は見送り、必要な場合は軽量な配列演算を優先する方針です。次の研究では実行時に取得できる特徴量、重複のない多様なデータ、独立評価を重視します。GPU性能や合成件数だけを品質の根拠にはしません。

上記は2026-12-16〜17のColab研究・監査の開発者報告（`ISSUE18_GPU_RESEARCH_REPORT.md` / `AUDIT_V2_REPORT.md` / `ANDROID_INTEGRATION_HANDOFF_SPEC.md`、非公開Drive保管）に基づく研究段階の結果であり、公開コードから独立再現されたものではありません。[研究方針 Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18)

## 時間とともに表情を変える縁側（採用済みデザイン・未実装）

機械の操作パネルではなく、キャラクターと暮らす空間へ。柔らかな和紙・木目、丸みのある吹き出し、思い出帳のような記憶画面、背景とUIが同期する時間帯テーマを採用しました。

| 時間（端末の現地時刻） | テーマ | 基調色 / アクセント |
| --- | --- | --- |
| 06:00〜10:00 | 若葉と生成り | `#F4F0E7` / `#829B7C` |
| 10:00〜16:00 | 空色と白雲 | `#ECF3F7` / `#7C9FB5` |
| 10:00〜16:00 | 桜と白磁 | `#FAF1F0` / `#BB8993` |
| 16:00〜19:00 | 蜂蜜と木漏れ日 | `#F5EADC` / `#B48D58` |
| 19:00〜翌06:00 | 月夜と藤色 | `#222532` / `#AD9FCB` |

ホームは同じ縁側・庭に固定し、朝昼夕夜・四季・風・雨・雲を軽量レイヤーで表現します。思い出は居間、設定は書斎をモチーフとします。キャラクターのタップで入力、長押しで観察モード切替、感情に応じた吹き出し、初回6段階の案内を採用方針としています（未統合）。背景の演出にAPIを使用しません。

昼は空色・桜色を日ごとに等確率で選び、同じ日には再起動しても維持。時間帯の境界は緩やかに切り替え、操作の配置は変えません。設定は「一緒に見る」「おしゃべりの頻度」「考える深さ」を中心に整理し、技術的な項目は詳細設定・APIタブに集約します。安全状態と即時停止は隠しません。

[正式UI設計 Issue #5 §8](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/5) に詳細を記録しています。

</details>

<details>
<summary>技術構成と開発資料</summary>

## 技術構成

```mermaid
flowchart TD
    V["画面・OCR"] --> C["状況理解・注意"]
    A["音声・音響"] --> C
    M["記憶・人格・感情"] <--> C
    C --> P["行動選択"]
    P --> E["表情・身体動作・生活行動"]
    P --> S["会話・静観"]
    C -. 必要時 .-> L["DeepSeek API（同意・予算付き）"]
    L --> C
```

図は Phase 8 の開発方針を示します（main は旧構成）。各機能の実装・検証範囲は開発記録を参照してください。利用した OSS の出典と採用範囲は個別に記録します。

## ドキュメント

| 資料 | 内容 |
| --- | --- |
| [正式UI設計 #5](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/5) | 時間帯テーマ・設定・観察同意 |
| [Perception Lab](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/perception-lab) | 視覚・聴覚・時系列認識の研究結果とAndroid移植仕様 |
| [GPU研究計画 #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18) | Turbo・アニメーション・蒸留 |
| [現在の開発状況・ブランチ索引](engawa/DEVELOPMENT_STATUS.md) | 最新状況・PR・リリース・整理方針 |
| [動画アニメーション引き継ぎ](engawa/VIDEO_ANIMATION_HANDOFF.md) | 次の素材変換・再生統合 |
| [Android README](engawa/README.md) | 導入・AI 接続・ビルド・制約 |
| [ロードマップ](engawa/ENGAWA_ROADMAP.md) | 開発段階・次の優先事項・ブランチ運用 |
| [開発記録](engawa/PROGRESS.md) | 実装と検証の履歴 |
| [共同鑑賞](engawa/CO_VIEWING_SYSTEM.md) | 画面観察・共同体験 |
| [生活システム](engawa/LIFE_SYSTEM.md) | キャラクターの自律行動 |
| [キャラクター仕様](engawa/CHARACTER_SPEC.md) | 素材形式・アニメーション |
| [エンジン接続仕様](engawa/ENGINE_INTERFACES.md) | 内部インターフェース |
| [OSS 採用一覧](engawa/OSS_DEPENDENCIES.md) / [調査記録](engawa/OSS_RESEARCH.md) | 既存技術の採用・出典 |
| [第三者ライセンス](engawa/THIRD_PARTY_NOTICES.md) | OSS の表示・帰属 |
| [権利と配布](RIGHTS_AND_DISTRIBUTION.md) | 名称・素材・配布前の確認事項 |

</details>

## プライバシーと権利

画面観察・音声取得はユーザーの明示的な許可を前提とし、保護されたコンテンツを迂回しません。クラウドへの画面・履歴・記憶の送信は個別の設定に従います。機密情報を扱うアプリは観察対象に含めないでください。

今後のUIでは、初回起動時に観察の目的・範囲を説明して同意を得た後、通常アプリを対象とする手動除外リスト方式を採用予定です。観察開始前に銀行・決済・パスワード管理・私的なメッセージ等を除外するよう案内し、端末内観察とクラウド送信の同意を分けます。機密アプリの自動判別・推薦・自動除外は後続課題であり、現時点で自動保護されるとは限りません。OS保護、キーボード中の観察停止、即時停止を維持します。

Engawa は独立した非公式プロジェクトであり、第三者の製品・キャラクターの権利者との提携を示すものではありません。名称は暫定で、商標・素材の再配布許諾は確認が必要です。第三者の素材やモデルには各自の利用条件が適用されます。

詳細は [RIGHTS_AND_DISTRIBUTION.md](RIGHTS_AND_DISTRIBUTION.md) を参照してください。
