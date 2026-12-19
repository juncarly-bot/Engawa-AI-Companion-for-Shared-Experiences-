# REVERSIBLE_ADAPTATION_REPORT.md — Event-sourced で可逆な個人適応（Priority 5）

対象コード:
- `java/src/dev/engawa/cognitive/adapt/EventSourcedAdaptation.java`（新規。`PersonalAdaptation.java` は **未変更**）
- `java/test/dev/engawa/cognitive/adapt/ReversibleAdaptationTest.java`
- `java/bench/dev/engawa/cognitive/adapt/ReversibleAdaptationBenchmark.java`
- `results/reversible/reversible_adaptation_eval.json`

> **重要な断り書き**: 評価はすべて **合成のマルチユーザー・ストリーム**（16 simulated users × 80 events）のみ。実ユーザー、個人データ、
> 実アプリの操作ログは一切使用していない。recovery time などは JVM / ファイルシステム依存の実測値であり、実行ごとに変動する。
> 一時ファイルはすべてシステムの一時ディレクトリに置き、テスト・ベンチマーク終了時に削除する（リポジトリには残らない）。

---

## 1. 目的

既存 `PersonalAdaptation`（8 戦略 + `Controller`）は「明示設定が learned estimate に常に優先」「無反応・沈黙は証拠にしない」という
安全契約を持つが、永続化と可逆性は限定的だった:

- 永続化 API は `exportUserSettings()` / `importUserSettings()`（explicit / hidden / paused のみ）。**学習状態そのものは再起動で失われる**。
- `delete(domain, value)` は `hidden` に追加して `strategy.remove(domain, value)` を呼ぶが、EMA のように `remove` が「観測が最初から無かった状態」と
  一致しない戦略がある。削除の監査履歴・巻き戻し・イベント単位の撤回は無い。
- 状態の改ざん検知・チェックサム・スナップショット・rollback は無い。

Priority 5 では、既存 8 戦略（rule_based, bayesian_profile, confidence_weighted, ema, time_decay, adwin_bayesian,
contextual_bandit_linucb, discounted_linear_thompson）を **そのまま再利用** し、append-only journal + 決定的な再構築 + snapshot +
rollback を提供する `EventSourcedAdaptation` を追加した。ユーザーは「明示訂正・値/ドメイン/イベント単位の削除・pause/resume・erase all・
任意 seq への rollback」を監査可能な形で実行でき、再起動後も同じ予測が再現される。

---

## 2. 既存 `PersonalAdaptation` との関係

| 項目 | `PersonalAdaptation`（既存・未変更） | `EventSourcedAdaptation`（新規） |
|---|---|---|
| 学習戦略 | 8 戦略（`Strategy` interface） | `buildStrategy(name, seed)` で同じ 8 クラスを生成して利用 |
| 安全契約 | `Controller` が explicit 優先・nonresponse 無視・pause 無視・hidden 非表示を強制 | `Engine` が同じフィルタ順序を踏襲（paused → nonresponse → explicit signal → hidden） |
| 永続化 | 明示設定・hidden・paused の export/import のみ | append-only hash-chained journal（JSON Lines）+ snapshot JSON。学習状態を含めて復元 |
| 削除 | `strategy.remove` + hidden 表示フィルタ | journal に `delete_value` / `delete_domain` / `delete_event` を追記し、effective ledger から該当証拠を除去して **戦略を最初から再 materialize** |
| 訂正 | `setExplicit`（上書き） | `correction`（supersedes を記録）と `set_explicit` / `clear_explicit` を別イベント化 |
| 再起動 | 学習状態は失われる | snapshot + tail replay（無ければ journal 全 replay）で予測・内部状態とも一致 |
| 巻き戻し | なし | `rollback(targetSeq)` を append し、prefix 1..targetSeq の状態へ time-travel。監査履歴は保持 |

`PersonalAdaptation.java` は 1 バイトも編集していない。既存 `AdaptationTest` も 96/96 で通過する。

---

## 3. 設計と API

### 3.1 構成要素（すべて `EventSourcedAdaptation` の static nested class）

