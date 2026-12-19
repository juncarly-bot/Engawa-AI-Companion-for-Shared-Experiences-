param(
  [string]$OldRef = "",
  [string]$MidRef = "",
  [string]$NewRef = "",
  [string]$Phase10Ref = "",
  [string]$Workdir = "",
  [switch]$SkipSelfTests
)
$ErrorActionPreference = "Stop"
$env:PYTHONIOENCODING = "utf-8"
Set-Location $PSScriptRoot

if (-not $SkipSelfTests) {
  Write-Host "[lab] running self-tests ..."
  python RUNNER\tests\run_tests.py
  if ($LASTEXITCODE -ne 0) { throw "self-tests failed" }
}

$argsList = @("RUNNER\run_e2e_lab.py")
if ($OldRef) { $argsList += @("--old-ref", $OldRef) }
if ($MidRef) { $argsList += @("--mid-ref", $MidRef) }
if ($NewRef) { $argsList += @("--new-ref", $NewRef) }
if ($Phase10Ref) { $argsList += @("--phase10-ref", $Phase10Ref) }
if ($Workdir) { $argsList += @("--workdir", $Workdir) }
python @argsList
if ($LASTEXITCODE -ne 0) { throw "runner failed" }
