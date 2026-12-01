<#
.SYNOPSIS
  Build debug APK, install to a USB-attached Android device (e.g. Nothing Phone 3a),
  capture bounded diagnostics, and optionally commit sanitized logs with [skip ci].
#>
param(
    [string]$Adb = "D:\Android\Sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
    [switch]$CommitLogs
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $Adb)) {
    Write-Error "adb not found at '$Adb'. Pass -Adb '<real-path-to-adb.exe>'."
    exit 1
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
$sha = (git rev-parse --short=12 HEAD).Trim()
$logDir = "worklogs\android-dpi-tg-bypass\acceptance\run-logs\usb-$timestamp"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$deviceModel = (& $Adb shell getprop ro.product.model).Trim()
$androidRel = (& $Adb shell getprop ro.build.version.release).Trim()
$androidSdk = (& $Adb shell getprop ro.build.version.sdk).Trim()

$manifest = [ordered]@{
    type           = "usb-dogfood"
    timestamp_utc  = $timestamp
    source_commit  = $sha
    device_model   = $deviceModel
    android_rel    = $androidRel
    android_sdk    = $androidSdk
    apk_path       = $apkPath
}
$manifest | ConvertTo-Json | Set-Content -Encoding UTF8 (Join-Path $logDir "run-manifest.json")

Write-Host "==> Capturing bounded logcat (last 500 lines) to $logDir\logcat.txt..."
& $Adb logcat -d -t 500 | Set-Content -Encoding UTF8 (Join-Path $logDir "logcat.txt")
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "==> Done! Logs saved to $logDir"

if ($CommitLogs) {
    Write-Host "==> Committing USB dogfood logs with [skip ci]..."
    git add $logDir
    git commit -m "test logs: usb $timestamp $sha [skip ci]"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    git push origin HEAD
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