| クラス | 役割 |
|---|---|
| `Journal` | append-only journal ファイル（`<name>.journal.jsonl`）の作成・追記・検証。`verify(path)` は `IntegrityReport` を返し、`open(path)` は破損時に `CorruptJournalException` |
| `Event` | `seq, type, at, payload, prevHash, hash`。payload は `LinkedHashMap`（JSON object） |
| `LedgerOp` | 実効証拠: `observe`（`Signal`）または `sample`（bandit の `sampleAction` 呼び出し。RNG 状態同期用） |
| `Core` | 純粋な状態機械。現在の `Strategy`、`paused`、`explicit`（value + sourceSeq）、`hidden`、`ledger`、カウンタ類、`retractedEvents`。イベント適用と `rebuildStrategy()` を持つ |
| `Engine` | 公開 API。journal への追記と `Core` の更新、復元、snapshot 入出力、`predict`、`inspect` を提供 |
| `Snapshot` | 書き出した snapshot のメタデータ（path, seq, journalHash, checksum, bytes, ledgerOps） |
| `IntegrityReport` | `ok, events, lastHash, error` |
| `CorruptJournalException` / `CorruptSnapshotException` | 破損検知 |

### 3.2 公開 API（`Engine`）

```java
Engine e = Engine.create(dir, "user", "bayesian_profile", 12345L);   // init イベントを書く
e.observe(Signal.direct("favorite_genre", "mystery", 0.9, at));       // 観測（Controller と同じフィルタ）
e.correct("humor_style", "dry", at);                                  // 明示訂正（supersedes を記録）
e.setExplicit("humor_style", "dry", at);  e.clearExplicit("humor_style", at);
e.deleteValue("favorite_genre", "sci_fi", at);                        // 該当証拠を除去し再 materialize、値は tombstone
e.deleteDomain("favorite_genre", at);                                 // ドメインの全証拠を除去し、既知の値を tombstone
e.deleteEvent(seq, at);                                               // observe/sample/explicit イベント 1 件を撤回
e.pause(at);  e.resume(at);
e.eraseAll(at);                                                       // explicit/hidden/ledger/counters を消去（paused は維持）
e.rollback(targetSeq, at);                                            // prefix 1..targetSeq の状態へ戻す（新イベントを append）
e.writeSnapshot(at);                                                  // <name>.snapshot.json を atomic に書き出す
String arm = e.sampleAction("humor_style", now, ctx);                 // bandit 用。sample_action も journal 化
Estimate est = e.predict("favorite_genre", now[, ctx]);               // explicit > learned > hidden filter
Map<String,Object> info = e.inspect();
List<LedgerOp> ledger = e.ledger();  Map<String,String> ex = e.explicitValues();
Map<String,List<String>> hidden = e.hiddenValues();

Engine r1 = Engine.restore(dir, "user");                 // snapshot があれば snapshot+tail、無ければ journal 全 replay
Engine r2 = Engine.restoreFromJournal(dir, "user");      // 常に journal 全 replay（整合性検証つき）
Engine r3 = Engine.restoreFromSnapshot(dir, "user");     // snapshot 検証 + tail。tail に rollback があれば全 replay に fallback
Engine r4 = Engine.restoreSnapshotOnly(snapshotPath);    // 研究用: snapshot 単体（journal 検証なし、read-only。ablation 用）
```

`Estimate` / `Signal` / `Strategy` は既存 `PersonalAdaptation` の型をそのまま使う。`predict` は `PersonalAdaptation.Controller.predict`
（explicit 優先、hidden 値の確率再正規化、`deleted_values_only` の扱い）を踏襲し、パリティテストで JSON 一致を確認している。

### 3.3 永続化ファイル

- `<dir>/<name>.journal.jsonl`: 1 行 1 イベントの JSON（UTF-8, LF）。append のみ。
- `<dir>/<name>.snapshot.json`: 単一 JSON。`state` に compact 化された実効 ledger と controller 状態、`journal_hash` に snapshot 時点の journal イベント hash、
  `checksum = SHA-256(JSON.stringify(body without checksum))`。一時ファイルに書いてから `ATOMIC_MOVE`（未対応 FS では `REPLACE_EXISTING`）。

---

## 4. イベントスキーマと完全性

### 4.1 journal レコード

```json
{"seq":12,"type":"observe","at":1700000000000,"payload":{"signal":{"domain":"favorite_genre","value":"mystery","type":"direct","confidence":0.9,"reward":1.0,"at":1700000000000,"context":{},"note":""}},"prev":"<64hex>","hash":"<64hex>"}
```

