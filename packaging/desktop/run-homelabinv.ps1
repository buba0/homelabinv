# HomelabInv desktop launcher for Windows: runs homelabinv-desktop.jar with Java 21.
#
#   powershell -ExecutionPolicy Bypass -File run-homelabinv.ps1 [-Jar <path>] [-Java <path>] [-NoBuild] [-Console] [-- app args]
#
# Java 21+ is looked for in this order: -Java, a "runtime" folder next to the script, JAVA_HOME,
# PATH, then the usual install folders. Building needs a JDK 21 exactly (Gradle 8.14 can't run on
# Java 25); one installed next to a newer Java is found and used for the build only. The jar: -Jar, or homelabinv-desktop.jar next to the script. Run from a clone of the
# repository, it builds the jar first (gradlew :desktop:shadowJar, so a git pull is picked up;
# that needs a JDK 21, not only a JRE); -NoBuild runs the last build as it is.
# By default the app starts without a console window (javaw); -Console keeps one open with the
# log, for debugging. Any other arguments go to the app, e.g.  -- --config D:\homelab\config.properties
[CmdletBinding()]
param(
  [string]$Jar,
  [string]$Java,
  [switch]$NoBuild,
  [switch]$Console,
  [Parameter(ValueFromRemainingArguments = $true)]
  [string[]]$AppArgs
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

function Find-Jar {
  if ($Jar) {
    if (-not (Test-Path $Jar)) { throw "Jar not found: $Jar" }
    return (Resolve-Path $Jar).Path
  }
  foreach ($c in @((Join-Path $here "homelabinv-desktop.jar"), (Join-Path $here "app\homelabinv-desktop.jar"))) {
    if (Test-Path $c) { return (Resolve-Path $c).Path }
  }
  $repo = Resolve-Path (Join-Path $here "..\..") -ErrorAction SilentlyContinue
  $gradlew = if ($repo) { Join-Path $repo "gradlew.bat" } else { $null }
  $built = if ($repo) { Join-Path $repo "desktop\build\libs\homelabinv-desktop.jar" } else { $null }
  if ($gradlew -and (Test-Path $gradlew)) {
    if (-not $NoBuild -or -not (Test-Path $built)) {
      $jdk = Find-BuildJdk
      Write-Host "Building homelabinv-desktop.jar with $jdk (the first build downloads Gradle and the libraries)..."
      $env:JAVA_HOME = $jdk
      Push-Location $repo
      try {
        & $gradlew --quiet :desktop:shadowJar
        if ($LASTEXITCODE -ne 0) { throw "Build failed (gradlew exit code $LASTEXITCODE)." }
      } finally {
        Pop-Location
      }
    }
    if (Test-Path $built) { return (Resolve-Path $built).Path }
  }
  throw "homelabinv-desktop.jar not found. Put it next to this script, run it from the repository, or pass -Jar <path>."
}

# Returns the major version of a java.exe, or 0 when it can't be run.
function Get-JavaMajor([string]$exe) {
  # java -version writes to stderr; with "Stop", Windows PowerShell 5.1 would turn that into an error
  $ErrorActionPreference = "Continue"
  try {
    $out = & $exe -version 2>&1 | Out-String
  } catch {
    return 0
  }
  if ($out -match 'version "(\d+)(\.(\d+))?') {
    $major = [int]$Matches[1]
    if ($major -eq 1 -and $Matches[3]) { $major = [int]$Matches[3] } # 1.8 style
    return $major
  }
  return 0
}

# Every Java home found, in order: -Java, "runtime" next to the script, JAVA_HOME, PATH, then the
# usual Windows install folders (Adoptium, Oracle, Microsoft, Zulu, Amazon).
function Get-JavaHomes {
  $homes = @()
  if ($Java) {
    if (Test-Path $Java -PathType Leaf) { $homes += (Split-Path -Parent (Split-Path -Parent $Java)) }
    else { $homes += $Java }
  }
  $homes += (Join-Path $here "runtime")
  if ($env:JAVA_HOME) { $homes += $env:JAVA_HOME }
  $onPath = Get-Command java.exe -ErrorAction SilentlyContinue
  if ($onPath) { $homes += (Split-Path -Parent (Split-Path -Parent $onPath.Source)) }
  foreach ($root in @($env:ProgramFiles, ($env:LOCALAPPDATA + "\Programs"))) {
    if (-not $root) { continue }
    foreach ($pattern in @("Eclipse Adoptium\jdk-*", "Eclipse Adoptium\jre-*", "Java\jdk-*", "Java\jre-*",
                           "Microsoft\jdk-*", "Zulu\zulu-*", "Amazon Corretto\jdk*")) {
      $homes += @(Get-ChildItem -Path (Join-Path $root $pattern) -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | ForEach-Object { $_.FullName })
    }
  }
  $seen = @{}
  foreach ($h in $homes) {
    $exe = Join-Path $h "bin\java.exe"
    if (-not (Test-Path $exe)) { continue }
    $key = (Resolve-Path $h).Path.ToLowerInvariant()
    if ($seen.ContainsKey($key)) { continue }
    $seen[$key] = $true
    [pscustomobject]@{
      Home  = (Resolve-Path $h).Path
      Major = (Get-JavaMajor $exe)
      Jdk   = (Test-Path (Join-Path $h "bin\javac.exe"))
    }
  }
}

$javas = @(Get-JavaHomes)

# To run the app: the first Java 21 or newer.
function Find-Java {
  $j = $javas | Where-Object { $_.Major -ge 21 } | Select-Object -First 1
  if (-not $j) {
    throw "Java 21 or newer not found. Install it (e.g. 'winget install EclipseAdoptium.Temurin.21.JDK'), set JAVA_HOME, or pass -Java <path>."
  }
  return $j.Home
}

# To build: a JDK 21 exactly. The project's Gradle (8.14) can't run on Java 25, and the build
# compiles with a Java 21 toolchain.
function Find-BuildJdk {
  $j = $javas | Where-Object { $_.Major -eq 21 -and $_.Jdk } | Select-Object -First 1
  if (-not $j) {
    $found = ($javas | ForEach-Object { "  Java $($_.Major)$(if ($_.Jdk) { ' JDK' } else { ' JRE' }): $($_.Home)" }) -join "`n"
    throw "Building needs a JDK 21 (the build can't use Java 22+ or a JRE). Install it next to your other Java with 'winget install EclipseAdoptium.Temurin.21.JDK', then run this again. Found:`n$found"
  }
  return $j.Home
}

$javaHome = Find-Java
$jarPath = Find-Jar
$jvm = @("-Xmx512m", "-Dfile.encoding=UTF-8", "-jar", $jarPath)
$all = $jvm + @($AppArgs | Where-Object { $_ -and $_ -ne "--" })

if ($Console) {
  Write-Host "Starting HomelabInv with $javaHome"
  & (Join-Path $javaHome "bin\java.exe") @all
  exit $LASTEXITCODE
}
$javaw = Join-Path $javaHome "bin\javaw.exe"
if (-not (Test-Path $javaw)) { $javaw = Join-Path $javaHome "bin\java.exe" }
# Quote every argument: Start-Process joins them with spaces, and paths may contain spaces.
$quoted = $all | ForEach-Object { '"' + ($_ -replace '"', '\"') + '"' }
Start-Process -FilePath $javaw -ArgumentList $quoted -WorkingDirectory (Split-Path -Parent $jarPath)
