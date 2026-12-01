---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I03
Roadmap-ID: RM-android-bypass
status: IN_PROGRESS
dependencies: [RM-android-bypass-I02]
---

# I03 — Pipeline, SDK 35 & Architecture Refactor (R1–R3)

## Goal and completion conditions

Transition the project from the slow, flaky API-37 CI-emulator loop to the **Hybrid Testing & Development Pipeline** (fast JVM TDD + headless instrumentation + real-device USB dogfooding), fix the three architectural defects verified in the I02 codebase, and verify the live DPI contour (Proxy + VPN/HEV + candidate recovery) on **Nothing Phone (3a)** over both Wi-Fi and cellular before activating Telegram (I04).

I03 is complete when all binary exit criteria pass:
1. **R1 (Pipeline & SDK 35):** `compileSdk = 35`, `targetSdk = 35`, `minSdk = 29` across Gradle, SDK scripts, release workflow, and Python SDK tests; push/PR CI runs only fast JVM tests + `lintDebug` + `assembleDebug` and passes green; heavy emulator/mutation jobs are manual `workflow_dispatch`; `.github/scripts/run_usb_dogfood.ps1` builds, installs via `adb install -r`, and captures bounded logs.
2. **R2 (Architecture Refactor via JVM TDD):** All three architectural contracts pass red→green JVM unit/contract tests (with JVM mutation kill + restore):
   - `PresetStore` persists canonical JSON (`schemaVersion`, `engineRevision`, `label`, `canonicalArgv`, `sourceProvenance`) and rejects/falls back on mismatch or legacy unversioned prefs.
   - `ByedpiEngineService` survives Recents swipe (`stopWithTask="false"`, `onTaskRemoved` does not stop an active engine) and `VpnModeService` detects unexpected upstream `:engine` loss and transitions truthfully out of `READY`.
   - `DpiController` owns Proxy/VPN/candidate orchestration and timers headlessly; `MainActivity.kt` is reduced to a thin view layer (≤ 300 lines, zero timers/executors/orchestration logic) while preserving existing `TEST_SEAM_PREFS` hooks.
3. **R3 (Live Device Proof):** `app-debug.apk` is installed via USB on Nothing Phone (3a) and passes the real-device DPI checklist on Wi-Fi and cellular separately, recorded in `ledger.md` and `e2e/`.

## Scope

- Gradle/SDK/CI/release files: `app/build.gradle.kts`, `.github/scripts/ensure_android_sdk_packages.sh`, `.github/workflows/android-ci.yml`, `.github/workflows/android-release.yml`, `worklogs/android-dpi-tg-bypass/acceptance/tests/test_android_sdk_packages.py`.
- USB dogfooding script: `.github/scripts/run_usb_dogfood.ps1`.
- Kotlin architecture refactor: `PresetStore.kt`, `DpiController.kt`, refactored `MainActivity.kt`, `AndroidManifest.xml`, `ByedpiEngineService.kt`, `VpnModeService.kt`.
- Real-device verification on Nothing Phone (3a).

## Non-goals

- Implementing Telegram MTProto↔WS relay (owned by I04).
- Autonomous strategy search / auto-switch (owned by I05).
- Changing ByeDPI (`e2684772…`) or HEV (`867e1e59…`) pinned native revisions.
- Rewriting all existing Espresso tests (keep only minimal UI smoke; new logic is verified via JVM TDD + headless instrumentation).

## Architectural invariants for this increment

- **ARCH-1 (Thin Activity):** `MainActivity` owns only view binding, rendering state from `DpiController`, and forwarding user clicks/system intents (≤ 300 lines). No timers, executors, `SharedPreferences` business logic, or service orchestration in `Activity`.
- **ARCH-2 (Typed Persistence — INV4):** Persisted presets must store `schemaVersion: 1`, `engineRevision`, `label`, `canonicalArgv`, and inert `sourceProvenance`. Any revision/schema mismatch, corrupt JSON, or legacy unversioned `CONFIG_PREFS` entry must invalidate the stored preset and fall back cleanly to `neutral-default` with a visible warning.
- **ARCH-3 (Background Survival — INV7):** Swiping the app from Recents must not kill `:engine` while Proxy or VPN is active (`stopWithTask="false"`, `onTaskRemoved` does not request stop). If the local SOCKS upstream dies while VPN is active, `VpnModeService` must surface a truthful error/stopped state rather than silently blackholing traffic.
- **ARCH-4 (Fast Deterministic CI — INV8):** Push/PR CI runs only deterministic, fast checks (JVM unit/contract tests + `lintDebug` + `assembleDebug`). Mutation testing runs on the JVM layer, not via repeated emulator APK rebuilds.

