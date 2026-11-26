---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I02
Roadmap-ID: RM-android-bypass
status: BLOCKED
dependencies: [RM-android-bypass-I01]
---

# I02 — DPI contour foundation

## Goal and completion conditions

Provide the first real DPI user path: choose a validated built-in strategy, start either SOCKS-only Proxy mode or VPN/TUN mode, send traffic through the chosen path, inspect state, and safely return to the previous/neutral state. Include domain-only hostlist composition and a manual candidate test with durable snapshot/restore. I02 does **not** implement autonomous search or Telegram; it must not break a TG owner when one is added later.

I02 is complete only when every CT below passes its named acceptance test through its real UI/service caller, test sensitivity and bypass-edge checks pass, and the required device/integration evidence is recorded. Unit tests alone do not close a slice.

## Scope

- Pin and build the chosen ByeDPI + HEV dependencies for agreed ABIs; implement the smallest app-to-native/runtime seam needed by the real Proxy and VPN start actions.
- Validated strategy/hostlist data; plain canonical domains inside the app; reject malformed or unsupported data and retain last-good.
- User-visible start/stop/state/errors, Android VPN consent/revoke behavior, and serialized manual candidate test with recovery.
- Real request path via the started engine; clear distinction between probe evidence and YouTube playback evidence.

## Non-goals

TG bridge/runtime, automatic evolution/monitor/autoswitch, remote update delivery, YouTube playback certification, CIDR/IPSet, root, second DPI engine/process, arbitrary shell/native argument import. No claim that TLS, a generic HTTP response, or a proxy test proves YouTube playback.

## Constraints and current state

- `minSdk 28`; release ABI `arm64-v8a`, CI/emulator ABI `x86_64`; target/compile SDK 37 (latest stable at implementation start); `applicationId` is fixed as `io.github.firstagentdev.byezapret`. Android Gradle Plugin 9.5.1 / Gradle 9.6.0 / JDK 17 are the initial pinned toolchain; CI run must validate compatibility.
- Keep the existing Q3/Q18 policy: last-good first; without it neutral/no-desync TUN + “bypass unconfirmed”; bounded search belongs to I04.
- Candidate stop/start is serial and DPI-only. Snapshot before disruption, restore on all exits, no probe-to-TUN recursion. The initial configurable candidate/rollback targets are 20s + 20s; I04 must use measured target-device timings and set the release ceiling.
- Strategy and hostlist inputs are structured/versioned data. No imported shell strings. Domain-only V1.

## Admission — BLOCKED

The initial shell baseline run `45690027635` passed its three selectors, but it did not admit DPI-engine work: the current SOCKS implementation is a direct TCP forwarder, not ByeDPI/HEV, and the strategy importer accepts any JSON object rather than a defined supported schema. Q24 records the user's choice of app-owned typed/versioned JSON, a pinned-ByeDPI allowlist and engine-side validation, with user-authored typed presets desirable. The 12-option app allowlist, bounds, exclusions and exact selectors are recorded. Both required mutation witnesses now have the planned assertion-red evidence: producer removal (E80) and real Start Proxy caller bypass (E86); these are sensitivity checks, not feature acceptance.

The restored-source run `45744948591` (commit `474b8da`) passed JVM/build, collected all six exact emulator selectors, and reported three PASS plus three assertion failures tied to the still-unimplemented preset validation/status/import behavior (E87). No selector-collection, setup or runner failure occurred in that run. This confirms the tests execute, not that the feature is implemented. ByeDPI has no dedicated parse-only API; a trailing `--version` can exit the parser before `run()`, but `main()` mutates global parser state and this adapter/reset path is not yet implemented or tested. `parse_offset()` also accepts some nonnumeric input. Keep I02 BLOCKED until the pinned engine dependency/source review is complete, native validation/reset passes validate-then-start and no-listener tests, the Slice 1 closure distinguishes real engine traffic from a direct-forwarding no-op, all six selectors pass after implementation, and required device evidence is recorded. Selector mismatch, zero tests, skip, setup error or inability to demonstrate sensitivity is ERROR/BLOCKED, never PASS. CI evidence is emulator-only; it does not satisfy target-device evidence.

Planned test package for the app acceptance suite: `dev.firstagent.androidbypass.acceptance` (test package only; does not decide app `applicationId`). Exact selectors and the current-red test-first contract are listed below; GitHub Actions must confirm collection before production behavior changes.