- `seq`: 1 から連番。init が seq 1。**欠番・重複・再利用なし**。rollback も新しい seq を消費する。
- `hash = SHA-256(seq + "|" + type + "|" + at + "|" + canonicalJSON(payload) + "|" + prev)`、`prev` は直前イベントの hash（先頭は 64 個の `0`）。
- `verify` / `open` は、JSON parse 不能、空行、フィールド欠落、seq 不連続、init が先頭でない/複数、prev 不一致、hash 不一致を検出する。

### 4.2 イベント種別

| type | payload | 意味 |
|---|---|---|
| `init` | `schema, journal_id, strategy, seed` | 最初の 1 件。戦略名と seed（DLTS の RNG 初期化） |
| `observe` | `signal{domain,value,type,confidence,reward,at,context,note}` | 観測シグナル。paused なら `ignored_while_paused`、nonresponse なら `ignored_nonresponses`、explicit 系 type なら explicit 設定、hidden 値なら `ignored_hidden` を増やして ledger に入れない |
| `correction` | `domain, value, at, supersedes` | 明示訂正。`supersedes` に直前の explicit 値を記録 |
| `set_explicit` / `clear_explicit` | `domain, value?, at` | 明示設定と解除。hidden の同値は解除 |
| `delete_value` | `domain, value, at` | 値の tombstone 追加、同値 explicit 解除、ledger から該当 observe を除去して再 materialize |
| `delete_domain` | `domain, at` | ドメインの全 observe 除去・explicit 解除。ledger/explicit から既知の値を tombstone 化 |
| `delete_event` | `target_seq, at` | 対象イベント（observe / sample_action / correction / set_explicit）の効果を撤回。observe/sample は ledger から除去して再 materialize、explicit は sourceSeq が一致する場合のみ解除。それ以外のイベント種別は `IllegalArgumentException` |
| `pause` / `resume` | `at` | observe を無視する区間の開始・終了（直接コマンドは pause 中も有効） |
| `erase_all` | `at` | explicit / hidden / ledger / signalCounts / retractedEvents を消去し戦略を初期化（paused・カウンタは維持） |
| `rollback` | `target_seq, from_seq, at` | prefix 1..target_seq の状態へ戻す |
| `sample_action` | `domain, at, context, arm` | bandit の行動選択。replay 時に同じ `sampleAction` を再実行して RNG 状態を同期。再実行結果が記録 arm と異なる場合は非決定的として例外 |

---

## 5. セマンティクス（明示）

1. **論理状態の純粋性**: journal prefix 1..n を適用した結果が論理状態。通常イベントは現在の状態に逐次適用し、`rollback` は
   `state(prefix 1..t)` を再帰的に再計算して代入する。nested rollback も同様（再計算ステップ上限 `MAX_REPLAY_STEPS = 5,000,000`）。
2. **Effective ledger**: 学習に実際に渡された `observe` と `sample_action` だけを順序どおり保持する。
   `rebuildStrategy()` は init の戦略名・seed から新しい戦略を作り、ledger を順に再生する。
   - `delete_value` / `delete_domain` / `delete_event` は ledger から該当 op を除いてから rebuild するため、**EMA でも「その観測が最初から無かった」状態と一致**する
     （テスト `delete_value_recomputes_ema_like_fresh_evidence` で、残存証拠だけを流した別 Engine と予測 JSON が一致。`strategy.remove` だけの naive 経路とは一致しないことも確認）。
   - hidden（tombstone）に入った値は以降の observe が `ignored_hidden` になり、ledger にも入らない。snapshot にも hidden が保存されるため、
     再起動後や **削除以降の seq への rollback** で復活しない。削除より前の seq への rollback は意図的な time travel として復元する。
3. **rollback の意味**: `rollback(T)` は journal を切り詰めず、`rollback{target_seq:T}` を seq n+1 として append する。
   結果の論理状態は `state(prefix 1..T)` に一致する。カウンタ・explicit・hidden・ledger・paused も T 時点に戻る。監査のためのイベント列はすべて残る。
   その後の新規イベントは n+2 以降に積まれる。
