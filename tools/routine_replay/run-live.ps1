# Live demo: replay one senior's real days through the app's own Layer 1 detector, then open the report.
#   powershell -ExecutionPolicy Bypass -File tools\routine_replay\run-live.ps1          (senior 45)
#   powershell -ExecutionPolicy Bypass -File tools\routine_replay\run-live.ps1 -Senior 90
#   powershell -ExecutionPolicy Bypass -File tools\routine_replay\run-live.ps1 -Data "C:\Users\Liezel\Downloads\New folder\Senior ID 45"
param([string]$Senior = "45", [string]$Data = "")

$repo = Resolve-Path "$PSScriptRoot\..\.."
$data = if ($Data) { (Resolve-Path $Data).Path } else { Join-Path $PSScriptRoot "data\$Senior" }
if (-not (Test-Path "$data\aggregates.csv")) { Write-Host "No data for senior $Senior in $data. Export it first (export.sql)."; exit 1 }

$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr" }
$env:ROUTINE_REPLAY_DIR = $data

Write-Host "Replaying senior $Senior's real days through MedianMadDetector.decide() ..."
Push-Location "$repo\android-app\SEENior"
& .\gradlew.bat :app:testDebugUnitTest --tests "*RoutineReplayTest*" --rerun -q 2>&1 | Where-Object { $_ -notmatch '^w:|warning' }
$ok = $LASTEXITCODE
Pop-Location
if ($ok -ne 0) { Write-Host "The test run failed (see above)."; exit $ok }

$report = Join-Path $data "routine-replay-results.md"
Write-Host "Done. Report: $report"
# Open without waiting: the VS Code launcher can hold a script until the window closes.
$code = Get-Command code -ErrorAction SilentlyContinue
if ($code) { Start-Process -FilePath $code.Source -ArgumentList "`"$report`"" -WindowStyle Hidden }
else { Start-Process notepad $report }