### Q24 native/build integration file scope (planned; no production edits in this test-first pass)

The repository currently has no ByeDPI submodule, CMake target, JNI bridge or external-native-build configuration. To satisfy Q24 without treating the direct TCP forwarder as DPI, the later production slice must be explicitly limited to at least:

- `.gitmodules` and `app/src/main/cpp/byedpi` gitlink pinned to tag `v0.17.3` / commit `7efde1b1296eaaa187b70e951894dde17527489c`; include the upstream MIT notice in APK-distributed license assets (for example `app/src/main/assets/licenses/BYEDPI-LICENSE.txt`) and preserve source attribution.
- `app/src/main/cpp/CMakeLists.txt` compiling the pinned source set and `app/src/main/cpp/byezapret_jni.c` (typed allowlist defense, native validation/start/stop/state); build the upstream `main` under a non-conflicting symbol name so the bridge can call it.
- `app/build.gradle.kts` for pinned NDK/CMake and release/emulator ABI filters; `.github/workflows/android-ci.yml` and `android-release.yml` for recursive submodule checkout, NDK/CMake installation and native build/test. Add `.gitmodules` to Android CI path filters so dependency-pin changes cannot bypass CI.
- `app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiEngine.kt` and `MainActivity.kt` for serialized validation/start/stop and truthful state; `Socks5ProxyServer.kt` must no longer be accepted as the DPI producer. Update `activity_main.xml`/`strings.xml` only for observable preset-order/engine state.
- Android acceptance sources, `.github/scripts/summarize_android_test_results.py`, plan-consistency tests, this increment, Q24, E2E procedure and append-only ledger.

The proposed validation seam is a native adapter around the pinned parser: call the parser with only generated allowlisted argv plus a terminal `--version` sentinel, which returns from the option loop before `get_default_ttl()`/`run()`; restore/reset `params` and getopt globals before any later engine start. Source audit confirms `ipv6_support()` opens/closes a socket but does not bind/connect; allowlisted parameters do not read files or daemonize. This is not yet implementation proof: native tests must establish parser result, clean state across validate-then-start, no listener side effect, and strict rejection of malformed/canonicalization-bypass argv. The upstream permissive `parse_offset()` means typed app validation and native allowlist checks remain mandatory.

## Invariants

### INV1 — Independent, explicitly selected contours

TEXT: A user's explicit DPI Proxy/VPN action starts only the requested mode; Proxy mode does not require VPN consent; DPI is not silently presented as YouTube playback success.
EVIDENCE: TEST_REQUIRED

### INV4 — Validated configuration and last-good preservation

TEXT: Strategies and hostlists are structured/versioned data; invalid input is rejected visibly without replacing active/last-good configuration or silently starting with empty/default arguments.
EVIDENCE: TEST_REQUIRED

### INV5 — Bounded DPI recovery

TEXT: Candidate testing uses a serialized DPI owner, durable pre-test state and explicit outcome; it restores or exposes a recovery failure on every terminal path, with no false healthy status or probe-to-TUN loop.
EVIDENCE: TEST_REQUIRED

### INV7 — Honest Android VPN lifecycle

TEXT: VPN mode requires Android consent; revoke/process interruption is reflected in UI and does not leave a falsely healthy or silently stranded TUN.
EVIDENCE: TEST_REQUIRED

### INV8 — CI is deterministic and release is gated

TEXT: The PR CI executes concrete JVM and emulator tests using the approved JDK/Gradle/Android SDK; test-selector mismatch or zero collected tests blocks the check. CI claims only the environment it actually ran.
EVIDENCE: TEST_REQUIRED

## Scenarios

### SCN-I02-1 — Start an explicit DPI path
PATH: User selects a validated strategy and Proxy mode; app starts the engine; a real SOCKS client sends an HTTP request through it and observes the response.
TRIGGER: User taps Start Proxy.
OUTCOME: UI reports the actual running state; the request completes through the configured listener; stopping the contour releases it.
CT-ID[]: [CT-I02-S1.1, CT-I02-S1.2, CT-I02-S1.3]