4. **erase_all**: 学習・設定・tombstone をすべて消すが、paused と累積カウンタは維持。rollback で erase 前に戻すことも可能（time travel）。
5. **snapshot + tail**: snapshot は `seq`、`journal_hash`、`journal_id`、`strategy`、`seed`、checksum、compacted ledger、controller 状態を持つ。
   `restoreFromSnapshot` は snapshot の checksum、journal 全体の整合性、journal_id 一致、`seq` 範囲、`journal[seq].hash == journal_hash` を検証し、
   snapshot の ledger から戦略を再構築して tail イベント（seq+1..N）を適用する。
   - tail に `rollback` が含まれる場合、time-travel には完全な履歴が必要なため **journal 全 replay に fallback** する（`restored_via = journal_fallback_after_snapshot_rollback`）。
   - snapshot 単体復元 `restoreSnapshotOnly` は journal 検証を行わない read-only ビュー（ablation / 診断用）。
6. **DLTS の RNG 再現**: `DiscountedLinearThompsonStrategy` は `sampleAction` 内で内部 RNG を使うため、`sample_action` を journal に記録し、
   replay / rebuild 時に同じ順序で `sampleAction` を再実行して RNG 消費を再現する。snapshot 復元後も同じ次の arm が選ばれることをテストで確認。
7. **破損検知**:
   - journal の 1 文字改ざん（payload 書換）→ hash 不一致 → `CorruptJournalException`
   - 行の削除 → seq 不連続 → `CorruptJournalException`
   - 末尾切れ → JSON parse 不能 → `CorruptJournalException`
   - snapshot の checksum 改ざん → `CorruptSnapshotException`、`restoreSnapshotOnly` も検出
   - 別 journal の snapshot を差し替え → journal_id 不一致 → `CorruptSnapshotException`
   - snapshot があっても `restoreFromSnapshot` は journal 全体を検証するため、journal 破損時は復元を拒否する
8. **単一プロセス前提**: 同時書き込み・ロックは範囲外（研究用）。

---

## 6. テスト（`ReversibleAdaptationTest`）

`ReversibleAdaptationTest` は一時ディレクトリ（`java.io.tmpdir/engawa-reversible-tests/...`）だけを使い、終了時に削除する。
実行結果: **`== REVERSIBLE ADAPTATION TESTS passed=62 failed=0 ==`**。

カバー範囲（62 checks）:
- journal の hash chain・イベント種別記録（2）
- **8 戦略すべて**の full replay 再起動等価性（8）と **8 戦略すべて**の snapshot + tail 等価性（write チェック込み 16）
- snapshot より後の tail delete が復活しないこと（1）、tail rollback での journal fallback（1）
- correction の上書き・supersedes・clear で learned へ復帰（2）
- delete_value の部分削除・非表示・無視カウンタ・再起動後も復活しないこと（2）
- delete_value の EMA 完全再計算と naive remove との差（2）
- delete_domain の該当ドメインのみ除去（1）、delete_event の observe/explicit 撤回・参照等価・非対応イベント拒否・再起動等価（3）
- rollback の状態復元・監査保持・再起動後の継続・nested rollback・削除後 rollback で復活しないこと（3）
- erase_all の消去・永続化・新規学習・rollback（2）
- pause/resume/非応答/explicit signal フィルタ（1）
- **5 戦略**（bayesian_profile, ema, adwin_bayesian, discounted_linear_thompson, rule_based）で 40 件の nonresponse/silence/ignore のみを流し、
  ledger 0・abstain・ignored 40・再起動後も同じ（5）
- journal 改ざん・行欠落・末尾切れ・snapshot checksum・snapshot anchor の検出（6）
- snapshot 単体復元・compaction（2）、DLTS の seed 再現・sample_action の RNG 状態復元・journal replay 等価（3）
- 既存 `PersonalAdaptation.Controller` との予測パリティ（1）

タスク要求の「restart restoration for >=4 strategies」は 8 戦略で、`ReversibleAdaptationTest` の `restart_journal_equivalent_*` と
`snapshot_plus_tail_equivalent_*` がそれぞれ 8 checks を担う。

---

## 7. ベンチマーク（`results/reversible/reversible_adaptation_eval.json`）

### 7.1 シミュレーション設定（すべて合成）

