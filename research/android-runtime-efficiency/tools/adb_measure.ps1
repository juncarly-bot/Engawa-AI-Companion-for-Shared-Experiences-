# ADB measurement script for Windows PowerShell (read-only on device).
# Usage:
#   powershell -ExecutionPolicy Bypass -File adb_measure.ps1 -DurationSeconds 1800 -IntervalSeconds 30 -Tag edge40_baseline
# READ-ONLY: dumpsys/getprop only. Real-device classification requires model=Motorola edge 40, sdk>=34.
param(
    [int]$DurationSeconds = 1800,
    [int]$IntervalSeconds = 30,
    [string]$Tag = "run",
    [string]$Package = "dev.muse.plus",
    [string]$Adb = "adb",
    [string]$Serial = $env:ANDROID_SERIAL,
    [string]$OutDir = ""
)
$ErrorActionPreference = "Stop"
function Invoke-Adb([string[]]$AdbArgs) {
    if ($Serial) { & $Adb -s $Serial @AdbArgs } else { & $Adb @AdbArgs }
}
$ErrorActionPreference = "Continue"
$state = Invoke-Adb @("get-state") 2>$null
if ($LASTEXITCODE -ne 0 -or -not $state) { Write-Error "No adb device connected. Connect Motorola edge 40 or set -Serial."; exit 1 }
$ErrorActionPreference = "Stop"
if (-not $OutDir) { $OutDir = Join-Path (Get-Location) ("engawa_adb_" + $Tag) }
New-Item -ItemType Directory -Force (Join-Path $OutDir "raw") | Out-Null
$csv = Join-Path $OutDir "summary.csv"
"elapsed_s,timestamp,pss_kb,java_heap_kb,native_heap_kb,graphics_kb,battery_level,voltage_mv,temp_c,thermal_status,interactive,foreground_pkg" | Set-Content -Encoding utf8 $csv
$meta = @()
$meta += "# Engawa ADB measurement (read-only) tag=$Tag duration_s=$DurationSeconds interval_s=$IntervalSeconds pkg=$Package"
foreach ($prop in @("ro.product.model", "ro.product.device", "ro.build.version.sdk", "ro.build.version.release", "ro.build.display.id")) {
    $meta += ("{0}={1}" -f $prop, ((Invoke-Adb @("shell", "getprop", $prop)) -join "`n").Trim())
}
$meta += ("wm_size=" + ((Invoke-Adb @("shell", "wm", "size")) -join " ").Trim())
$meta += ("started=" + (Get-Date -Format o))
$meta | Set-Content -Encoding utf8 (Join-Path $OutDir "meta.txt")
$meta | ForEach-Object { Write-Output $_ }

$start = Get-Date
$sample = 0
while ($true) {
    $elapsed = [int]((Get-Date) - $start).TotalSeconds
    if ($elapsed -gt $DurationSeconds) { break }
    $sample++
    $rawFile = Join-Path $OutDir ("raw\sample_{0:d5}_{1}s.txt" -f $sample, $elapsed)
    $mem = (Invoke-Adb @("shell", "dumpsys", "meminfo", $Package)) -join "`n"
    $bat = (Invoke-Adb @("shell", "dumpsys", "battery")) -join "`n"
    $pow = (Invoke-Adb @("shell", "dumpsys", "power")) -join "`n"
    $thm = (Invoke-Adb @("shell", "dumpsys", "thermalservice")) -join "`n"
    $cpu = (Invoke-Adb @("shell", "dumpsys", "cpuinfo")) -join "`n"
    $act = (Invoke-Adb @("shell", "dumpsys", "activity", "activities")) -join "`n"
    @("### elapsed=$elapsed", "### meminfo", $mem, "### battery", $bat, "### power", $pow, "### thermalservice", $thm, "### cpuinfo", $cpu, "### activities", $act) |
        Set-Content -Encoding utf8 $rawFile
    function First-Match([string]$text, [string]$pattern) {
        $m = [regex]::Match($text, $pattern)
        if ($m.Success) { return $m.Groups[1].Value } else { return "" }
    }
    $pss = First-Match $mem "(?m)TOTAL PSS:\s*(\d+)"
    $java = First-Match $mem "(?m)Java Heap:\s*(\d+)"
    $native = First-Match $mem "(?m)Native Heap:\s*(\d+)"
    $gfx = First-Match $mem "(?m)Graphics:\s*(\d+)"
    $level = First-Match $bat "(?m)level:\s*(\d+)"
    $volt = First-Match $bat "(?m)voltage:\s*(\d+)"
    $interactive = First-Match $pow "mInteractive=([a-z]+)"
    $thermal = First-Match $thm "Thermal Status:\s*([^\r\n]+)"
    if (-not $thermal) { $thermal = First-Match $thm "mStatus=([^\r\n]+)" }
    $fg = First-Match $act "mResumedActivity:.*? ([A-Za-z0-9_.]+)/"
    if (-not $fg) { $fg = First-Match $act "topResumedActivity=.*? ([A-Za-z0-9_.]+)/" }
    "{0},{1},{2},{3},{4},{5},{6},{7},,{8},{9},{10}" -f $elapsed, (Get-Date -Format o), $pss, $java, $native, $gfx, $level, $volt, ($thermal -replace ',', ' '), $interactive, $fg |
        Add-Content -Encoding utf8 $csv
    Write-Output ("sample={0} elapsed={1}s pss={2}KB battery={3}% thermal={4}" -f $sample, $elapsed, $pss, $level, $thermal)
    $now = Get-Date
    $sleepMs = $IntervalSeconds * 1000 - [int](($now - $start).TotalMilliseconds % ($IntervalSeconds * 1000))
    Start-Sleep -Milliseconds ([Math]::Max(500, $sleepMs))
}
$gfxOut = (Invoke-Adb @("shell", "dumpsys", "gfxinfo", $Package)) -join "`n"
$memOut = (Invoke-Adb @("shell", "dumpsys", "meminfo", $Package)) -join "`n"
@("### gfxinfo", $gfxOut, "### meminfo_full", $memOut) | Set-Content -Encoding utf8 (Join-Path $OutDir "raw\final_gfx_mem.txt")
Add-Content -Encoding utf8 (Join-Path $OutDir "meta.txt") ("finished=" + (Get-Date -Format o))
Write-Output "Saved raw dumps and $csv"
Write-Output "Classify as device measurement ONLY if meta.txt model is Motorola edge 40 and sdk>=34."
