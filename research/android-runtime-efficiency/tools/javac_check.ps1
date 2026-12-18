# Lightweight javac syntax/type check for the Engawa app main sources WITHOUT Gradle.
# It is NOT a substitute for the project's Gradle/AGP build or lint: it compiles against
# android.jar from the local SDK, classes.jar extracted from cached AAR/JAR dependencies,
# and a generated stub for R/BuildConfig (resources are not processed).
#
# Usage: powershell -File javac_check.ps1 -Worktree <path-to-engawa-repo-worktree>
param(
    [Parameter(Mandatory = $true)][string]$Worktree
)
$ErrorActionPreference = 'Stop'
$cp = Join-Path $env:TEMP 'opencode\engawa-cp'
if (-not (Test-Path $cp)) { throw "Dependency classpath dir missing: $cp (see reports/03_ANDROID_PORTING_GUIDE.md)" }
$androidJar = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platforms\android-35\android.jar'
if (-not (Test-Path $androidJar)) { throw "android.jar not found: $androidJar" }
$srcRoot = Join-Path $Worktree 'engawa\app\src\main\java'
if (-not (Test-Path $srcRoot)) { throw "source root not found: $srcRoot" }
$stub = Join-Path $env:TEMP ("engawa-stubs-" + [Math]::Abs($Worktree.GetHashCode()))
$cls = Join-Path $env:TEMP ("engawa-cls-" + [Math]::Abs($Worktree.GetHashCode()))
if (Test-Path $stub) { Remove-Item -Recurse -Force $stub }
if (Test-Path $cls) { Remove-Item -Recurse -Force $cls }
New-Item -ItemType Directory -Force (Join-Path $stub 'dev\muse\plus') | Out-Null
New-Item -ItemType Directory -Force $cls | Out-Null
$map = @{}
foreach ($f in (Get-ChildItem $srcRoot -Recurse -Filter *.java)) {
    $txt = [System.IO.File]::ReadAllText($f.FullName)
    foreach ($m in [regex]::Matches($txt, '\bR\.(\w+)\.(\w+)')) {
        $t = $m.Groups[1].Value; $n = $m.Groups[2].Value
        if (-not $map.ContainsKey($t)) { $map[$t] = New-Object System.Collections.Generic.HashSet[string] }
        [void]$map[$t].Add($n)
    }
}
$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('package dev.muse.plus;')
[void]$sb.AppendLine('public final class R {')
foreach ($t in ($map.Keys | Sort-Object)) {
    [void]$sb.AppendLine("  public static final class $t {")
    foreach ($n in ($map[$t] | Sort-Object)) { [void]$sb.AppendLine("    public static final int $n = 0;") }
    [void]$sb.AppendLine('  }')
}
[void]$sb.AppendLine('}')
[System.IO.File]::WriteAllText((Join-Path $stub 'dev\muse\plus\R.java'), $sb.ToString(), [System.Text.Encoding]::ASCII)
$bc = @(
    'package dev.muse.plus;',
    'public final class BuildConfig {',
    '  public static final boolean DEBUG = true;',
    '  public static final String APPLICATION_ID = "dev.muse.plus";',
    '  public static final String VERSION_NAME = "0.6.0-dev";',
    '  public static final int VERSION_CODE = 6;',
    '}') -join "`n"
[System.IO.File]::WriteAllText((Join-Path $stub 'dev\muse\plus\BuildConfig.java'), $bc, [System.Text.Encoding]::ASCII)
$jars = @($androidJar) + @(Get-ChildItem $cp -Filter *.jar | ForEach-Object { $_.FullName })
$cptxt = $jars -join ';'
$srcs = @(Get-ChildItem $stub -Recurse -Filter *.java | ForEach-Object { $_.FullName }) +
        @(Get-ChildItem $srcRoot -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$arg = Join-Path $env:TEMP ("engawa-javac-" + [Math]::Abs($Worktree.GetHashCode()) + ".txt")
$lines = @('-proc:none', '-nowarn', '-encoding', 'UTF-8', '--release', '17', '-cp', $cptxt, '-d', $cls) + $srcs
[System.IO.File]::WriteAllLines($arg, $lines, [System.Text.Encoding]::ASCII)
$ErrorActionPreference = 'Continue'
& javac "@$arg" 2>&1 | Out-File -Encoding utf8 (Join-Path $env:TEMP 'engawa-javac-last.txt')
$code = $LASTEXITCODE
Get-Content (Join-Path $env:TEMP 'engawa-javac-last.txt') -Encoding utf8 | Select-Object -First 30
Write-Output ("JAVAC_CHECK worktree={0} sources={1} exit={2}" -f $Worktree, ($srcs.Count - 2), $code)
exit $code