- 16 simulated users、各 80 events（virtual day 1 日 = 1 event、event e は `T0 + e·DAY`、crash 時のクエリは `T0 + (e+1)·DAY`）。
  合計 1,280 events、1 ユーザーあたり 81 virtual days、合計 1,296 virtual days。
- 戦略は 4 コア（`bayesian_profile`, `ema`, `adwin_bayesian`, `discounted_linear_thompson`）を round-robin。seed は `500 + user·13`、ストリームは `new Random(1000 + user·97)`。
- 1 ユーザーのストリーム: 観測（direct / implicit、約 12–15% のノイズ値混入）、feedback（`humor_fit`、文脈 4 次元）、nonresponse 約 8–14%、
  pause 区間（event 8–11、うち 9・10 は観測だが無視される）、event 28 に `favorite_genre=sci_fi` の `delete_value`、
  event 30・38・46・70・78 に削除済み `sci_fi` の観測試行、event 42 に `humor_style=dry` の `correction`、event 48 に `clear_explicit`、
  event 55 に `humor_style=playful` の `delete_value`、event 50–54 に `favorite_genre=nature` の直接観測 5 件、
  event 63 に `rollback(target_seq=45)`（= event 44 適用後の状態へ）。
- snapshot は 10 event ごと（event 10,20,...,80）。1 ユーザーあたり 11 個の crash probe（event 16, 25, 29, 32, 40, 47, 56, 62, 68, 73, 80）。
  16 ユーザー × 11 = **176 crash probes**、各 probe で 4 ドメイン × 1 文脈 = 4 クエリ、合計 **704 クエリ**。
- 復元のたびに一時ディレクトリへコピーしてから復元し、元の live engine と比較。truth は中断なしの live engine。

### 7.2 比較ポリシー

| policy | 復元方法 | 備考 |
|---|---|---|
| `full_event_sourced` | 最新 snapshot + journal tail（整合性検証つき）。rollback・tombstone・再計算すべて有効 | 提案手法 |
| `no_snapshot_replay` | snapshot を使わず journal 全 replay（整合性検証つき） | 正しさは同じだが毎回全履歴を再生 |
| `snapshot_only_no_journal` | crash 時点で最後に書かれた snapshot のみ（journal なし）。rollback はスキップ | snapshot 以降のイベント・rollback が失われる |
| `no_rollback` | snapshot + tail で復元するが rollback イベントを適用しない | 削除・tombstone は有効、rollback だけ無効 |
| `no_tombstone_deletion` | fresh strategy に永続化した全観測を replay（delete は live メモリのみで log に残さない、rollback なし） | 古典的な「削除を記録しない event sourcing」バグの研究用モデル |

### 7.3 結果（最終 JSON の実測値）

| policy | state equivalence | vector equivalence | prediction top-1 agreement | prediction vector agreement | rollback accuracy | deletion revival | silence applied | journal bytes/event | snapshot bytes mean | recovery time mean / p95 / max (µs) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| **full_event_sourced** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **1.0000** | **0 / 144 (0.0)** | **0** | 369.33 | 5837.15 | 3987.80 / 7897.9 / 18017.0 |
| no_snapshot_replay | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 0 / 144 | 0 | 369.33 | 0.0 | 2298.55 / 4770.3 / 27616.9 |
| snapshot_only_no_journal | 0.0909 | 0.1136 | 0.7855 | 0.4290 | 0.0000 | 16 / 144 (0.1111) | 0 | 0.0 | 6361.90 | 1662.55 / 4014.5 / 8638.9 |
| no_rollback | 0.7273 | 0.7273 | 0.9318 | 0.7656 | 0.0000 | 0 / 144 | 0 | 366.11 | 6361.90 | 3227.06 / 5970.6 / 8051.4 |
| no_tombstone_deletion | 0.1818 | 0.1818 | 0.8409 | 0.5938 | 0.0000 | 144 / 144 (1.0000) | 0 | 193.17（参考値） | 0.0 | 77.68 / 220.8 / 731.9 |

- `deletion_revival` の分母 144 は、削除イベント（event 28）より後の crash probe 16 × 9 件。truth が無視した nonresponse は合計 **93 件** で、全ポリシーで
  learned state に入った nonresponse は **0 件**（`silence applied = 0`）。