### SCN-I02-2 — Start and revoke VPN mode
PATH: User selects VPN mode, grants Android consent, sends a request through the TUN path, then revokes VPN permission.
TRIGGER: User taps Start VPN and later revokes permission.
OUTCOME: Traffic uses the requested TUN path while active; revoke leads to a visible stopped/recovery state, not a stale healthy state.
CT-ID[]: [CT-I02-S2.1]

### SCN-I02-3 — Test candidate then recover
PATH: User starts a manual candidate check while DPI is active; test reaches success, failure, cancel or timeout.
TRIGGER: User taps Test candidate / cancels / test times out.
OUTCOME: Pre-test state is restored, or a visible actionable recovery failure is shown; next test cannot overlap a pending recovery.
CT-ID[]: [CT-I02-S3.1, CT-I02-S3.2]

## Traceability and acceptance tests

| TEST-ID | CT-ID (exactly one) | Exact planned selector / command | Evidence level |
|---|---|---|---|
| TEST-I02-CI.1 | CT-I02-CI.1 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ApplicationIdentityTest.applicationIdMatchesApprovedIdentity'` | Pinned GitHub-hosted JVM task; stable package identity |
| TEST-I02-CI.2 | CT-I02-CI.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName'` | Android 17 emulator + installed app launch |
| TEST-I02-1.1 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest'` | App caller + on-device engine + real local test-server request |
| TEST-I02-1.2 | CT-I02-S1.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest#rejectInvalidStrategyAndKeepLastGood'` | Historical malformed-JSON selector; retain unchanged |
| TEST-I02-1.3 | CT-I02-S1.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectWrongRevisionAndForbiddenFlagsWithoutReplacingLastGood'` | Real import UI; wrong schema/engine version/revision, unknown field, excluded `--port`, wrong JSON type, out-of-range offset and unsorted split/TLS-record offsets reject; last-good stays active |
| TEST-I02-1.4 | CT-I02-S1.3 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importOrderedTypedPresetAndKeepListenerStopped'` | Real import caller; ByeDPI native validation accepts ordered typed operations without opening listener |
| TEST-I02-1.5 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest'` | Real import + explicit Proxy start + pinned engine identity + HTTP request/response through engine |
| TEST-I02-2.1 | CT-I02-S2.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#grantStartTrafficAndRevoke'` | Android VPN consent/revoke + TUN traffic on emulator/device |
| TEST-I02-3.1 | CT-I02-S3.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries'` | Real settings/import caller; domain-only composition and malformed/CIDR rejection |
| TEST-I02-3.2 | CT-I02-S3.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#httpProbeCannotClaimYoutubePlayback'` | Real result UI; ordinary HTTP/TLS success cannot promote a video capability |
| TEST-I02-3.3 | CT-I02-S3.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath'` | Candidate UI caller + engine lifecycle; success/failure/cancel/timeout/process-recreation fault injection |
| TEST-I02-3.4 | CT-I02-S3.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#blockNextCandidateUntilRecoveryCompletes'` | Real candidate UI caller; overlapping candidate/recovery edge rejected |

CI and Android emulator have collected and run the three Slice 1 shell-level selectors; see `../acceptance/tests/README.md` and ledger E73. These passes cover app launch, malformed JSON display/last-good label, and a local SOCKS TCP request only. They do not prove native ByeDPI/HEV integration or the required producer/caller mutation sensitivity, so Slice 1 and I02 remain open.

## Slices

## SLICE-I02-0: Android project and acceptance-first CI bootstrap

INTENT: Turn the planning-only repository into a buildable Android test target and establish observable PR CI before DPI behavior. Use the selected app identity and current stable API/toolchain; run named JVM and emulator selectors. This slice is infrastructure and a minimal app shell only—not DPI completion.
DEPENDENCIES: Q12 identity confirmed; GitHub-hosted Actions and Actions/Checks permissions confirmed; Android 17 platform/build tools available on hosted runner.
PRODUCTION PRODUCER: Gradle Android app configuration and `.github/workflows/android-ci.yml`.
REAL CALLER / EDGE: GitHub push/PR event invokes exact Gradle commands; emulator launches installed `ByeZapret` shell. Missing test selectors, a changed applicationId or broken Activity launch must fail the required check.