## Traceability and TDD contracts

| TEST-ID | CT-ID | Layer | Planned selector / command |
|---|---|---|---|
| TEST-I03-R1.1 | CT-I03-R1.1 | JVM / Build | `gradle :app:lintDebug :app:assembleDebug :app:testDebugUnitTest` + `python3 -m unittest test_android_sdk_packages` (SDK 35) |
| TEST-I03-R2.1 | CT-I03-R2.1 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.PresetStoreTest.*'` |
| TEST-I03-R2.2 | CT-I03-R2.2 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest.*'` |
| TEST-I03-R2.3 | CT-I03-R2.3 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.DpiControllerTest.*'` |
| TEST-I03-R3.1 | CT-I03-R3.1 | Device USB | USB dogfooding checklist on Nothing Phone (3a) (Wi-Fi + cellular separately) |

## Slices

### SLICE-I03-R1: Pipeline & SDK 35 stabilization

INTENT: Eliminate CI-emulator flakiness, align all SDK references to API 35 (`minSdk = 29`), and establish a fast push/PR gate + one-command USB dogfooding script.
PRODUCTION PRODUCER: `app/build.gradle.kts`, `.github/scripts/ensure_android_sdk_packages.sh`, `.github/workflows/android-ci.yml`, `.github/workflows/android-release.yml`, `.github/scripts/run_usb_dogfood.ps1`.
REAL CALLER / EDGE: GitHub push/PR triggers fast `jvm-and-build` job; Windows PowerShell invokes `run_usb_dogfood.ps1` against Nothing Phone (3a).

CONTRACTS:
- **CT-I03-R1.1 [CONSTRAINT] INV: INV8** — `compileSdk = 35` (no `compileSdkMinor`), `targetSdk = 35`, `buildToolsVersion = "35.0.0"`, `minSdk = 29`. All SDK bootstrap scripts, release `apksigner` path, and `test_android_sdk_packages.py` match API 35. Push/PR CI executes only JVM tests, `lintDebug`, and `assembleDebug`; emulator/mutation jobs run only on manual `workflow_dispatch`.

STEPS:
- [ ] **STEP-I03-R1.1:** Update `app/build.gradle.kts` (`compileSdk = 35`, remove `compileSdkMinor`, `buildToolsVersion = "35.0.0"`, `targetSdk = 35`, keep `minSdk = 29`), `.github/scripts/ensure_android_sdk_packages.sh` (`platforms;android-35`, `build-tools;35.0.0`), `.github/workflows/android-release.yml` (`android-35` / `35.0.0`), and `test_android_sdk_packages.py`. Verify `test_android_sdk_packages` passes.
- [ ] **STEP-I03-R1.2:** Update `.github/workflows/android-ci.yml` so `push`/`pull_request` runs only `jvm-and-build` (fast gate), while `emulator-acceptance` and `q29-diagnostic` run only on `workflow_dispatch` (using API 35 image).
- [ ] **STEP-I03-R1.3:** Add `.github/scripts/run_usb_dogfood.ps1` with parameters `--adb <path>` and optional `--commit-logs`: wraps execution in `$ErrorActionPreference = 'Stop'`, checks `$LASTEXITCODE` after `.\gradlew.bat :app:assembleDebug` and `adb install -r`, captures bounded `adb logcat -d -t 500` into `worklogs/android-dpi-tg-bypass/acceptance/run-logs/usb-<timestamp>/`, and optionally commits sanitized logs with `[skip ci]`.

### SLICE-I03-R2: Architectural refactor (JVM TDD)

