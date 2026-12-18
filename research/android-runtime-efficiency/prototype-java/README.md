# Prototype (standalone Java) — JVM proxy microbenchmarks

**Evidence class: `jvm_proxy`** — OpenJDK 17 on a Windows x64 desktop.
These runs validate the candidate policy state machines and give relative cost signals for the
pure-Java logic that the Android porting patches introduce. They are **not** Android/ART,
emulator, battery, thermal or real-device measurements.

## Files

| File | Mirrors | Notes |
|---|---|---|
| `RuntimeBudget.java` | `patches/03_...` `RuntimeBudget` | FULL/LIGHT/MODERATE/SEVERE, immediate escalation, 60 s recovery hysteresis, immediate screen-on recovery |
| `EventCoalescer.java` | `patches/01_...` + `ScreenAccess` 250 ms coalescer | at most one `schedule()` evaluation per 250 ms window |
| `RenderCadence.java` | `patches/02_03_...` `WebpMascot` caps | 38 ms active, 84 ms idle, 160 ms idle-static (FULL); tier tables |
| `AudioBlockPool.java` | `patches/05_...` | 24 x 4000-sample block pool (192 KB), overflow falls back to allocation |
| `OcrReuseGate.java` | `patches/03_...` + `ScreenAccess` | 4-streak / 60 s staleness bounds, reset on visual change |
| `VadSilenceGate.java` | `patches/05_...` | 2-block -54 dBFS silence bypass, immediate re-enable on loud block |
| `EngineRetention.java` | `patches/05_...` `PlaybackService` | 300 s TTL engine retention across pauses |
| `PermitCheck.java` | `Rules.permittedPackage` baseline vs memoized | quantifies the per-accessibility-event regex/HashSet cost |
| `PrototypeBench.java` | — | prints `JVM_PROXY ...` lines |

## Reproduce

```powershell
$out = Join-Path $env:TEMP 'engawa-proto-build'
New-Item -ItemType Directory -Force $out | Out-Null
javac -encoding UTF-8 -d $out prototype-java/src/dev/muse/research/runtime/*.java
java -cp $out dev.muse.research.runtime.PrototypeBench
```

Recorded output: `../results/jvm_proxy_bench.txt`.

## Summary of the recorded run (proxy only)

| Case | Result |
|---|---|
| RuntimeBudget | 10,000,000 steps, 19.0 ns/step (JVM proxy); trace `FULL,LIGHT,MODERATE,SEVERE,SEVERE,SEVERE,FULL` confirms escalation and 60 s hold |
| EventCoalescer | 1,728,000 events (8 h at 60/s): 1,728,000 → 115,201 evaluations (-93.33 %), 11.7 ns/event |
| RenderCadence (8 h, state change every 3 s) | 407,157 → 351,157 draws (-13.75 %) |
| RenderCadence (10 min pure idle) | 8,333 → 3,807 draws (-54.32 %); thermal idle-static intervals `0:160 1:250 2:333 3:500 ms` |
| AudioBlockPool | 4,000,000 acquire/release cycles, 7.45 ns/op, 0 overflow; vs `new short[4000]` 112.91 ns/op in the same proxy (8 h capture blocks = 115,200 blocks = 921,600,000 bytes) |
| OcrReuseGate | 2,000,000 decisions, 80 % skip on 1-in-5-change stream, 5.98 ns/decision |
| VadSilenceGate | 4,000,000 blocks, 80 % bypass in a 90 % digital-silence stream (after the 2-block warm-up + loud blocks), 5.27 ns/block |
| EngineRetention | 19 sessions, 9 short / 9 long pauses: baseline 19 loads → 10 loads, 9 reuses, 9 unloads |
| PermitCheck | 1,000,000 calls: baseline 13,371 ns/call, regex-cache 5,279 ns/call, memoized 50 ns/call (~266x) |

JVM proxy timings vary run to run (desktop JIT/GC); ratios and state traces are the useful output, not absolute ns.
