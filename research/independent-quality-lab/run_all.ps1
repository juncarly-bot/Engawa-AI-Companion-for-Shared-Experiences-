# Engawa Independent Quality Lab - one-shot PowerShell runner
# 製品コードは変更しません。すべての成果物は research/independent-quality-lab/ 配下に出力されます。
param(
  [string]$NewRef = "",
  [switch]$SkipLongterm,
  [string]$Workdir = ""
)
$ErrorActionPreference = "Stop"
$env:PYTHONIOENCODING = "utf-8"
$lab = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $lab

Write-Host "[1/5] Generate & validate artificial scenario corpus"
Set-Location "$lab\SCENARIOS"; python generate_scenarios.py; if ($LASTEXITCODE -ne 0) { throw "scenario generation failed" }
python validate_scenarios.py; if ($LASTEXITCODE -ne 0) { throw "scenario validation failed" }
Set-Location $lab

Write-Host "[2/5] Lab self-tests"
python BENCHMARK_RUNNER\tests\run_tests.py; if ($LASTEXITCODE -ne 0) { throw "self-tests failed" }

Write-Host "[3/5] Independent benchmark (old/mid/new refs; optional long-term)"
$argsList = @("BENCHMARK_RUNNER\run_benchmark.py")
if ($NewRef -ne "") { $argsList += @("--new-ref", $NewRef) }
if ($SkipLongterm) { $argsList += "--skip-longterm" }
if ($Workdir -ne "") { $argsList += @("--workdir", $Workdir) }
& python @argsList; if ($LASTEXITCODE -ne 0) { throw "benchmark failed" }

Write-Host "[4/5] Refresh regression test results (with benchmark invariants)"
python BENCHMARK_RUNNER\tests\run_tests.py

Write-Host "[5/5] Done. Open DASHBOARD\index.html (load results\evaluation_results.json to update)."
Get-ChildItem $lab -File | Where-Object { $_.Name -match 'REPORT|FAILURE_CASES|MODEL_COMPARISON' } | Select-Object Name, Length
