# Engawa

**日本語** · [English](README.en.md) · [開発状況](engawa/DEVELOPMENT_STATUS.md) · [技術ガイド](engawa/TECHNOLOGY.md) · [ロードマップ](engawa/ENGAWA_ROADMAP.md)

**同じ場面を見て、話すことも、黙って見守ることもできる Android 向け AI コンパニオン。**  
ゲームで逆転した瞬間に一緒に喜ぶ。映画で会話が続く間は、口を挟まず画面に見入る。以前立てた予想を、物語の続きで思い出す。Engawa はこうした共同体験を目指しています。

## どの版を見ればいい？

2026年12月20日更新 · Android 14 以降 · 開発中

| 目的 | 入口 | この版で分かること |
| --- | --- | --- |
| 試してみたい | [v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) | 旧構成の公開試験版。以下の開発機能は含まれるとは限りません。 |
| 統合版をビルドしたい | [ソース 4e84057](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa) · [手順](engawa/README.md) | 身体表現・認知・発話判定を接続。JVM 566件成功、実機評価はこれからです。 |
| 認識の精度を知りたい | [Stage 8 研究](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/FINAL_REPORT.md) · [Android 統合仕様](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/71f58dffa4d2f5cd8f6394070f66847debb4702e/engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md) | モデルの選抜と入力設計まで。新しい視覚モデルは未搭載です。 |

> **試す前に**　[独立監査](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/PRIVACY_AUDIT.md)では機密情報の見逃しと削除した記憶が復活する問題が見つかりました。統合版での修正確認はまだです。共有可能なテスト素材だけを使い、対象アプリを個別に許可してください。画面・再生音・クラウド送信の範囲はそれぞれ確認してください。

## 一緒に見ている間に何が起きる？

| 場面 | 端末内で行う処理 | 開発上の注意点 |
| --- | --- | --- |
| ゲームで勝利画面が出た | 画面の変化と読めた文字を照合し、同じ結果に何度も反応しないようにする | 大きな画面変化だけでは勝敗を決められません。 |
| 登場人物が話し始めた | 再生音の言葉と環境音を分けて扱い、コメントを待つか判断する | 新しい発話モデルは開発者向けの比較専用です。 |
| 以前の予想が外れた | 観測した出来事と予想を分けて記録し、根拠が変わったときに見直す | Phase 13 の追加認知機能は既定で無効です。 |

**言葉を返す場合**は、設定と予算に応じて DeepSeek API を利用します。**表情や動きだけの反応**は端末内で処理できます。API 利用には料金が発生する場合があります。[処理の流れと技術の詳細](engawa/TECHNOLOGY.md)

## どこまで動いた？

- **身体表現**　[Phase 12](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/b7cb0f60e0e334beb173037961c72da8a6b9b2ed/engawa/EMBODIED_INTELLIGENCE_INTEGRATION.md) で53動作 ID を確認。Android 15 エミュレーターの30分試験では、発話中の1,259描画フレームで口形の描画漏れは0件でした。
- **認知と会話**　[統合報告](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md)では、既存の発話判断を維持したまま新方式と比較できます。通常は従来方式の `LEGACY`。比較用の `SHADOW` でも実際の発話や API 回数は変わりません。
- **残る検証**　長い動画での見逃しや誤反応、Motorola edge 40 での電池・発熱、反応の自然さ、実利用時の費用。[検証状況と次の作業](engawa/ENGAWA_ROADMAP.md)

## 導入と資料

署名が異なる APK は上書きできません。記憶や設定を退避できないときは現在のアプリをアンインストールしないでください。[導入・ビルド](engawa/README.md) · [過去の研究と UI 設計](engawa/RESEARCH_HISTORY.md) · [開発記録](engawa/PROGRESS.md)

独立した非公式プロジェクトです。第三者のキャラクター・素材・モデルの権利は各権利者に帰属します。[権利と配布](RIGHTS_AND_DISTRIBUTION.md) · [第三者表記](engawa/THIRD_PARTY_NOTICES.md)
