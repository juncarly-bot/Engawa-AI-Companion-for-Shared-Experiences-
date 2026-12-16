# Engawa

**日本語** | [Read in English](README.en.md)
**AI Companion for Shared Experiences**

ゲームも、映画も、勉強も。スマートフォンの中で日常を一緒に過ごす AI コンパニオン。

An independent Android AI companion designed to share everyday experiences, respond through expressive animation, and remember moments together.

> **開発中 / Development preview**  
> 安定版としての一般配布はまだ行っていません。以下では main の基盤と実験ブランチの成果を区別しています。

## Engawa が目指すもの：一緒に見る、考える、感じる、覚えている

**会話の相手であるだけでなく、同じ体験に参加する存在。** Engawa は、ユーザーが許可したスマートフォンの画面・音響を手がかりに、ゲームやアニメ、読書、勉強を一緒に楽しむことに特化した AI コンパニオンです。操作代行や汎用アシスタント機能の網羅よりも、共同体験の豊かさを優先します。

### 4つの設計上の強み

| | Engawa のアプローチ |
| --- | --- |
| **① 自発的な共同鑑賞** | ユーザーが質問しなくても、画面・音響の変化から話す、驚く、喜ぶ、静かに見守るといった行動を選択。毎回クラウドに問い合わせるのではなく、端末内の判断と必要時の DeepSeek を組み合わせる。 |
| **② 予想・考察・答え合わせ** | 物語の展開を予想し、観測した根拠から考え直し、答え合わせする。予想と確定事実を区別し、作品・話数ごとの文脈とネタバレ防止を重視する。 |
| **③ 共同体験で変化する人格** | 自律人格エンジン v3（M1〜M10）が気分、感情、意見、興味、目標、会話の流れ、記憶と内省を管理。共有した体験を後日の話題や意見形成に活かす。単に会話履歴を蓄積するだけではない設計。 |
| **④ 言葉だけに頼らない身体表現** | 発話と身体動作を独立させ、うなずき、驚き、喜び、落胆、読書、お茶などを状況に応じて選ぶ。何も話さない時間も共同体験の一部として扱う。 |

### 次の重点：Turbo × 共同体験の人格

**Turbo（研究・開発予定）** は 1〜3 秒間隔の観察を候補とし、出来事の検出から身体反応まで1秒以内を初期目標とします（観察待ち時間は別計測）。即時の端末内反応と、必要な時だけ行うクラウドでの深い理解・発話を分離し、API 呼び出し、発熱、電池消費との両立を検証します。

**Animation Lab（研究・開発予定）** では既存53動作を基盤に、生成動画14本を候補として、全身スプライト、時間的一貫性、動作の接続、自然な感情表現を改善します。重大な描画破綻は不採用とし、人間による目視評価を必須にします。

**GPU蒸留・軽量化（研究予定）** では、画面変化の重要度、発言と沈黙、感情・演技、記憶検索などを軽量な端末内判断へ移せるか評価します。スマートフォン上で巨大な生成モデルを動かすこと自体は目的ではありません。

これらは [正式な開発方針 Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18) に記録された目標です。競合製品より速い、あるいは唯一の機能であるという主張は、同条件での比較測定がない限り行いません。

## 開発状況（2026-12-16）

**main は旧基盤・案内文書、公開試験版は v0.5.1-preview、最新開発系列は Phase 8（PR #16 → #17 → #19、未マージ）です。** 以下の成果は公開 APK にすべて含まれるわけではありません。

| 領域 | 最新の開発状況 |
| --- | --- |
| 共同鑑賞・会話 | DeepSeek Flash Vision、画面・音響観察、自発発話、同意付き画像送信（#15） |
| 自律人格 | v3 の M1〜M10 を Java に移植。53 動作選択、記憶・内省、感情・意見・関心を接続（#16） |
| 予想と共同記憶 | 端末内の答え合わせと v3 の接続（#17）、記憶の根拠付け・想起順位の修正、未決の予想に関する断定抑制（#19） |
| 推論 | 内蔵 Qwen / llama.cpp を廃止し、軽量な端末内人格エンジン＋同意付き DeepSeek API に移行。端末内のみでは生成 LLM・オフライン画像理解は使わず OCR 等で動作 |
| UI | 縁側・思い出・人物・API・設定の5タブ。API使用量・推定費用を記録（#16） |
| 身体表現 | 旧 WebP 159点・53動作の試験版あり。動画14本を候補とする新素材の加工・品質評価・再生統合は研究段階（#18） |
| 配布 | 開発 APK は Actions Artifact 経由。継続署名の鍵登録と実機検証は未完了 |

### 測定済みの成果

| 指標 | 結果と測定条件 |
| --- | --- |
| 人格エンジン移植 | 研究版との1,676ティックの判断一致（同一入力・応答・設定、JVM / Android 15、#16） |
| 記憶想起 | 独立評価 phase8n で端末のみ・他作品の気づきあり・実 DeepSeek の各条件3/3（小規模な模擬評価、#19） |
| 実 DeepSeek | 3回の試験で合計費用上限推定 $0.067、平均応答時間1.7〜2.0秒、キャッシュヒット率55〜63%（#19） |
| 静観と答え合わせ | 静かにすべき43段での発言0、修正後の答え合わせとの食い違い0（試験シナリオ内、#19） |
| 回帰試験 | JVM 275件・Android 15 の40件で失敗0（#19報告。Android のスキップを含む総数は成功数と同義ではない） |

実機での連続共同鑑賞、自然さ、発熱・消費電力、Turboの遅延目標、新スプライトの品質は未検証です。小規模な評価を一般的な性能保証とはみなしません。

- [自律人格・API管理 PR #16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) · [予想・記憶統合 PR #17](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/17) · [記憶改善・実 API 評価 PR #19](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/19)
- [GPU研究・正式方針 Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18) · [研究ブランチ](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/autonomous-engine) · [開発状況・PR・ブランチ索引](engawa/DEVELOPMENT_STATUS.md)

## 試す・開発する

対象は Android 14 以降、主要検証環境は Android 15 エミュレーターです。

- 公開試験版：[v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview)（旧デザイン、旧推論構成）。リリースの素材条件・署名・バックアップ注意を必ず確認してください。安定版ではありません。
- 最新開発版：[Phase 8 の Actions](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49783025270)。開発用 Artifact はログイン・権限が必要な場合があります。素材を含むビルドの公開配布は権利確認を優先してください。
- Phase 8 の継続署名鍵は登録待ちです。署名が異なる APK は上書きできません。記憶・設定を先に保全し、失ってはいけないデータがある場合はアンインストールしないでください。[署名手順](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)
- [Android README](engawa/README.md) は main の旧基盤向けです。Phase 8 の仕様は [報告書](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/feature/phase8-memory/engawa/PHASE8_REPORT.md) を優先してください。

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

## プライバシーと権利

画面観察・音声取得はユーザーの明示的な許可を前提とし、保護されたコンテンツを迂回しません。クラウドへの画面・履歴・記憶の送信は個別の設定に従います。機密情報を扱うアプリは観察対象に含めないでください。

Engawa は独立した非公式プロジェクトであり、第三者の製品・キャラクターの権利者との提携を示すものではありません。名称は暫定で、商標・素材の再配布許諾は確認が必要です。第三者の素材やモデルには各自の利用条件が適用されます。

詳細は [RIGHTS_AND_DISTRIBUTION.md](RIGHTS_AND_DISTRIBUTION.md) を参照してください。
