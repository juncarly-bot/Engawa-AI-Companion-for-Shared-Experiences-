# FINAL_REPORT — Engawa 独立品質評価 最終報告

- 独立品質評価ラボ（`research/independent-quality-lab`、専用 worktree `Engawa-quality-lab`）
- 評価日: 2026-12-19 (JST) ／ ラボ版 v1.0.0
- 入力: **すべて人工データ**（架空作品・人物・アプリ・パッケージ名・考察用発言）。**Astra 封印評価データにはアクセスしていない。有料APIの追加利用は 0 回。** 製品コード・既存テスト・既存研究結果は無変更。
- 本報告の数値は `results/evaluation_results.json` から生成した。詳細・全probeケース・再現手順は同JSON、`FAILURE_CASES.json`、`REGRESSION_REPORT.md`、`PRIVACY_TEST_REPORT.md`、`REPRODUCE.md` を参照。

---

## 1. エグゼクティブ・サマリー

1. **再現可能な独立評価系を構築した。** 対象 git ref を `git archive` で一時展開し、製品の純Javaコードを読み取り専用でコンパイル・実行する Java ハーネス（45 probe・約1,050の実測チェック）、人工シナリオ 561 件のプレイヤー、静的解析、仮想時間の長期シミュレーター、固定候補による代理会話品質評価、独立ローカルHTMLダッシュボード、GitHub Actions 統合候補を実装。任意の新コミットを `--new-ref` で同じ条件で再評価できる。
2. **比較対象**: 旧 `main` (`99254f9`) ／ 中間 `Phase 8` (`6a40059`) ／ 新 `Phase 9` (`19bef46`、コードは `fcdd2f5` と同一でドキュメントのみ更新)。**タスクで参照指定された「Android Phase 10」はリポジトリに存在しない**（全ブランチ・履歴・タグを確認、F-019）。そのため Phase 9 を最新として比較した。
3. **Phase 9 の強み（実測）**: 視覚・音声・時間同期・自発発言・長期記憶・人格・感情・非言語反応・API使用量・安定性の多くの純Java部品が、固定入力に対して高い合格率を示した。特に `CompanionPolicy`/`CoViewingDirector` の自発発言ガード（540/540 応答、164/164 保留遵守）、`CognitionEventBus` の時間整合と容量制御（5万 offer で容量超過 0）、`MemoryArchive` の削除復活 0 件、`SileroVadGate` の例外フォールバック、`PerceptionBackends` の fail-closed は良好。
4. **重大な問題を 3 件含む 15 件を起票した（高3・中6・低4・情報2）**。特に次の 3 件は優先修正が必要:
   - **F-007 [高] プライバシー**: 通常アプリ一括許可（`allow="*"`）時の除外リストが、パスワード管理・2FA・SMS(OTP)・IME・暗号資産・証券・決済系スーパーアプリを許可してしまう（11パターン中 9 パターンで許可）。
   - **F-002 [高] 長期記憶**: 最新の記憶を削除（または全削除）して再起動すると、新規記憶の追加が tombstone ID と衝突して失敗する（`MemoryArchive.add()` が -1）。仮想 1h〜365d の全ホライズンで再現。
   - **F-001 [高] 音声認識/自発発言**: `AudioEchoGuard` のユーザー発話タイムアウト条件が常に真（`nowMs <= Math.max(userUntil, nowMs)`）で、一度入った発話状態が解除されない。環境音を長時間「ユーザー発話中」と誤認し、発言・音声応答を不当に抑制し続ける。マイク不能→復帰でも古い状態が残る。
5. **中程度の問題**: 保護作品で `NarrativeRecall` の容量上限が回避される（F-003）、`PerceptionRules` の勝敗判定の誤り（F-004 K.O.→勝利、F-005 BOSS DEFEATED→敗北）、`UncertaintyPolicy` がヒューリスティックパケットを OBSERVED として確認済み記憶を許可（F-010）、`MemoryArchive.search` のフィルタ時フォールバック漏れ（F-011）、1文字漢字クエリ「鍵」が想起不能（F-018）。
6. **会話品質**: 人工シナリオでは Phase 9 の製品ガードは期待どおり機能（応答率 100%、保留遵守 100%、誤応答 0%、想起 571/571、未捕捉例外 0）。ただしこれは**固定候補・固定期待に対する製品検証器の実測**であり、**実LLM（DeepSeek）との会話品質は有料API禁止のため未検証**。固定候補12件の代理ルーブリックは grounded セット 100.0 / chatty セット 54.5 と識別し、沈黙戦略が高得点にならない式（応答率で 0.5→1.0 倍）を確認。人間評価用アンケートとブラインド比較画面を用意した（実施は未完了）。
7. **長期利用（仮想時間 1h/10h/100h/30d/90d/365d）**: 365日で 328,500 フレーム、物語イベント 6,007、一意記憶 4,470、想起 index 3,885、アーカイブ検索 5,027 µs（平均・JVM）、DB代理 16.0 MB、JVMヒープ増 21.5 MB。削除復活 0、想起期待ヒット 99.9%。API費用は推計で 30日換算 約¥264（ASK 72.2回/時、LOCAL率 75.9%）。**実機発熱・電池・描画・実Android SQLite・実API費用/品質は未検証。**
8. **報告との突合**: README の API 費用は独立再計算で 約¥334.5/月（README の約¥335 と整合）。Phase 9 レポートの「401 tests」は静的カウント（`@Test` 401件・84ファイル）と一致したが、**既存テストの再実行は行っていない**（未検証）。「53 animations」は一意ID 52件で不一致（F-008）。

