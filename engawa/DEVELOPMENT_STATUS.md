# Engawa 開発状況・リポジトリ索引

確認：2026-12-16 JST。GitHub の main、PR、Actions、Releases と Phase 8 報告を照合したスナップショット。将来の状態は各リンクで確認する。

## 入口

| 目的 | リンク |
| --- | --- |
| 概要 | [日本語](../README.md) / [English](../README.en.md) |
| 公開試験版 | [v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) |
| 最新開発版（未マージ） | [PR #16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) / [Phase 8 報告](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/PHASE8_REPORT.md) / [APK CI](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049) |
| 研究 | [research/autonomous-engine](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/autonomous-engine)（c312ee4） |
| 設計・次の作業 | [ロードマップ](ENGAWA_ROADMAP.md) / [動画アニメーション](VIDEO_ANIMATION_HANDOFF.md) / [Issue #5](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/5) |
| 履歴・利用条件 | [PROGRESS](PROGRESS.md) / [権利と配布](../RIGHTS_AND_DISTRIBUTION.md) / [第三者表記](THIRD_PARTY_NOTICES.md) |

## 現在の状態と試験

- main の確認時点は 06be7e4（旧Android基盤と文書）。Phase 8 は未マージの下書き。公開済みAPKは v0.5.1-preview（1bf2881）、最新開発版は 05fb596。
- #15 の実API試験は独立試験アプリ30分。最終10分の発言表示9回、中央値4.3秒。実ゲーム・動画・実機に一般化しない。
- #16 は自律人格v3、端末内LLMの廃止、APIタブ、SQLite v4。報告書ではAndroid 15試験37成功、0失敗。最新 [APK CI](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049) のビルド、lint、単体試験、端末試験、更新試験成功。別の表現評価はスキップ。
- [0.5.1移行試験](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49745676455) はエミュレーター上。旧公開APKの署名は異なり、同じ鍵での更新と再インストール時の移行を区別する。継続署名鍵は未登録。 [署名ガイド](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)。
- 研究バックアップの内容は c312ee4 に復元。元 Git bundle がないため元コミット daa7c0f の履歴は復元されていない。下書きバックアップは公開・削除しない。
- 動画原本11本はリポジトリ未登録。方針・カタログのみ。素材の権利、変換、実機検証が必要。

## PR の依存関係（確認時点で14件 open）

これは GitHub 上の base/head の関係であり、全PRを順にマージする指示ではない。統合ブランチに既に含まれる変更の重複、未統合の差分、競合を確認してから統合する。

| PR | head → base | 状態・役割 |
| --- | --- | --- |
| [#16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) | feature/phase8-autonomous-engine → main | 下書き。#15依存の最新統合候補 |
| [#15](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/15) | feature/deepseek-vision → feature/experience-lab | DeepSeek、公開0.5.1系列 |
| [#14](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/14) | feature/experience-lab → feature/one-tap | 体験・操作試験 |
| [#13](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/13) | feature/one-tap → feature/quiet-company | 観察開始・会話操作 |
| [#12](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/12) | feature/quiet-company → feature/visual-ui-overhaul | 共同生活 |
| [#11](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/11) | feature/visual-ui-overhaul → integration/veranda-shared-life | 下書き、UI刷新 |
| [#9](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/9) | integration/veranda-shared-life → feature/engawa-veranda | 下書き、生活・縁側統合 |
| [#7](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/7) | feature/engawa-veranda → integration/engawa-experience | 縁側 |
| [#10](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/10) | feature/judgement-and-stability → feature/shared-life | 判定と安定性 |
| [#8](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/8) | feature/shared-life → feature/daily-life | 共同生活拡張 |
| [#6](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/6) | feature/daily-life → integration/engawa-experience | 日記・予想・生活支援 |
| [#4](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/4) | integration/engawa-experience → main | 初期統合 |
| [#3](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/3) | feature/narrative-memory → feature/integrated-cognition | 物語記憶 |
| [#2](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/2) | feature/companion-intelligence → feature/shared-audio | 認知・記憶 |

## ブランチ・リリースの整理ルール

確認時点で32ブランチ。main は案内と統合基盤、feature/* と integration/* は開発系列、research/* は研究成果、lab/* は比較試験・配布・移行検証用。chore/engawa-branding は名称変更の履歴。

- 最新の作業起点は #16 の head。研究作業は research/autonomous-engine。旧PRの統合状態を確認するまでは feature/integration を削除しない。
- lab/*、chore/engawa-branding、同じ c312ee4 を指す research/phase7-restore は整理候補に留める。PR、タグ、CI再現、バックアップへの参照と固有コミットを調べ、不要と確認してから別途削除判断する。
- Releases は試験版と非公開バックアップを区別する。過去版のAPK・ハッシュ・ライセンス表記を保全する。Phase 8 はリリース済みと表記しない。
- Issue #5 は採用方針の原本として保持。PR #16 に実装がある部分と、未完了・実機待ちの部分を分ける。新規実装・PRのクローズ・マージ・ブランチ削除はこの文書整理では実施しない。

## 優先課題

1. Phase 8 の統合差分と未マージPRの重複を確認し、継続署名・移行を整備する。
2. 実機で共同鑑賞、自発発話、電池・発熱、記憶移行、API予算を検証する。
3. 動画アニメーションの権利確認・変換PoC・再生アダプター・実機評価を進める。
