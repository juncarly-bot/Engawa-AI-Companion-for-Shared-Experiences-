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

## 個人用キャラクター素材

東北イタコ・東北三姉妹の権利者は株式会社SSS LLC。Muse 提供の AI 生成による非公式二次創作で、公式素材や公認製品ではありません。個人研究・非商用の開発試作向けです。元画像・加工素材の再配布、販売は禁止。追加パックの LICENSE.md は公開 APK への同梱を禁じています。両 ZIP、展開物、これらを含む APK を Git、公開 Releases、公開 CI 成果物に含めないでください。GitHub で管理する私用ビルドは公開不可の下書きに限定し、公開前には素材を除いたビルドに差し替えてください。権利条件が変わる場合は権利者と制作者の許諾を個別に確認してください。各 LICENSE.md は私用 APK の assets/engawa と同 expansion 内に保持します。音声モデルの再配布許可は含みません。