- `rollback accuracy` は rollback イベント（event 63）以降の crash probe（event 68, 73, 80 × 16 ユーザー = 48 probes）で truth と prediction vector が一致した割合。
- `state equivalence` は engine 系ポリシーでは inspect の explicit / hidden / ledger / counters / strategy describe と予測ベクトルの完全一致。
  `no_tombstone_deletion` は engine 状態を持たないため予測ベクトル一致で代用（JSON に明記）。
- `snapshot bytes/event` は full 583.71、snapshot-only 636.19、no-rollback 636.19（snapshot 8 個 / 80 events）。full の journal+snapshot は 1 event あたり約 953 bytes。
- `no_tombstone_deletion` の journal bytes/event 193.17 は受容シグナルの JSON サイズ + 80 bytes の概算。

**読み方（正直な評価）**:
- full は 176/176 で state 完全一致、rollback 1.000、削除復活 0、silence 適用 0。
- **no_snapshot_replay は正しさでは full と同等**（state/予測/rollback すべて 1.000）。この 80 event の短いストリームでは、full の
  snapshot 復元は「snapshot 読み込み + checksum 検証 + journal 全体の検証」のコストが加わるため、recovery time は full の方が遅い
  （mean 3987.8µs vs 2298.6µs）。full の利点は正しさではなく、**snapshot による ledger の compaction** と**tail 再生の有界性**、
  および削除・rollback を含む履歴の再構築コスト削減にある（§7.4 の compaction probe を参照）。
- snapshot_only は「snapshot 時点までの状態」しか復元できず、state equivalence は 1/11（event 40 のみ = 0.0909）。予測 top-1 は
  0.7855 だが vector 一致は 0.4290。delete 直後（event 29、snapshot は event 20 時点）の crash では削除前の snapshot が復元され、
  16/144 で削除済み `sci_fi` が復活した。rollback も 0。
- no_rollback は rollback 前の 8/11 probe（event 16,25,29,32,40,47,56,62）では一致するが、event 63 の rollback を適用しないため
  それ以降（68,73,80）は truth とずれる（state 0.7273、top-1 0.9318、rollback accuracy 0）。
- no_tombstone は削除前の 2/11 probe（event 16,25）だけ一致（0.1818）し、削除後は **144/144 で削除済み値が復活**。
  予測 top-1 が 0.8409 と比較的高いのは、削除された `sci_fi` が top-1 にならないケースでも確率 mass や下位値としては残るため
  （vector agreement 0.5938）。削除の「部分的な復活」は top-1 だけ見ると見逃す、という教訓も示す。
- recovery time は µs オーダーの JVM 実測値でノイズが大きい（max 値は GC / ファイル I/O の影響を受ける）。特に Windows の一時ファイル読み書きが支配的なため、
  「アルゴリズムの純粋な計算時間」ではなく「参考値」として扱う。

### 7.4 Compaction probe（削除が多いストリームでの snapshot の効果）

単一ユーザー `bayesian_profile`、primary 観測 600 件 + 「noise_i を観測→即 delete_value」を 60 回、最後に snapshot 1 回:

| 指標 | 実測値 |
|---|---:|
| journal events | 721（init + 600 + 60 noise observe + 60 delete） |
| journal bytes | 248,231 |
| snapshot ledger ops | 600（ledger / journal events = 0.8322） |
| snapshot bytes | 103,991 |
| journal 全 replay 時間（10 回平均） | 12,666.03 µs |
| snapshot + tail 復元時間（10 回平均） | 12,382.18 µs |
| speedup | 1.0229× |
| 予測等価 / 削除済み noise 非存在 | true / true |

snapshot は 721 イベントから 600 op へ ledger を圧縮するが、復元時に journal 全体の SHA-256 検証と JSON parse を行うため、
721 イベント規模では速度差は約 1.02 倍にとどまる。snapshot の価値は「削除・上書き・rollback が積み重なった長い履歴でも、
復元時に再生する学習 op 数と tail を有界にできること」であり、短いログでの latency 改善ではない。

### 7.5 8 戦略カバレッジ（同一ストリーム: user 0 のストリーム、crash 6 点）