INTENT: Close the INV4 raw-`argv` persistence gap, fix `:engine` task-removal death + VPN upstream loss, and extract headless `DpiController` from `MainActivity.kt` (1,218 lines → ≤ 300 lines).
PRODUCTION PRODUCER: `PresetStore.kt`, `ByedpiEngineService.kt`, `VpnModeService.kt`, `AndroidManifest.xml`, `DpiController.kt`, `MainActivity.kt`.
REAL CALLER / EDGE: `DpiController` calls `PresetStore` and service clients; `MainActivity` renders `DpiController` state; Android system invokes `onTaskRemoved` and VPN upstream socket close.

CONTRACTS:
- **CT-I03-R2.1 [CONSTRAINT] INV: INV4** — `PresetStore` serializes/deserializes canonical JSON `{schemaVersion: 1, engineRevision, label, canonicalArgv, sourceProvenance}`. Loading a preset with mismatched `engineRevision`, unknown `schemaVersion`, corrupt JSON, or legacy unversioned keys rejects it, returns `neutral-default`, and surfaces a visible warning.
- **CT-I03-R2.2 [PRESERVATION] INV: INV7** — `ByedpiEngineService` declares `android:stopWithTask="false"` in `AndroidManifest.xml` and does **not** stop an active engine in `onTaskRemoved()`. When `VpnModeService` is `READY`, a bounded periodic/event upstream-loss check detects a dead local SOCKS listener and transitions VPN truthfully out of `READY` to a failed/stopped state.
- **CT-I03-R2.3 [PRESERVATION] INV: INV7** — `DpiController` owns Proxy/VPN/candidate state transitions, generation tokens, and recovery timers independently of `Activity` lifecycle (preserving `TEST_SEAM_PREFS` hooks). Recreating `MainActivity` immediately renders live state without losing running status or triggering duplicate starts. `MainActivity.kt` stays ≤ 300 lines.

STEPS:
- [ ] **STEP-I03-R2.1 (`PresetStore`):** Write RED JVM tests (`PresetStoreTest`: round-trip valid preset, reject wrong `engineRevision`, reject unknown `schemaVersion`, reject corrupt JSON, reject legacy unversioned keys → fallback to `neutral-default` + warning). Implement `PresetStore.kt`, wire into `MainActivity.kt`, verify GREEN + JVM mutation kill.
- [ ] **STEP-I03-R2.2 (`:engine` survival & VPN upstream health):** Write RED JVM tests (`EngineVpnSurvivalTest`: manifest `stopWithTask="false"`, `ByedpiEngineService` does not stop on `onTaskRemoved`, VPN upstream-loss transition moves `READY` → `FAILED`/cleanup). Update `AndroidManifest.xml`, `ByedpiEngineService.kt` (remove stop-on-`onTaskRemoved`), and `VpnModeService.kt` (upstream-loss detection), verify GREEN + JVM mutation kill.
- [ ] **STEP-I03-R2.3 (`DpiController` & thin `MainActivity`):** Write RED JVM tests (`DpiControllerTest`: state survives view detach/reattach, generation-token stale callback rejection, candidate start/timeout/cancel/recovery state machine). Implement `DpiController.kt`, slim `MainActivity.kt` to ≤ 300 lines, verify GREEN + `:app:lintDebug :app:assembleDebug` + JVM mutation kill.

### SLICE-I03-R3: Nothing Phone (3a) USB dogfooding & I02/I03 closeout

INTENT: Validate real-world DPI + VPN behavior on the target hardware over Wi-Fi and cellular before activating Telegram (I04).
REAL CALLER / EDGE: User operating the installed APK on Nothing Phone (3a), including Recents swipe and Android Settings VPN revoke.

CONTRACTS:
- **CT-I03-R3.1 [FUNCTIONAL] INV: INV1 / INV7** — On Nothing Phone (3a) (Wi-Fi and cellular separately): import strategy → Start Proxy → Start VPN (consent) → real traffic flows → swipe app from Recents (VPN & Proxy stay alive) → revoke VPN in Android Settings (UI honestly shows stopped) → candidate test restores prior state.

STEPS:
- [ ] **STEP-I03-R3.1:** Run `run_usb_dogfood.ps1` to install `app-debug.apk` on Nothing Phone (3a) and execute the R3 checklist on Wi-Fi and cellular. Record findings in `ledger.md` and `e2e/`.
- [ ] **STEP-I03-R3.2:** Fix any device-discovered defects, then mark I03 COMPLETE and activate I04 (Telegram contour).