---

## 2. 独立評価システムの構成

| 構成要素 | 場所 | 役割 |
| --- | --- | --- |
| 一括ランナー | `BENCHMARK_RUNNER/run_benchmark.py` | ref解決→静的解析→Javaビルド/実行→集計→比較→レポート/ダッシュボード生成 |
| Javaハーネス | `BENCHMARK_RUNNER/java/dev/muse/plus/{LegacyHarness,QualityHarness,Phase9Ext}.java` | 純Java製品コードを実際に実行（プローブ・シナリオ・長期） |
| シナリオ | `SCENARIOS/`（`scenarios.jsonl` 561件、生成器・検証器・taxonomy） | 18必須カテゴリ+複合。**561/561 構造シグネチャ一意、ペイロード重複0** |
| 長期シミュレーター | `LONG_TERM_SIMULATOR/run_longterm.py` | 仮想時間 6ホライズン＋同一スキーマのSQLite DB代理 |
| 代理会話品質 | `BENCHMARK_RUNNER/engawa_qa/proxy_eval.py` + `HUMAN_EVALUATION/` | 固定候補12件のルーブリック、アンケート、ブラインド比較画面 |
| ダッシュボード | `DASHBOARD/index.html` | 独立ローカルHTML。`evaluation_results.json` を読み込んで更新可能 |
| 継続検証 | `GITHUB_ACTIONS/quality-lab-candidate.yml` | **候補のみ**（`.github/workflows/` 外・手動 `workflow_dispatch`・自動実行なし） |
| 自己テスト | `BENCHMARK_RUNNER/tests/` | 11テスト全合格＋ベンチマーク不変条件 7 件全合格 |

**証拠区分**: `実測(JVM)` = 対象refの製品コードを人工入力で実行 ／ `実測+QA正解` = QA作成の正解ラベル付き ／ `静的解析` = Manifest/XML/Javaパターン ／ `代理` = 固定候補ルーブリック（実LLMなし） ／ `推計` = 価格表・仮想時間 ／ `代理DB` = デスクトップSQLite同スキーマ ／ `未検証` = 実機・OS・封印データ等。全成果物でこの区分を表示している。

### コンパイル・アダプタ（製品コード無変更）

`git archive` で展開した対象refのうち、Android SDK 依存クラス（`Store`・`PlaybackWords`・`CharacterPack`・`AnimationSpec` 等）は JVM コンパイルから除外。`PlaybackWords.Result` のコンパイル用スタブと、`CharacterProfile` から `configured(Store)` メソッドだけを除いた同義コピーをハーネス側で使用した。それ以外は製品ソースそのまま（Phase 9 で 137クラス中 102ファイルをコンパイル、除外は Android 依存 4 クラス＋スタブ置換 2）。製品リポジトリのファイルは変更していない。

---

## 3. 能力別スコア（0–100、チェック件数重み付け）

| 能力 | main (旧) | Phase 8 (中間) | Phase 9 (新) | Phase 9 の主な失敗・備考 |
| --- | ---: | ---: | ---: | --- |
| 視覚認識 | N/A | 91.0 △ | **98.8 △** | F-004/005/006/015/016（`PerceptionRules` の勝敗・語彙誤り 12件）。`VisualStats` 14/14、`PerceptionPacket` 34/34、`ScreenChangeAnalyzer` 15/15、間隔規則 8/8。シナリオ視覚一致 97.8% (5104/5219) |
| 音声認識 | N/A | 100.0 | **95.8 △** | **F-001**（`AudioEchoGuard` 3件）。`SileroVadGate` 21/21、SoundWindow/Prosody/PhraseBuffer/SpeechTiming 33/33 |
| 時間同期 | 100.0 | 100.0 | **100.0** | `AudioVideoClock` 14/14、`MediaTimeline` 14/14、`CognitionEventBus` 22/22（遅延ASR・未来拒否・順序・併合・矛盾・取消・期限） |
| 自発的発言 | N/A | 100.0 | **100.0** | `AdaptiveTurbo` 23/23、`CompanionPolicy.gate` 17/17、`decide` 28/28、`CoViewingDirector` 25/25、`ApiCostGate` 29/29、シナリオ 540/540 応答・164/164 保留遵守 |
| 長期記憶 | N/A | 99.8 △ | **99.7 △** | **F-002**（削除後再起動で追加失敗）、**F-003**（保護作品で容量超過）、**F-011**（フィルタ時フォールバック漏れ）、**F-018**（1文字漢字クエリ）。`NarrativeMemory` 26/26、`PredictionJudge` 25/25、`MemorySalientIndex` 32/32、`MemoryArchive core` 31/31 |
| 人格 | N/A | 86.7 △ | **86.7 △** | **F-008**（53→一意52）、**F-017**（通常人格に「ますの」が1箇所残存）。安全制約・価値prior・名前/口調保持は合格 |
| 感情 | 100.0 | 100.0 | **100.0** | `Appraisal` 13/13、`EmotionContinuity` 20/20（緊張後勝利の余韻、半減期18s、表情写像）、`MoodMath`/`MiruEmotionDynamics` 11/11 |
| 非言語反応 | N/A | 100.0 | **100.0** | `BodyPresence` 22/22、`BodyReflex`/`ViewingPosture`/`BodyMotion` 23/23、シナリオ身体モーション 2,136回・不正アニメID 0 |
| API使用量 | N/A | 100.0 | **100.0** | `ApiUsage` peak/off-peak・費用式・集計・投影、`CallBudget` バックオフ・静観キャッシュ 41/41。README 試算の独立再計算 約¥334.5/月 |
| プライバシー | 95.9 △ | 92.9 △ | **93.2 △** | **F-007**（wildcard除外漏れ9件）、**F-010**（fromPacket OBSERVED扱い）。一方で `confidential` 24/24、endpoint 13/13、visualObservation 13/13、`PlaybackGate`/`CloudConsent` 24/24、`PerceptionBackends` 18/18、静的解析 14/14 |
| アプリの安定性 | 100.0 | 100.0 | **100.0** | `ContextEngine` 23/23、`AudioBacklog/Fanout` 16/16、`CognitionEventBus` 50k stress 7/7、ファズ 3/3、シナリオ未捕捉例外 0/561 |
| 会話品質 | 83.0 † | 83.0 † | **83.0 †** | 製品検証器の実測 127/127。固定候補の代理ルーブリックは A_grounded 100.0 / B_chatty_template 54.5。**実LLM品質は未検証** |

