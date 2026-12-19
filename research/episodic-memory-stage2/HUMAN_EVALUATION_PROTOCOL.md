# Human Evaluation Protocol vs Machine Evaluation

Stage 2 reports **machine evaluation only**. No human-subject evaluation was conducted in this stage (no
participant recruitment, no IRB, no human ratings). This document separates what the automatic metrics establish
from what would require human evaluation, and specifies a protocol if the team wants to validate beyond retrieval.

## 1. What machine evaluation measures (and does not)

| Machine metric (Stage 2) | What it establishes | What it does NOT establish |
|---|---|---|
| Evidence hit@10 / session hit@10 | Whether the annotated evidence record/session is retrieved in top-10 | Whether a downstream answer generator would answer correctly or naturally |
| Neighbour hit@10 (±2 turns, diagnostic) | Whether the answer-bearing turn adjacent to an annotated caption/evidence turn was retrieved | Whether the evidence is logically sufficient for the question |
| Abstention recall (unanswerable) / over-abstention (answerable) | Whether the grounding verifier abstains on the curated/adversarial unanswerable sets and answers on answerable sets | Whether users perceive abstentions as helpful vs annoying, or agree with the "unanswerable" label |
| Multi-session all-gold-sessions@10 / coverage | Whether all gold sessions for aggregation questions appear in top-10 | Whether the user's question was interpreted correctly in context |
| Grounding reason counts | Which verifier rule fired | Whether the rule's judgement matches human reasoning on paraphrases |
| Latency / DB size / RAM | Desktop JVM behaviour of this implementation | Android device performance, battery, thermal, UX latency |

Known machine-eval limitations (see `FAILURE_ANALYSIS.md`): LoCoMo evidence annotations are noisy/adjacent;
LongMemEval and LoCoMo are English-only and differ in style from companion-app conversations; the constructed
suite is synthetic and saturated (100% dev before test), so its absolute numbers overstate real-world performance.

## 2. Human evaluation protocol (proposed; NOT executed)

### 2.1 Research questions for humans
- **H1 (evidence sufficiency):** For answerable queries, do humans judge the retrieved evidence sufficient to answer
  (fully / partially / not at all)?
- **H2 (abstention appropriateness):** For queries the engine abstains on, do humans agree the memory lacks the
  information (appropriate abstention vs over-abstention)?
- **H3 (grounding errors):** On samples where the engine is grounded/abstains, what is the human-annotated error
  taxonomy (wrong evidence, right evidence but insufficient, right evidence with wrong subject, ambiguity, ...)?
- **H4 (preference):** Blind pairwise comparison of Stage 2 vs baseline (B0 or Stage 1 config) outputs for top-10
  evidence lists: which is more helpful for answering the user's question, and why?

### 2.2 Sampling design
- Strata: (a) constructed dev/test EN+JA (known labels, for calibration of raters), (b) LoCoMo held-out 8
  conversations (English conversations, multiple sessions), (c) LongMemEval oracle and a random 100-question subset
  of S-cleaned, (d) Japanese conversations (Aozora-derived or internally recorded synthetic role-play only; no
  private user data without consent).
- Per stratum, sample answerable and unanswerable/adversarial queries separately; include all failure cases from
  the top-10 retrieval results plus a random sample of successes (case-control design) so failure modes are covered.
- Blind condition labels; randomize order; use two independent raters per item with a third adjudicator for
  disagreements.

### 2.3 Rating form (per query)
1. Is the question answerable from the retrieved memory alone? (Yes / No / Unsure)
2. If yes, rate evidence sufficiency: 3 = sufficient, 1 = partially useful, 0 = irrelevant/wrong.
3. If the engine abstained: was abstention appropriate? (Yes / No, evidence exists / Unsure)
4. Error tags (multi-select): wrong entity/subject, wrong session, adjacent-turn only, temporal error, numeric/counter
   error, negation/correction missed, stale/superseded fact used, ambiguity unresolved, language/orthography issue,
   other (free text).
5. Optional free-text note; no PII capture; do not copy raw LoCoMo text into public reports beyond short quotes
   allowed by CC-BY-NC-4.0.

### 2.4 Metrics and analysis
- Agreement: Cohen's κ (two raters) per stratum; report with confidence intervals.
- Human evidence sufficiency rate (≥2) vs machine evidence hit@10; appropriate abstention rate vs machine
  abstention; disagreement matrix to identify systematic gaps (e.g., annotation-adjacent evidence).
- Pairwise preference: win/tie/loss rates with bootstrap CIs.
- Stratify by language (EN/JA), category (single-session, multi-session, temporal, knowledge update, preference,
  adversarial/unanswerable) and by engine decision (grounded vs abstained).

### 2.5 Ethics and privacy
- No personal data, no sealed data, no recordings without consent; synthetic or public datasets only unless a
  separate consented study is approved.
- Raters compensated at local norms; no rater sees credentials or unrelated app data.
- LoCoMo (CC-BY-NC-4.0) and LongMemEval (MIT) license terms apply to shared samples; raw data is not redistributed.

## 3. Distinguishing machine vs human claims in reports

- All tables in `BENCHMARK_RESULTS.md` and `results/RESULTS_TABLES.md` are **machine evaluation** on the listed
  datasets/splits.
- Target attainment (constructed suite) is a machine-eval statement; public benchmark gaps are disclosed separately.
- No statement in Stage 2 reports claims human-rated quality; the protocol above is future work. The final
  adoption recommendation is therefore conditional on on-device testing and (optionally) the human evaluation above.
