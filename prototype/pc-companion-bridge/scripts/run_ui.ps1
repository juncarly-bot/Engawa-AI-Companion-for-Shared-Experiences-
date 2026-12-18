# Launch the Engawa PC Companion Bridge control panel.
# Nothing is captured until a window is selected, the explicit consent checkbox is ticked,
# and the user presses the start button. Settings/state live under %LOCALAPPDATA%\EngawaPcBridge.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$exe = Join-Path $root "src\Engawa.PcBridge\bin\Release\net10.0-windows10.0.19041.0\Engawa.PcBridge.exe"
if (-not (Test-Path $exe)) {
    & (Join-Path $PSScriptRoot "build.ps1")
}
& $exe @args