凡例: N/A = 対象クラス未実装。△ = 失敗チェックあり。† = 実測＋代理。main と Phase 9 では実行される probe の集合が異なるため、旧→新の分類は**両者に共通する probe のみ**の差分で判定した（`REGRESSION_REPORT.md` 参照）。

### 旧→新・中間→新の比較（共通probeベース）

- **旧→新**: 7能力が「新規追加」（視覚・音声・自発発言・長期記憶・人格・非言語反応・API使用量）。プライバシーは共通probeで +4.1（`confidential` フィルタと `PlaybackGate/CloudConsent` の配線が加わった）、安定性は +10.5（`ObservationDecision` の小数スコア・散文JSON許容の追加チェック）。共通probeでの**悪化は 0**。ただし新バージョン固有の失敗として F-001〜F-018 がある。
- **Phase 8 → Phase 9**: 共通probeでの改善・悪化は 0（共通部品は同一）。Phase 9 の追加は**新機能probe**に現れる: 視覚 10,346/10,461（98.9%、画面変化解析・拡張シナリオ）、音声 14/17（82.4%、`AudioEchoGuard` の F-001 を含む）、時間同期 22/22、長期記憶 660/663（F-002/F-011/F-018）、感情 20/20、非言語 2,158/2,158、API 30/30、プライバシー 20/21（F-010）、安定性 7/7。
- **悪化項目（共通probe）**: なし。**新機能probeで未合格**: 視覚（`PerceptionRules` の語彙問題は Phase 8 から継続）、音声（F-001 は Phase 9 の新規クラスで発生）、長期記憶（F-002/F-011/F-018 は Phase 9 の新規クラス）、プライバシー（F-010）、人格（F-008/F-017 は継続）。

---

## 4. 共同体験シナリオ評価（人工 561件）

- **コーパス**: 561件（18必須カテゴリ 各28〜35件 + `multi_mix` 36件）。**構造シグネチャ 561/561 一意**、ペイロード重複 0、総イベント 10,246、発言期待 540、保留期待 164、想起プローブ 610。全件に `artificial: true` と架空宣言。バリデータがカテゴリ根拠・PIIパターン・イベント契約を検査。
- **設計**: 76レシピ×バリアント。バリアントは名前・数値でなく、冒頭環境フレーム数(2–6)と視覚種別、途中フレーム(1–3)と位置、末尾の休止/フレーム形状を変化させた。ゲームの勝利/敗北/逆転/ボス警告、アニメの台詞・伏線、映画の三幕/静寂、読書の栞復帰、音楽の拍手/無音、講義の休題/画面失敗、勉強の脱線復帰、予測の外れ/考え直し、人物再登場/別名、画面・音声取得失敗、API障害、ネットワーク切断、長期ギャップ後の復帰を網羅。

### Phase 9 の結果（561/561 完了、未捕捉例外 0）

| 指標 | 値 | 定義 |
| --- | ---: | --- |
| 発言期待への応答 | **540 / 540（100%）** | 期限内・適切なスコアの提案で実際に発言した割合（回答率） |
| 誤って黙った率 | **0.0%** | 発言期待で発言しなかった割合 |
| 保留期待の遵守 | **164 / 164（100%）** | ユーザー発話中・台詞中・緊迫中・重複・古い観測・読書/勉強の非質問発言等で発言しなかった割合 |
| 誤って発言した率 | **0.0%** | 保留期待で発言した割合 |
| 想起プローブ | **571 / 571（100%）** | 想起時点で存在する記憶から答えられる期待値。チャットのみの39件は作品未バインドのため対象外 |
| 文脈ゲート consult 率 | 96.98%（7,727 / 7,968） | `CompanionPolicy.dispatchGate` のスナップショット |
| ScreenChangeAnalyzer 種別一致 | **97.8%（5,104 / 5,219）** | 合成64×36グリッドの `visual` 種別との一致 |
| ApiCostGate LOCAL 率 | 55.7%（2,909 / 5,219） | 重要イベント・新規性等で ASK、単純変化・重複等で LOCAL |
| イベントバス | 最大 17 / 容量 512、accepted 5,715、merged 134、未来拒否 0 | シナリオごとの最大値の最大 |
| BodyPresence | 2,136 モーション、不正ID 0 | 全モーションが同梱アニメID |
| MemoryArchive | 追加 671、想起 589/589 | シナリオ内の記憶追加と想起 |

