# HomelabInv desktop swap script for Windows (SPEC-UPDATE 4.4). Same steps as swap.sh.
#   swap.ps1 <base> <old pid> <new version> <start|verify|rollback>
param([string]$Base, [int]$OldPid, [string]$New, [string]$Mode = "start")
$ErrorActionPreference = "Stop"
$App = Join-Path $Base "app"; $Old = "$App.old"; $NewDir = "$App.new"; $Status = Join-Path $Base "update-status.json"
$Timeout = if ($env:HLINV_SWAP_TIMEOUT) { [int]$env:HLINV_SWAP_TIMEOUT } else { 120 }
function Log($m) { "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') swap: $m" | Add-Content (Join-Path $Base "update.log") }
function Set-Status($phase, $reason) {
  $o = @{ phase = $phase; to = $New }; if ($reason) { $o.reason = $reason }
  $o | ConvertTo-Json -Compress | Set-Content "$Status.tmp"; Move-Item -Force "$Status.tmp" $Status
}
function Get-Phase { if (Test-Path $Status) { try { (Get-Content $Status -Raw | ConvertFrom-Json).phase } catch { "" } } }
function Rename-Retry($from, $to) {
  for ($i = 0; $i -lt 10; $i++) { try { Rename-Item -Path $from -NewName (Split-Path $to -Leaf); return $true } catch { Start-Sleep 1 } }
  return $false
}
function Start-App([string[]]$a) { Start-Process -FilePath (Join-Path $App "HomelabInv.exe") -ArgumentList $a -PassThru }

Log "mode $Mode, new version $New, waiting for pid $OldPid"
for ($i = 0; $i -lt 120; $i++) { if (-not (Get-Process -Id $OldPid -ErrorAction SilentlyContinue)) { break }; Start-Sleep -Milliseconds 500 }
if (Get-Process -Id $OldPid -ErrorAction SilentlyContinue) { Log "the old app is still running; nothing changed"; exit 10 }

if ($Mode -eq "rollback") {
  if (-not (Test-Path $Old)) { Log "no app.old"; exit 11 }
  if (-not (Rename-Retry $App "$App.rollback")) { exit 11 }
  if (-not (Rename-Retry $Old $App)) { Rename-Retry "$App.rollback" $App | Out-Null; exit 11 }
  Rename-Retry "$App.rollback" $Old | Out-Null
  Set-Status "rolled_back" "rolled back by the user"; Start-App @() | Out-Null; exit 0
}

if (Test-Path $Old) { Remove-Item -Recurse -Force $Old }
if (-not (Rename-Retry $App $Old)) { Log "rename app failed"; exit 11 }
if (-not (Rename-Retry $NewDir $App)) { Rename-Retry $Old $App | Out-Null; Log "rename app.new failed, restored"; exit 11 }
Set-Status "swapped" $null
Log "swapped in $New"
$args = @("--post-update", $New); if ($Mode -eq "verify") { $args += "--verify-only" }
$p = Start-App $args
$deadline = (Get-Date).AddSeconds($Timeout); $reason = $null
while ((Get-Date) -lt $deadline) {
  if ((Get-Phase) -eq "ok") { Log "$New reported ok"; exit 0 }
  if ($p.HasExited) { if ((Get-Phase) -eq "ok") { exit 0 }; $reason = "the new version exited before it was ready"; break }
  Start-Sleep -Milliseconds 500
}
if (-not $reason) { $reason = "the new version didn't report ready within $Timeout s" }
Log "rolling back: $reason"
if (-not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
if (Test-Path "$App.failed") { Remove-Item -Recurse -Force "$App.failed" }
Rename-Retry $App "$App.failed" | Out-Null; Rename-Retry $Old $App | Out-Null
Set-Status "rolled_back" $reason
Start-App @("--update-failed", $New) | Out-Null
exit 12
