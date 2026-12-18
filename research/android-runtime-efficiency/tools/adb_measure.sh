# ADB measurement script for Engawa Android Runtime Efficiency & Reliability
# Usage (Git Bash / WSL / Linux/macOS with adb):
#   bash adb_measure.sh <duration_seconds> [interval_seconds] [tag]
# Example (30 min, sample every 30 s):
#   bash adb_measure.sh 1800 30 edge40_30min_baseline
#
# READ-ONLY on the device (dumpsys/getprop only; no install, no force-stop, no settings change).
# It records raw device outputs and a summary CSV. Device/ART measurements are only valid when the
# output says device=<Motorola edge 40> and sdk>=34; an emulator result is NOT a real-device result.
set -u
DURATION="${1:-1800}"
INTERVAL="${2:-30}"
TAG="${3:-run}"
PKG="${ENGAWA_PKG:-dev.muse.plus}"
OUTDIR="${ENGAWA_ADB_OUT:-$PWD/engawa_adb_$TAG}"
ADB="${ADB:-adb}"
SERIAL="${ANDROID_SERIAL:-}"

if [ -n "$SERIAL" ]; then ADB="$ADB -s $SERIAL"; fi
if ! $ADB get-state >/dev/null 2>&1; then
  echo "No adb device connected. Connect Motorola edge 40 (USB debugging) or set ANDROID_SERIAL." >&2
  exit 1
fi

mkdir -p "$OUTDIR/raw"
CSV="$OUTDIR/summary.csv"
echo "elapsed_s,timestamp,pss_kb,java_heap_kb,native_heap_kb,graphics_kb,battery_level,voltage_mv,temp_c,thermal_status,interactive,foreground_pkg" > "$CSV"

echo "== Engawa ADB measurement ==" | tee "$OUTDIR/meta.txt"
date -Iseconds | tee -a "$OUTDIR/meta.txt"
{
  echo "tag=$TAG duration_s=$DURATION interval_s=$INTERVAL pkg=$PKG"
  echo "model=$($ADB shell getprop ro.product.model | tr -d '\r')"
  echo "device=$($ADB shell getprop ro.product.device | tr -d '\r')"
  echo "sdk=$($ADB shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "release=$($ADB shell getprop ro.build.version.release | tr -d '\r')"
  echo "build=$($ADB shell getprop ro.build.display.id | tr -d '\r')"
  echo "wm_size=$($ADB shell wm size | tr -d '\r')"
  echo "wm_density=$($ADB shell wm density | tr -d '\r')"
  echo "charge_counter_uah=$($ADB shell dumpsys battery | tr -d '\r' | grep -i 'charge counter' || true)"
  echo "battery_cycle=$($ADB shell dumpsys battery | tr -d '\r' | grep -i 'Cycle' || true)"
} >> "$OUTDIR/meta.txt"
cat "$OUTDIR/meta.txt"

# Verify the app process exists once before sampling.
if ! $ADB shell pidof "$PKG" >/dev/null 2>&1; then
  echo "WARNING: $PKG is not running on the device; screenshots of meminfo will show no process." | tee -a "$OUTDIR/meta.txt"
fi

