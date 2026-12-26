<#
.SYNOPSIS
  Device acceptance handshake, user side: build the debug APK from the current
  checkout, run the instrumented acceptance suite (plus optional manual items)
  on a USB-attached Android device (the 'full' suite ALSO runs the complete JVM unit
  gate :app:testDebugUnitTest on the host — every unit class incl. Tg* — and merges
  its results into the same verdict; found 2026-12-26: this script used to run the
  instrumented suite only, so the Tg* unit witnesses never executed here), and
  publish a machine-readable verdict as
  acceptance-result.json under worklogs/.../run-logs/<RUN_ID>/.

.DESCRIPTION
  This is the producer half of the device evidence handshake
  (.github/skills/android-increment-workflow/SKILL.md, "Device evidence
  handshake"). The agent asks for ONE run and waits with
  scripts/await_device_evidence.sh; you run this script; the agent reads the
  JSON verdict instead of a human summary.

  The script never runs on the agent's behalf: you execute it, and it only
  touches (a) the build outputs, (b) one new directory under
  worklogs/android-dpi-tg-bypass/acceptance/run-logs/, and (c) a git commit
  limited to that directory with subject "test logs: device-<RUN_ID> [skip ci]".

  Conventions inherited from run_usb_dogfood.ps1: the adb serial is pinned for
  this script and every child process (an inherited ANDROID_SERIAL silently
  retargets the run), source provenance is captured before the build, and
  -ExpectSha fails fast instead of testing the wrong commit.

.EXAMPLE
  # The agent's request (paste exactly what it gives you):
  .\.github\scripts\run_acceptance.ps1 -RunId device-20261219T220500Z -ExpectSha 8a5bbf05628d9c0c0cb1ad3b826e815c26a2a948

  # --flag shapes work too (handy when copying the sibling i02 gate commands):
  #   .\.github\scripts\run_acceptance.ps1 --adb "C:\path\to\platform-tools\adb.exe" --run-id device-... --expect-sha ...

  # Smoke subset (the shade-Next journey class only):
  .\.github\scripts\run_acceptance.ps1 -RunId device-... -ExpectSha ... -Suite smoke

  # One exact Class#method for fast debug loops (e.g. the handoff journey):
  .\.github\scripts\run_acceptance.ps1 -RunId device-... -ExpectSha ... -Suite method:dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke

  # Write evidence without committing (agent will read the file from chat):
  .\.github\scripts\run_acceptance.ps1 -RunId device-... -ExpectSha ... -NoCommit
#>
[CmdletBinding(PositionalBinding = $false)]
param(
    [string]$RunId = "",
    [string]$ExpectSha = "",
    [string]$Adb = "D:\Android\Sdk\platform-tools\adb.exe",
    [string]$Serial = "",
    [string]$Suite = "full",
    [string]$ManualFile = "",
    [switch]$Force,
    [switch]$NoCommit,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$DashDash = @()
)

$ErrorActionPreference = 'Stop'
$ScriptVersion = "run_acceptance.ps1/2"
# Target package of the debug APK under test (manifest/tests pin the same name).
$TargetPackage = "io.github.firstagentdev.byezapret"

# Accept argparse-style --flags alongside native PowerShell -Flags: the sibling i02
# gate (run_i02_hev_acceptance.ps1 -> python) takes --adb, and users pass the same
# shape here on their machines (adb lives at a different path per PC and is always
# passed explicitly). PositionalBinding is off so a bare --adb can never be silently
# swallowed by -RunId; unknown tokens fail loudly.
for ($i = 0; $i -lt $DashDash.Count; $i++) {
    $token = $DashDash[$i]
    $name = $token.TrimStart('-')
    $inline = $null
    $eq = $name.IndexOf('=')
    if ($eq -ge 0) {
        $inline = $name.Substring($eq + 1)
        $name = $name.Substring(0, $eq)
    }
    $name = $name.ToLowerInvariant()
    $value = $inline
    if ($name -in @('adb', 'run-id', 'expect-sha', 'suite', 'serial', 'manual-file') -and $null -eq $value) {
        if ($i + 1 -ge $DashDash.Count) {
            Write-Error "Missing value for $token (use '$token <value>' or '$token=<value>')"
            exit 2
        }
        $i++
        $value = $DashDash[$i]
    }
    switch ($name) {
        'adb' { $Adb = $value }
        'run-id' { $RunId = $value }
        'expect-sha' { $ExpectSha = $value }
        'suite' { $Suite = $value }
        'serial' { $Serial = $value }
        'manual-file' { $ManualFile = $value }
        'force' { $Force = $true }
        'no-commit' { $NoCommit = $true }
        default {
            Write-Error "Unknown argument: $token (expected -Adb/-RunId/-ExpectSha/-Suite/-Serial/-ManualFile/-Force/-NoCommit, or the same --flag shapes)"
            exit 2
        }
    }
}

if (-not (Test-Path -LiteralPath $Adb)) {
    Write-Error "adb not found at '$Adb'. Pass -Adb '<real-path-to-adb.exe>'."
    exit 1
}

# ---- run identity ----
if (-not $RunId) {
    $RunId = "device-" + (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
}
if ($RunId -notmatch '^device-20\d{6}T\d{6}Z$') {
    Write-Error "RunId must look like device-YYYYMMDDTHHMMSSZ (got '$RunId')."
    exit 1
}

# ---- pin the adb serial for this script and every child (ANDROID_SERIAL trap) ----
if (-not $Serial) {
    # The @(...) wrap must sit around the WHOLE pipeline result: with exactly one
    # device a bare pipeline yields a scalar string and $devices[0] would index its
    # first character ('e' from 'emulator-5554'). An array wrap keeps Count/index
    # semantics identical for 0, 1 and N devices.
    $devices = @(
        & $Adb devices | Select-String -Pattern "\sdevice$" | ForEach-Object {
            (($_ -split "\s+")[0]).Trim()
        } | Where-Object { $_ }
    )
    if ($devices.Count -ne 1) {
        Write-Error "Expected exactly one attached device, found [$($devices -join ', ')]. Pass -Serial <id>."
        exit 1
    }
    $Serial = [string]$devices[0]
    if (-not $Serial -or $Serial -match "\s") {
        Write-Error "Parsed an invalid adb serial '$Serial' from 'adb devices'; pass -Serial <id>."
        exit 1
    }
}
$env:ANDROID_SERIAL = $Serial
Write-Host "==> Device serial pinned: $Serial"

# ---- source provenance, captured before anything is built ----
$fullSha = (git rev-parse HEAD).Trim()
$branch = (git rev-parse --abbrev-ref HEAD).Trim()
$dirtyPaths = @(git status --porcelain)
$treeClean = ($dirtyPaths.Count -eq 0)
Write-Host "==> Source: branch '$branch' commit $fullSha (clean tree: $treeClean)"
if (-not $treeClean) {
    Write-Warning "Working tree has $($dirtyPaths.Count) uncommitted path(s): the APK will NOT correspond to $fullSha."
}
if ($ExpectSha) {
    $expect = $ExpectSha.Trim().ToLowerInvariant()
    if ($fullSha.ToLowerInvariant() -ne $expect) {
        if (-not $Force) {
            Write-Error "HEAD is $fullSha but the agent requested $expect. Do: git fetch origin; git switch $branch; git merge --ff-only origin/$branch — or rerun with -Force (recorded as forced:true)."
            exit 1
        }
        Write-Warning "-Force: testing $fullSha while the agent expects $expect. The JSON will record forced:true."
    }
}

# ---- build from source (provenance) ----
# This handshake already commits its own device verdict and logcat. Suppress only
# successful nested Gradle bundles (the XML/evidence is recorded below); keep the
# automatic publisher enabled for Gradle failures, when its console/build logs matter.
Write-Host "==> Building debug APK + androidTest APK..."
$previousGradleFailureOnly = [Environment]::GetEnvironmentVariable('GRADLE_AUTO_LOG_FAILURES_ONLY', 'Process')
$env:GRADLE_AUTO_LOG_FAILURES_ONLY = '1'
& .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
$gradleBuildExit = $LASTEXITCODE
if ($gradleBuildExit -ne 0) { Write-Error "gradle build failed."; exit 1 }

$apkPath = "app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path -LiteralPath $apkPath)) { Write-Error "APK not found at $apkPath"; exit 1 }
$apkSha256 = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "==> APK sha256: $apkSha256"

# ---- full gate: JVM unit tests (every class incl. Tg*) on the host ----
$unitGradleExit = 0
if ($Suite -eq 'full') {
    Remove-Item -Recurse -Force "app\build\test-results\testDebugUnitTest" -ErrorAction SilentlyContinue
    Write-Host "==> Running JVM unit gate (full, incl. Tg*): :app:testDebugUnitTest"
    & .\gradlew.bat :app:testDebugUnitTest
    $unitGradleExit = $LASTEXITCODE
}

Write-Host "==> Installing on device $Serial..."
& $Adb -s $Serial install -r $apkPath | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Error "adb install failed."; exit 1 }

# ---- E373: pre-grant POST_NOTIFICATIONS (mirror of the i02 gate's pre-grant step) ----
# MainActivity.onCreate requests POST_NOTIFICATIONS on API 33+ (I05-3.3); without a
# pre-grant the system "allow notifications" dialog parks over the activity and every
# UI smoke dies with NoActivityResumedException (device-20261220T201011Z: 5 failures).
& $Adb -s $Serial shell pm grant $TargetPackage android.permission.POST_NOTIFICATIONS
if ($LASTEXITCODE -ne 0) {
    Write-Warning "notification pre-grant failed (pm grant $TargetPackage POST_NOTIFICATIONS); UI smokes may block on the permission dialog"
}

# ---- host-side VPN HTTP fixture: the same deterministic origin as the i02 gate ----
# The instrumented suite probes http://10.0.2.2:18080/vpn-check from the emulator;
# without this fixture preflightTestPackageUidReachesFixtureWithoutVpn fails with
# ECONNREFUSED (device-20261220T201011Z).
$fixturePort = 18080
$runDir = Join-Path 'worklogs/android-dpi-tg-bypass/acceptance/run-logs' $RunId
New-Item -ItemType Directory -Force -Path $runDir | Out-Null
$fixtureProc = $null
$fixtureProbe = $null
try {
    $fixtureProbe = Invoke-WebRequest -Uri "http://127.0.0.1:$fixturePort/vpn-check" -TimeoutSec 2 -UseBasicParsing
} catch {
    $fixtureProbe = $null
}
if ($fixtureProbe -and $fixtureProbe.StatusCode -eq 200 -and "$($fixtureProbe.Content)" -eq 'vpn-fixture-ok') {
    Write-Host "==> VPN HTTP fixture already serving on port $fixturePort (reusing)"
} else {
    $pythonExe = $null
    $pythonArgs = @()
    foreach ($probe in @(
        @{ exe = 'py'; args = @('-3') },
        @{ exe = 'python'; args = @() },
        @{ exe = 'python3'; args = @() }
    )) {
        $cmd = Get-Command $probe.exe -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $cmd) { continue }
        $ver = & $cmd.Source @($probe.args) -c "import sys; print('%d.%d' % sys.version_info[:2])" 2>$null
        if ($LASTEXITCODE -eq 0 -and "$ver" -match '^\d+\.\d+$') {
            $pythonExe = $cmd.Source
            $pythonArgs = @($probe.args)
            break
        }
    }
    if (-not $pythonExe) {
        Write-Error "Python 3 is required for the VPN HTTP fixture (.github/scripts/vpn_http_fixture.py) — the same toolchain the i02 gate uses."
        exit 1
    }
    $fixtureReady = Join-Path $runDir 'vpn-http-fixture.ready'
    $fixtureLog = Join-Path $runDir 'vpn-http-fixture.log'
    $fixtureErrLog = Join-Path $runDir 'vpn-http-fixture.err.log'
    Remove-Item -LiteralPath $fixtureReady -Force -ErrorAction SilentlyContinue
    Write-Host "==> Starting VPN HTTP fixture on port $fixturePort ($pythonExe)..."
    $fixtureProc = Start-Process -FilePath $pythonExe `
        -ArgumentList ($pythonArgs + @('.github/scripts/vpn_http_fixture.py', '--port', "$fixturePort", '--ready-file', $fixtureReady)) `
        -PassThru -NoNewWindow -RedirectStandardOutput $fixtureLog -RedirectStandardError $fixtureErrLog
    $readyDeadline = (Get-Date).AddSeconds(15)
    while (-not (Test-Path -LiteralPath $fixtureReady) -and (Get-Date) -lt $readyDeadline) {
        Start-Sleep -Milliseconds 200
    }
    if (-not (Test-Path -LiteralPath $fixtureReady)) {
        Stop-Process -Id $fixtureProc.Id -Force -ErrorAction SilentlyContinue
        Write-Error "VPN HTTP fixture failed to become ready (see $fixtureLog / $fixtureErrLog)."
        exit 1
    }
    Write-Host "==> VPN HTTP fixture ready on port $fixturePort"
}

