# Engawa — Android 導入・開発ガイド

[概要](../README.md) · [開発状況](DEVELOPMENT_STATUS.md) · [技術ガイド](TECHNOLOGY.md)

## 統合版をビルドする

Android 14 以降（minSdk 34、compileSdk / targetSdk 35）。この文書ブランチのコードは main と同じ旧構成です。統合版は別ディレクトリに取得してください。JDK 17〜21、Android SDK 35、Build Tools 35.0.0 を用意し、[依存関係とモデル取得設定](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/app/build.gradle) を確認します。

```bash
git clone --branch integration/phase13-embodied-speech-gate https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git Engawa-integration
cd Engawa-integration
git switch --detach 4e840575fdbb6b5bd3e72ede9ccd37a805daac21
cd engawa
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Windows の場合は最終行の `./gradlew` を `.\\gradlew.bat` に置き換えます。初回は依存ファイルの取得が必要です。端末試験は別途実施します。

## 初回の確認

1. 記憶と設定を退避して署名を確認します。上書きできない場合は旧版を保持してください。
2. 機密情報を含まない対象アプリだけを許可し、画面・再生音・クラウド送信の範囲を確認します。[監査の注意点](DEVELOPMENT_STATUS.md)
3. 発話判定の既定は LEGACY。デバッグ版で比較する場合のみ開発者設定の `spontaneousSpeechGateShadow` を有効にします。比較後は無効に戻します。

[統合試験の記録](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md) · [旧版の導入資料](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4a61653882805e7526fa840fd94554c04d16cf7c/engawa/README.md)。旧版の Qwen 導入手順は統合版では不要です。