CONTRACTS:
- CT-I02-CI.1 [FUNCTIONAL] INV: INV8 — CI uses pinned JDK 17 / Gradle 9.6.0 / AGP 9.5.1 / Android SDK 37; runs the exact identity and emulator-launch tests and uploads test reports. An unmatched selector, skip or zero tests is not green. CI evidence is limited to its JVM/emulator environment.

KILL-TARGETS:
- CT-I02-CI.1 | TEST-I02-CI.1 / TEST-I02-CI.2 | SITE: remove the referenced test selector from the workflow or alter the applicationId/activity launch; the exact Gradle task or assertion must fail, not report a vacuous success.

STEP-EXIT-CHECKS:
- CHECK-I02-CI.1 | STEP: STEP-I02-CI.1 | TEST-ID[]: [TEST-I02-CI.1, TEST-I02-CI.2]

- [ ] STEP-I02-CI.1: Create the minimal Gradle app shell, acceptance harness and PR workflow; trigger CI and inspect reports for exact collection. Feature acceptance tests may be assertion-red against the intentionally inert shell; collection/setup/runner errors are not acceptable. EXIT-CHECK: CHECK-I02-CI.1.

## SLICE-I02-1: User-started validated Proxy path

INTENT: Complete the smallest vertical seam from a user's mode/strategy choice through validation and the DPI engine to a real SOCKS request, with observable state and stop. Do not pre-design private implementation classes; first establish the working producer-to-caller path.
DEPENDENCIES: App scaffold and dependency pins; slice is not admitted until the admission gate above passes.
PRODUCTION PRODUCER: App's explicit Proxy-mode Start action and selected structured strategy.
REAL CALLER / EDGE: The app's local SOCKS listener consumed by the on-device acceptance client and local HTTP fixture; observer reads actual response and app lifecycle state.

CONTRACTS:
- CT-I02-S1.1 [FUNCTIONAL] INV: INV1 — Explicit Proxy-mode start creates a usable SOCKS path without requesting VPN permission; a real request completes through the running engine, and explicit stop makes the path unavailable.
- CT-I02-S1.2 [CONSTRAINT] INV: INV4 — Malformed, wrong-revision, unknown-field, non-allowlisted, wrong-typed or out-of-range preset input fails visibly, does not reach native start, and does not replace the previous valid configuration.
- CT-I02-S1.3 [FUNCTIONAL] INV: INV4 — A valid user-authored typed preset is accepted only after the pinned ByeDPI validator accepts its exact ordered argv; validation does not open/bind the proxy listener, and the imported ordered preset remains the active last-good selection.

KILL-TARGETS:
- CT-I02-S1.1 | TEST-I02-1.1 / TEST-I02-1.5 | SITE: remove/bypass the app Start caller or pinned-engine producer; the imported-preset request must fail to reach the fixture, or the asserted engine identity must be absent.
- CT-I02-S1.2 | TEST-I02-1.2 / TEST-I02-1.3 | SITE: force JSON-only acceptance, ignore engine-revision mismatch, or allow `--port`; test must observe visible rejection and preserved last-good.
- CT-I02-S1.3 | TEST-I02-1.4 | SITE: replace the native validator with unconditional success, reorder/drop a typed parameter, or accidentally start the listener during validation; test must detect the bad status/order or an open listener.

STEP-EXIT-CHECKS:
- CHECK-I02-1.1 | STEP: STEP-I02-1.1 | TEST-ID[]: [TEST-I02-1.1, TEST-I02-1.2, TEST-I02-1.3, TEST-I02-1.4, TEST-I02-1.5]

- [ ] STEP-I02-1.1: Build the app-to-engine Proxy-mode path and explicit UI state. EXIT-CHECK: CHECK-I02-1.1.

## SLICE-I02-2: VPN/TUN user path and lifecycle

INTENT: Complete an explicit VPN-mode start/traffic/revoke path, with honest permission and runtime status. Reuse the DPI engine seam from Slice 1; do not assume the proxy path proves TUN integration.
DEPENDENCIES: SLICE-I02-1; actual Android project and device/emulator with VPN permission UI.
PRODUCTION PRODUCER: App's explicit VPN-mode Start action and Android `VpnService` consent/lifecycle callbacks.
REAL CALLER / EDGE: A request issued by the acceptance client through Android's established TUN; platform VPN revoke is the negative edge.

