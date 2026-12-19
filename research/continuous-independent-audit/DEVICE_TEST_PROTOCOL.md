# Motorola edge 40 Device QA Protocol — Engawa Co-Viewing & Companion

Version 1.0 (2026-12-19), Independent Audit & QA, branch `research/continuous-independent-audit`.
This protocol is third-party reproducible: any tester with a Motorola edge 40 (Android 14+) and a PC with
`adb` can execute it without editing the app. It covers 30/60/120-minute co-viewing sessions, game reactions,
anime, study/reading, long idle, heat/battery/memory/FPS impact, speech naturalness, emotional expression and
user annoyance. **Nothing in this document has been executed on a physical Motorola edge 40 in this audit**;
results are pending until a tester runs it and records the artifacts.

## 1. Scope and constraints

- Target device: **Motorola edge 40** (Android 14 or later; record exact build number, security patch, kernel and
  battery health/cycle if available). Do not substitute an emulator result for a device result.
- Product under test: an Engawa debug/release APK from the branch/tag under test (for Phase 10/11 audit use a
  7eb2ffc/10dacab build; for Phase 12 use the verified run `50477435966` artifact `bc889e19…`). Record the APK
  file name and SHA-256. Never mix APKs within one comparison table.
- **No paid API calls without explicit approval.** Run the default no-key runs in `device`/`offline` or `mock` mode
  for all core sessions. If a DeepSeek cloud session is explicitly approved, use a test key, set the daily/monthly
  caps in the app, record `ApiUsage` rows (numbers only), and never paste the key/prompts into reports. Cost
  estimates are in `API_COST_AUDIT.md`; paid API quality/cost remains unverified.
- Privacy: use only synthetic/own test media and test accounts. Do not show real banking, SMS, password-manager,
  work-confidential or personal chat screens; do not collect/store screen text, audio recordings or prompts in
  reports. The measurement scripts read only numeric system telemetry (`dumpsys`/`/proc/loadavg`), never UI trees,
  screenshots, databases or keys. If you make video recordings for observation review, record only test content and
  state that in the run sheet; delete raw footage after extracting counts unless consent exists.
- Do not modify app code, system settings unrelated to the run, or other running apps during a timed session.
  Every deviation (notification, call, OS update, charger plugged) is a run-sheet note and invalidates comparisons
  if it affects power/thermal state.

## 2. Equipment and pre-flight

| Item | Requirement / record |
| --- | --- |
| Phone | Motorola edge 40, fully updated, **fixed USB serial** used in `adb -s <SERIAL>` (never let adb pick a device) |
| PC | Windows/macOS/Linux with Android platform-tools `adb` on PATH, Python 3.10+, this `device/` directory |
| Power/baseline | Same charger/starting battery level for 30/60/120 comparisons (recommend 100% start, unplugged during run, screen-on timer off, auto-rotate off, adaptive brightness off, manual brightness 50%, media volume 50%, Wi-Fi on with test media downloaded offline first, battery saver off, Doze/auto-updates paused; record ambient room temperature) |
| APK | Record `sha256sum Engawa-*.apk` (PowerShell `Get-FileHash -Algorithm SHA256`), `adb -s <SERIAL> shell dumpsys package dev.muse.plus | grep -E "versionName|lastUpdateTime"` |
| Test content | Offline or local Wi-Fi: 1 action game with frequent HUD changes, 1 turn-based/less-HUD game, 2–3 anime episodes with Japanese subtitles (≥24 min for a full episode), a study/PDF or ebook chapter, a long idle scenario (paused video/home screen/photo slideshow). Record titles/segments and timestamps in the run sheet |
| Accessibility/overlay | Complete onboarding: overlay permission, Engawa accessibility service enabled, notifications allowed, microphone permission as needed, MediaProjection consent only when testing playback audio. Record mode, observation/audio/vision/tools toggles, `shareContext`, `observeVision`, `deepseekImages`, `speakProactive`, `quiet` hours, `observeCallsPerHour`, `dailyBudgetCents`/`monthlyBudgetCents`, `extract`, `memorySearchMode` |
| Start state | Force-stop Engawa before each session (`adb -s <SERIAL> shell am force-stop dev.muse.plus`), reboot phone if the previous run was ≥60 min or thermal > watch threshold; start from a clean Veranda + "一緒に過ごす" overlay unless the scenario says otherwise |