# ---- run the instrumented suite ----
$testArgs = @(":app:connectedDebugAndroidTest")
switch -Regex ($Suite) {
    '^full$' { }
    '^smoke$' {
        $testArgs += '--project-prop=android.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest'
    }
    '^class:.+' {
        $fqcn = $Suite.Substring(6)
        $testArgs += "--project-prop=android.testInstrumentationRunnerArguments.class=$fqcn"
    }
    '^method:.+' {
        # E488: single Class#method selector for fast debug loops — the exact
        # single-selector mechanics the mutation runner and the E487 lane use
        # (a CSV of Class#method entries is last-wins in AndroidJUnitRunner).
        $selector = $Suite.Substring(7)
        if ($selector -notmatch '^[A-Za-z0-9_.$]+#[A-Za-z0-9_]+$') {
            Write-Error "Invalid -Suite 'method:' selector '$selector' (expected <Class#method>)."
            exit 1
        }
        $testArgs += "--project-prop=android.testInstrumentationRunnerArguments.class=$selector"
    }
    default {
        Write-Error "Unknown -Suite '$Suite' (use: full | smoke | class:<FQCN> | method:<Class#method>)."
        exit 1
    }
}
$started = (Get-Date).ToUniversalTime().ToString("o")
Write-Host "==> Running instrumented suite: $Suite"
try {
    & .\gradlew.bat @testArgs
    $gradleTestsExit = $LASTEXITCODE
} finally {
    if ($fixtureProc) {
        Stop-Process -Id $fixtureProc.Id -Force -ErrorAction SilentlyContinue
        Write-Host "==> VPN HTTP fixture stopped"
    }
    if ($null -eq $previousGradleFailureOnly) {
        Remove-Item Env:GRADLE_AUTO_LOG_FAILURES_ONLY -ErrorAction SilentlyContinue
    } else {
        $env:GRADLE_AUTO_LOG_FAILURES_ONLY = $previousGradleFailureOnly
    }
}
if ($gradleTestsExit -ne 0) {
    # Gradle prints "BUILD FAILED" whenever ANY task fails — including a
    # test-only failure with a fully assembled APK. The parsed verdict below
    # separates assembly from test results; do not read the banner as a build break.
    Write-Host "==> Gradle banner note: 'BUILD FAILED' is Gradle's status for any failed task (connectedDebugAndroidTest included); APK assembly itself may have succeeded — see the parsed items in the verdict below."
}
$finished = (Get-Date).ToUniversalTime().ToString("o")