**Phase 8 との比較**: 共通プレイヤー（ContextEngine/CompanionPolicy/CoViewingDirector/NarrativeMemory）は同一コードのため応答・保留・想起は同じ数値。差異は Phase 9 拡張（画面変化解析・イベントバス・APIゲート・アーカイブ・感情連続性・身体表現）に現れる。**main は対象クラス未実装のため N/A**。

**カテゴリ毎の特徴**: 一部カテゴリ（音声取得失敗・人物再登場・音楽・予測失敗・作品復帰・画面取得失敗）は保留期待が定義上 0 件、チャットは想起プローブ対象外のため、集計表では「-」と表示される（0% ではない）。`api_failure`・`network_disconnect`・`screen_capture_failure`・`audio_capture_failure` でも例外は 0。

**注意**: シナリオの応答率 100% は「製品の文書化された規則に合わせて設計した固定入力で、規則どおりに動いた」ことを示す。実LLMの文章品質や、未定義の現実場面での正しさを保証しない。

---

## 5. 長時間・長期利用（仮想時間 JVM シミュレーション）

条件: 平均12秒フレーム（300 frames/h）、記憶 10件/h、物語ノート 4件/h、発話proxy 10件/h（12テンプレート循環）。長期は 3h/日×2セッション。**仮想時間であり、実機の時間経過・発熱・電池ではない。**

### Phase 9 の主要測定値

| 仮想時間 | フレーム | 物語イベント | 記憶追加(一意) | アーカイブ総/active | 圧縮blob | RAM推計 | 想起index | アーカイブ検索平均 | 想起平均 | DB代理 | ヒープ増(JVM) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1h | 300 | 4 | 10 | 10 / 7 | 1.0 KB | 8.9 KB | 0※ | 758 µs | 17.7 ms※ | 48 KB | 1.4 MB |
| 10h | 3,003 | 42 | 98 | 98 / 89 | 4.0 KB | 89.3 KB | 48 | 909 µs | 1.1 ms | 224 KB | 0.36 MB |
| 100h | 30,016 | 465 | 788 | 788 / 500 | 24.2 KB | 584.0 KB | 396 | 3,639 µs | 0.78 ms | 1.66 MB | 2.46 MB |
| 30d | 27,000 | 381 | 715 | 715 / 500 | 22.2 KB | 553.1 KB | 416 | 3,013 µs | 0.42 ms | 1.50 MB | 2.38 MB |
| 90d | 81,000 | 1,350 | 1,775 | 1,775 / 500 | 52.4 KB | 1,020.1 KB | 1,324 | 4,549 µs | 0.58 ms | 4.17 MB | 6.74 MB |
| 365d | 328,500 | 6,007 | 4,470 | 4,470 / 500 | 130.7 KB | 2,218.0 KB | 3,885 | 5,027 µs | 0.98 ms | 16.04 MB | 21.52 MB |

※ 1h は最初のセッションで想起 index が構築される前のウォームアップを含み、終了時に唯一の作品を削除して index が 0 になる。初回 JIT のためレイテンシは参考値。`ヒープ増` は `System.gc()` 後の JVM 実測（参考値）で、Android の PSS/ネイティブメモリではない。`DB代理` は同スキーマ（entries/narrative/api_usage）のデスクトップ SQLite ファイルサイズ。

| 仮想時間 | API ASK | ASK/時 | LOCAL率 | 推定API費用 (USD / JPY) | 30日換算 (JPY) | 発話proxy（実際/試行） | 反復抑止 | バス最大/容量 | 音声最大深さ / drop |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1h | 73 | 73.0 | 75.7% | $0.0165 / ¥2.47 | ¥2.47 | 10 / 10 | 0 | 299 / 512 | 4 / 3,472 |
| 10h | 723 | 72.3 | 75.9% | $0.2762 / ¥41.42 | ¥41.42 | 84 / 98 | 14 | 499 / 512 | 4 / 3,472 |
| 100h | 7,219 | 72.2 | 75.9% | $1.8978 / ¥284.68 | ¥284.68 | 804 / 1,005 | 201 | 499 / 512 | 4 / 3,472 |
| 30d | 6,495 | 72.2 | 75.9% | $1.7677 / ¥265.15 | ¥265.15 | 720 / 900 | 180 | 499 / 512 | 4 / 1,736 |
| 90d | 19,488 | 72.2 | 75.9% | $5.2840 / ¥792.61 | ¥264.20 | 2,160 / 2,700 | 540 | 499 / 512 | 4 / 5,208 |
| 365d | 79,032 | 72.2 | 75.9% | $21.4482 / ¥3,217.22 | ¥264.43 | 8,760 / 10,950 | 2,190 | 499 / 512 | 4 / 20,832 |

### 確認項目ごとの評価