| strategy | state eq | top-1 agreement | rollback acc | revival | silence applied | journal bytes/event | snapshot bytes mean | recovery mean / p95 (µs) |
|---|---:|---:|---:|---:|---:|---:|---:|---|
| rule_based | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.80 | 5488.13 | 2636.95 / 4122.9 |
| bayesian_profile | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.88 | 5494.13 | 2477.27 / 4430.3 |
| confidence_weighted | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.91 | 5497.13 | 4269.87 / 11002.6 |
| ema | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.71 | 5481.13 | 2801.38 / 4284.0 |
| time_decay | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.80 | 5488.13 | 3215.65 / 4828.5 |
| adwin_bayesian | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.85 | 5492.13 | 3128.30 / 4870.7 |
| contextual_bandit_linucb | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 367.98 | 5502.13 | 2721.58 / 4027.1 |
| discounted_linear_thompson | 1.0000 | 1.0000 | 1.0000 | 0 | 0 | 368.00 | 5504.13 | 3184.52 / 6473.4 |

すべての 8 戦略で full ポリシーが state 完全一致・rollback 正確・削除復活 0・silence 0 を達成。
DLTS は `sample_action` の journal 化により、snapshot 復元後も次のサンプリング arm が一致することを別途テストで確認している
（ベンチマークのストリームでは `sampleAction` は呼んでいない）。

---

## 8. 限界（Limitations）

1. **合成のみ**: 16 simulated users × 80 events、実ユーザーなし。実際の嗜好分布・削除要求・クラッシュ頻度を反映したものではない。
2. **短いストリーム**: 80 events / user は小規模。journal/snapshot の bytes は JSON のオーバーヘッドを含む小ファイル実測であり、
   長時間運用でのスケーリング（数十万イベント）は未評価。journal は自動 compaction しない（snapshot は ledger を圧縮するが journal は追記され続ける）。
3. **Recovery time のばらつき**: JMH ではなく単発 `System.nanoTime()` 計測。ファイル I/O と JIT の影響が大きく、同じコードでも実行間で mean が 2.6–4.0ms 程度変動した。
   したがって recovery time の大小比較は参考値であり、正しさの指標（state/予測/rollback/revival/silence）を主結果とすべき。
4. **snapshot 復元は journal 全体を検証**: 完全性を優先したため `restoreFromSnapshot` は `Journal.open` で全イベントを再検証する。
   そのため短いログでは snapshot の速度メリットが出ない（compaction probe で 1.02×）。大規模ログでは「検証は全件・再生は snapshot+tail」の分離が効く設計だが、
   検証コスト自体は O(N) のまま。
5. **Ablation のモデル化**: `snapshot_only_no_journal` と `no_tombstone_deletion` はベンチマーク内の研究用モデルであり、製品 API ではない。
   `no_tombstone` の bytes/event は概算、state equivalence は予測ベクトル一致で代用している。
6. **単一プロセス・単一スレッド**: 同時書き込み、クラッシュ中の部分書き込み（journal 末尾の torn write は検知できるが自動修復しない）、fsync 保証は範囲外。
7. **delete_event の範囲**: 撤回できるのは observe / sample_action / correction / set_explicit のみ。delete や rollback 自体の撤回は rollback で行う。
8. **DLTS の RNG 再現**: `sample_action` を Engine 経由で呼ぶことが前提。`strategy()` を直接取り出して `sampleAction` を呼ぶと journal に記録されず再現できない。
9. **rollback の計算量**: nested rollback は再帰再計算のため、悪意ある大量 rollback では `MAX_REPLAY_STEPS` に達して例外になる（DoS 耐性は範囲外）。

---

## 9. Android 移植性（Portability）

- **依存関係**: 追加依存なし。JSON codec（`dev.engawa.world.Json` 相当）と `java.nio.file` / `java.security.MessageDigest` のみ。
  Android では `java.nio.file` は API 26+、`MessageDigest("SHA-256")` は標準。JSON は既存の org.json か lab の `Json` 移植で置換可能。