CONTRACTS:
- CT-I02-S2.1 [PRESERVATION] INV: INV7 — VPN mode starts only after consent; routed test traffic is observed while active; revoke transitions to a truthful stopped/error state and releases or reports the unavailable TUN.

KILL-TARGETS:
- CT-I02-S2.1 | TEST-I02-2.1 | SITE: bypass the app's real start/consent flow or ignore revoke; test must fail on missing routed request or stale-active state.

STEP-EXIT-CHECKS:
- CHECK-I02-2.1 | STEP: STEP-I02-2.1 | TEST-ID[]: [TEST-I02-2.1]

- [ ] STEP-I02-2.1: Wire VPN consent, start, traffic observation and revoke behavior through the real app path. EXIT-CHECK: CHECK-I02-2.1.

## SLICE-I02-3: Hostlist data and manual test recovery

INTENT: Add validated domain-only hostlist/strategy composition and user-invoked candidate checks. Preserve structured last-good settings around serial DPI stop/start; classify probe outcomes without claiming video playback.
DEPENDENCIES: SLICE-I02-1 and SLICE-I02-2; test seam must permit deterministic success/failure/cancel/timeout/process-recreation faults without changing the production authority path.
PRODUCTION PRODUCER: User-supplied/bundled structured strategy and hostlist data, plus the manual Test action.
REAL CALLER / EDGE: App settings/import/test UI invokes the same validator, active configuration and DPI lifecycle used during service operation; recovery path is observed after injected faults.

CONTRACTS:
- CT-I02-S3.1 [FUNCTIONAL] INV: INV4 — Domain hostlists compose to validated engine inputs; unsupported CIDR/IPSet and malformed entries are rejected; a manual probe reports classified outcomes and never labels generic HTTP/TLS success as YouTube playback.
- CT-I02-S3.2 [PRESERVATION] INV: INV5 — Before candidate disruption, preserve active DPI state; success, failure, cancel, timeout and process-recreation paths restore it or surface actionable recovery failure; only one candidate/recovery owner is active.

KILL-TARGETS:
- CT-I02-S3.1 | TEST-I02-3.1 / TEST-I02-3.2 | SITE: bypass hostlist validation or accept CIDR/malformed input; acceptance observes rejection/no active-data replacement. Force ordinary HTTP/TLS success to be mislabeled as playback; the real result UI assertion must fail.
- CT-I02-S3.2 | TEST-I02-3.3 / TEST-I02-3.4 | SITE: remove snapshot/restore or bypass the serialized lifecycle caller; each injected terminal path must expose lost prior state, overlap, or recovery failure.

STEP-EXIT-CHECKS:
- CHECK-I02-3.1 | STEP: STEP-I02-3.1 | TEST-ID[]: [TEST-I02-3.1, TEST-I02-3.2, TEST-I02-3.3, TEST-I02-3.4]

- [ ] STEP-I02-3.1: Implement typed domain hostlist composition and the manual candidate/recovery path only after acceptance tests for both data rejection and every lifecycle terminal path are execution-closed. EXIT-CHECK: CHECK-I02-3.1.

## Required admission and verification workflow

1. Confirm the exact app repository and inspect its build files, manifest, source, existing tests, runner versions, device matrix and current Git status. Do not infer these from this planning checkout.
2. Resolve the `applicationId` gate; choose/verify the acceptance package and exact selectors. Update this document through a versioned TEST-DEFECT/replan workflow if the original test contract is invalid—never silently replace it.
3. Write acceptance tests before production behavior. Execute collection/setup; prove selector collection and sensitivity by temporarily removing the producer and bypassing the real caller/EDGE. Record expected assertion failure separately from collection/setup/runner errors. Restore witness changes before implementation.
4. Only admit a slice when tests have been run, defects classified, and sensitive expected-red evidence is recorded. Then implement the smallest seam and run tests after changes, including both kill-targets.
5. Record commands, code revision, test versions, outcomes, environment/device, reviewer, limitations and remaining work in the project ledger (`../ledger.md`, relative to `increments/`) and E2E records. A local pass is not device/host proof.

## I02 exit gate

All TEST-I02 selectors resolve and pass after known-bad witness sensitivity; each real UI/service caller is exercised; invalid-data/recovery negatives fail safely; proxy and VPN paths are observed at their appropriate levels; no TG behavior is claimed from I02. Target-device and end-to-end claims remain pending until actually run.
