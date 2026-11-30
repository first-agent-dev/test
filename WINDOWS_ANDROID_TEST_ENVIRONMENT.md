# Windows Android test environment (VS Code + PowerShell)

This sets up the repository's pinned Android toolchain without requiring Android Studio. Run commands in **VS Code's PowerShell terminal**, not Bash. Keep your existing checkout and any local SDK intact; only use the example paths below if they match your machine.

## 1. Choose the checkout and SDK locations

```powershell
$RepoRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\test'
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
Set-Location $RepoRoot
```

If cloning a fresh checkout instead, choose a parent folder and clone there (do not clone over an existing directory):

```powershell
$GitHubRoot = 'C:\Users\<your-user>\Documents\GitHub'
New-Item -ItemType Directory -Force $GitHubRoot | Out-Null
Set-Location $GitHubRoot
git clone https://github.com/first-agent-dev/test.git
$RepoRoot = Join-Path $GitHubRoot 'test'
Set-Location $RepoRoot
```

Use a stable, short path for the SDK. The repository-specific paths are examples; substitute your own locations consistently.

## 2. Install prerequisites

Install Git for Windows (provides Bash), Eclipse Temurin JDK 17, and Python 3.12 with winget:

```powershell
winget install --id Git.Git -e
winget install --id EclipseAdoptium.Temurin.17.JDK -e
winget install --id Python.Python.3.12 -e
```

Restart VS Code after installation so its integrated terminal inherits the updated PATH. Verify:

```powershell
git --version
java -version
python --version
```

`java -version` must report version 17. The gate uses Python and Git Bash; Gradle uses the repository's pinned wrapper. Android Studio is optional, not required.

## 3. Install Android command-line tools

If `$SdkRoot\cmdline-tools\latest\bin\sdkmanager.bat` is not already installed, download the **Command line tools only for Windows** ZIP from the official Android Studio downloads page: <https://developer.android.com/studio#command-line-tools-only>. Save it as `commandlinetools-win.zip` in your Downloads folder. The archive is versioned by Google, while the project package IDs below are explicitly pinned.

```powershell
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
$ZipPath = Join-Path $HOME 'Downloads\commandlinetools-win.zip'
$ExtractRoot = Join-Path $env:TEMP 'android-command-line-tools-install'
$LatestTools = Join-Path $SdkRoot 'cmdline-tools\latest'
$SdkManager = Join-Path $LatestTools 'bin\sdkmanager.bat'
if (Test-Path $SdkManager) {
    Write-Host "Using existing command-line tools: $SdkManager"
} elseif (Test-Path $LatestTools) {
    throw "An incomplete tools folder already exists at $LatestTools; inspect it before changing anything."
} else {
    if (-not (Test-Path $ZipPath)) { throw "Download the official Windows command-line-tools ZIP to $ZipPath first." }
    Expand-Archive -LiteralPath $ZipPath -DestinationPath $ExtractRoot -Force
    if (-not (Test-Path (Join-Path $ExtractRoot 'cmdline-tools\bin\sdkmanager.bat'))) { throw 'Unexpected ZIP layout: cmdline-tools\bin\sdkmanager.bat was not found.' }
    New-Item -ItemType Directory -Force (Split-Path $LatestTools) | Out-Null
    Move-Item -LiteralPath (Join-Path $ExtractRoot 'cmdline-tools') -Destination $LatestTools
}
```

Set SDK variables for **this PowerShell session** and install the exact packages needed for build plus the API 37 emulator:

```powershell
$env:ANDROID_HOME = $SdkRoot
$env:ANDROID_SDK_ROOT = $SdkRoot
$SdkManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
& $SdkManager --licenses
if ($LASTEXITCODE -ne 0) { throw "sdkmanager --licenses failed: $LASTEXITCODE" }
& $SdkManager --install 'platform-tools' 'platforms;android-37.0' 'build-tools;37.0.0' 'ndk;27.2.12479018' 'cmake;3.22.1' 'emulator' 'system-images;android-37.0;google_apis;x86_64'
if ($LASTEXITCODE -ne 0) { throw "SDK package installation failed: $LASTEXITCODE" }
```