- **保存先**: `context.getFilesDir()/adaptation/<name>.journal.jsonl` と `<name>.snapshot.json`。アプリ専用領域に閉じ、外部ストレージやネットワーク送信は不要。
- **Android 統合の推奨**:
  1. `Engine` を既存 `PersonalAdaptation.Controller` の代替ラッパーとして使い、`observe` を既存シグナル経路から呼ぶ。既存 `Strategy` 実装はそのまま。
  2. 起動時は `Engine.restore(dir, name)`。破損時は `CorruptJournalException` / `CorruptSnapshotException` を捕捉してユーザーに通知し、
     安全側（新規 `Engine.create` ではなく、まずバックアップ退避と再構築の選択肢を UI に出す）。
  3. snapshot は「削除・訂正・rollback 後」および一定イベント数ごとにバックグラウンドで `writeSnapshot`（atomic temp→rename）。
  4. ユーザー UI: 「学習内容を検査（inspect）」「値/ドメイン/イベント削除」「訂正」「一時停止」「全消去」「rollback」を明示操作として提供。
     削除・消去は tombstone と journal で復活しないことを保証。
  5. `erase_all` は学習状態を消すが journal には履歴が残る（監査目的）。「完全消去（監査ログも消す）」が必要なら journal ファイル自体の削除ポリシーを別途定義する
     （研究用ラボでは監査保持を優先）。
  6. 性能: 復元は journal 全体検証 O(N) + ledger 再構築 O(M)。イベント数が増えるため、起動時復元はバックグラウンドスレッド + snapshot 併用を推奨。
     bandit の `sampleAction` は必ず `Engine.sampleAction` 経由で呼ぶ（RNG 同期のため）。
- **プライバシー**: 保存するのは Signal（ドメイン・値・型・信頼度・報酬・文脈・時刻）と明示設定のみ。Android 実装では既存方針どおり
  ユーザープロフィールと AI 人格を分離し、`user_profile` を AI 人格側に書かないこと。

---

## 10. 再現コマンド（PowerShell, research root から）

```powershell
$root = "C:\Users\junca\OneDrive\文档\Default Project\Engawa-cognitive-intelligence-lab\research\cognitive-intelligence-lab"
$deps = "$env:LOCALAPPDATA\Temp\opencode\episodic\deps"
$cp = "$deps\sqlite-jdbc-3.46.1.3.jar;$deps\slf4j-api-2.0.16.jar;$deps\slf4j-nop-2.0.16.jar"
$classes = "$env:LOCALAPPDATA\Temp\opencode\subagent-b-all"
$files = Get-ChildItem "$root\java\src","$root\java\bench","$root\java\test" -Recurse -Filter *.java | % FullName
javac -encoding UTF-8 -cp $cp -d $classes $files
Set-Location $root
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.adapt.ReversibleAdaptationTest
# -> == REVERSIBLE ADAPTATION TESTS passed=62 failed=0 ==
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.adapt.AdaptationTest
# -> == ADAPTATION TESTS passed=96 failed=0 ==  （既存テスト・未変更）
java -Dfile.encoding=UTF-8 -cp "$classes;$cp" dev.engawa.cognitive.adapt.ReversibleAdaptationBenchmark
# -> results/reversible/reversible_adaptation_eval.json を再生成
```

最小構成（自分のファイルのみ）: `java/src/dev/engawa/world/Json.java`、`java/src/dev/engawa/cognitive/adapt/PersonalAdaptation.java`、
`java/src/dev/engawa/cognitive/adapt/EventSourcedAdaptation.java`、`java/test/dev/engawa/cognitive/adapt/ReversibleAdaptationTest.java`、
`java/bench/dev/engawa/cognitive/adapt/ReversibleAdaptationBenchmark.java`。

---

## 11. 成果物一覧

| パス | 内容 |
|---|---|
| `java/src/dev/engawa/cognitive/adapt/EventSourcedAdaptation.java` | journal / ledger / Core / Engine / Snapshot / 検証 |
| `java/test/dev/engawa/cognitive/adapt/ReversibleAdaptationTest.java` | 62 checks（8 戦略の再起動・snapshot、削除・rollback・破損検知・DLTS 再現など） |
| `java/bench/dev/engawa/cognitive/adapt/ReversibleAdaptationBenchmark.java` | 16 users × 80 events、5 ポリシー比較、compaction probe、8 戦略カバレッジ |
| `results/reversible/reversible_adaptation_eval.json` | ベンチマーク実測値（synthetic=true、timings 含む） |
| `REVERSIBLE_ADAPTATION_REPORT.md` | 本レポート |

既存ファイル（`PersonalAdaptation.java`、`Main`/Android アプリ、他レポート）は一切変更していない。git add / commit も行っていない。