START=$(date +%s)
END=$((START + DURATION))
SAMPLE=0
while :; do
  NOW=$(date +%s)
  ELAPSED=$((NOW - START))
  if [ "$ELAPSED" -gt "$DURATION" ]; then break; fi
  SAMPLE=$((SAMPLE + 1))
  RAWF="$OUTDIR/raw/sample_$(printf '%05d' $SAMPLE)_${ELAPSED}s.txt"
  {
    echo "### elapsed=$ELAPSED"
    echo "### meminfo"
    $ADB shell dumpsys meminfo "$PKG" 2>/dev/null | tr -d '\r'
    echo "### cpuinfo"
    $ADB shell dumpsys cpuinfo 2>/dev/null | tr -d '\r' | grep -E "Load:|$PKG|TOTAL" | head -n 12
    echo "### battery"
    $ADB shell dumpsys battery 2>/dev/null | tr -d '\r'
    echo "### power"
    $ADB shell dumpsys power 2>/dev/null | tr -d '\r' | grep -E "mInteractive|mWakefulness|mHoldingDisplay|mScreenOn|mStayOn|mProximityPositive|mPowerSave|Thermal" | head -n 20
    echo "### thermalservice"
    $ADB shell dumpsys thermalservice 2>/dev/null | tr -d '\r' | head -n 60
    echo "### activity_top"
    $ADB shell dumpsys activity activities 2>/dev/null | tr -d '\r' | grep -E "mResumedActivity|topResumedActivity|ResumedActivity" | head -n 5
    echo "### procstats_short"
    $ADB shell dumpsys procstats --hours 0.02 2>/dev/null | tr -d '\r' | grep -A 3 -E "$PKG" | head -n 12
  } > "$RAWF"

  # Parse a compact row (Android dumpsys formats; tolerant of missing fields).
  PSS=$(grep -E "TOTAL PSS:|TOTAL:" "$RAWF" | head -n 1 | awk '{for(i=1;i<=NF;i++) if($i=="TOTAL") {print $(i+2); exit} else if($i=="TOTAL" && 0){}}' )
  # Robust parse: /proc-like line "TOTAL PSS:   123456  TOTAL RSS: ..." (Android 12+ meminfo)
  PSS=$(grep -m1 "TOTAL PSS:" "$RAWF" | sed -E 's/.*TOTAL PSS:[[:space:]]*([0-9]+).*/\1/')
  JAVA=$(grep -m1 -E "Java Heap:" "$RAWF" | sed -E 's/.*Java Heap:[[:space:]]*([0-9]+).*/\1/')
  NATIVE=$(grep -m1 -E "Native Heap:" "$RAWF" | sed -E 's/.*Native Heap:[[:space:]]*([0-9]+).*/\1/')
  GRAPHICS=$(grep -m1 -E "Graphics:" "$RAWF" | sed -E 's/.*Graphics:[[:space:]]*([0-9]+).*/\1/')
  LEVEL=$(grep -m1 -E "level:" "$RAWF" | sed -E 's/.*level:[[:space:]]*([0-9]+).*/\1/')
  VOLT=$(grep -m1 -E "voltage:" "$RAWF" | sed -E 's/.*voltage:[[:space:]]*([0-9]+).*/\1/')
  TEMP=""
  if [ -r /sys/class/thermal/thermal_zone0/temp ] 2>/dev/null; then :; fi
  THERM=$(grep -m1 -E "Thermal Status:|mStatus=" "$RAWF" | sed -E 's/^[[:space:]]*//' | head -n 1)
  INTERACTIVE=$(grep -m1 "mInteractive=" "$RAWF" | sed -E 's/.*mInteractive=([a-z]+).*/\1/')
  FG=$(grep -m1 -E "mResumedActivity|topResumedActivity" "$RAWF" | sed -E 's/.* ([A-Za-z0-9_.]+)\/[^ ]+.*/\1/' | head -n 1)
  echo "${ELAPSED},$(date -Iseconds),${PSS:-},${JAVA:-},${NATIVE:-},${GRAPHICS:-},${LEVEL:-},${VOLT:-},,${THERM:-},${INTERACTIVE:-},${FG:-}" >> "$CSV"
  echo "sample=$SAMPLE elapsed=${ELAPSED}s pss=${PSS:-?}KB battery=${LEVEL:-?}% thermal=${THERM:-?}"
  SAMPLE_END=$(date +%s)
  SLEEP=$((INTERVAL - (SAMPLE_END - NOW)))
  if [ "$SLEEP" -lt 1 ]; then SLEEP=1; fi
  # Stop early if the deadline passed during sampling.
  [ "$(date +%s)" -ge "$END" ] && break
  sleep "$SLEEP"
done

# One final gfxinfo + full dumpsys meminfo for frame-time / memory detail.
{
  echo "### gfxinfo"
  $ADB shell dumpsys gfxinfo "$PKG" 2>/dev/null | tr -d '\r' | head -n 80
  echo "### meminfo_full"
  $ADB shell dumpsys meminfo "$PKG" 2>/dev/null | tr -d '\r'
  echo "### accessibility"
  $ADB shell dumpsys accessibility 2>/dev/null | tr -d '\r' | head -n 40
} > "$OUTDIR/raw/final_gfx_mem.txt"
date -Iseconds >> "$OUTDIR/meta.txt"
echo "Saved raw dumps and $CSV"
echo "Classify results: device measurement ONLY if meta.txt model is the target phone (Motorola edge 40) and sdk>=34."
