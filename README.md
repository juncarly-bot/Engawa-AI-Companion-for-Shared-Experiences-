# Engawa

**日本語** | [Read in English](README.en.md)
**AI Companion for Shared Experiences**

ゲームも、映画も、勉強も。スマートフォンの中で日常を一緒に過ごす AI コンパニオン。

An independent Android AI companion designed to share everyday experiences, respond through expressive animation, and remember moments together.

> **開発中 / Development preview**  
> 安定版としての一般配布はまだ行っていません。以下では main の基盤と実験ブランチの成果を区別しています。

## コンセプト

Engawa は質問に答えるだけのチャットボットではなく、ユーザーが許可した画面や音声から状況を把握し、必要に応じて会話・表情・身体動作・静観を選択するコンパニオンを目指します。

- **共同体験**：ゲーム、動画、音楽、読書、学習を一緒に楽しむ。
- **豊かな身体表現**：発話と動作を分け、無言でも表情や生活行動で反応する。
- **記憶**：ユーザーの承認を経て共有した出来事を保存し、後の会話に活かす。
- **端末内処理**：軽量な認識・判断を優先し、必要に応じて許可された AI モデルへ問い合わせる。

## 開発状況（2026-12-16）

**main は旧基盤・案内文書、公開試験版は v0.5.1-preview、最新開発版は Phase 8（PR #16、下書き・未マージ）です。** 以下の新機能は main や公開 APK にすべて含まれるわけではありません。

| 領域 | 最新の開発状況 |
| --- | --- |
| 共同鑑賞・会話 | DeepSeek Flash Vision、画面・音響の観察、自発発話、同意付き画像送信、明示操作の確認（#15） |
| 自律人格 | v3 の M1〜M10 を Java に移植。注意、感情、関心、意見、会話、記憶・内省、53 動作選択を接続（#16） |
| 推論 | Phase 8 では端末内 Qwen / llama.cpp を廃止。軽量な端末内人格エンジン＋許可された DeepSeek API。端末内のみでは生成 LLM・画像理解を使わず OCR 等で動作 |
| 記憶・生活 | 作品記憶、予想と答え合わせ、日記、生活支援、身体反応を開発系列で実装 |
| UI | 縁側・思い出・人物・API・設定の5タブ。API使用量・推定費用を記録（#16） |
| キャラクター | 旧 WebP 159点・53動作の試験版あり。生成動画11本の活用方針を採用、原本登録・変換・再生統合は未完了 |
| 検証 | Phase 8 の Android 15 エミュレーター試験37成功・0失敗（報告書）。最新CIも成功。実機・実動画・実ゲームの品質は未確認 |

- [Phase 8 PR #16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) · [詳細報告](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/PHASE8_REPORT.md) · [最新CI（05fb596）](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049)
- [DeepSeek共同鑑賞 PR #15](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/15) · [研究ブランチ](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/autonomous-engine)
- [開発状況・PR・ブランチ索引](engawa/DEVELOPMENT_STATUS.md) · [開発履歴](engawa/PROGRESS.md)

## 試す・開発する

対象は Android 14 以降、主要検証環境は Android 15 エミュレーターです。

- 公開試験版：[v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview)（旧デザイン、旧推論構成）。リリースの素材条件・署名・バックアップ注意を必ず確認してください。安定版ではありません。
- 最新開発版：[Phase 8 の Actions](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049)。開発用 Artifact はログイン・権限が必要な場合があります。素材を含むビルドの公開配布は権利確認を優先してください。
- Phase 8 の継続署名鍵は登録待ちです。署名が異なる APK は上書きできません。記憶・設定を先に保全し、失ってはいけないデータがある場合はアンインストールしないでください。[署名手順](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)
- [Android README](engawa/README.md) は main の旧基盤向けです。Phase 8 の仕様は [報告書](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/PHASE8_REPORT.md) を優先してください。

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
