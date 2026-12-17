# HomelabInv desktop, per-user install for Windows (SPEC-UPDATE 4.2). No admin rights needed.
# From the unpacked zip:  powershell -ExecutionPolicy Bypass -File install.ps1
# Puts the app in %LOCALAPPDATA%\HomelabInv\app and a Start menu shortcut. Run again to repair.
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$base = Join-Path $env:LOCALAPPDATA "HomelabInv"
if (-not (Test-Path (Join-Path $here "app\HomelabInv.exe"))) { throw "Run this from the unpacked homelabinv-desktop zip" }
New-Item -ItemType Directory -Force $base | Out-Null
$app = Join-Path $base "app"
if ($here -ne $base) {
  if (Test-Path "$app.install") { Remove-Item -Recurse -Force "$app.install" }
  Copy-Item -Recurse (Join-Path $here "app") "$app.install"
  if (Test-Path $app) { Remove-Item -Recurse -Force $app }
  Rename-Item "$app.install" "app"
}
$menu = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs"
$sc = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path $menu "HomelabInv.lnk"))
$sc.TargetPath = Join-Path $app "HomelabInv.exe"
$sc.WorkingDirectory = $app
$sc.Save()
Write-Host "Installed in $base. Start HomelabInv from the Start menu."