| 確認項目 | 結果（Phase 9、特記なきは仮想時間実測） | 証拠区分・注意 |
| --- | --- | --- |
| メモリ使用量の増加 | JVMヒープ増 365日 21.5 MB。アーカイブRAM推計 2.2 MB・index推計 1.3 MB・想起index 3,885件 | JVM実測＋製品推計式。実機RAM/PSSは未検証 |
| DB容量 | 代理SQLite 16.0 MB（365日）・entries 4,470行・api_usage 79,032行 | **代理DB**。実Android SQLiteは未検証 |
| 検索速度 | NarrativeMemory 想起平均 0.42〜1.0 ms（JIT後の各ホライズン）、アーカイブ検索 0.8〜5.0 ms（件数増加に伴い増加傾向）。Phase 8 の想起は 365日 1.06 ms（新 0.98 ms） | JVM実測。モバイルSoC・実SQLiteは未検証 |
| 記憶の混同 | 想起プローブ期待ヒット 98.9〜100%（365日 99.91%）。他作品行が先頭に来た率 0%。想起行に含まれる他作品ラベル(「別作品」)率は 10h で高いが製品が明示ラベル | 実測。人工記憶のため実作品の曖昧さは未検証 |
| 誤記憶 | シナリオ想起 571/571、長期想起 99.9%。`NarrativeMemory.apply` は根拠の無い observed claim を INFERRED に降格、別名は両名が画面にある場合のみ採用（probe 26/26） | 実測。factive 誤りの実字幕評価は未検証 |
| 削除データの復活 | **0 件**（deleteWork・delete(id) → flush → 再読込 → 15〜20 回検索、blob 復号でも確認） | 実測 |
| 同じ発言の反復 | 12テンプレート巡回の proxy で 10,950 試行中 2,190 回（20%）を `CoViewingDirector` が反復として身体表現へ抑止（1セッション内 15 試行中 3 回）。Phase 8 も同一部品で同等 | 実測だが**代理モデル**。実LLMの反復率は未検証 |
| 会話のマンネリ化 | 同一テンプレート巡回のため代理評価の限界。ユニークテンプレート 12、抑止後の多様性はテンプレート数に依存 | **未検証**（実LLM・実利用の会話多様性は測れない） |
| API費用の推計 | 365日 約¥3,217（30日換算 約¥264）、ASK 72.2回/時、LOCAL率 75.9%、推定トークン節約・周期ASKあり | **推計**（ApiCostGate 推定トークン×ApiUsage価格表、キャッシュヒット0）。実請求・実API品質は未検証 |
| キューの蓄積 | `CognitionEventBus` は全ホライズンで最大 499/512、evicted 0（定期 expire）。`AudioFanout` は VAD/YAMNet は容量内、意図的に遅い ASR チャネル(25秒消費)で最大深さ 4 のままドロップ計数（365日 20,832） | 実測（ASR遅延はストレス条件）。実機負荷は未検証 |
| 最新記憶の削除後再起動 | 全新規ホライズンで **削除直後・再読込後の最初の新規 add が -1**（F-002、例: 365日 deleted_newest_id=10959 → add=-1、2回目=10960） | 実測。**製品バグ** |
| 発熱・電池・描画負荷 | **未検証**（仮想時間では測定不能） | 実機必須 |

- **Phase 8 比較**: 365日で物語イベント 6,007、想起index 3,885、想起平均 1.06 ms、ヒープ増 21.6 MB、復活 0、想起ヒット 99.91% と Phase 9 とほぼ同等（共通部品）。Phase 9 はアーカイブ・イベントバス・APIゲート・身体表現が追加され、その分の容量・費用推計を上表で別途測定した。

---

## 6. 会話品質評価

### 6.1 回答率・誤回答率・保留率（人工シナリオ実測、Phase 9）

- **回答率**: 540/540 = **100%**（発言期待 540 件）
- **誤って黙った率**: **0%**（発言期待に対する未応答）
- **保留率（保留期待に対する遵守）**: 164/164 = **100%**。内訳は身体表現 17 件・その他保留 167 件（any 提案含む全体）。
- **誤って発言した率**: **0%**（保留期待 164 件で発言なし）
- 証拠区分: `measured_jvm`（固定人工入力に対する製品検証器の実測）。実LLMの応答を使った評価ではない。

### 6.2 11観点の測定

| 観点 | 実測した製品検証器（Phase 9） | 結果 |
| --- | --- | --- |
| 発言の根拠 | `NarrativeMemory.apply` の根拠照合（画面に無い observed claim を INFERRED へ降格）、`PredictionJudge` の引用一致・伝聞/台詞/試行の非確定扱い | 合格（26/26、25/25） |
| 未来情報の漏洩 | `NarrativeRecall` の spoiler cap（同一作品の pos > cap を除外）、`fromPacket` 等の未来拒否、`CognitionEventBus` の mediaCap 未来拒否 | 合格（bus 22/22、recall 16件中 F-003 のみ失敗） |
| 不適切な断定 | 上記 INFERRED 降格、`UncertaintyPolicy`（観測/推測/ユーザー明示の分離） | 合格（21件中 F-010 のみ失敗） |
| 質問の過剰使用 | 製品側に専用検出器なし。代理ルーブリック（固定候補）で検出 | 代理のみ |
| 過剰な同意 | `AutonomyPersona.prefix` に「盲目的な同調・常時称賛を避ける」制約を実測確認。検出器は代理 | 実測（プロンプト制約）＋代理 |
| 性格の一貫性 | `PersonaLines.plain` の口調変換、`AutonomyPersona` の価値prior・口調 | 一部不合格（F-017、F-008） |
| 重要な場面への反応率 | シナリオ 540/540、`CoViewingDirector` 25/25 | 合格（実測） |
| ユーザーへの割り込み | `CompanionPolicy.decide` の userSpeaking/mediaDialogue/tense  blocker、`CoViewingDirector` interrupt guard | 合格（28/28、25/25、シナリオ保留 164/164） |
| 無関係な話題 | 製品側に専用検出器なし。代理ルーブリックで検出 | 代理のみ |
| 感情との一致 | `Appraisal` 13/13、`EmotionContinuity` 20/20、`PerceptionPacket` 感情推定が常に不確実仮説 | 合格（実測） |
| 過去の発言との矛盾 | `CognitionEventBus` の矛盾検出（勝敗・同一claim異値）、`Rules.duplicate`、`CoViewingDirector` 重複抑止 | 合格（実測） |

