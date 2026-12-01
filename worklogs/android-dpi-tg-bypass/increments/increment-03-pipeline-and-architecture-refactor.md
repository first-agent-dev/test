---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I03
Roadmap-ID: RM-android-bypass
status: IN_PROGRESS
dependencies: [RM-android-bypass-I02]
---

# I03 — Pipeline, SDK 35 & Architecture Refactor (R1–R3)

## Goal and completion conditions

Transition the project from the slow, flaky API-37 CI-emulator loop to the **Hybrid Testing & Development Pipeline** (fast JVM TDD + headless instrumentation + real-device USB dogfooding), fix the three architectural defects discovered in the I02 implementation, and verify the live DPI contour (Proxy + VPN/HEV + candidate recovery) on **Nothing Phone (3a)** over both Wi-Fi and cellular before activating Telegram (I04).

I03 is complete when:
1. **R1 (Pipeline & SDK 35):** `compileSdk`/`targetSdk` = 35 (`minSdk` = 29 preserved), PR/push CI runs only fast JVM tests + `lintDebug` + `assembleDebug`, heavy emulator/mutation lanes are manual `workflow_dispatch`, and a one-command USB dogfooding script installs `debug APK` on Nothing Phone (3a) and captures/commits sanitized logs.
2. **R2 (Architecture Refactor via JVM TDD):** All three architectural contracts pass red→green JVM unit/contract tests (with JVM mutation verification):
   - Typed `PresetStore` persists canonical JSON with `schemaVersion` + `engineRevision` (no raw `argv` trusted without revision check).
   - `ByedpiEngineService` survives task removal (`stopWithTask="false"`) and `VpnModeService` detects/handles unexpected upstream `:engine` loss truthfully.
   - `MainActivity` is reduced to a thin view layer (≤ 250–300 lines, no timers/network/orchestration); all Proxy/VPN/candidate orchestration lives in a headless `DpiController`.
3. **R3 (Live Device Proof):** `app-debug.apk` (and `ByeZapret-RC-I02` / `RC-I03` signed APK) is installed via USB on Nothing Phone (3a) and passes the real-device DPI checklist on Wi-Fi and cellular, recorded in `ledger.md` and `e2e/`.

## Scope

- Gradle/SDK configuration (`compileSdk = 35`, `targetSdk = 35`, `minSdk = 29`).
- `.github/workflows/android-ci.yml` split into fast PR gate vs manual heavy gate.
- Local PowerShell/USB dogfooding helper for Nothing Phone (3a) (`adb install -r` + log bundle capture).
- Kotlin architecture refactor: `PresetStore`, `DpiController`, thin `MainActivity`, `ByedpiEngineService` task-removal survival, and `VpnModeService` upstream-loss handling.
- Real-device verification on Nothing Phone (3a).

## Non-goals

- Implementing Telegram MTProto↔WS relay (owned by I04).
- Autonomous strategy search / auto-switch (owned by I05).
- Changing ByeDPI or HEV pinned native revisions.
- Rewriting all existing Espresso tests (keep only minimal UI smoke; move logic verification to JVM + headless instrumentation).

## Architectural invariants for this increment

- **ARCH-1 (Thin Activity):** `MainActivity` owns only view binding, rendering state from `DpiController`, and forwarding user clicks/system intents. No timers, executors, `SharedPreferences` business logic, or service orchestration in `Activity`.
- **ARCH-2 (Typed Persistence — INV4):** Persisted presets/configs must store `schemaVersion`, `engineRevision`, canonical typed structure, and inert provenance. Any revision/schema mismatch must invalidate the stored preset and fall back cleanly to `neutral-default` with a visible warning.
- **ARCH-3 (Background Survival — INV7):** Swiping the app from Recents must not silently kill `:engine` while Proxy or VPN is active. If `:engine` terminates unexpectedly while VPN is active, `VpnModeService` must surface a truthful error/stopped state rather than silently blackholing traffic.
- **ARCH-4 (Fast Deterministic CI — INV8):** Push/PR CI runs only deterministic, fast checks (JVM unit/contract tests + `lintDebug` + `assembleDebug`). Mutation testing runs on the JVM layer, not via repeated emulator APK rebuilds.

## Traceability and TDD contracts

| TEST-ID | CT-ID | Layer | Planned selector / command |
|---|---|---|---|
| TEST-I03-R1.1 | CT-I03-R1.1 | JVM / Build | `gradle :app:lintDebug :app:assembleDebug :app:testDebugUnitTest` (on SDK 35) |
| TEST-I03-R2.1 | CT-I03-R2.1 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.PresetStoreTest.*'` |
| TEST-I03-R2.2 | CT-I03-R2.2 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.DpiControllerTest.*'` |
| TEST-I03-R2.3 | CT-I03-R2.3 | JVM TDD | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest.*'` |
| TEST-I03-R3.1 | CT-I03-R3.1 | Device USB | Manual + USB script checklist on Nothing Phone (3a) (Wi-Fi + cellular) |

