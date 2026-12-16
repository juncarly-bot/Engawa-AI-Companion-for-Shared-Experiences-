# Rights and distribution review (2026-12-12)

Engawa is a provisional development name, not a cleared trademark. An independent unofficial project, not affiliated with Meta or character rights holders.

- Muse branding and M+ icon are retired. Preserve internal Android applicationId, database keys, and existing component classes for data compatibility; no change to signing keys.
- Japanese trademark screening surfaced ENGAWA registrations 7033178 (SUBARU) and 6190272 (Dentsu), both including classes 9 and 42. These are preliminary leads, not a legal opinion. Verify current status, designated goods/services and confusing similarity in J-PlatPat before public distribution under a permanent name. https://www.j-platpat.inpit.go.jp/t0100
- Tohoku Itako is third-party character IP. https://zunko.jp/guideline.html and https://zunko.jp/guideline_qa.html apply to character use and generated derivative images. Do not bundle unverified images or claim affiliation. Official illustrations may be used as AI drawing references within the applicable terms; third-party art has separate permissions. Noncommercial use has conditions; paid apps may need the individual small-scale digital license. Keep original/neutral assets for distribution and allow optional local character packs. Do not license third-party assets as project-owned OSS.
- VOICEVOX Itako synthesized output requires appropriate credit (VOICEVOX:東北イタコ) and compliance with usage restrictions including political/religious activity, targeted criticism or endorsement and intentional falsehood. For unrestricted general discussion, switch to a suitable independently licensed voice and neutral character. Verify engine, model distribution and output terms separately before bundling or redistributing any model. https://www.zunko.jp/con_ongen_kiyaku.html
- Retain Apache-2.0/MIT licenses, notices, authors and modification attribution. See engawa/THIRD_PARTY_NOTICES.md and engawa/OSS_DEPENDENCIES.md. No blanket license over third-party assets. Models, OCR SDKs and future audio dependencies require separate review.
- Co-viewing: opt-in screen/audio capture, respect Android protected surfaces and app capture restrictions; do not bypass DRM, redistribute copyrighted footage, transcripts or audio, or send sensitive material to providers without permission. Prefer ephemeral buffers and user-approved summaries. Review provider terms and Google Play requirements before publication.
- No comprehensive freedom-to-operate or legal audit has been completed. Do not claim trademark clearance, commercial clearance or complete license compliance from this checklist alone.

## 縁側背景素材（オリジナル情景イラスト）

`engawa/app/src/main/assets/veranda/` の 5 枚（朝・昼・夕方・夜・雨の日本家屋縁側背景 WebP）は、第三者キャラクター IP・ロゴ・人物・テキストを一切含まないオリジナル情景イラストとして本開発で制作したものです。公開リポジトリへの同梱可否および商用利用時の生成 AI 利用規約は、一般配布前に改めて確認してください。

## キャラクター素材の配布方針（非商用・無料配布）

- **権利帰属の分離**：ソースコードおよび OSS ライセンス（`engawa/THIRD_PARTY_NOTICES.md`）と、キャラクター素材の利用条件（`ASSET_LICENSE.md` および `engawa/app/src/main/assets/engawa/LICENSE.md`）を明確に分離しています。東北イタコの権利は株式会社 SSS LLC に帰属し、Engawa には帰属しません。
- **非公式の非商用・無料二次創作**：株式会社 SSS LLC の公式ガイドライン（https://zunko.jp/guideline.html / https://zunko.jp/guideline_qa.html）に基づき、非商用・無料配布の非公式二次創作アプリとして同梱・公開します。
- **生成元と旧 `LICENSE.md` 制限の由来**：現在同梱している 512px WebP キャラクター素材 159 点（基本 103 点＋拡張 56 点、全 53 動作）は、2026-12-12 に開発用 AI エージェント（Muse）が AI 画像生成＋プログラム効果レイヤーで新規制作した非公式二次創作素材であり、公式立ち絵データや第三者の二次創作イラストは使用していません。旧 ZIP 内 `LICENSE.md` の「再配布の許諾が確認できないため公開 APK に同梱せず〜」という制限は、外部第三者の要求ではなく当時の AI 開発エージェントが予防的に付与した独自制限であったことを確認したため、公式ガイドラインに準拠する非商用・無料配布へと方針を改めました。
- **開発 APK の Artifact 配布（2026-12-16）**：0.6.0-dev 以降の開発 APK は GitHub Actions の Artifact（GitHub にログインした利用者がダウンロード可能、保存 14〜90 日）でも配布します。条件は公開プレビュー版と同じ非商用・無料配布で、`ASSET_LICENSE.md` と `engawa/THIRD_PARTY_NOTICES.md` を同梱します。手順は `engawa/SIGNING.md`。
- **禁止事項の遵守**：商用利用、公序良俗に反する表現、キャラクターイメージを著しく損なう表現、政治・宗教活動等での利用は禁止です。音声モデルの再配布許可は含みません。