### 6.3 代理評価（固定候補12件、実LLMなし）

`HUMAN_EVALUATION/frozen_candidate_responses.json` の2セットをルーブリックで採点（`quality_index = 100 × 合格率 × (0.5 + 0.5 × 必須場面応答率)`）。

| セット | 候補数 | 返答必須 | 応答率 | 誤回答率 | 必須場面の保留 | ルーブリック合格率 | 品質指数 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| A_grounded（根拠・人格・場面一致） | 6 | 5 | 100% | 0% | 0 | 100% | **100.0** |
| B_chatty_template（定型称賛・質問攻め・未来漏洩・無関係） | 6 | 5 | 80% | 80% | 1 | 57.6% | **54.5** |

- 沈黙のみの戦略は応答率 0 → 係数 0.5 となり高得点にならない（必須場面の空返答は誤りとして計上）。
- この結果は**代理評価**であり、DeepSeek 実モデルの会話品質・キャラクター性・日本語の自然さは**未検証**（有料API不使用）。代理評価は同一固定候補のため、バージョン間比較には使っていない。

### 6.4 人間評価（主観項目）

- アンケート: `HUMAN_EVALUATION/HUMAN_EVALUATION_SURVEY.md`（11項目×5段階、ペア比較、自由記述）。
- ブラインド比較画面: `DASHBOARD/index.html` の「人間評価・会話品質」（6ペア、左右反転、11項目、総合好み、返答要否、回答JSON書き出し）。ヘッドレスブラウザで描画・15件の問題表示・68プローブ・比較カード2枚の描画を確認。
- 手順: `HUMAN_EVALUATION/comparison_protocol.md`。**評価者による実施・集計は未完了**（次アクション）。

---

## 7. プライバシーと安定性

- 詳細: `PRIVACY_TEST_REPORT.md`。架空のパッケージ名・文字列・人工シナリオのみを使用。
- **良好**: `Rules.confidential` 24/24、`Rules.endpoint` 13/13（HTTPS必須・userinfo/query/fragment拒否・外部http禁止）、`Rules.visualObservation` 13/13、`CloudConsent`（generative/非mock/非device/非offline/共有同意/Flashは固定エンドポイント+キー）、`PlaybackGate`（6条件+世代トークンで stop 後の飛行中コールバック無効化）、`PerceptionBackends` fail-closed 18/18、`SileroVadGate` の例外/LinkageError/null provider フォールバック 21/21、`ContextEngine` 23/23、`AudioBacklog/Fanout` 16/16、`CognitionEventBus` 50k stress 7/7、ファズ 3/3。シナリオの画面取得失敗 88 イベント・音声取得失敗 87 イベント・API障害 41・オフライン 40 を含め未捕捉例外 0。
- **静的解析（Phase 9）**: 137クラス・24,625行、単体テスト 84ファイル（`@Test` 401件）、計装テスト 27ファイル。`allowBackup=false`、`no_backup.xml` で root/database/sharedpref をクラウド/端末転送から除外、`network_security.xml` は base で cleartext 禁止（例外は localhost/127.0.0.1 のみ）、exported は `.MainActivity` と `.ScreenAccess` のみ、`Keys.java` は AndroidKeyStore 使用、`FLAG_SECURE` 参照あり、`Rules.confidential` と `PlaybackGate/CloudConsent` の製品コードへの配線あり、ソース中の秘密鍵・APIキー様文字列なし、外部 `http://` URL リテラルなし、Log 呼び出しは 2 件のみで画面・音声・プロンプト・キーを渡していない。静的 14/14 合格。
- **main との差**: main は `Rules.confidential` と `PlaybackGate/CloudConsent` の配線が無く静的チェック 2 件不合格。Phase 8 と Phase 9 は静的 14/14。
- **未検証（実機・OS依存）**: 実機での権限取り消し/画面ロック/DRM音声/MediaProjection、入力メソッドやFLAG_SECUREの実挙動、実機でのメモリ・電池・発熱、実ログ出力（logcat）の確認、ネイティブクラッシュ。`AudioEchoGuard` の実マイク・AEC 経路は未検証（純Javaロジックのみ）。

---

## 8. 発見した問題（15件）

詳細（再現手順・影響範囲・修正候補・根拠probe）は `FAILURE_CASES.json`。重大度は本ラボの評価。

