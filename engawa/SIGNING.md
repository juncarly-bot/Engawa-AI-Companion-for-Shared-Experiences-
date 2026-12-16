# 署名と APK の受け渡し

更新：2026-12-16（Phase 8）

## 方針

- 0.6.0-dev 以降の開発 APK は、Engawa 専用の**継続署名鍵**（PKCS12、RSA 4096 bit、alias `engawa`）で署名します。同じ鍵で署名した版どうしは、アンインストールせずに上書き更新できます。
- 秘密鍵とパスワードは、GitHub の Actions Secrets（`ENGAWA_KEYSTORE_B64`、`ENGAWA_KEYSTORE_PASSWORD`）と、利用者が保管するオフラインのバックアップにだけ置きます。リポジトリ、Artifact、ログには入れません。
- 署名は `Engawa APK` ワークフローの `release-signed-apk` ジョブで行います。このジョブは署名用スクリプトだけを取得し、Gradle（プロジェクトのビルドコード）を実行しません。鍵は一時ファイルに書き出して apksigner に渡し、終了時に削除します。
- 公開してよい証明書の SHA-256 を `engawa/ci/release-signing-cert.sha256` に記録します（鍵の登録後）。記録後は、Secrets の鍵が別の鍵に差し替わっていると署名ジョブが失敗します。
- 署名方式は APK Signature Scheme v2 と v3（minSdk 34）。v3 は将来の鍵の切り替え（ローテーション）にも対応しています。

## 旧版の署名鍵は使えるか

使えません。公開済みの4つの版の署名証明書を確認しました（2026-12-16、`apksigner verify --print-certs`）。

| 版 | 証明書 DN | 証明書 SHA-256 |
| --- | --- | --- |
| v0.3.1-preview | CN=Android Debug | `35b08c9eb583d876358264524e8b8acff22bd6f292e375c2cda5455d5b4c8a9e` |
| v0.4.0-preview | CN=Android Debug | `2276b4c39cc31f82e177b00971f391eb7f88de1e4b84446defa89bd46934b0c2` |
| v0.5.0-preview | CN=Android Debug | `afe3721caa64812ed288294e7935155f68f8ca4d0f2607012e3b15f2d8a7455a` |
| v0.5.1-preview | CN=Android Debug | `dc1a4163cd10a497770e199913ca455bfc3357463599406a5d89f8affe0143c6` |

- 4つとも Android Gradle Plugin が GitHub Actions の実行ごとに自動生成するデバッグ鍵で、版ごとに異なります。実行が終わると鍵は破棄されるため、どこにも残っていません。リポジトリの全ブランチの履歴にも鍵ファイル（`.keystore`、`.jks`、`.p12`、`.pk8`、`.pem`）はありません。
- そのため 0.5.1 から 0.6.0 へは上書き更新できず、**一度だけアンインストールと再インストールが必要**です。継続署名鍵を使い始めた後は、この作業は不要になります。

## 0.5.1 から移るときに引き継げるもの

0.5.1 の「設定 → 記憶の管理・バックアップ → JSON 書き出し」で書き出せるのは、記憶（長期・学習・共同体験・目標・未解決の疑問・要約）だけです。無効化した記憶、AI の推測と確信度、更新日時は保たれます。

次のものは JSON に含まれず、アンインストールすると消えます。

- 会話の履歴
- 作品ごとの物語記憶と関係性
- 共同体験の日記
- キャラクターの生活・気分の状態
- 設定（送信許可、予算上限など）
- 登録した API キー
- API の使用量の累計

再インストール後に、設定と API キーは登録し直してください。

## 継続署名鍵の作成と登録（初回のみ）

1. 自分のパソコン（JDK の `keytool` が使えるもの）で、Git の作業ディレクトリの外で実行します。

   ```bash
   bash engawa/ci/new-signing-key.sh ~/engawa-signing
   ```

2. GitHub のリポジトリで Settings → Secrets and variables → Actions → New repository secret を開き、次の2つを登録します。
   - `ENGAWA_KEYSTORE_B64`：`engawa-release.p12.base64` の中身
   - `ENGAWA_KEYSTORE_PASSWORD`：`engawa-release.password` の中身
3. `engawa-release.p12` と `engawa-release.password` を、2か所以上のオフラインの場所（暗号化した USB メモリとパスワード管理ソフトなど）に保管します。**失うと、それ以降の版で上書き更新ができなくなります。**
4. 表示された証明書の SHA-256（公開してよい値）を `engawa/ci/release-signing-cert.sha256` に記録してコミットします。
5. 次の push から、`release-signed-apk` ジョブが継続署名の APK を作ります。

## APK のダウンロード（GitHub Actions の Artifact）

1. リポジトリの Actions → 「Engawa APK」→ 対象の実行を開きます（GitHub へのログインが必要です）。
2. 実行の概要（Summary）に、APK のファイル名、サイズ、SHA-256、署名証明書の SHA-256 が表示されます。
3. 下部の Artifacts から次のいずれかを取得します。
   - `Engawa-<版>-<コミット>`：継続署名の APK。上書き更新できます（保存期間 90 日）。
   - `Engawa-<版>-<コミット>-debug`：この実行だけの一時デバッグ鍵で署名した APK。次の版への上書き更新はできません（保存期間 14 日）。
4. ZIP を展開すると、APK、`.sha256`、`SIGNING-CERT.txt`、`ASSET_LICENSE.md`、`THIRD_PARTY_NOTICES.md` が入っています。`sha256sum -c Engawa-….apk.sha256` で照合してから端末に入れてください。

Artifact はリリースへの添付とは別の経路で、公開リリースは作りません。キャラクター素材は、公開済みのプレビュー版と同じく非商用・無料配布の条件で同梱しています（`RIGHTS_AND_DISTRIBUTION.md`、`ASSET_LICENSE.md`）。

## 更新の検証（GitHub Actions、Android 15 エミュレーター）

`upgrade-from-051` ジョブ（`ci/prepare-upgrade.sh`、`ci/check-upgrade.sh`）が、公開中の 0.5.1-preview APK（SHA-256 `09940282…2e8879` を照合）を使って次を確認します。署名には、その場で作って破棄する試験用の鍵を使います。

1. 公開中の 0.5.1（CI のデバッグ鍵）に、別の鍵の 0.6 は上書きできないこと。
2. 0.5.1 自身のコードで記憶・設定・物語記憶・日記・生活状態・予算の使用額を書き、JSON を書き出すこと。0.5.1 のソースに書き込み用の試験 `ci/upgrade/SeedFrom051.java` だけを加えて実行します。
3. 同じ鍵での上書き更新と、更新直後にデータが1バイトも変わらないこと。初回起動では、内蔵 Qwen から「端末内のみ」への移行と、モデル削除の確認ダイアログが表示されることを確認します。確認するまでファイルは消えません。権限・送信許可・予算上限・今月の使用額の引き継ぎ、上限 0 での停止、端末内のみで AI を試行しないこと、v3 人格状態の保存も確認します。
4. 強制停止の後、新しいプロセスで人格状態・生活・気分が同じ値で読み戻されること。
5. アンインストールと新規インストールの後、0.5.1 の JSON を取り込むと全件が戻り、2回取り込んでも重複しないこと。