The SDK pins match the repository: Android platform `37.0`, Build Tools `37.0.0`, NDK `27.2.12479018`, and CMake `3.22.1`. Install licenses interactively and accept each prompt. Setting both variables in the terminal is intentional: child Python, Git Bash, and Gradle processes must inherit the same SDK path. The full-gate command below accepts `--sdk` and explicitly forwards both variables; do not depend on a `local.properties` file.

### Persist SDK environment variables for this Windows account

The setup is intentionally split into short checkpoints: each command prints a result, so it is clear which part is taking time. Run them in the same PowerShell window. These settings are saved for the current Windows user; the commands also update the current session so child gate processes see them immediately. On another PC, change only `$SdkRoot` to that PC's SDK location.

1. Set the machine-specific SDK root and confirm the expected ADB file exists. `True` means continue; a missing file stops with an error.

```powershell
$SdkRoot='D:\Android\Sdk'; $Adb=Join-Path $SdkRoot 'platform-tools\adb.exe'; if(-not(Test-Path -LiteralPath $Adb)){throw "ADB not found: $Adb"}; Write-Host "ADB file found: $Adb"
```

2. Persist both Android SDK variables for the current user and set them in this PowerShell process.

```powershell
[Environment]::SetEnvironmentVariable('ANDROID_HOME',$SdkRoot,'User'); [Environment]::SetEnvironmentVariable('ANDROID_SDK_ROOT',$SdkRoot,'User'); $env:ANDROID_HOME=$SdkRoot; $env:ANDROID_SDK_ROOT=$SdkRoot; Write-Host "ANDROID_HOME and ANDROID_SDK_ROOT set to $SdkRoot"
```

3. Add this SDK's `platform-tools` to the current user's `Path`, preserving existing entries and avoiding an exact duplicate. The command also prepends it to this terminal's `Path`.

```powershell
$PlatformTools=Split-Path -Parent $Adb; $UserPath=[Environment]::GetEnvironmentVariable('Path','User'); if(($UserPath -split ';') -notcontains $PlatformTools){$NewUserPath=if([string]::IsNullOrWhiteSpace($UserPath)){$PlatformTools}else{"$PlatformTools;$UserPath"}; [Environment]::SetEnvironmentVariable('Path',$NewUserPath,'User')}; if(($env:Path -split ';') -notcontains $PlatformTools){$env:Path="$PlatformTools;$env:Path"}; Write-Host "platform-tools added: $PlatformTools"
```

4. Probe ADB separately. This should print its version promptly; if it stalls, the issue is the ADB executable/startup, not the environment-variable writes.

```powershell
& $Adb version
if ($LASTEXITCODE -ne 0) { throw "adb version failed: $LASTEXITCODE" }
```

Then run the local gate from the repository root, passing this exact SDK's ADB path:

```powershell
.\.github\scripts\run_i02_hev_acceptance.ps1 --adb "$Adb"
```

`D:\Android\Sdk` is only the example for the current PC; change `$SdkRoot` in step 1 on another PC. These are per-user Windows settings, not repository settings. The current terminal is updated immediately; restart VS Code for other/new VS Code terminals to inherit the saved settings. After `platform-tools` is on `Path`, `Get-Command adb.exe` can locate ADB, but always pass `$Adb` to the gate so it cannot select ADB from a different SDK. Do not set a custom `$env:adb` and expect `Get-Command` to use it: command discovery searches `Path`, while this gate accepts the explicit `--adb` argument.

## 4. Enable Windows hypervisor acceleration and create the AVD

In an **Administrator PowerShell** terminal, enable Windows Hypervisor Platform, then restart Windows if prompted (and ensure CPU virtualization is enabled in firmware):

```powershell
Enable-WindowsOptionalFeature -Online -FeatureName HypervisorPlatform -All
```

Back in the normal VS Code PowerShell, create the API 37 Google APIs x86_64 AVD only if it does not already exist:

```powershell
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
$env:ANDROID_HOME = $SdkRoot
$env:ANDROID_SDK_ROOT = $SdkRoot
$AvdManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\avdmanager.bat'
$AvdPath = Join-Path $HOME '.android\avd\i02-api37.avd'
if (-not (Test-Path $AvdPath)) {
    @('no') | & $AvdManager create avd --name 'i02-api37' --package 'system-images;android-37.0;google_apis;x86_64' --device 'pixel_2'
    if ($LASTEXITCODE -ne 0) { throw "AVD creation failed: $LASTEXITCODE" }
} else {
    Write-Host 'i02-api37 already exists; keeping the existing AVD.'
}
```

Start the AVD only if `emulator-5554` is not already running (avoid launching a duplicate emulator):

```powershell
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
$Adb = Join-Path $SdkRoot 'platform-tools\adb.exe'
$Emulator = Join-Path $SdkRoot 'emulator\emulator.exe'
$Devices = & $Adb devices
$EmulatorRow = $Devices | Where-Object { $_ -match '^emulator-5554\s+' }
if ($EmulatorRow -and $EmulatorRow -notmatch '^emulator-5554\s+device\b') { throw "emulator-5554 exists but is not ready: $EmulatorRow" }
if (-not $EmulatorRow) {
    Start-Process -FilePath $Emulator -ArgumentList @('-avd', 'i02-api37', '-no-snapshot', '-no-boot-anim', '-gpu', 'auto')
}
& $Adb -s emulator-5554 wait-for-device
$Booted = $false
for ($Attempt = 0; $Attempt -lt 120; $Attempt++) {
    if ((& $Adb -s emulator-5554 shell getprop sys.boot_completed).Trim() -eq '1') { $Booted = $true; break }
    Start-Sleep -Seconds 2
}
if (-not $Booted) { throw 'emulator-5554 did not finish booting within 240 seconds.' }
$Api = (& $Adb -s emulator-5554 shell getprop ro.build.version.sdk).Trim()
if ($Api -ne '37') { throw "Expected API 37, got API $Api." }
& $Adb devices -l
```

Confirm the device row says `device`, not `offline` or `unauthorized`. If the emulator window closes immediately, run `& $Emulator -avd i02-api37 -no-snapshot -no-boot-anim -gpu auto -verbose` in the foreground to expose the fatal startup message; `Start-Process` hides that diagnostic. The full gate itself waits for Android's boot broadcast queues to become idle before starting the VPN mutation phase.

## 5. Run the full I02 gate

From the repository root, run the Windows-aware Python orchestrator—not the `.sh` file directly. This is the strict full gate: it preserves the existing test selectors, runs the VPN preflight/mutation sequence and then the complete Android acceptance selector suite.

```powershell
$RepoRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\test'
$SdkRoot = 'C:\Users\r.kolomeichuk.ao\Documents\GitHub\Android'
Set-Location $RepoRoot
$Adb = Join-Path $SdkRoot 'platform-tools\adb.exe'
$GitBash = 'C:\Program Files\Git\bin\bash.exe'
python .github/scripts/run_i02_hev_acceptance.py --sdk $SdkRoot --adb $Adb --bash $GitBash
```

Change only the paths to match your installation. `--bash` is optional if the orchestrator discovers Git for Windows automatically. The `--sdk` option is explicit by design; when omitted, the orchestrator infers the SDK from `--adb` if it is under `platform-tools`, then falls back to `ANDROID_HOME`/`ANDROID_SDK_ROOT`. It validates the SDK directory before touching the emulator and passes the same root to Bash and Gradle. A missing SDK now fails immediately with a setup error instead of later appearing as a zero-JUnit test failure.

The gate can take a while. Do not interrupt it between mutation and restoration phases. At completion, the script reports the published log-bundle path; inspect that bundle's `run-manifest.json` and exact JUnit XML before interpreting the result. A Gradle configuration/setup failure is not an assertion failure and is not evidence that the Android product passed or failed. The emulator gate is still emulator-only evidence; it does not replace the signed I02 release, Nothing Phone (3a) testing, or the other roadmap exit criteria.
