# Build all Windows components (Release). Requires .NET 10 SDK on Windows.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$projects = @(
    "src\Engawa.PcBridge\Engawa.PcBridge.csproj",
    "src\Engawa.TargetGame\Engawa.TargetGame.csproj",
    "src\Engawa.GpuSampler\Engawa.GpuSampler.csproj",
    "src\Engawa.Stage6Probe\Engawa.Stage6Probe.csproj"
)
foreach ($p in $projects) {
    Write-Host "== build $p"
    dotnet build (Join-Path $root $p) -c Release --nologo
    if ($LASTEXITCODE -ne 0) { throw "build failed: $p" }
}
Write-Host "Build complete."
Write-Host "UI / headless executable: $(Join-Path $root 'src\Engawa.PcBridge\bin\Release\net10.0-windows10.0.19041.0\Engawa.PcBridge.exe')"
Write-Host "Synthetic target game:    $(Join-Path $root 'src\Engawa.TargetGame\bin\Release\net10.0-windows\Engawa.TargetGame.exe')"
