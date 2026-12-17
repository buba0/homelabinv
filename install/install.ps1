# HomelabInv: build the desktop app from source and install it for this user (Windows).
# No prebuilt release needed. One line in PowerShell:
#   gh api -H "Accept: application/vnd.github.raw" /repos/buba0/homelabinv/contents/install/install.ps1 | Out-String | iex
# (public repo: irm https://raw.githubusercontent.com/buba0/homelabinv/main/install/install.ps1 | iex)
# Needs git. JDK 21 is downloaded (Eclipse Temurin) if none is found. Options via env:
#   $env:HOMELABINV_REF = "<branch|tag>"  (default main)   $env:HOMELABINV_REPO = "<owner/repo>"
$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"   # Invoke-WebRequest is very slow with the progress bar

$repo = if ($env:HOMELABINV_REPO) { $env:HOMELABINV_REPO } else { "buba0/homelabinv" }
$ref = if ($env:HOMELABINV_REF) { $env:HOMELABINV_REF } else { "main" }
$cache = Join-Path $env:LOCALAPPDATA "HomelabInv\cache"

function Say($m) { Write-Host "==> $m" -ForegroundColor Cyan }
function Have($c) { [bool](Get-Command $c -ErrorAction SilentlyContinue) }

if (-not (Have git)) { throw "git is needed: winget install Git.Git (then open a new PowerShell)" }
$arch = if ($env:PROCESSOR_ARCHITECTURE -eq "ARM64") { "aarch64" } else { "x64" }

$work = Join-Path ([IO.Path]::GetTempPath()) ("homelabinv-build-" + [guid]::NewGuid().ToString("N").Substring(0, 8))
New-Item -ItemType Directory -Path $work | Out-Null
try {
  # ---- JDK 21 with jpackage -----------------------------------------------------------
  function JdkOk($h) {
    if (-not $h -or -not (Test-Path (Join-Path $h "bin\jpackage.exe"))) { return $false }
    # read the JDK's release file: running java -version writes to stderr, which Windows
    # PowerShell 5.1 turns into a terminating error under ErrorActionPreference=Stop
    $rel = Join-Path $h "release"
    if (-not (Test-Path $rel)) { return $false }
    return [bool](Select-String -Path $rel -Pattern '^JAVA_VERSION="21[."]' -Quiet)
  }
  $jdk = $null
  foreach ($c in @($env:JAVA_HOME, (Join-Path $cache "jdk-21"))) { if (JdkOk $c) { $jdk = $c; break } }
  if (-not $jdk) {
    Say "Downloading JDK 21 (Eclipse Temurin, windows/$arch)"
    New-Item -ItemType Directory -Force -Path $cache | Out-Null
    $zip = Join-Path $work "jdk.zip"
    Invoke-WebRequest -UseBasicParsing -Uri "https://api.adoptium.net/v3/binary/latest/21/ga/windows/$arch/jdk/hotspot/normal/eclipse" -OutFile $zip
    $tmp = Join-Path $cache "jdk-21.tmp"
    if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
    Expand-Archive -Path $zip -DestinationPath $tmp
    $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
    $jdk = Join-Path $cache "jdk-21"
    if (Test-Path $jdk) { Remove-Item -Recurse -Force $jdk }
    Move-Item $inner.FullName $jdk
    Remove-Item -Recurse -Force $tmp
    if (-not (JdkOk $jdk)) { throw "the downloaded JDK doesn't work" }
  }
  $env:JAVA_HOME = $jdk
  $env:Path = (Join-Path $jdk "bin") + ";" + $env:Path

  # ---- source -------------------------------------------------------------------------
  Say "Getting the source ($repo @ $ref)"
  $src = Join-Path $work "src"
  $ghOk = $false
  if (Have gh) {
    # native stderr must not become a terminating error here (Windows PowerShell 5.1)
    $ErrorActionPreference = "Continue"
    gh auth status *> $null
    $ghOk = ($LASTEXITCODE -eq 0)
    $ErrorActionPreference = "Stop"
  }
  if ($ghOk) { gh repo clone $repo $src -- --depth 1 --branch $ref -q }
  else { git clone -q --depth 1 --branch $ref "https://github.com/$repo.git" $src }
  if ($LASTEXITCODE -ne 0) { throw "can't clone $repo (private repo: run 'gh auth login' first)" }
  Set-Location $src
  $m = Select-String -Path CHANGELOG.md -Pattern '^## \[?v?([0-9][0-9.]*)' | Select-Object -First 1
  $version = if ($m) { $m.Matches[0].Groups[1].Value } else { "1.0.0" }

  # ---- build and install --------------------------------------------------------------
  Say "Building HomelabInv $version (a few minutes the first time)"
  & .\gradlew.bat --no-daemon -q :desktop:desktopArchive "-PappVersion=$version"
  if ($LASTEXITCODE -ne 0) { throw "the build failed" }
  $archive = Get-ChildItem "desktop\build\dist\homelabinv-desktop-*.zip" | Select-Object -First 1
  if (-not $archive) { throw "the build made no archive" }
  $pkg = Join-Path $work "pkg"
  Expand-Archive -Path $archive.FullName -DestinationPath $pkg
  Say "Installing"
  Set-Location $pkg
  & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $pkg "install.ps1")
  if ($LASTEXITCODE -ne 0) { throw "the installer failed" }
  Say "Done. HomelabInv $version is installed."
}
finally {
  Set-Location $env:USERPROFILE
  Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
