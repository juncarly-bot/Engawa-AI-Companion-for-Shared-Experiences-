# Engawa 自律人格・共同体験エンジン — 外部技術調査・採用台帳

- **調査実施日**: 2026-12-15
- **対象リポジトリ数**: 5 件（すべて GitHub API / raw 取得または浅いクローンにより、**ファイル単位のライセンス・ヘッダ・NOTICE・ネストされた LICENSE** まで検証済み）
- **基本方針（クリーンルーム設計抽出）**: アプリ全体の移植やソースコードの丸ごとコピーは一切行わず、ライセンス条件が明確なアルゴリズム・状態遷移契約・プロンプト構造・評価プロトコルのみを設計参照として Python で独自実装する。コピーレフト／非商用専用（例：`CC BY-NC-SA 4.0`）や出所不明のファイル・素材は**一切取り込まない**。
- **既存 Engawa の OSS 慣行との整合**: `engawa/app/src/main/assets/notices/Memory-algorithms-SOURCES.txt` および `AIRI-MIT.txt` と同様に、リポジトリ URL・検証コミット SHA・ライセンス・出典ファイル・採用理由・変更内容を明記し、[`../THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) にライセンス表示を保持する。

---

## 1. 調査対象リポジトリ一覧（検証時点の HEAD コミット）

| # | リポジトリ | 検証ブランチ / コミット SHA | コミット日時 (UTC) | ルートライセンス | ファイル単位ライセンス監査の特記事項 | 総合判定 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `olise366oi/kairos-agent` | `main` / `9cbf47b86e1b2fbf5b2f984d94ee70e86e8310ed` | 2026-10-14T12:25:19Z | **MIT** | **【要注意・ネスト例外検出】** `backend/drivesoid/LICENSE` が **CC BY-NC-SA 4.0**（v2.1.0 以降、`Copyright (c) 2026 A1batr055`）。`backend/drivesoid/` 配下は**完全除外**。`backend/companion_awakening/`・`backend/api_usage.py`・`docs/` はルート MIT のみ。 | 部分採用（`drivesoid/` 除外） |
| 2 | `Project-N-E-K-O/N.E.K.O` | `main` / `c16203a3b1254c0d6787f6770cf91dc101e17a95` | 2026-12-15T05:59:29Z | **Apache-2.0** | `NOTICE` あり（`static/libs/`, `services/knowledge/data/LICENSE-*.txt`, `nekopower/runtime/loop/` 等に第三者帰属）。調査対象ファイル群はすべて `Copyright 2025-2026 Project N.E.K.O. Team` / Apache-2.0 配下であることを確認。 | 部分採用 |
| 3 | `moeru-ai/airi` | `main` / `1dc6837763e784f5a2071eef6a52766c3da33ca0` | 2026-12-15T09:17:44Z | **MIT** | `Copyright (c) 2024-PRESENT Neko Ayaka`。`engines/stage-tamagotchi-godot/addons/*` や `packages/stage-ui-spine/LICENSE.md` 等に個別の第三者ライセンスあり（未使用）。`integrations/minecraft/.../temporal-detector.ts`、`integrations/telegram-bot/.../attention-handler.ts`、`packages/core-agent/src/agents/spark-notify/*` はルート MIT 配下。 | 部分採用 |
| 4 | `joonspk-research/generative_agents` | `main` / `fe05a71d3e4ed7d10bf68aa4eda6dd995ec070f4` | 2023-08-11T07:07:21Z | **Apache-2.0** | `Copyright 2023 Joon Sung Park`。`reverie/backend_server/persona/cognitive_modules/{retrieve,reflect}.py` はルート Apache-2.0 配下（ファイル先頭著者明記、別ライセンス上書きなし）。 | 部分採用 |
| 5 | `RuixiangZhao/OmniPro` | `main` / `7c72e8117f180bf9a22320c1dc2c005bbe4c4a0f` | 2026-07-27T06:24:15Z | **MIT** | `Copyright (c) 2026 OmniProact-Bench Authors`。`third_party/` は別ライセンスの外部モデル参照用（未使用）。論文 `arXiv:2605.18577`。`evaluators/online_evaluator.py`・`metrics/online/scorer.py`・`metrics/probe/aggregator.py` はルート MIT 配下。 | 部分採用（評価・因果ループ） |

---

## 2. ファイル単位のライセンス確認・採用／除外台帳

### 2.1 採用項目（すべてクリーンルーム再設計・Python 独自実装）

| ID | 出典リポジトリ / ファイルパス | コミット SHA (短縮) | ファイル単位ライセンス確認結果 | 抽出したアルゴリズム・構造 | 適用先モジュール | 採用理由 | Engawa 向け変更内容 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| K-1 | `kairos-agent` / `backend/companion_awakening/heartbeat.py` | `9cbf47b8` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | **`think_threshold` と `speak_threshold` の二段階分離**、`private-experience` 未発話思考ログ、送信前のユーザー復帰チェック、夜間静黙ショートサーキット | M2 `thought.py` / M8 `conversation.py` | 思考と発話を分離し、無用な API 呼び出しと割り込みを抑えつつ「考えていたが今は黙った」内面履歴を残せるため。 | 60秒チャット用 `is_conversation_active(15m)` ではなく、共同体験中の会話勢い・発話衝突・画面状況に適合させ、未発話思考を M7 話題バッファへ退避可能に拡張。 |
| K-2 | `kairos-agent` / `backend/companion_awakening/engine.py` | `9cbf47b8` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | 8 軸の候補思考スコア（`urge`, `memory_relevance`, `novelty`, `timing`, `information_gap`, `expected_impact`, `urgency`, `coherence`）、疲労による減衰、発話後の**圧力部分解放**（0 リセットではなく乗算減衰）、指数型次回起床間隔 `exp(-k * strength)` | M2 `thought.py` / M3 `emotion.py` | ランダムカウンタに頼らない決定論的な欲求圧と、発話直後に感情が急に 0 にならない自然な余韻を実装できるため。 | 英語空白分割 Jaccard を日本語文字バイグラム + キーワード重複に変更。`drivesoid/` には依存せず、Engawa の共同体験向け 6 軸（好奇心・共感/親和・表現欲・内省欲・静穏欲・疲労）を独自定義。 |
| K-3 | `kairos-agent` / `backend/api_usage.py`, `docs/DESIGN_DECISIONS.md` | `9cbf47b8` | MIT（ルート `LICENSE` 適用） | 同族モデル（DeepSeek）でのシステムプロンプト共通化・思考スイッチ (`thinking`) 統一・決定論的トークン/コスト記録 | `llm/client.py` / `llm/pricing.py` | 2026 年時点の DeepSeek API（`deepseek-flash` / `deepseek-v4-pro`）のピーク/オフピーク単価とプレフィックスキャッシュ割引を正確に計測・比較するため。 | 複数ベンダーフォールバックは省き、Colab Secrets 管理・SQLite コンテンツアドレスキャッシュ・USD ハード上限・`external_transmission_allowed` プライバシーゲートを追加。 |
| N-1 | `N.E.K.O` / `docs` & `.agent/skills/proactive-chat/references/gate-chain.md`, `main_logic/proactive_chat/decisions.py` | `c16203a3` | Apache-2.0（`decisions.py` 先頭 Apache-2.0 ヘッダ確認済み、他リポ移植対象外） | **明示的 `reason_code` 付き多段ゲートチェーン**（プライバシー fail-closed `PASS_PRIVACY` → ビジー/会話中 → ソース空 → Phase 1/2 分離 → 出力ガード → コミット前帰属検査 `DELIVERY_PREEMPTED`） | M1 `perception.py` / M8 `conversation.py` / M9 `action_select.py` | 「なぜ沈黙したか／なぜ発話したか」を監査・アブレーション可能にし、保護画面や直前ユーザー介入での誤発話を防ぐため。 | WebSocket/TTS 非同期ロックではなく単一因果ティックに適合させ、3 要素の帰属検査（`speech_id`, `round_id`, `last_user_engagement_ts`）を遅延/競合シミュレーションへ簡潔に表現。 |
| N-2 | `N.E.K.O` / `.agent/skills/proactive-chat/references/anti-repeat.md` | `c16203a3` | Apache-2.0（ルート `LICENSE`・`NOTICE` 適用） | **前景窓 TTL 付き BM25 重複抑制（`FG_TTL`）**、未応答長窗チェック、ユーザー禁令（`PASS_USER_DIRECTIVE`）をログ出力前の最優先段に置く順序 | M7 `topic_buffer.py` / M9 `action_select.py` | **アイドルデッドロック**（棄却された草稿が前景窓を進めず、以後ずっと `PASS_DUPLICATE` で黙り続ける構造的バグ）を防ぐため。 | 日本語 CJK バイグラム BM25 として独自実装。禁令語に一致したドラフトはキャッシュ／重複コーパスにも一切書き込まない。 |
| N-3 | `N.E.K.O` / `docs/design/deep-topic-hooks.md`, `main_logic/topic/delivery.py` | `c16203a3` | Apache-2.0（ルート `LICENSE`・`NOTICE` 適用） | **話題フック契約**（`hook` は強制送信命令ではなく「後で続ける価値がある信号」、`is_ready` ≠ 今割り込んでよい、`defer` / `ack` 意味論、実際に提示した ID のみ既出記録、保護ソース除外） | M7 `topic_buffer.py` / `persona.py` | 「思い浮かんだが今は台詞中なので後で自然に出す」挙動を安全に実現し、アンケート調の「最近の興味によると…」を防ぐため。 | 外部 Web 検索や小モデル前処理パイプラインは入れず、Engawa 内の観察・記憶・意見・関心から生成した候補の TTL・文脈共鳴再浮上・セッション跨ぎ失効に特化。 |
| N-4 | `N.E.K.O` / `main_logic/activity/master_emotion.py`, `.agent/skills/proactive-chat/references/focus.md` | `c16203a3` | Apache-2.0（`master_emotion.py` 先頭 Apache-2.0 ヘッダ確認済み） | ユーザー側の瞬間 VA 読取（`valence`, `arousal`, `confidence`, `complexity`）とキャラクター自身の外向き感情の厳格分離、1 ターン遅延による決定論性、欠損時は `None`（0 に黙って丸めない） | M3 `emotion.py` | ユーザー自身の感情と東北イタコの気分が混線して同調過多になるのを防ぎ、ユーザー苦痛・高集中時の割り込みを抑えるため。 | 既存 `MiruEmotionDynamics`（キャラクター VA 慣性・減衰）と併存させ、ユーザー VA は M1/M9 の割り込み抑制と M3 の共感入力のみに使用。 |
| A-1 | `airi` / `integrations/minecraft/src/cognitive/perception/rules/temporal-detector.ts` | `1dc68377` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | 純粋関数 `(state, input) -> (should_fire, new_state)` の**スライディング／タンブリング時間窓カウンタ**（既存 `Cognition.Window` と同系統） | M1 `perception.py` | 既存の `Cognition.java`（AIRI `temporal-detector.ts` 由来）との互換性を保ちつつ、バースト検知を副作用なし・再現可能にするため。 | Python のイミュータブル dataclass で再実装し、タンブリング窓（同一窓で最大 1 回発火）を追加して通知連打を防止。 |
| A-2 | `airi` / `integrations/telegram-bot/src/bots/telegram/agent/attention-handler.ts` | `1dc68377` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | 経過分に応じた注意・応答率の減衰と、直接呼びかけ／トリガー語による一時的回復、無視語（ignore words）フィルタ | M1 `perception.py` / M8 `conversation.py` | 会話直後は応答しやすく、静かな時間が続くと自然に落ち着く勢い減衰をシンプルに表現できるため。 | 確率的 `Math.random() < rate` は廃止し、Optuna 再現性と因果テストのため完全決定論的なスコア式に置換。 |
| A-3 | `airi` / `packages/core-agent/src/agents/spark-notify/schema.ts` | `1dc68377` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | 割り込み種別の 3 値明示（`interrupt: "force" | "soft" | "false"`）、優先度 (`critical | high | normal | low`)、意図 (`plan | proposal | action | pause | resume | context`)、OpenAI 互換 JSON スキーマ契約 | `types.py` / M9 `action_select.py` / `persona.py` | 発話・吹き出しのみ・身体動作のみ・保留・沈黙を単一スキーマで厳密に区別するため。 | Zod/TypeScript ではなく Python dataclass + JSON バリデータとして実装し、Engawa の `Prompts.SCHEMA` と互換な拡張フィールドを定義。 |
| G-1 | `generative_agents` / `reverie/backend_server/persona/cognitive_modules/retrieve.py` | `fe05a71d` | Apache-2.0（ルート `LICENSE` 適用、著者 Joon Sung Park） | `recency`（指数減衰）・`importance`（poignancy）・`relevance` の min-max 正規化＋重み付き合算検索 | M10 `memory.py` | 既存 `MemoryRank.java` の離散ステップ（1日/7日/30日）を滑らかにし、長期記憶検索の重みを Optuna で探索・感度分析可能にするため。 | 外部埋め込み API の代わりに日本語 CJK バイグラム + エンティティ一致（+ 任意で事前計算埋め込み）を用い、単一ノード時の min-max ゼロ割を安全に処理。既存 `MemoryRank` の「推測ペナルティ」と「未視聴ネタバレ防止（`story_pos <= viewing_cap`）」を統合。 |
| G-2 | `generative_agents` / `reverie/backend_server/persona/cognitive_modules/reflect.py` | `fe05a71d` | Apache-2.0（ルート `LICENSE` 適用、著者 Joon Sung Park） | **累積重要度トリガ型内省（`importance_trigger_curr <= 0`）**、焦点抽出 → 関連記憶検索 → **根拠ノード ID (`evidence`) 付き高次洞察**の生成 | M10 `memory.py` / M4 `opinion.py` | 毎ターン高価な内省を走らせず、重要な共同体験が溜まった時だけ根拠付きで振り返り・意見見直しを行えるため。 | 既存 `Predictions.java` の思想に合わせ、根拠ノードが存在しない洞察は棄却。内省結果を M4 意見モジュールと M5 関心モジュールへの入力として接続。 |
| O-1 | `OmniPro` / `evaluators/online_evaluator.py` | `7c72e811` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | **真のオンライン因果ループ**（`begin → observe(frame_t, t_sec, past_history_only, audio_t) → end`）、強制プローブなしの自律発火判定、連続断片マージ | `simulator.py` | 未来の字幕・映像・会話をモデルに一切見せない厳密な因果評価プロトコルを確立するため。 | `decord`/`ffmpeg` 必須依存を外し、フレームメタデータ/合成 PNG・字幕・音響イベント・ユーザー発話を統合した `CausalStreamView`（未来インデックス参照時に例外送出）として実装。 |
| O-2 | `OmniPro` / `metrics/online/scorer.py`, `metrics/probe/aggregator.py` | `7c72e811` | MIT（ルート `LICENSE` 適用、独自制限ヘッダなし） | **グローバル最小 `|Δt|` による貪欲 1 対 1 時間マッチング**（許容窓 `±tolerance`）、**タイミング指標と内容指標の分離報告**（単一数値へ潰さない原則）、事前/事後ペア評価（pre/post paired probe） | `metrics.py` | 発話回数を増やして Recall だけ稼ぐ報酬ハッキングを防ぎ、重要場面の見逃し率と不要発言率を公平に測るため。 | Engawa 向けに「事前/事後ペア」を **意見独立性・根拠変化後の柔軟性プローブ** と **記憶 QA プローブ** に拡張し、非対称許容窓（未来の出来事への事前発火を `TP` にしない `0 <= t_emit - t_gt <= tolerance`）に変更。 |

### 2.2 調査済み・不採用／除外項目（コンプライアンス・スコープ管理）

| 出典リポジトリ / パス | コミット SHA (短縮) | ライセンス確認結果 | 判定 | 除外理由 |
| --- | --- | --- | --- | --- |
| `kairos-agent` / `backend/drivesoid/**` | `9cbf47b8` | **CC BY-NC-SA 4.0**（v2.1.0 以降、`Copyright (c) 2026 A1batr055`） | **厳格除外** | ルート MIT ではなく ShareAlike・非商用専用の CC ライセンス。ソースコードのライセンス汚染（MIT/Apache-2.0 との非互換）を防ぐため、コード閲覧・流用・パラメータ移植とも一切行わない。 |
| `kairos-agent` / `wecom/**`, `backend/home/**`, `backend/rag/*_kb.py` | `9cbf47b8` | MIT（ルート適用、一部ドメイン知識データ含む） | 除外 | 特定チャット基盤（企業微信）および特定キャラクター固有の生活/趣味 KB であり、Engawa の共同体験エンジンと無関係。 |
| `N.E.K.O` / `static/libs/**`, `services/knowledge/data/**`, `nekopower/**` | `c16203a3` | 複数の第三者ライセンス（`NOTICE`・`THIRD_PARTY_NOTICES.md` 参照） | 除外 | Live2D/MMD 描画・外部コーパス・エージェントシェル実行基盤であり、Engawa には不要かつ個別ライセンス管理対象。 |
| `N.E.K.O` / `config/prompts/prompts_proactive.py`（約 399 KB 原文） | `c16203a3` | Apache-2.0 | 文面不採用 | 他キャラクター世界観向けの大規模プロンプト。文面は一切流用せず、東北イタコ（`CharacterProfile.ITAKO`）と既存 `Prompts.java` を基に独自設計。 |
| `airi` / `engines/**`, `packages/stage-ui-spine/**`, `packages/stage-ui-live2d/**`, `apps/**` | `1dc68377` | MIT + 一部第三者ライセンス（`LICENSE.md` 等） | 除外 | Live2D/VRM/Spine/Godot/Electron のフロントエンド全体であり移植対象外。 |
| `generative_agents` / `reverie/backend_server/persona/memory_structures/spatial_memory.py`, `environment/**` | `fe05a71d` | Apache-2.0 | 除外 | 2D 仮想街（Smallville）の空間タイル座標用であり、スマートフォン上の共同体験（縁側・画面/音声観察）には不要。 |
| `OmniPro` / `third_party/**`, `data/benchmark.json`（外部動画） | `7c72e811` | `third_party/` は各外部モデル固有ライセンス、動画は HuggingFace 別リポ（権利個別確認要） | 除外 | 外部モデルコードや第三者映像の無断再配布を避け、評価指標の設計のみ参照。比較データセットは 100% オリジナル日本語スクリプト＋合成 PNG フレームで構築。 |

---

## 3. Engawa 独自設計部分（外部リポジトリに直接存在しなかった要素）

1. **M4 独立意見形成と不変改訂履歴（`opinion.py`）**: 既存 `Predictions.java`（不変履歴＋`REVISED` リンク＋根拠検証）の思想を拡張し、**同調バイアス（sycophancy）と逆張りバイアス（contrarianism）の双方を防ぐ** `stance ∈ [-1, 1]`・`confidence ∈ [0, 1]`・`persona_prior`・`evidence_delta` 分離モデルを独自設計。ユーザーからの「意見のみ（根拠なし）」の圧力では立場を反転させず、**新しい観測根拠**が閾値を超えた場合のみ履歴を保持して改訂する。
2. **M5 自律的な関心・目的形成（`interest.py`）**: 東北イタコ初期興味（お茶・読書・音楽・科学・歴史・哲学・ゲーム・動画）をシードとしつつ、観察中の未解決疑問（information gap）・再登場回数・セッション跨ぎ継続性から動的に関心強度と自律目標（例：「次の場面で伏線の回収を確認する」「一息ついたら関連テーマを共有する」）を形成・減衰させる。
3. **M9 Engawa 実機 53 動作カタログ連携（`animations.py`）**: 復元済み Muse 素材 159 点の `manifest-light.json`（基本 16 動作）＋ `manifest-expansion.json`（拡張 37 動作）の全 53 動作 ID に直接マッピング（例：意見表明 `debate` / `explain` / `point_up`、懐疑・再考 `skeptical` / `head_tilt` / `realization`、無言の共感 `emotional_silence` / `nod` / `moved` / `curious_lean`）。
