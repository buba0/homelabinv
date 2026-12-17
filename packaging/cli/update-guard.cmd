@echo off
rem Agent rollback guard (SPEC-UPDATE 5.4) for Windows; same rules as update-guard.sh.
powershell.exe -NoProfile -ExecutionPolicy Bypass -Command ^
 "$b = %~1.TrimEnd(\); $f = Join-Path $b update-status.json;" ^
 "if (-not (Test-Path $f)) { exit 0 }; $s = Get-Content $f -Raw | ConvertFrom-Json;" ^
 "if ($s.phase -ne switched) { exit 0 }; $n = [int]$s.attempts + 1;" ^
 "if ($n -ge 4 -and (Test-Path (Join-Path $b previous.txt))) {" ^
  "$c = (Get-Content (Join-Path $b current.txt)).Trim(); $p = (Get-Content (Join-Path $b previous.txt)).Trim();" ^
  "Set-Content (Join-Path $b current.txt) $p; Set-Content (Join-Path $b previous.txt) $c;" ^
  "@{phase=rolled_back; from=$s.from; to=$s.to; attempts=$n; reason=the new version failed to start 3 times} | ConvertTo-Json -Compress | Set-Content $f; exit 1 }" ^
 "@{phase=switched; from=$s.from; to=$s.to; attempts=$n} | ConvertTo-Json -Compress | Set-Content $f; exit 0"