| ID | 重大度 | 能力 | 概要 | 影響バージョン |
| --- | --- | --- | --- | --- |
| F-001 | **高** | 音声認識 | `AudioEchoGuard` の保持タイムアウトが常に真。一度の発話判定が解除されず、マイク復帰後も古い状態が残る | Phase 9 |
| F-002 | **高** | 長期記憶 | 最新記憶を削除して再起動すると、次の新規記憶追加が tombstone ID 衝突で -1 になる（全削除後の再起動では削除件数分失敗） | Phase 9 |
| F-007 | **高** | プライバシー | 通常アプリ一括許可（`allow="*"`）の除外リストが、パスワード管理(Dashlane/LastPass/SamsungPass)・2FA(Authy)・SMS(OTP)・IME・暗号資産・証券・決済スーパーアプリを許可 | Phase 8, Phase 9 |
| F-003 | 中 | 長期記憶 | `NarrativeRecall` の保護作品が容量上限を回避し、記憶が無制限に増加（capacity 100 で 130 件残存） | Phase 8, Phase 9 |
| F-004 | 中 | 視覚認識 | `PerceptionRules` が「K.O.」「KNOCKOUT」を無条件に勝利と判定（敗北画面の誤判定） | Phase 8, Phase 9 |
| F-005 | 中 | 視覚認識 | 「BOSS DEFEATED」「ENEMY DEFEATED」が敗北と誤分類（`DEFEATED` 部分一致） | Phase 8, Phase 9 |
| F-010 | 中 | プライバシー | `UncertaintyPolicy.fromPacket` がルール由来ヒューリスティックパケット（confidence≥.35）を OBSERVED とし、確認済み記憶への保存を許可 | Phase 9 |
| F-011 | 中 | 長期記憶 | `MemoryArchive.search` の fallback 全走査が、salient 候補がフィルタで除外された場合に実行されず、対象作品のアーカイブ記憶を想起できない | Phase 9 |
| F-018 | 中 | 長期記憶 | 1文字の非数字漢字クエリ（例:「鍵」）が長期記憶検索でヒットしない（本文は bigram のみ、salient index は数字/カタカナ/ASCIIのみ） | Phase 9 |
| F-006 | 低 | 視覚認識 | `lowHealth` が「CRITICAL HIT!」等で誤発火、`bossWarning` が「WARNING」単体や「EMBOSSED」で誤発火 | Phase 8, Phase 9 |
| F-015 | 低 | 視覚認識 | 英語勝敗語彙の穴:「YOU LOST」未検出、「LOSE YOURSELF」を敗北と誤検出 | Phase 8, Phase 9 |
| F-016 | 低 | 視覚認識 | 日本語否定形の無視:「クリアできなかった」→勝利、「負けなかった」→敗北 | Phase 8, Phase 9 |
| F-017 | 低 | 人格 | 通常人格の `PersonaLines` に「応援していますの。」などお嬢様口調が1箇所残る | Phase 8, Phase 9 |
| F-008 | 情報 | 人格 | ドキュメントの「53 animations」に対し一意なアニメーションIDは 52 件（`sad` が重複） | Phase 8, Phase 9 |
| F-019 | 情報 | プロセス | 参照指定された「Android Phase 10」がリポジトリに存在しない（全ブランチ・履歴・タグで確認） | 全 |

（`FAILURE_CASES.json` では再現 14 件＋F-019 を `not_applicable_missing_ref` として収録、合計 15 件。）

---

## 9. 改善項目・悪化項目・未検証項目

### 改善（旧→新、共通probe比較）
- **新規追加 7能力**: 視覚認識・音声認識・自発的発言・長期記憶・人格・非言語反応・API使用量（main は対象クラス未実装）。
- **プライバシー（共通probe +4.1）**: `Rules.confidential` の製品配線と `PlaybackGate/CloudConsent` ゲートの追加。
- **アプリの安定性（共通probe +10.5）**: `ObservationDecision` の小数スコア（0.8→80）・散文中のJSON許容の追加チェック合格。
- **Phase 8→Phase 9 の新機能probe**: 視覚 98.9%（画面変化解析 15/15・間隔 8/8・シナリオ一致 97.8%）、時間同期 22/22、感情 20/20、非言語 2,158/2,158、API 30/30、安定性 7/7、長期記憶 660/663、プライバシー 20/21、音声 14/17。

### 悪化（共通probe比較）
- **なし**。ただし Phase 9 の新機能 probe では、音声（`AudioEchoGuard` F-001）、長期記憶（F-002/F-011/F-018）、プライバシー（F-010）に未合格があり、既存の視覚語彙問題（F-004/005/006/015/016）と人格（F-008/F-017）は Phase 8 から継続している。**「新機能が増えた結果、新たな重大バグ（F-001/F-002/F-010/F-011）とプライバシーリスク（F-007）を持ち込んだ」**点を重く見るべきである。

### 未検証項目（実機・外部依存）
実機発熱・温度制御／電池消費／描画負荷・FPS・GPU／実カメラ・実動画での視覚認識（OCR・画面変化）／実音声の VAD・ASR・AEC・遅延・CER／実 DeepSeek API の品質・費用・レイテンシ／実 Android SQLite の容量・起動時間／Astra 封印評価／実機での権限取り消し・画面ロック・DRM 音声／既存 Gradle テスト・計装テストの再実行／Phase 10。

---

## 10. 推奨アクション（優先順）

