<#
.SYNOPSIS
  Build debug APK, install to a USB-attached Android device (e.g. Nothing Phone 3a),
  capture bounded diagnostics, and optionally commit sanitized logs with [skip ci].

.DESCRIPTION
  Source provenance is captured BEFORE the build and follows the repository standard set by
  publish_android_test_logs.py:snapshot_source_provenance (commit + branch + tree cleanliness),
  because a bare short SHA cannot answer "which branch was this APK built from?". The only
  pre-existing usb-dogfood manifest (run-logs/usb-20261201T141405Z) records
  source_commit 7617b7cf237e, which resolves to no object in this repository, so that device
  evidence cannot be tied to any source. Pass -ExpectBranch to fail fast instead of building
  the wrong branch: single-branch clones (remote.origin.fetch pinned to one ref) silently keep
  a stale origin/<other-branch>, so "switch branch + pull" may not fetch it at all.
#>
param(
    [string]$Adb = "D:\Android\Sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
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

Write-Host "==> Checking connected ADB device..."
& $Adb devices -l
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "==> Installing $apkPath via adb install -r..."
& $Adb install -r $apkPath
if ($LASTEXITCODE -ne 0) {
    Write-Error "adb install -r failed with exit code $LASTEXITCODE"
    exit $LASTEXITCODE
}

$timestamp = (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
$logDir = "worklogs\android-dpi-tg-bypass\acceptance\run-logs\usb-$timestamp"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$deviceModel = (& $Adb shell getprop ro.product.model).Trim()
$androidRel = (& $Adb shell getprop ro.build.version.release).Trim()
$androidSdk = (& $Adb shell getprop ro.build.version.sdk).Trim()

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
    device_model          = $deviceModel
    android_rel           = $androidRel
    android_sdk           = $androidSdk
}
$manifest | ConvertTo-Json -Depth 4 | Set-Content -Encoding UTF8 (Join-Path $logDir "run-manifest.json")

Write-Host "==> Capturing bounded logcat (last 500 lines) to $logDir\logcat.txt..."
& $Adb logcat -d -t 500 | Set-Content -Encoding UTF8 (Join-Path $logDir "logcat.txt")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "==> Done! Logs saved to $logDir (branch '$branch', commit $sha, clean: $treeClean)"

if ($CommitLogs) {
    Write-Host "==> Committing USB dogfood logs with [skip ci]..."
    git add $logDir
    git commit -m "test logs: usb $timestamp $sha [skip ci]"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    git push origin HEAD
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