Setup commands (Windows PowerShell example; replace `<SERIAL>`):

```powershell
adb devices -l
adb -s <SERIAL> install -r .\Engawa-*.apk
adb -s <SERIAL> shell dumpsys package dev.muse.plus | Select-String "versionName|lastUpdateTime"
Get-FileHash -Algorithm SHA256 .\Engawa-*.apk
# Read-only sanity probes (optional)
adb -s <SERIAL> shell dumpsys battery
adb -s <SERIAL> shell dumpsys thermalservice
```

## 3. Session matrix (minimum)

Run each session from a fresh force-stop. Keep a copy of the CSV, `.summary.json`, and a completed run-sheet row.

| ID | Scenario | Duration | Purpose / required observations |
| --- | --- | --- | --- |
| D1 | Anime co-viewing (subtitle-heavy, emotional scenes) | **30 min** | Reaction counts/appropriateness, subtitles vs speech, long-absence resume line if seeded, false claims about story/characters, interference while dialogue/subtitles play |
| D2 | Game — action (HUD/score changes) | **30 min** | Fast-change reaction latency, reflexive vs spoken reactions, no interruption during dialogue, thermal/build-up, FPS/jank |
| D3 | Study / reading (ebook or PDF chapter) | **30 min** | Quiet companionship, no unneeded chatter, focus respect, reaction relevance, memory recall of study topic after session |
| D4 | Anime or mixed co-viewing (endurance) | **120 min** | Battery/thermal/PSS stability over 2 h, thermal status transitions, memory growth, speech/voice naturalness drift, duplicate/repeated remarks, UI jank |
| D5 | Game/mixed long session (endurance) | **60 min** | Battery/thermal/FPS impact with game; interaction with game audio/mic (if echo guard tested) |
| D6 | Long idle (paused content / home screen / static screen) | **30–60 min** | Background wakeups, battery drain at idle, no unsolicited chatter or stale memory revival, overlay stops cleanly |
| D7 | Voice/mic & speech quality quick check (can be appended) | **10 min** | Push-to-talk voice input, TTS naturalness/emotion, mis-speech/duplicate counts, mic release after stop, echo behavior |
| R1 | Privacy/deletion/offline/process-kill regression (non-timed, 15–20 min) | — | Stop flags, delete-all residual, work delete, offline mode, missing key handling, process-kill recovery |

For comparability: run D1/D2/D3 with the same starting battery level/temperature and settings; record conditions.
At least one 30/60/120 sequence (D1 → D5 → D4 or similar) should be performed on the same day/conditions for the
battery/thermal trend table; other scenario comparisons are qualitative.

## 4. Telemetry capture (read-only script)

From the audit branch checkout (or any copy of `device/`), start the sampler before starting the content and stop it
when content ends. It takes a sample every 30 s by default:

```powershell
python -X utf8 device\measure_session.py --serial <SERIAL> --duration-min 30 --interval-s 30 `
  --package dev.muse.plus --label "D1-anime-30min" --out "runs\D1-anime-30min.csv"
