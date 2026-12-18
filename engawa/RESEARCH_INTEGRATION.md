# GPU研究・継続理解モジュールとの接続（Phase 8 項目6）

OpenCode＋DeepSeek が Google Colab で進める Continuous Understanding Lab の GPU 研究（新しい認識モデル、映像・音声の継続理解）と、Android 製品側の Engawa を重複させずに接続するための取り決めです。Android 側は **モデル研究・学習・データセット作成を再実装しません**。研究側が検証済みの成果物を渡したときだけ、下のゲートを通して差し込める形を用意しています。

## 現在の接続点（Phase 7 までに存在するもの）

- `PerceptionPacket.build` / `PerceptionRules`: 端末内の PerceptionPacket v1（観測事実・音声特徴・不確実な感情仮説・矛盾保留）。
- `PerceptionBackend` / `PerceptionBackends`（Phase 8 で拡張）: 研究モジュールがパケットを洗練する唯一の入口。既定は `PerceptionBackend.NOT_IMPLEMENTED`。
- `PerceptionFeed` / `CompanionData.perception`: Astra と API タブへ数値・状態だけを渡す読み取り口（画面本文・音声は入れない）。
- `NarrativeLink` / `NarrativeMemory`: 端末内の場面・予想・過去の共同体験の記憶。研究モジュールはここを直接書き換えません。
- `AutonomyEngine`（v3、1,676 tick パリティ）: 端末内の人格・発話判断。研究モジュールの採用で研究版パリティを壊さないことを `AutonomyParityTest` / `AutonomyDeviceParityTest` で維持します。

## 研究モジュールの契約

実装クラスは `PerceptionBackend` を実装し、`info()` で次を返します。

| 項目 | 内容 |
| --- | --- |
| `id` / `version` | 研究成果物の一意な名前と版 |
| `modelSha256` | 使うモデルファイルの SHA-256（固定値。実行時に差し替えない） |
| `verification` | `UNVERIFIED` / `LOCAL_ONLY` / `DEVICE_VERIFIED` |
| `deviceOnly` | 端末内だけで完結するか（オフライン時に必須） |
| `requiresShareContext` | 画面・会話文脈の共有許可が要るか |
| `requiresAudioContext` | 再生音の文脈共有許可が要るか |
| `provenance` | 研究ノートブック・データセット・ライセンスの出所 |

`refine(local)` は次の制約を守ります。

- `timestamp` と `sessionId` を変えない（同じフレームの観測として洗練する）。
- `eventType` は `PerceptionPacket.EVENT_TYPES` の語彙だけ、`confidence` は 0〜1 の有限値、`observedFacts` と `emotionEstimate` は非 null。
- 例外・null・上記違反は `PerceptionBackends` が拒否し、ローカルパケットへフォールバックする（fail-closed）。
- 生の画面画像・音声・テキストを保存しない。クラウドへ送る経路は既存の `CloudConsent` / `Ai` / 予算と同じ許可・記録を通す。研究モジュール自身が独自に通信しない。

## 採用ゲート（未検証モデルを無条件に採用しない）

`PerceptionBackends.apply(backend, local, consent)` は次の順で判定します。

1. `NOT_IMPLEMENTED`（既定）またはローカル経路 → ローカルパケットのまま。
2. メタデータ不完全（id/version/modelSha256/provenance の欠落）→ 拒否。
3. `UNVERIFIED` / `LOCAL_ONLY` → 拒否。**端末で検証済みの `DEVICE_VERIFIED` だけが製品パケットを変更できる**。
4. 研究モジュールの明示許可（設定 `researchPerceptionModules`、既定 **オフ**）が無い → 拒否。
5. オフラインで `deviceOnly=false` → 拒否。`requiresShareContext` / `requiresAudioContext` はそれぞれの同意が無ければ拒否。
6. `refine` の結果が上の互換性検査を通らなければ拒否。

研究モデル・重み・ノートブックの自動ダウンロード、既定での有効化、無条件の製品採用は行いません。

## 研究側（OpenCode＋Colab）への受け渡しチェックリスト

研究側の作業（モデル選定・学習・評価・GPU 推論の検証）と重複しないよう、Android 側へ渡す前に次を揃えてください。

- [ ] モデル形式（ONNX / TFLite など）とファイルサイズ、**SHA-256 固定値**
- [ ] 学習データ・ライセンス・出所（`provenance`、再配布条件、CC-BY-NC 等の制約）
- [ ] 入力契約: PerceptionPacket のどのフィールド、映像フレーム数、音声窓、必要な前処理
- [ ] 出力契約: `eventType` / `emotionEstimate` / `observedFacts` のどれを洗練するか、語彙の範囲
- [ ] 端末内で完結するか（`deviceOnly`）、共有文脈・再生音文脈の要否
- [ ] Android 15 エミュレーター（x86_64）と実機（arm64-v8a）での遅延・メモリ・電池の測定値
- [ ] 研究データでの評価指標と、誤検出・未検証の範囲の明記
- [ ] 端末内での推論ラッパー候補（既存 sherpa-onnx / TFLite など）とネイティブライブラリのライセンス
- [ ] プライバシー: 画面・音声の生データを保存・外部送信しないことの確認

## Android 側の受け入れ手順（将来）

1. 研究側のラッパーを `PerceptionBackend` 実装に包み、`ModuleInfo` に上記メタデータを設定する（`DEVICE_VERIFIED` は検証完了後にのみ付ける）。
2. `researchPerceptionModules` を既定オフのまま、開発者設定または明示的な設定からのみ有効にする。
3. JVM の `PerceptionBackendsTest`（検証・同意・互換性・例外の fail-closed）と、Android 15 の回帰・`AutonomyDeviceParityTest`・新規の実モデル/エミュレーター試験を追加する。
4. 実機の検証手順（下の「実機検証」）で遅延・発熱・電池・自然さを確認し、未検証なら製品既定にしない。
5. 研究版の Python / Colab のノートブックや評価データは Android リポジトリへ持ち込まず、成果物（モデル・契約・評価結果）だけを固定して接続する。

## 実機検証（研究モジュール・製品性能で共通）

実機（Motorola edge 40 など）が使えない間は、次の手順を用意してあります。エミュレーターの結果と実機の結果はレポートで区別します。

1. Actions またはローカルの Artifact から検証済み APK を取得し、`.sha256` と一致することを確認してインストールする。
2. 設定 → AIの利用 / 観察 / 再生音 / キャラクター詳細を確認し、有料 API を使う試験は事前に予算上限を設定する（研究モジュールの試験は `端末内のみ` またはオフラインで行えること）。
3. 30 分以上の共同鑑賞（ゲーム・動画・読書・勉強）を行い、判断トレース、API タブの回数・推定費用、吹き出し、身体動作を記録する。
4. 計測コマンド例（実機接続時）:
   ```sh
   adb shell dumpsys meminfo dev.muse.plus
   adb shell dumpsys batterystats --reset   # 試験前
   adb shell dumpsys batterystats --charged dev.muse.plus | head -80
   adb logcat -s EngawaPhase7:* TestRunner:* > device-coving.log
   ```
5. 研究モジュールを有効にする試験では、モデルの SHA-256・端末内/共有文脈の同意・`verification` を記録し、未検証モデルは製品既定にしない。
