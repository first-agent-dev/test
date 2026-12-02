<#
.SYNOPSIS
  Build debug APK, install to a USB-attached Android device (e.g. Nothing Phone 3a),
  capture bounded diagnostics, and optionally commit sanitized logs with [skip ci].

.DESCRIPTION
  Device selection is explicit. adb honours the ANDROID_SERIAL environment variable, and every
  harness script in this repository defaults it to emulator-5554
  (publish_android_test_logs.py:722, run_android_acceptance.sh:101, run_vpn_acceptance_mutations.py:173),
  so an inherited value silently retargets a USB dogfood run to a stopped emulator and fails with
  "adb.exe: device 'emulator-5554' not found". This script pins the serial for itself and for every
  child process, verifies the device is attached and ready BEFORE building, and records the serial
  it actually used in the manifest.

  Source provenance is captured BEFORE the build and follows the repository standard set by
  publish_android_test_logs.py:snapshot_source_provenance (commit + branch + tree cleanliness),
  because a bare short SHA cannot answer "which branch was this APK built from?". The first
  usb-dogfood manifest (run-logs/usb-20261201T141405Z) records source_commit 7617b7cf237e, which
  resolves to no object in this repository, so that device evidence cannot be tied to any source.
  Pass -ExpectBranch to fail fast instead of building the wrong branch: single-branch clones
  (remote.origin.fetch pinned to one ref) keep a stale origin/<other-branch>, so switching branch
  and pulling can report 'Already up to date' while the tip never moved.

.EXAMPLE
  # Physical USB phone, current branch, with launch and log publication:
  .\.github\scripts\run_usb_dogfood.ps1 -ExpectBranch arena/30be8868-test -Launch -CommitLogs

  # A specific device, when a phone and an emulator are attached at the same time:
  .\.github\scripts\run_usb_dogfood.ps1 -Serial 00151157P001599 -Launch
#>
param(
    [string]$Adb = "D:\Android\Sdk\platform-tools\adb.exe",
    [string]$Serial = "",
    [string]$Package = "io.github.firstagentdev.byezapret",
    [switch]$SkipBuild,
    [switch]$CleanInstall,
    [switch]$Launch,
    [switch]$CommitLogs,
    [string]$ExpectBranch = ""
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Adb)) {
    Write-Error "adb not found at '$Adb'. Pass -Adb '<real-path-to-adb.exe>'."
    exit 1
}

# ---- source provenance, captured before anything is built ----
$sha = (git rev-parse --short=12 HEAD).Trim()
$fullSha = (git rev-parse HEAD).Trim()
$branch = (git rev-parse --abbrev-ref HEAD).Trim()
$dirtyPaths = @(git status --porcelain)
$treeClean = ($dirtyPaths.Count -eq 0)

Write-Host "==> Source: branch '$branch' commit $sha (clean tree: $treeClean)"

if ($ExpectBranch -and ($branch -ne $ExpectBranch)) {
    Write-Error "On branch '$branch' but -ExpectBranch '$ExpectBranch' was requested. Fetch it explicitly: git fetch origin refs/heads/${ExpectBranch}:refs/remotes/origin/${ExpectBranch} ; then git switch ${ExpectBranch} ; git merge --ff-only origin/${ExpectBranch}"
    exit 1
}

if (-not $treeClean) {
    Write-Warning "Working tree has $($dirtyPaths.Count) uncommitted path(s): the APK will NOT correspond to source_commit $sha."
}

if ($SkipBuild) {
    Write-Warning "-SkipBuild: the APK on disk may come from any earlier commit or branch. The source fields below describe the current checkout, not the APK."
}

# ---- pin the device before building, so no work is wasted on a missing target ----
if ($Serial) {
    # Overrides any inherited ANDROID_SERIAL for this process and its children (adb, Gradle/AGP).
    $env:ANDROID_SERIAL = $Serial
}

Write-Host "==> Resolving ADB target device..."
$deviceRows = @(& $Adb devices | Select-Object -Skip 1 | Where-Object { "$_".Trim().Length -gt 0 })
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$readySerials = @($deviceRows | Where-Object { "$_" -match '^\S+\s+device(\s|$)' } | ForEach-Object { ("$_" -split '\s+')[0] })

if ($readySerials.Count -eq 0) {
    if ($deviceRows.Count -gt 0) {
        & $Adb devices -l
        Write-Error "No device is in the 'device' state. Attached but unusable: $($deviceRows -join ' | '). Accept the RSA prompt on the phone, or fix the cable/port."
    }
    else {
        Write-Error "No ADB device attached at all. Connect the phone over USB, enable USB debugging, and accept the RSA prompt."
    }
    exit 1
}