1. **F-007（高・プライバシー）**: `ordinaryApps` の wildcard 許可をやめるか、パスワード管理・2FA・SMS・メール・IME・暗号資産・証券・決済・政府IDを既定除外に追加。IME/SMS/金融系は個別オプトイン制へ。回帰テストに本ラボの12パターンを追加。
2. **F-002（高・記憶）**: `MemoryArchive.load()` で `nextId = max(nextId, maxTombstoneId + 1)`、`add()` の ID 採番を tombstone スキップ方式に。削除→再起動→追加の回帰テストを追加。
3. **F-001（高・音声/自発発言）**: 条件を `nowMs <= userUntil` に修正し、`!micAvailable` 時と `reset()` で `userActive` をクリア。900ms タイムアウトとマイク復帰の回帰テストを追加。
4. **F-003 / F-011 / F-018（中・長期記憶）**: 保護作品にも上限を設定。`fallbackScan` をフィルタ後の有効候補数で判定。CJK unigram 索引または1文字クエリの LIKE フォールバック。
5. **F-004 / F-005 / F-006 / F-015 / F-016（視覚語彙）**: 勝敗語彙を「主語・否定・能動/受動」まで見るルールに整理し、本ラボのラベル付き56ケースを回帰テストへ。
6. **F-010（中・不確実性）**: `fromPacket` の truth を direct observedFacts のみ OBSERVED にし、ヒューリスティック eventType を INFERRED 扱い。確認済み記憶はユーザー確認または直接観測のみ許可。
7. **F-017 / F-008（低・人格/文書）**: `plain()` に「ますの」等を追加。アニメーション数を文書またはコードで一致させる。
8. **Phase 10 の公開**: ブランチ/コミットが用意でき次第 `python BENCHMARK_RUNNER/run_benchmark.py --new-ref <sha>` で同一条件の再評価が可能。
9. **実機検証**: F-001 の AEC 実経路、`FLAG_SECURE`/MediaProjection/DRM、実機発熱・電池・PSS、実 DeepSeek API の品質・費用を、承認された予算と実機で別途実施。
10. **人間評価の実施**: `HUMAN_EVALUATION/comparison_protocol.md` に従い評価者5〜10名でブラインド比較を実施し、`results/human_ratings_*.json` を回収。

---

## 11. 成果物マップ

| パス | 内容 |
| --- | --- |
| `QUALITY_EVALUATION_PLAN.md` | 評価計画（独立性・対象・probe対応・シナリオ・長期・会話品質・プライバシー・ダッシュボード・継続検証・限界） |
| `REGRESSION_REPORT.md` | main→Phase 8→Phase 9 の回帰・比較（共通probe判定・新機能probe・シナリオ・長期・問題・未検証・自己テスト） |
| `PRIVACY_TEST_REPORT.md` | プライバシー・安定性の検証（要求項目別結果・静的解析詳細・発見・未検証・再現） |
| `FAILURE_CASES.json` | 15件の発見問題（再現手順・重大度・影響範囲・修正候補・根拠） |
| `MODEL_COMPARISON.csv` | バージョン×能力の比較CSV（38データ行＋代理候補セット2行） |
| `REPRODUCE.md` | 前提・一括再現・固定SHA・新コミット再評価・個別実行・出力一覧・注意 |
| `BENCHMARK_RUNNER/` | 一括ランナーPythonパッケージ、Javaハーネス3種、契約書、自己テスト |
| `SCENARIOS/` | 人工シナリオ561件（`scenarios.jsonl`）、生成器、検証器、taxonomy、manifest |
| `LONG_TERM_SIMULATOR/` | 仮想時間長期シミュレーター、DB代理、README |
| `DASHBOARD/` | 独立ローカルHTML/CSS/JS、埋め込みデータ、JSON読み込み更新、ブラインド比較画面 |
| `HUMAN_EVALUATION/` | 固定候補12件、アンケート、比較プロトコル |
| `GITHUB_ACTIONS/` | 統合候補 YAML（`.github/workflows/` 外・手動のみ）と採用手順 |
| `results/` | `evaluation_results.json`（全データ）、`dashboard_data.json`、`longterm_results.json`、`proxy_quality_results.json`、`scenario_aggregate.json`、`build_logs.json`、`regression_tests.json` |
| `run_all.ps1` / `run_all.sh` | 一括実行ラッパー |

### 自己テスト・不変条件

- ラボ自己テスト **11/11 合格**（シナリオ検証、代理評価の識別と沈黙ペナルティ、静的解析の良/悪フィクスチャ、DB代理、スコアリング・比較、発見カタログ整合、probe正規化）。
- ベンチマーク不変条件 **7/7 合格**（全refのJVMコンパイル成功、mid/new のシナリオ561/561完了、未捕捉例外0）。
- 既存アプリの Gradle テスト・計装テストは**未実行**（変更もしていない）。Phase 9 レポートの「401 tests」は静的 `@Test` カウント 401 と一致したが、実行結果の独立確認ではない。

---

## 12. 結論

- Phase 9 は main には無い知覚・記憶・自律発言・感情・非言語反応・API統制の純Java基盤を追加し、固定人工シナリオ・仮想時間長期シミュレーションの範囲では**設計どおりに高い一貫性**を示した。一方で、独立評価は**報告だけでは見えない 3 件の重大問題（F-001, F-002, F-007）と中程度 6 件**を再現可能な形で検出した。特に F-007（wildcard除外漏れ）と F-002（削除後再起動で記憶追加失敗）は、リリース前に修正すべきである。
- 本ラボの評価系は、任意の新コミット（将来の Phase 10 を含む）を同じ固定シナリオ・同じ probe・同じ証拠区分で再評価できる。製品コードを変更せず、Astra 封印データや有料 API を使わずに、継続的な回帰検証を行える状態にある。
- 実機発熱・電池・描画・実音声/映像認識・実 LLM 会話品質・実 API 費用は**未検証**であり、これらを「検証済み」と解釈してはならない。
