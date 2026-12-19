# Engawa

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

## 開発状況

2026-12-12 時点の確認済み開発記録に基づく概要です。

| 領域 | main の基盤 | 統合開発版 |
| --- | --- | --- |
| 常駐表示・会話 | 実装済み | 維持・拡張 |
| 画面認識 | ML Kit OCR・画像差分 | 字幕・得点・画面変化の追跡を改善 |
| 音声・音響 | 音声入力・読み上げ | SenseVoice / sherpa-onnx・YAMNet を追加 |
| 認知・行動 | 観察判定・静観・無言反応 | イベント駆動の状況理解・注意・発話調停 |
| 生活・記憶 | 生活行動・SQLite 記憶 | 感情強度・身体動作・記憶 v2 |
| キャラクター | 旧形式 PNG パック | 512px WebP 完成素材の統合が次の課題 |
| ローカル推論 | なし（0.6 で llama.cpp / Qwen を廃止） | 端末内は自律人格・軽量認識（ML Kit、YAMNet、SenseVoice）のみ。Qwen は研究用比較に限定 |

統合開発版の実装コミット `301c1c4` では、JVM 単体テスト101件、Android 15 エミュレーター20件成功・失敗0件・スキップ1件が報告されています。これは実機での使用感や映画・ゲームの理解精度を保証するものではありません。

- [統合開発版の検証結果](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566)
- [統合開発ブランチ](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/tree/feature/integrated-cognition)
- [詳細な開発記録（main）](engawa/PROGRESS.md)

## 試す・開発する

対象は Android 14 以降です。主要検証対象は Android 15。実機の長時間動作、発熱、電池消費は未検証です。

1. [GitHub Actions](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions) から目的のブランチの成功した実行を選び、Engawa-debug アーティファクトを取得します。
2. ZIP を展開し、APK をインストールします。最初は API キー不要のモックモードで確認できます。
3. 必要に応じて常駐表示、通知、画面観察の権限を個別に許可します。

[確認済み統合開発版の APK（ログインが必要な場合があります）](https://github.com/juncarly-bot/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566/artifacts/16613123146) は完成キャラクター素材の統合前のビルドです。署名が異なる版を更新する場合は記憶を事前に書き出してください。

詳しい設定・ビルド方法は [Android アプリの README](engawa/README.md) を参照してください。

## 技術構成

```mermaid
flowchart TD
    V["画面・OCR"] --> C["状況理解・注意"]
    A["音声・音響"] --> C
    M["記憶・人格・感情"] <--> C
    C --> P["行動選択"]
    P --> E["表情・身体動作・生活行動"]
    P --> S["会話・静観"]
    C -. 必要時 .-> L["ローカル AI / 許可済みクラウド AI"]
    L --> C
```

図は目標とする統合構成です。各機能の実装・検証範囲は開発記録を参照してください。利用した OSS の出典と採用範囲は個別に記録します。

## ドキュメント

| 資料 | 内容 |
| --- | --- |
| [Android README](engawa/README.md) | 導入・AI 接続・ビルド・制約 |
| [ロードマップ](engawa/ENGAWA_ROADMAP.md) | 開発段階・次の優先事項・ブランチ運用 |
| [開発記録](engawa/PROGRESS.md) | 実装と検証の履歴 |
| [共同鑑賞](engawa/CO_VIEWING_SYSTEM.md) | 画面観察・共同体験 |
| [生活システム](engawa/LIFE_SYSTEM.md) | キャラクターの自律行動 |
| [キャラクター仕様](engawa/CHARACTER_SPEC.md) | 素材形式・アニメーション |
| [キャラクター表現エンジン Phase 2](character-animation-engine/README.md) | 連続身体性・感情時間モデル・非言語ユーモア・実エンジンデモ・Phase 14 統合ハンドオフ |
| [エンジン接続仕様](engawa/ENGINE_INTERFACES.md) | 内部インターフェース |
| [OSS 採用一覧](engawa/OSS_DEPENDENCIES.md) / [調査記録](engawa/OSS_RESEARCH.md) | 既存技術の採用・出典 |
| [第三者ライセンス](engawa/THIRD_PARTY_NOTICES.md) | OSS の表示・帰属 |
| [権利と配布](RIGHTS_AND_DISTRIBUTION.md) | 名称・素材・配布前の確認事項 |

## プライバシーと権利

画面観察・音声取得はユーザーの明示的な許可を前提とし、保護されたコンテンツを迂回しません。クラウドへの画面・履歴・記憶の送信は個別の設定に従います。機密情報を扱うアプリは観察対象に含めないでください。

Engawa は独立した非公式プロジェクトであり、第三者の製品・キャラクターの権利者との提携を示すものではありません。名称は暫定で、商標・素材の再配布許諾は確認が必要です。第三者の素材やモデルには各自の利用条件が適用されます。

詳細は [RIGHTS_AND_DISTRIBUTION.md](RIGHTS_AND_DISTRIBUTION.md) を参照してください。