if ($Serial) {
    if ($readySerials -notcontains $Serial) {
        & $Adb devices -l
        $listed = if ($readySerials.Count -gt 0) { $readySerials -join ', ' } else { 'none' }
        Write-Error "Device '$Serial' is not attached and ready (ready devices: $listed). Pass -Serial <id> from 'adb devices -l'."
        exit 1
    }
}
else {
    # No -Serial: prefer the physical USB device over an emulator, since an inherited
    # ANDROID_SERIAL=emulator-5554 is exactly what makes USB dogfood runs fail.
    $usbSerials = @($readySerials | Where-Object { "$_" -notmatch '^emulator-' })
    if ($usbSerials.Count -eq 1) {
        $Serial = $usbSerials[0]
    }
    elseif ($readySerials.Count -eq 1) {
        $Serial = $readySerials[0]
    }
    else {
        & $Adb devices -l
        Write-Error "Cannot pick one device automatically: $($readySerials.Count) are ready ($($readySerials -join ', ')). Pass -Serial <id>."
        exit 1
    }
    $env:ANDROID_SERIAL = $Serial
}

Write-Host "==> Target device: $Serial (ANDROID_SERIAL pinned for child processes)"
& $Adb -s $Serial devices -l
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if (-not $SkipBuild) {
    Write-Host "==> Building debug APK..."
    .\gradlew.bat :app:assembleDebug
    if ($LASTEXITCODE -ne 0) {
        Write-Error "Gradle :app:assembleDebug failed with exit code $LASTEXITCODE"
        exit $LASTEXITCODE
    }
}

$apkPath = "app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path -LiteralPath $apkPath)) {
    Write-Error "APK not found at '$apkPath'."
    exit 1
}

# APK identity, so a stale artifact from an earlier commit/branch is detectable after the fact.
$apkItem = Get-Item -LiteralPath $apkPath
$apkSha256 = (Get-FileHash -LiteralPath $apkPath -Algorithm SHA256).Hash.ToLowerInvariant()
$apkModifiedUtc = $apkItem.LastWriteTimeUtc.ToString("yyyy-MM-ddTHH:mm:ssZ")

if ($CleanInstall) {
    Write-Warning "-CleanInstall wipes app data: secret, CF-domain list and h2MediaEnabled revert to defaults. State is NOT comparable with previous runs unless reconfigured."
    Write-Host "==> Uninstalling $Package (ignored if absent)..."
    & $Adb -s $Serial uninstall $Package | Out-Null
}

Write-Host "==> Installing $apkPath via adb install -r..."
& $Adb -s $Serial install -r $apkPath
if ($LASTEXITCODE -ne 0) {
    Write-Error "adb install -r failed with exit code $LASTEXITCODE"
    exit $LASTEXITCODE
}

if ($Launch) {
    Write-Host "==> Clearing logcat and launching $Package..."
    & $Adb -s $Serial logcat -c
    & $Adb -s $Serial shell monkey -p $Package -c android.intent.category.LAUNCHER 1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Write-Error "monkey launch failed with exit code $LASTEXITCODE"
        exit $LASTEXITCODE
    }
}

$timestamp = (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
$logDir = "worklogs\android-dpi-tg-bypass\acceptance\run-logs\usb-$timestamp"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$deviceModel = (& $Adb -s $Serial shell getprop ro.product.model).Trim()
$androidRel = (& $Adb -s $Serial shell getprop ro.build.version.release).Trim()
$androidSdk = (& $Adb -s $Serial shell getprop ro.build.version.sdk).Trim()

$manifest = [ordered]@{
    type                  = "usb-dogfood"
    timestamp_utc         = $timestamp
    source_commit         = $sha
    source_commit_full    = $fullSha
    source_branch         = $branch
    source_tree_clean     = $treeClean
    dirty_paths           = @($dirtyPaths | Select-Object -First 20)
    apk_built_by_this_run = (-not $SkipBuild)
    apk_path              = $apkPath
    apk_sha256            = $apkSha256
    apk_modified_utc      = $apkModifiedUtc
    android_serial        = $Serial
    package               = $Package
    clean_install         = [bool]$CleanInstall
    launched              = [bool]$Launch
    device_model          = $deviceModel
    android_rel           = $androidRel
    android_sdk           = $androidSdk
}
$manifest | ConvertTo-Json -Depth 4 | Set-Content -Encoding UTF8 (Join-Path $logDir "run-manifest.json")

Write-Host "==> Capturing bounded logcat (last 500 lines) to $logDir\logcat.txt..."
& $Adb -s $Serial logcat -d -t 500 | Set-Content -Encoding UTF8 (Join-Path $logDir "logcat.txt")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# The TG contour log is the evidence that matters for I04 (session outcome lines carry
# via=, close=, up=, down=, setupMs=, dur=, the exception class in error= and, since
# CT-I04-6.1, attempts=[KIND/route/stage/elapsedMs/ok|fail: ...] per upstream dial).
Write-Host "==> Capturing TG-contour logcat to $logDir\logcat-tgrelay.txt..."
& $Adb -s $Serial logcat -d -t 500 -s TgRelayService:V VpnModeService:V AndroidRuntime:E | Set-Content -Encoding UTF8 (Join-Path $logDir "logcat-tgrelay.txt")

Write-Host "==> Done! Logs saved to $logDir (branch '$branch', commit $sha, clean: $treeClean, device: $Serial)"

if ($CommitLogs) {
    Write-Host "==> Committing USB dogfood logs with [skip ci]..."
    git add $logDir
    git commit -m "test logs: usb $timestamp $sha [skip ci]"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    git push origin HEAD
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