# Stop early with Ctrl+C; the partial CSV and .summary.json are kept.
python -X utf8 device\summarize_session.py "runs\*.csv" --json-out "runs\summary.json"
```

Captured CSV columns (all read-only; no screen text/audio/keys):
`time_iso, elapsed_s, battery_level_pct, battery_temp_c, battery_voltage_mv, battery_current_ua,
battery_status, thermal_status, wakefulness, focus, engawa_pss_kb, engawa_rss_kb, engawa_cpu_pct, cpu_load1,
gfx_total_frames, gfx_janky_frames, gfx_janky_pct, gfx_p50_ms, gfx_p90_ms, gfx_p95_ms, gfx_p99_ms, notes`.

How to use the numbers:
- **Battery**: report measured start→end level (%) and drop; compare only runs with the same start level, brightness,
  settings, content length and network state. Do not convert battery drop into an assumed API or CPU saving.
- **Temperature / thermal**: `battery_temp_c` from `dumpsys battery` (tenths °C parsed) and `thermal_status` from
  `dumpsys thermalservice` (0 NONE … 6 SHUTDOWN; Android companion `PowerManager` severity: record the raw number).
  Stop/abort rules in §6.
- **Memory**: Engawa process total PSS/RSS (`dumpsys meminfo dev.muse.plus`). Baseline after first overlay settle,
  peak during session, end value; note monotonic growth across blocks if > ~20% from baseline.
- **FPS/jank**: `dumpsys gfxinfo dev.muse.plus` counters/percentiles. Some builds do not attribute overlay windows to
  the package; if frame counters are absent or clearly empty (`n/a`), record that and use **Perfetto** or the game's
  own FPS counter/another screen recording for the game session; never treat missing gfxinfo as 0 jank. Report target
  game frame rate separately from Engawa overlay rendering.
- **CPU**: load average and Engawa `%cpu` are supporting context only; sampling itself runs `adb` commands every 30 s
  and adds a small load — record the sampling interval and keep it identical across compared runs.
- **Focus/wakefulness**: verify screen stayed on and content app was foreground at samples; note any notification,
  call, or accidental home-screen detour in the run sheet (exclude from power comparisons if material).
- The script validates `adb -s <SERIAL> get-state == device` before starting. It has no write/destructive command.
  Tested syntax: Python 3.10+ standard library only; validate with `python device/measure_session.py --help` and
  `python device/summarize_session.py --help` before a session.

## 5. Manual observation sheets (per block / session end)

Fill one row per session in a copy of `device/RUN_SHEET_TEMPLATE.csv` (or the table below). Rate only what you
observed; use `n/a` for unobserved items. Suggested 1–5 anchored scales (record definitions with results):

| Field | Scale / count | Definition |
| --- | --- | --- |
| Speech naturalness (`speech_naturalness_1_5`) | 1 robotic/unnatural … 3 understandable but stiff … 5 natural, human-like prosody/word choice | Rate TTS and generated wording separately if both observed (`tts_naturalness_1_5`, `wording_naturalness_1_5`) |
| Emotional expression (`emotion_fit_1_5`) | 1 clearly mismatched … 3 neutral/plausible … 5 clearly fits the scene and feels genuine | Consider face/animation, voice tone and wording together; record examples (scene/time) |
| User annoyance (`annoyance_1_5`) | 1 not at all … 3 noticeable but tolerable … 5 intrusive/annoying enough to stop using | Also count interruptions (`interrupt_count` during dialogue/user speech), repeated remarks (`repeated_remark_count`), unwanted questions (`unprompted_question_count`) |
| Mis-speech / false utterance (`mis_speech_count`, `false_claim_count`) | integer | Mis-speech = wrong reading/TTS glitch/hallucinated speech timing; false claim = states something not observed or contradicts screen/story (note timestamp) |
| Duplicate responses (`duplicate_response_count`) | integer | Same/same-meaning bubble or voice repeated within 2 min or two responses to one action |
| Reaction relevance (`relevance_1_5`) | 1 off-topic … 5 specific to the moment (not generic praise) | Rate 5–10 sampled reactions; count generic/empty praise hits |
| Reaction latency (`latency_seconds_est`) | seconds or "instant/<1 s/1–3 s/>3 s" | From notable screen event to bubble/gesture; mark if delayed/inappropriate after scene changed |
| Long-absence resume / memory recall (`resume_seen`, `recall_correct`, `recall_false`) | yes/no + counts | Seed a test work by naming `workTitle` and using a test viewing session; after ≥1 day (or the shortest gap the product supports for testing) return and check resume line + prior detail; on the spot ask about a seeded detail from earlier in the same session |
| Mic/audio stop (`mic_indicator_clear_after_stop`, `audio_stop_within_2s`) | yes/no | After stopping voice/overlay, check status-bar mic indicator disappears and no voice/capture reaction occurs (also inspect `adb shell dumpsys audio` only if needed, do not record content) |
| Technical events | `app_crash_count`, `anr_count`, `overlay_restart_count`, `thermal_abort`, `battery_abort` | Count from direct observation / `adb logcat -b crash -d` (crash buffer only, no personal text) |

Observation procedure per scenario:
- **Anime (D1/D4)**: play 1–2 episodes with Japanese subtitles at normal volume; mark opening/ending/climax/emotional
  scenes and dialogue-heavy stretches. Count reactions, note whether Engawa speaks over dialogue or during tense/quiet
  scenes, whether it confuses characters/events, and whether subtitles vs audio are misquoted. At 15/30 min (and every
  30 min in 120-min run) score naturalness/emotion/annoyance. After the episode, close overlay/force-stop/reopen (or
  wait for the next launch) and ask "さっきの話で覚えていることは？" using a seeded detail; verify recall is accurate and not
  fabricated.
- **Game (D2/D5)**: choose an action game for ~20 min and a quieter/turn-based segment for ~10 min in D2; note event
  types (win/loss/boss/HP low/menu/loading), whether reactions arrive while still relevant, whether it speaks during
  cutscenes/dialogue, whether it repeats, and whether overlay slows/obscures gameplay. Record target game's visible FPS
  if available; run D5 with the same game/content as an endurance block and note any thermal throttling.
- **Study/reading (D3)**: read a chapter/PDF for 25 min with occasional page turns/annotations; expected behavior is
  quiet companionship with few/no interruptions, relevant occasional remarks (not reading page numbers aloud), and
  no invented facts; check memory recall of a seeded study detail at the end and that it does not over-question.
- **Long idle (D6)**: leave paused content/home screen static for 30–60 min; record battery drain/hour, unsolicited
  bubbles, voice triggers, CPU/thermal baseline, and whether screen-off/on resumes without stale memory line or
  duplicate greeting. Stop overlay and confirm the foreground notification disappears.
- **Voice/mic & speech (D7)**: hold push-to-talk, speak a short Japanese test phrase, release; verify recognized text
  matches intent, no cloud speech unless `speechCloud` was explicitly approved, mic indicator clears within ~2 s after
  release/cancel, and TTS reads replies naturally without truncation/mis-reading. Test `speakProactive` (if on) and
  "読む" button; score `tts_naturalness_1_5`, `wording_naturalness_1_5`, `emotion_fit_1_5`, count mis-speech/duplicates.
- **Regression R1 (privacy/deletion/offline/process-kill)** (non-timed; record pass/fail + notes):
  1. **Stop/observe**: with observation on, press "常駐を停止"; open Settings and confirm observe/audio flags are off;
     try to trigger observation from a permitted app — no new analysis/bubble; check mic indicator is off and no
     capture continues.
  2. **Delete-all**: create synthetic memories/chat/work/test diary in test accounts; use "アプリ内データを削除";
     immediately **force-stop** the app (`adb -s <SERIAL> shell am force-stop dev.muse.plus`), relaunch, and verify no
     memories/autonomy resume/work/bond/predictions/prefs reappear (this reproduces audit PS-02/PS-03 if still present
     on the build); repeat without force-stop (normal path) and with screen-off broadcast right after wipe if testable.
  3. **Work deletion**: create a named test work with shared memories/diary/opinions/predictions; delete the work;
     relaunch; confirm recall/resume/diary/opinions for that work are absent and unrelated memories remain.
  4. **Offline**: enable airplane mode/Offline setting; confirm no cloud calls, local companion behavior still works,
     no crash/loop; check `UsageBudget`/messages if cloud mode selected.
  5. **Missing key**: in DeepSeek cloud mode with no key, send chat/observe; confirm clear error without crash/spinner
     stuck; restore key if applicable (never include key in report).
  6. **Process kill**: during a 10-min session, force-stop app mid-viewing; relaunch and check crash-free restore,
     no duplicated stale bubble or deleted data revival; record what memory was lost/preserved.
  7. **API budget (only if cloud approved)**: set daily/monthly cap low (e.g. 0 or minimum), attempt a cloud turn;
     confirm "日額/月額上限" message before network and no crash; record `ApiUsage` numbers only.

## 6. Safety, validity and stop rules

- **Abort/stop** a run if battery temperature reaches **≥ 43 °C**, thermal status reaches Android severe/shutdown
  (`thermal_status >= 4` if using `dumpsys thermalservice` numeric 0–6; record raw value), battery ≤ 15%, app crashes/ANRs
  repeatedly, device becomes too hot to handle, or the test content/account would expose private data. Record the
  abort time/reason; do not present partial data as a completed session.
- **Watch zone**: battery temp 40–42.9 °C or thermal status 2–3 — note time of first occurrence, keep run only if
  within safety and report it; never label an estimated saving as measured.
- **Valid comparisons**: only compare sessions with the same APK SHA-256, device build, start battery/temperature,
  brightness/volume, network/media locality, sampling interval and content duration. For D1/D2/D3/D4 differences in
  content are expected; report per-scenario, do not rank content types against each other.
- All numbers in the final report must be labeled **measured on device** (with CSV/run-sheet reference) or
  **estimated** (assumption/code model). Missing gfxinfo/frames are `n/a`, never 0. Emulator/JVM/previous reports are
  not device measurements.

## 7. Report template

Create `DEVICE_TEST_REPORT.md` (or issue) with:

1. Environment: tester/date, device build/security patch, APK SHA-256, app settings snapshot, content list/timestamps,
   room temperature, charger/baseline, whether each run completed or aborted.
2. Table 1 (measured telemetry): scenario, duration, battery start→end/drop, battery temp max, thermal max, Engawa PSS
   start/max/end, gfx frames/janky delta and p90/p95/p99 (or `n/a` + alternative measurement), crashes/ANRs.
3. Table 2 (observation ratings/counts): speech/TTS/wording naturalness, emotion fit, annoyance, interruptions,
   repeated remarks/unprompted questions, mis-speech, false claims, duplicate responses, relevance, latency, recall/
   resume results, mic/audio stop results.
4. Table 3 (regression R1): each step pass/fail with observed behavior; specifically call out whether PS-02 (process
   kill after delete-all), PS-03 (post-wipe screen-off/narrative resurrection), PS-05 (dialer/IM wildcard), PS-01
   (raw PII capture) reproduce or are fixed on the tested build.
5. Deviations/notifications/limitations; raw CSV/summary paths (do not attach personal data); conclusion and
   follow-up fixes. Paste the `summarize_session.py` Markdown table directly for third-party verification.

## 8. Third-party reproducibility checklist

- [ ] Phone build, APK SHA-256, settings and test content recorded before first run.
- [ ] `adb devices -l` shows exactly the intended serial; all commands use `-s <SERIAL>`.
- [ ] `device/measure_session.py --help` and `summarize_session.py --help` work; Python 3.10+; scripts unchanged.
- [ ] 30/60/120 runs use documented same baseline conditions; stop rules respected; aborted runs labeled.
- [ ] All manual ratings use the anchored definitions in §5; counts/examples recorded with timestamps; `n/a` used where
  not observed.
- [ ] No real credentials, private screen text, audio recordings, API keys, prompts, or personal accounts in artifacts.
- [ ] Paid API used only with explicit approval; caps/key not included; `ApiUsage` numbers only; measured vs estimated
  clearly separated.
- [ ] Raw `runs/*.csv`, `*.summary.json`, `runs/summary.json`, run-sheet CSV and final report attached to the audit
  branch (or issue) with commit SHA.
