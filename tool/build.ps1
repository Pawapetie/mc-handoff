# Build (and optionally test) the Play tool on Windows. No Gradle/Maven: plain javac + jar.
#   powershell -ExecutionPolicy Bypass -File tool\build.ps1          -> dist\mc-handoff.jar
#   powershell -ExecutionPolicy Bypass -File tool\build.ps1 test     -> build + run the test suite
param([string]$Target = "build")
$ErrorActionPreference = "Stop"
$Tool = $PSScriptRoot
$Root = Split-Path $Tool -Parent

function Find-Jdk {
    if ($env:HANDOFF_JAVA_HOME -and (Test-Path (Join-Path $env:HANDOFF_JAVA_HOME "bin\javac.exe"))) { return $env:HANDOFF_JAVA_HOME }
    $cands = @()
    foreach ($base in @("$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Java")) {
        if (Test-Path $base) { $cands += Get-ChildItem $base -Directory | Where-Object { $_.Name -match '^jdk-(2[5-9]|[3-9]\d)' } }
    }
    $pick = $cands | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $pick) { throw "JDK 25+ not found. Install Eclipse Temurin 25 or set HANDOFF_JAVA_HOME." }
    return $pick.FullName
}

$Jdk = Find-Jdk
$javac = Join-Path $Jdk "bin\javac.exe"
$jar = Join-Path $Jdk "bin\jar.exe"
$java = Join-Path $Jdk "bin\java.exe"
Write-Host "Using JDK: $Jdk"

$Build = Join-Path $Tool "build"
if (Test-Path $Build) { Remove-Item -Recurse -Force $Build }
$Classes = Join-Path $Build "classes"
$TestClasses = Join-Path $Build "test-classes"
New-Item -ItemType Directory -Force $Classes, $TestClasses | Out-Null

$src = Get-ChildItem (Join-Path $Tool "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $javac --release 25 -encoding UTF-8 "-Xlint:unchecked,deprecation" -d $Classes @src
if ($LASTEXITCODE -ne 0) { throw "compile failed" }

$Manifest = Join-Path $Build "MANIFEST.MF"
Set-Content -Path $Manifest -Encoding ascii -Value @("Main-Class: handoff.app.Main", "Enable-Native-Access: ALL-UNNAMED")
$Dist = Join-Path $Root "dist"
New-Item -ItemType Directory -Force $Dist | Out-Null
& $jar --create --file (Join-Path $Dist "mc-handoff.jar") --manifest $Manifest -C $Classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
Write-Host "Built dist\mc-handoff.jar"

if ($Target -eq "test") {
    $tests = Get-ChildItem (Join-Path $Tool "test") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
    & $javac --release 25 -encoding UTF-8 -cp $Classes -d $TestClasses @tests
    if ($LASTEXITCODE -ne 0) { throw "test compile failed" }
    $cp = "$Classes;$TestClasses"
    & $java --enable-native-access=ALL-UNNAMED "-Dhandoff.toolRoot=$Root" -cp $cp handoff.test.TestRunner @args
    if ($LASTEXITCODE -ne 0) { throw "tests failed" }
}