# ---- parse JUnit XML results into handshake items ----
# Explicit XPath + GetAttribute on purpose: the PowerShell XML adapter's property
# access is ambiguous for attribute-vs-element names (e.g. `name`) and produced zero
# items on a well-formed testsuites-rooted AGP report (device-20261220T201011Z).
$items = @()
$xmlFiles = @(Get-ChildItem -Path "app\build\outputs\androidTest-results" -Recurse -Filter *.xml -ErrorAction SilentlyContinue)
if ($Suite -eq 'full') {
    $xmlFiles += @(Get-ChildItem -Path "app\build\test-results\testDebugUnitTest" -Recurse -Filter *.xml -ErrorAction SilentlyContinue)
}
foreach ($file in $xmlFiles) {
    $doc = New-Object System.Xml.XmlDocument
    $doc.Load($file.FullName)
    foreach ($case in $doc.SelectNodes('//testsuite/testcase')) {
        $class = $case.GetAttribute('classname')
        $name = $case.GetAttribute('name')
        $failure = $case.SelectSingleNode('failure|error')
        $skip = $case.SelectSingleNode('skipped')
        $result = if ($failure) { "FAIL" } elseif ($skip) { "SKIP" } else { "PASS" }
        $evidence = "$class#$name"
        if ($failure) {
            $msg = $failure.GetAttribute('message')
            if (-not $msg) { $msg = @("$($failure.InnerText)" -split "`n")[0] }
            $evidence += " :: $msg"
        }
        $items += [ordered]@{ id = "$($class.Split('.')[-1])#$name"; result = $result; evidence = $evidence }
    }
}