## Slices

### SLICE-I03-R1: Pipeline & SDK 35 stabilization

INTENT: Eliminate CI-emulator flakiness and establish a fast, high-ROI feedback loop.
PRODUCTION PRODUCER: `app/build.gradle.kts`, `.github/workflows/android-ci.yml`, `.github/scripts/run_usb_dogfood.ps1`.

CONTRACTS:
- **CT-I03-R1.1 [CONSTRAINT] INV: INV8** — `compileSdk = 35`, `targetSdk = 35`, `minSdk = 29`. Push/PR CI executes JVM tests, `lintDebug`, and `assembleDebug` without blocking on emulator UI tests. Emulator/mutation jobs remain available via `workflow_dispatch`.

STEPS:
- [ ] **STEP-I03-R1.1:** Update `app/build.gradle.kts` and CI SDK bootstrap from API 37 to API 35 (`minSdk = 29` unchanged).
- [ ] **STEP-I03-R1.2:** Split `.github/workflows/android-ci.yml` into fast push/PR gate (`jvm-and-build`) and manual `workflow_dispatch` heavy gate.
- [ ] **STEP-I03-R1.3:** Add `.github/scripts/run_usb_dogfood.ps1` to build `debug APK`, `adb install -r` to Nothing Phone (3a), collect bounded logcat/state, and optionally commit sanitized logs with `[skip ci]`.

### SLICE-I03-R2: Architectural refactor (JVM TDD)

INTENT: Eliminate God-Activity, close the INV4 raw-`argv` persistence gap, and ensure background survival when swiped from Recents.
PRODUCTION PRODUCER: `PresetStore.kt`, `DpiController.kt`, refactored `MainActivity.kt`, `AndroidManifest.xml`, `ByedpiEngineService.kt`, `VpnModeService.kt`.

CONTRACTS:
- **CT-I03-R2.1 [CONSTRAINT] INV: INV4** — `PresetStore` serializes/deserializes canonical typed preset JSON including `schemaVersion` and `engineRevision`. Loading a preset with a mismatched `engineRevision`, unknown `schemaVersion`, or corrupt JSON rejects it, returns `neutral-default`, and surfaces a visible warning.
- **CT-I03-R2.2 [PRESERVATION] INV: INV7** — `DpiController` owns Proxy/VPN/candidate state transitions, generation tokens, and recovery timers independently of `Activity` lifecycle. Recreating `MainActivity` immediately renders the live state without losing running status or triggering duplicate starts.
- **CT-I03-R2.3 [PRESERVATION] INV: INV7** — `ByedpiEngineService` uses `android:stopWithTask="false"` and does not tear down an active engine on `onTaskRemoved`. If the local SOCKS upstream dies while VPN is active, `VpnModeService` detects it and transitions truthfully out of `READY`.

STEPS:
- [ ] **STEP-I03-R2.1:** Write red JVM tests (`PresetStoreTest`), implement `PresetStore`, verify green + JVM mutation kill.
- [ ] **STEP-I03-R2.2:** Write red JVM tests (`EngineVpnSurvivalTest`), remove `stopWithTask="true"` on `:engine`, add upstream-loss handling in `VpnModeService`, verify green.
- [ ] **STEP-I03-R2.3:** Write red JVM tests (`DpiControllerTest`), extract orchestration from `MainActivity` into `DpiController`, slim `MainActivity` to a thin view layer, verify green + `lintDebug` + `assembleDebug`.

### SLICE-I03-R3: Nothing Phone (3a) USB dogfooding & I02/I03 closeout

INTENT: Validate real-world DPI + VPN behavior on the target hardware over Wi-Fi and cellular.
REAL CALLER / EDGE: User operating the installed APK on Nothing Phone (3a), including Recents swipe and Android Settings VPN revoke.

CONTRACTS:
- **CT-I03-R3.1 [FUNCTIONAL] INV: INV1 / INV7** — On Nothing Phone (3a) (Wi-Fi and cellular separately): import strategy → Start Proxy → Start VPN (consent) → real traffic flows → swipe app from Recents (VPN/Proxy stay alive) → revoke VPN in Android Settings (UI honestly shows stopped) → candidate test restores prior state.

STEPS:
- [ ] **STEP-I03-R3.1:** Install `app-debug.apk` via USB on Nothing Phone (3a) and execute the R3 checklist on Wi-Fi and cellular. Record findings in `ledger.md` and `e2e/`.
- [ ] **STEP-I03-R3.2:** Fix any device-discovered defects, then mark I03 COMPLETE and activate I04 (Telegram contour).