# ---- optional manual items: lines "id|question" ----
if ($ManualFile) {
    foreach ($line in Get-Content -LiteralPath $ManualFile) {
        if (-not $line.Trim() -or $line.StartsWith('#')) { continue }
        $parts = $line -split '\|', 2
        $answer = Read-Host "$($parts[1]) (PASS/FAIL/SKIP)"
        $result = switch -Regex ($answer.Trim().ToUpperInvariant()) {
            '^P' { "PASS" }; '^F' { "FAIL" }; default { "SKIP" }
        }
        $items += [ordered]@{ id = $parts[0].Trim(); result = $result; evidence = "manual: $($parts[1])" }
    }
}

# ---- overall ----
$results = @($items | ForEach-Object { $_.result })
if ($results -contains 'FAIL' -or $results -contains 'ERROR') { $overall = 'FAIL' }
elseif ($items.Count -eq 0 -or ($results | Where-Object { $_ -ne 'SKIP' }).Count -eq 0) { $overall = 'INCONCLUSIVE' }
else { $overall = 'PASS' }
if ((($gradleTestsExit -ne 0) -or ($unitGradleExit -ne 0)) -and $overall -eq 'PASS') { $overall = 'FAIL' }

# ---- write evidence under run-logs/<RUN_ID>/ (log territory; realign-guard compatible) ----
$runDir = Join-Path 'worklogs/android-dpi-tg-bypass/acceptance/run-logs' $RunId
New-Item -ItemType Directory -Force -Path $runDir | Out-Null
$evidence = [ordered]@{
    schema = 1
    run_id = $RunId
    commit = $fullSha
    apk_sha256 = $apkSha256
    device = [ordered]@{ model = (& $Adb -s $Serial shell getprop ro.product.model).Trim(); android = (& $Adb -s $Serial shell getprop ro.build.version.release).Trim() }
    mode = if ($ManualFile) { 'mixed' } elseif ($Suite -eq 'full') { 'full' } else { 'instrumented' }
    started = $started
    finished = $finished
    script_version = $ScriptVersion
    forced = [bool]($Force -and $ExpectSha -and $fullSha.ToLowerInvariant() -ne $ExpectSha.ToLowerInvariant())
    items = @($items)
    overall = $overall
}
$jsonPath = Join-Path $runDir 'acceptance-result.json'
$evidence | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $jsonPath -Encoding UTF8
& $Adb -s $Serial logcat -d -v threadtime | Set-Content -LiteralPath (Join-Path $runDir 'logcat-dump.txt') -Encoding UTF8
if ($xmlFiles) { Copy-Item -Path $xmlFiles.FullName -Destination $runDir -Force }
Write-Host "==> Evidence written: $jsonPath"

# ---- publish (commit limited to the run directory) ----
if (-not $NoCommit) {
    git add -- $runDir
    git commit -m "test logs: $RunId [skip ci]"
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "git commit failed (nothing new?). Evidence stays in the working tree."
    } else {
        git push origin $branch
        if ($LASTEXITCODE -ne 0) {
            Write-Warning "git push failed (remote moved?). Tell the agent: RUN_ID=$RunId is ready but push was rejected — it will realign. Fallback: paste acceptance-result.json into the chat."
        }
    }
} else {
    Write-Host "==> -NoCommit: evidence left in the working tree only. Paste acceptance-result.json to the agent if needed."
}

Write-Host ""
Write-Host "=== ACCEPTANCE RESULT: $overall (run_id=$RunId commit=$($fullSha.Substring(0,12))) ==="
foreach ($item in $items) {
    Write-Host ("  [{0}] {1}" -f $item.result, $item.id)
}
Write-Host "Tell the agent: RUN_ID=$RunId -> $overall"
if ($overall -ne 'PASS') { exit 1 } else { exit 0 }
