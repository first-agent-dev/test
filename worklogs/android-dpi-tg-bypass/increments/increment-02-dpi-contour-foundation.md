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

- Build the Q26-selected ByeDPI revision `e2684772fbda45f2ff4fc220922a010370534216` for agreed Android ABIs after the Q24 schema/validator and Q25 lifecycle contracts are re-audited. Keep Proxy mode separate; use the user-selected pinned HEV TUN-to-SOCKS adapter for VPN slice 2 after its build/readiness/data-path gates. Exclude Telegram and ByeZapret packages from that VPN; Telegram uses the independent local MTProto↔WS proxy with direct relay egress.
- Validated strategy/hostlist data; plain canonical domains inside the app; reject malformed or unsupported data and retain last-good.
- User-visible start/stop/state/errors, Android VPN consent/revoke behavior, and serialized manual candidate test with recovery.
- Real request path via the started engine; clear distinction between probe evidence and YouTube playback evidence.

## Non-goals

TG bridge/runtime, automatic evolution/monitor/autoswitch, remote update delivery, YouTube playback certification, CIDR/IPSet, root, second DPI engine/process, shell execution or arbitrary native command import. V1 may import one-line ByeDPI CLI strategy syntax only through the strict converter in Q24, which converts to typed data and never executes a shell. No claim that TLS, a generic HTTP response, or a proxy test proves YouTube playback.

## Constraints and current state

- `minSdk 29` (Android 10+; supersedes the earlier API 28 choice to match HEV's upstream floor); release ABI `arm64-v8a`, CI/emulator ABI `x86_64`; target/compile SDK 37 (latest stable at implementation start); `applicationId` is fixed as `io.github.firstagentdev.byezapret`. Android Gradle Plugin 9.5.1 / Gradle 9.6.0 / JDK 17 are the initial pinned toolchain; CI run must validate compatibility. Android 9/API 28 is no longer supported.
- Keep the existing Q3/Q18 policy: last-good first; without it neutral/no-desync TUN + “bypass unconfirmed”; bounded search belongs to I04.
- Candidate stop/start is serial and DPI-only. Snapshot before disruption, restore on all exits, no probe-to-TUN recursion. The initial configurable candidate/rollback targets are 20s + 20s; I04 must use measured target-device timings and set the release ceiling.
- Canonical strategy/hostlist data is structured/versioned. Accept existing one-line ByeDPI CLI profiles only through Q24's non-shell importer to typed AST; never evaluate imported shell strings. Domain-only V1.

## Admission — BLOCKED

The initial shell baseline run `45690027635` passed its three selectors, but it did not admit DPI-engine work: the current SOCKS implementation is a direct TCP forwarder, not ByeDPI/HEV, and the strategy importer accepts any JSON object rather than a defined supported schema. Q24 records the user's choice of app-owned typed/versioned JSON with a pinned-engine allowlist and engine-side validation. The user has now selected ByeDPI commit `e2684772fbda45f2ff4fc220922a010370534216` under Q26; however the prior engine-specific allowlist was derived from v0.17.3 and is not yet valid for this SHA. The old 12-option map and exact feature selectors remain provisional and cannot be treated as backend-neutral. Both required mutation witnesses have targeted assertion-red evidence for the existing Start Proxy seam (E80/E86); these are sensitivity checks, not feature acceptance.

The restored-source run `45744948591` (commit `474b8da`) passed JVM/build, collected all six exact emulator selectors, and reported three PASS plus three assertion failures tied to the still-unimplemented preset validation/status/import behavior (E87). No selector-collection, setup or runner failure occurred in that run. This confirms the tests execute, not that the feature is implemented. ByeDPI has no dedicated parse-only API; a trailing `--version` can exit the parser before `run()`, but `main()` mutates global parser state and this adapter/reset path is not yet implemented or tested. `parse_offset()` in the v0.17.3 candidate accepts some nonnumeric input. Keep I02 BLOCKED until the selected Q26 source is reviewed and Android-built, its Q24 native validation/reset and Q25 lifecycle pass the relevant no-listener/start-stop tests, the Slice 1 closure distinguishes real engine traffic from a direct-forwarding no-op, all applicable selectors pass after implementation, and required device evidence is recorded. Selector mismatch, zero tests, skip, setup error or inability to demonstrate sensitivity is ERROR/BLOCKED, never PASS. CI evidence is emulator-only; it does not satisfy target-device evidence.

The app acceptance package is `dev.firstagent.androidbypass.acceptance` (test package only; it does not decide app `applicationId`). Actions run `45744948591` confirmed collection of all six unchanged emulator selectors; three pass and three expose the expected assertion-red import/preset behavior (E87). Feature production changes remain blocked until engine integration contracts are settled and negative witnesses are execution-closed.

### Q24 native/build integration scope (selected engine; no dependency currently integrated)

E89 records a temporary ByeDPI `v0.17.3` build candidate and successful host compilation; after the user's request to re-evaluate the backend, E91 removed that uncommitted candidate from the workspace. No `.gitmodules`, engine source, CMake target, license asset or Gradle/CI native dependency wiring is currently present. No Android NDK build was run. Q26 has selected ByeDPI at the immutable SHA above; Q25 lifecycle review now applies to this engine, and Q28 selects pinned HEV for the separate VPN TUN-to-SOCKS adapter; integration evidence remains pending.

- **Current scope:** Keep the app-owned typed/versioned configuration boundary (Q24). Engine identity/revision is selected by Q26; the allowlist, CLI lowering and current ByeDPI-specific test fixtures remain provisional until re-audited against the selected SHA. Existing exact Android selectors are expected-red evidence for the old ByeDPI plan only; revise contracts/selectors through the versioned TEST-DEFECT/replan process and repeat sensitivity checks.
- **Required next:** Audit/build the selected engine, design its safe validation/start/stop/readiness seam, connect the real Proxy caller, and test negative config, no unintended listener, actual request path, stop and lifecycle failures. Integrate selected HEV and prove its pinned build/readiness/data path only for VPN slice 2. Do not start an additional engine/backend in parallel under I02.
- **Acceptance/evidence still required:** Android native build; selected-engine validation and lifecycle proof; real request path; required producer and caller/EDGE mutation checks; all applicable acceptance selectors green; device evidence as required. Append exact Actions/device records to E2E and ledger. The engine-agnostic-but-not-yet-executable procedure is `../e2e/dpi-engine-compatibility.md`; exact TEST-ID/selectors depend on Q26.

The earlier `--version` sentinel adapter is a source-derived hypothesis for ByeDPI `v0.17.3` only (E88), not an implementation choice and not applicable to the selected SHA without re-audit. Derive a fresh engine-specific dry-validation and lifecycle seam from the exact pinned source revision; prove parser state/reset, no unintended side effects, strict typed/canonical argument handling, and validate-then-start before production integration. Keep the permissive `parse_offset()` finding scoped to the old v0.17.3 candidate.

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

### TEST-DEFECT-I02-Q24-1 — selected-SHA CLI importer replan

The prior TEST-I02-1.2–1.4 fixtures/selectors encoded v0.17.3 JSON allowlisting and offset rejection; they do not represent Q24's selected-SHA, non-executing CLI-line importer or the user-approved clamp contract. Preserve their run history (E87) as historical evidence only. The current importer displays a typed preview, preserves order/groups, shows clamp/normalization warnings and rejects unsupported syntax without changing last-good. Under Q25, an accepted preview is dry-validated in disposable `:validator`; only a native acceptance promotes it to active, and this must never bind the listener. TEST-I02-1.6 independently asserts that transition. The full engine request test must assert ByeDPI SHA `e2684772fbda45f2ff4fc220922a010370534216`; a direct-forwarding SOCKS response cannot pass. This update does not assert selector collection, product behavior, or acceptance.

| TEST-ID | CT-ID (exactly one) | Exact planned selector / command | Evidence level |
|---|---|---|---|
| TEST-I02-CI.1 | CT-I02-CI.1 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ApplicationIdentityTest.applicationIdMatchesApprovedIdentity'` | Pinned GitHub-hosted JVM task; stable package identity |
| TEST-I02-CI.2 | CT-I02-CI.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName'` | Android 17 emulator + installed app launch |
| TEST-I02-CI.3 | CT-I02-CI.1 | `PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_android_acceptance_runner` | Runner-adapter E2E: one script-parser command invokes helper; all 14 ordered Android selectors are preserved; fake logcat and the local VPN fixture are started/reaped, with a real host-side GET checking its exact body before Gradle; on failure its last bounded request lines are surfaced as an annotation; Gradle 0 and nonzero statuses are preserved |
| TEST-I02-CI.4 | CT-I02-CI.1 | `PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_gradle_diagnostics` | Fake Gradle failure diagnostics are emitted as bounded check annotations while the exact nonzero exit code is preserved; successful Gradle emits no failure annotation |
| TEST-I02-CI.5 | CT-I02-CI.1 | `PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_android_test_result_summarizer` | Strict summarizer classifies Espresso `RootViewWithoutFocusException` as ERROR, retains bounded stack context, and still fails the exact-selector gate rather than reporting infrastructure failure as product FAIL/PASS |
| TEST-I02-CI.6 | CT-I02-CI.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn'` | Separate androidTest package UID with declared `ACCESS_LOCAL_NETWORK` permission and test-only app-op grant first receives 404 for a wrong fixture path (negative response oracle), then reaches the deterministic 200/body; verifies UID separation and no active VPN independently of the absent VPN producer |
| TEST-I02-CI.7 | CT-I02-CI.1 | `PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_hev_smoke_mutations` | Fake Gradle/JUnit E2E verifies that the Android mutation runner requires exact selector collection, expected producer/JNI failure markers, restored-source PASS, byte-for-byte restoration and raw-XML cleanup; it is harness verification, not Android runtime mutation evidence |
| TEST-I02-1.1 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest'` | App caller + on-device engine + real local test-server request |
| TEST-I02-1.2 | CT-I02-S1.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood'` | Versioned TEST-DEFECT replacement: malformed CLI syntax rejects visibly and preserves last-good; JSON-only behavior is no longer the import contract |
| TEST-I02-1.3 | CT-I02-S1.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importBoundedCommunityLineAndShowTypedGroups'` | Typed preview preserves signed offsets, caps, `+nmh` warning, ordered operations/groups; native acceptance promotes last-good and listener remains closed |
| TEST-I02-1.4 | CT-I02-S1.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset'` | Real importer rejects Q9 `-j`/CIDR and unknown flags without changing active or preview state |
| TEST-I02-1.5 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest'` | Real import + explicit Proxy start + full selected SHA identity + HTTP request/response through ByeDPI, not direct-forwarding shell |
| TEST-I02-1.6 | CT-I02-S1.3 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener'` | Pinned native dry validation accepts ordered imported argv through disposable `:validator`; no listener bind; only then may active config change |
| TEST-I02-1.14 | CT-I02-S1.3 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener'` | Typed valid source is lowered by Q24 importer and reaches pinned `parse_args()` in a disposable process; repeated calls use distinct process identity and must not trigger ActivityManager service restarts; reserved listener remains bound; unsupported source syntax is rejected before service launch |
| TEST-I02-1.15 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'` | Isolated `:engine` process starts once; readiness requires SOCKS5 greeting; stop joins native worker or invokes bounded process-kill fallback and releases/rebinds listener |
| TEST-I02-1.16 | CT-I02-S1.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning'` | Bind conflict and cancellation before readiness produce terminal failure/stopped state, no false RUNNING, and no surviving engine process/listener |
| TEST-I02-1.17 | CT-I02-S1.3 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted'` | Malformed numeric syntax rejected by pinned parser; native validation infrastructure errors remain distinct from input rejection |
| TEST-I02-1.7 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.parsesCommunityLineToTypedOrderedGroupsAndCanonicalArgv'` | Selected-SHA parser maps source line into typed groups/operations and deterministic canonical argv |
| TEST-I02-1.8 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds'` | Zero/negative repeat/step reject; valid upper-bound overages clamp |
| TEST-I02-1.9 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.rejectsIpSetUnknownOptionsAndShellSyntax'` | Q9 `-j`, unknown options, shell metacharacters and unsafe file options reject |
| TEST-I02-1.10 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.preservesExactSniPlaceholderAndRequiresValidatedBindingForLowering'` | Only exact `{sni}` remains typed until validated target binding; lowering rejects unbound/invalid hostnames |
| TEST-I02-1.11 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.retainsMd5AsCapabilityRequirementInsteadOfDroppingIt'` | `-S` remains in typed AST and canonical argv with explicit `TCP_MD5_SIGNATURE` requirement |
| TEST-I02-1.12 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.rejectsOutOfRangeNonClampableSourceOptions'` | Native TTL/TLS-minor/UDP-fake source ranges reject rather than inheriting offset/repeat/step clamp semantics |
| TEST-I02-1.13 | CT-I02-S1.2 | `gradle :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest.lowersAuditedTypedOperationsInInputOrder'` | Non-position flags in the audited subset lower to ordered native argv; invalid OOB data rejects |
| TEST-I02-2.1 | CT-I02-S2.1 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke'` | Actual Start VPN obtains system consent, creates the VpnService TUN and pinned HEV→ByeDPI path, then passes a complete deterministic HTTP request from a separate test-package UID whose active network is VPN; the target app UID must retain its underlying non-VPN network. Use the system revoke/disconnect path and require cleanup + truthful stopped UI while Proxy remains independently controlled. Android exposes no public VPN UID-range accessor in the compile SDK; on Nothing Phone (3a), separately verify the installed official Telegram package is excluded through the device E2E procedure and record the observed route. The emulator selector does not claim Telegram-package runtime evidence. |
| TEST-I02-2.2 | CT-I02-S2.2 | `gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats'` | API 37 x86_64 emulator loads the app-owned HEV JNI library, verifies its pinned revision constant and calls the linked upstream statistics API before service start; JVM build/package compiles the app's supported arm64-v8a and x86_64 ABIs. This validates native integration only, not VPN lifecycle or data path. |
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
- CT-I02-CI.1 [FUNCTIONAL] INV: INV8 — CI uses pinned JDK 17 / Gradle 9.6.0 / AGP 9.5.1 / Android SDK 37; invokes the emulator test helper as one command through the pinned line-oriented runner adapter, preserves Gradle's exit status, runs exact selectors and uploads reports/logcat. An unmatched selector, skip or zero tests is not green. Gradle failures are surfaced through bounded diagnostics; `RootViewWithoutFocusException` is reported as ERROR, never PASS or product FAIL. CI evidence is limited to its JVM/emulator environment.

KILL-TARGETS:
- CT-I02-CI.1 | TEST-I02-CI.1 / TEST-I02-CI.2 | SITE: remove the referenced test selector from the workflow or alter the applicationId/activity launch; the exact Gradle task or assertion must fail, not report a vacuous success.
- CT-I02-CI.1 | TEST-I02-CI.3 | SITE: remove the workflow's helper invocation, put shell stateful commands on separate runner-script lines, omit/reorder a selector, or force a successful exit after Gradle failure; the harness E2E must fail on producer wiring, exact selector argv, logcat cleanup, or preserved exit status.
- CT-I02-CI.1 | TEST-I02-CI.4 / TEST-I02-CI.5 | SITE: drop Gradle error annotation/output or force a zero exit, or classify a root-focus infrastructure exception as product FAIL/PASS; the diagnostic contracts must fail while preserving nonzero strict CI status.
- CT-I02-CI.1 | TEST-I02-CI.6 | SITE: redirect the test UID away from the fixture, return a non-success response, break the host mapping, or collapse the test APK into the target app UID; the negative wrong-path check, exact 200/body oracle, or UID-distinction assertion must fail while TEST-I02-2.1 remains an independent VPN feature gate.
- CT-I02-CI.1 | TEST-I02-CI.7 | SITE: accept a mutation without its exact JUnit testcase/reason, skip byte-for-byte restoration, or leak mutation XML into the full run; the harness E2E must fail closed.

STEP-EXIT-CHECKS:
- CHECK-I02-CI.1 | STEP: STEP-I02-CI.1 | TEST-ID[]: [TEST-I02-CI.1, TEST-I02-CI.2, TEST-I02-CI.3, TEST-I02-CI.4, TEST-I02-CI.5, TEST-I02-CI.6, TEST-I02-CI.7]

- [ ] STEP-I02-CI.1: The original bootstrap exit was met on `46057833843` (`69d489a`): CI selectors TEST-I02-CI.1–CI.6 were covered by the passing JVM/build and API 37 jobs; all 13 Android selectors collected exactly (12 PASS, the separate expected-red missing-VpnService TEST-I02-2.1 FAIL, zero ERROR/SKIP/mismatch). Runner diagnostics appeared directly in Checks. Reopened only to include TEST-I02-CI.7, the new mutation-harness E2E regression test; close again after that test and the unchanged 14-selector full gate pass on the new revision. VPN Slice 2 and I02 remain separate.

## SLICE-I02-1: User-started validated Proxy path

INTENT: Complete the smallest vertical seam from a user's mode/strategy choice through validation and the DPI engine to a real SOCKS request, with observable state and stop. Do not pre-design private implementation classes; first establish the working producer-to-caller path.
DEPENDENCIES: App scaffold and dependency pins; slice is not admitted until the admission gate above passes.
PRODUCTION PRODUCER: App's explicit Proxy-mode Start action and selected structured strategy.
REAL CALLER / EDGE: The app's local SOCKS listener consumed by the on-device acceptance client and local HTTP fixture; observer reads actual response and app lifecycle state.

CONTRACTS:
- CT-I02-S1.1 [FUNCTIONAL] INV: INV1 — Explicit Proxy-mode start creates a usable SOCKS path without requesting VPN permission; a real request completes through the running engine, and explicit stop makes the path unavailable.
- CT-I02-S1.2 [CONSTRAINT] INV: INV4 — Malformed, wrong-revision, unknown/unsafe/unsupported CLI syntax fails visibly, does not reach native start, and preserves last-good. Otherwise well-formed recognized numeric values above the approved offset/step/repeat cap are clamped to the effective boundary with a visible per-parameter warning; signed offset is preserved, repeat/step remain nonnegative, and invalid lower bounds reject.
- CT-I02-S1.3 [FUNCTIONAL] INV: INV4 — A valid user-authored typed preset is accepted only after the pinned ByeDPI validator accepts its exact ordered argv; validation does not open/bind the proxy listener, and the imported ordered preset remains the active last-good selection.

KILL-TARGETS:
- CT-I02-S1.1 | TEST-I02-1.1 / TEST-I02-1.5 | SITE: remove/bypass the app Start caller or pinned-engine producer; the imported-preset request must fail to reach the fixture, or the asserted engine identity must be absent.
- CT-I02-S1.2 | TEST-I02-1.2 / TEST-I02-1.3 | SITE: force JSON-only acceptance, ignore engine-revision mismatch, or allow `--port`; test must observe visible rejection and preserved last-good.
- CT-I02-S1.3 | TEST-I02-1.6 / TEST-I02-1.14 / TEST-I02-1.17 | SITE: replace native validation with unconditional success, drop/reorder a typed parameter, or invoke `main()`/`run()` during dry validation; invalid-option assertions or the reserved-port check must fail.

STEP-EXIT-CHECKS:
- CHECK-I02-1.1 | STEP: STEP-I02-1.1 | TEST-ID[]: [TEST-I02-1.1, TEST-I02-1.2, TEST-I02-1.3, TEST-I02-1.4, TEST-I02-1.5, TEST-I02-1.6, TEST-I02-1.7, TEST-I02-1.8, TEST-I02-1.9, TEST-I02-1.10, TEST-I02-1.11, TEST-I02-1.12, TEST-I02-1.13, TEST-I02-1.14, TEST-I02-1.15, TEST-I02-1.16, TEST-I02-1.17]

- [x] STEP-I02-1.1: Build the app-to-engine Proxy-mode path and explicit UI state. EXIT-CHECK: CHECK-I02-1.1 passes at the API 37 CI-emulator/local-fixture level: restored run `45999085212` passed all 11 exact Android selectors and required JVM selectors; producer-removal run `45995636276` and Import-caller-bypass run `45997434904` each caused the targeted UI/engine acceptance assertions to fail after collection. Physical-device Internet bypass/effectiveness is explicitly NOT established and remains part of I02/device gates.

## SLICE-I02-2: VPN/TUN user path and lifecycle

INTENT: Complete an explicit VPN-mode start/traffic/revoke path, with honest permission and runtime status. Reuse the DPI engine seam from Slice 1; do not assume the proxy path proves TUN integration.
DEPENDENCIES: SLICE-I02-1 CI-emulator/local-fixture checks and producer/caller mutation sensitivity now pass (E151–E153); physical-device Internet effectiveness is still NOT RUN and remains an I02/device gate. Use the actual Android project and an emulator/device with VPN permission UI.

ACCEPTANCE-FIRST STATUS: Exact TEST-I02-2.1 is registered in the runner and strict XML summarizer. Run `46009154610` on `e8f9994` compiled and collected exactly 12 instrumentation selectors: 11 passed; the VPN selector failed at its first expected-red assertion because the app-owned VpnService is absent. Strict summarization correctly failed on the collected test failure (no collection/compile issue). The selector therefore has NOT yet reached consent, local fixture request, test-UID VPN transport, target-app non-VPN transport, system Settings revoke, stopped UI or Proxy independence; these checks remain unexecuted. To close the non-feature fixture gap separately, added exact supplemental selector `DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn` (TEST-I02-CI.6), which validates test-APK UID distinction and deterministic host HTTP response with VPN inactive. It does not replace TEST-I02-2.1; the runner/summarizer now require 13 selectors. Run `46012480920` compiled/collected all 13: 11 existing selectors passed, TEST-I02-2.1 remained expected-red at absent VpnService, and the preflight selector errored after 15s. Logcat identifies `NoClassDefFoundError: kotlin.Result` in the androidTest service's `runCatching`, before route evidence. Replacing `runCatching` with try/catch removed that symbol but run `46014370072` then found a second test-APK runtime dependency: `NoClassDefFoundError: kotlin.io.CloseableKt` from Kotlin `.use` in the service. The instrumentation run collected all 13 but also lost Espresso window focus after the test-service crash; no fixture response was established. Replaced `.use` and other Kotlin runtime helpers in the test service with explicit Java close/getBytes handling; verify again. Fixture reachability remains unestablished. Three test-source API defects were diagnosed and corrected on earlier runs (`NetworkCapabilities.uids` unavailable; `By.textMatches` missing; and `BySelector` constructor package-private in the pinned UiAutomator API). The body is now written against public per-UID active-network observations. The host fixture runner owns/cleans up its service and the harness asserts cleanup, but this has not proven routed VPN traffic. Public compile SDK does not expose VPN UID ranges; installed official Telegram's package-route exclusion remains a Nothing Phone (3a) device-E2E check, not an emulator assertion. The helper preserves full API Gradle output and emits bounded failure diagnostics. No production VpnService/UI/HEV adapter is present. Follow the required workflow: TEST-I02-CI.6 now records host fixture preflight independently. Before VPN production implementation, run the newly wired producer-removal and real JNI caller-edge mutations against TEST-I02-2.2 on API 37 and require the restored selector to pass; expected-red producer absence alone is not the slice gate. No VPN/HEV feature acceptance or Slice 2 completion is established. Runs `46003036244`, `46004627788`, `46006249655`, and `46007611179` were respectively unobservable, test compile errors, test compile errors, and test compile errors—not runtime VPN outcomes. Retry `46016443272` on `cd0df28` also has no usable result: JVM/build passed, but API 37 remained in the compound emulator-runner step >45m without selector/Gradle/fixture diagnostics. Normal and force-cancel requests were submitted; run eventually concluded cancelled with no XML. Whether emulator boot or Android helper stalled is UNKNOWN, and no compile/fixture outcome can be assigned to that revision. The next run `46024327950` did start instrumentation setup but failed `:app:compileDebugAndroidTestKotlin` because Kotlin source `String.getBytes` was unresolved; it collected no selectors. Java probe service on `5842f8c` then compiled and run `46026294128` collected all 13 selectors: 11 existing PASS, TEST-I02-2.1 expected-red on missing VpnService, and TEST-I02-CI.6 failed with `SocketTimeoutException` after 8s before a fixture response. Strict summary correctly rejected the two assertion failures. No test-service classpath issue remains on that run, but emulator-to-host route is not verified; run `46028048187` repeated all 13-selector collection: 2 FAIL (missing VpnService; `connect:SocketTimeoutException`), 3 PASS, and 8 ERROR from RootViewWithoutFocusException. Those 8 are instrumentation errors, not product failures. Phase reporting and fixture-log annotation worked. Run `46030041697` on `04537b4` repeated the test-UID connect timeout, but failure-only shell diagnostics showed the emulator route `10.0.2.2 dev wlan0 src 10.0.2.16` and shell TCP connect exit 0; fixture logs still show only the host's own GET. Therefore emulator-to-host mapping is reachable from shell, while access is blocked specifically for app/test UID. Added the API-37 `ACCESS_LOCAL_NETWORK` runtime permission to the androidTest manifest. Run `46033690017` showed `UiAutomation.grantRuntimePermission` did not grant it (both VPN selectors stopped at self-permission assertion `-1`, before socket probe); run `46035507501` showed shell `pm grant` also left it denied. Updated harness to assert its merged test manifest declares the permission, set `ACCESS_LOCAL_NETWORK` app-op to allow via shell, and verify that state before probing. User-provided log bundle `logs_124566221102.zip` for run `46044291164` establishes the exact result: 13/13 selectors collected, 12 PASS, 1 FAIL, 0 ERROR/SKIPPED, no missing/unexpected selectors. TEST-I02-CI.6 passed (0.69s): androidTest UID obtained the deterministic HTTP response, differed from target UID, and observed no VPN. TEST-I02-2.1 remains intentionally expected-red at the app-owned VpnService assertion (0.04s). It stops before real UI action, consent, TUN/HEV routed traffic, revoke, cleanup or Proxy-independence. This is fixture/preflight evidence only; no VPN production acceptance. Logs were supplied by user, so no repeated artifact request was needed. The next run `46047668030` on `a5a4fab` confirms TEST-I02-CI.6 PASS with both wrong-path 404 and valid fixture response, but collected 4 PASS, 1 expected VpnService FAIL, and 8 Espresso `RootViewWithoutFocusException` ERRORs (no skips/mismatches). The final window snapshot shows launcher focus. Treat the eight as test infrastructure/execution errors, not product outcomes; investigate the current emulator report before another full API run.
STEP-I02-2.1 IMPLEMENTATION CANDIDATE (CI PENDING): Added an app-owned consent-gated `VpnModeService`, foreground notification/lifecycle, explicit VPN UI and competing-VPN choice (replace / start the existing local Proxy mode without a new VPN / cancel), a service-side fail-closed race check, self+official-Telegram exclusions, IPv4/IPv6 TUN routes, and an app-owned JNI runner that signals only after pinned HEV config/TUN initialization. The fixed HEV config targets the existing local ByeDPI SOCKS listener; service requires a successful SOCKS5 greeting before establishing VPN. System revoke and explicit stop request cooperative native shutdown; the service retains the TUN fd until the native worker returns and reports an error rather than claiming stopped on timeout. Added a runtime mutation harness for the unchanged `TEST-I02-2.1` exact selector: fresh install per phase, baseline PASS, VpnService producer removal kill, VPN-start caller-edge bypass kill, byte-for-byte restore and restored PASS; only then does the existing strict full 14-selector gate run. Host suite passes 36/36, XML resource parsing, Python AST, Bash syntax and `git diff --check`; **no Android/Kotlin/NDK build or API 37 runtime result exists yet**. Relay package remains intentionally unresolved/not present and is not guessed; device/carrier/Telegram/YouTube/release evidence is still separate. Keep STEP-I02-2.1 open until hosted mutation sequence and unchanged full gate pass, then record any remaining device evidence separately.

Q29 FOLLOW-UP DIAGNOSTIC LANE (manual-only, non-gating): the `q29-diagnostic` job in `.github/workflows/android-ci.yml` runs only the fixed `AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName`, `DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort`, and `DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats` selectors, with emulator cores set to 2 to match the observed KVM capacity. It captures bounded `dumpsys activity lastanr`, CPU/memory/I/O PSI, `dumpsys cpuinfo`, and `top` evidence. The separate `q29-diagnostic` profile is exact-set strict and reports NON-GATING; it cannot establish VPN/data-path/device acceptance or authorize merge/I02 closure. Run `46123780041` collected exactly those 3 selectors: AppLaunch and HEV smoke PASS, while the lifecycle selector ERRORed with `RootViewWithoutFocusException` at `DpiNativeLifecycleAcceptanceTest.kt:72` (window focus false). Per-test logcat timestamps show lifecycle began 08:11:06.627 and failed 08:11:23.137; AppLaunch ran 08:10:56.359–08:11:06.478 and HEV smoke 08:11:23.227–08:11:23.278. The newly uploaded repository artifact `android-q29-diagnostic-46123780041.zip` includes full logcat, JUnit XML and resource snapshot (SHA-256 `e0c28fc275c4248dbc30ccd5c2a3212fd054057a42f031cb998bbcb9c375fb87`). It resolves the prior artifact-access gap: raw logcat contains nine system-process ANR records from 08:04:26–08:07:53, all before the focused tests began; none identify the app. The first is SystemUI `SystemUIService` waiting 20,071 ms, with load `12.59/3.72/1.31`, CPU PSI `some avg10=83.43`, memory PSI `some avg10=0.51`, and I/O PSI `some avg10=28.31`; later system ANR CPU PSI `some avg10` peaks at 96.47. At teardown the focused window is still `Application Not Responding: com.android.systemui`, with launcher resumed. However, `dumpsys activity lastanr` says “no ANR has occurred since boot”; direct shell reads of CPU/memory PSI are denied. The artifact’s immediate post-test snapshot reports I/O PSI `some avg10=9.35`/`full avg10=0.14`, while `top` shows 189% idle on 2 vCPUs; those snapshots are not contemporaneous with the ANR or test failure. No thread stack or selector-time ANR is available. System ANRs preceding the focus ERROR and a lingering SystemUI ANR window make system/emulator focus interference plausible, but do not prove the mechanism or causal link. The same-commit full push run `46122773966` collected all 14 exact selectors: 13 PASS, 1 product FAIL (app-owned `VpnService` absent), 0 ERROR/SKIP/mismatch; the lifecycle selector PASSed in 6.53s. The full gate remains red on the VPN producer and mandatory for merge/I02 closure; neither result establishes VPN/data-path/device acceptance.

PRODUCTION PRODUCER: App's explicit VPN-mode Start action and Android `VpnService` consent/lifecycle callbacks.
REAL CALLER / EDGE: A request issued by the acceptance client through Android's established TUN; platform VPN revoke is the negative edge.

CONTRACTS:
- CT-I02-S2.1 [PRESERVATION] INV: INV7 — VPN mode starts only after consent and uses selected HEV to route eligible applications through the ByeDPI SOCKS listener. The official Telegram package and ByeZapret package are excluded from the TUN; the local MTProto↔WS relay egress is direct. Revoke transitions to a truthful stopped/error state; Telegram routing remains independent.
- CT-I02-S2.2 [CONSTRAINT] INV: INV8 — The VPN adapter is built from the immutable HEV revision and pinned dependency commits for supported Android ABIs, and the app can load the native library and call its linked API. This is build/link evidence only; it does not imply TUN readiness or VPN traffic acceptance.

KILL-TARGETS:
- CT-I02-S2.1 | TEST-I02-2.1 | SITE: bypass the app's real start/consent flow or ignore revoke; test must fail on missing routed request or stale-active state.
- CT-I02-S2.2 | TEST-I02-2.2 | SITE: remove the HEV native target or its upstream sources from the app CMake build, or sever the native API link; the exact instrumentation selector must fail library loading, revision assertion, or linked stats call after successful collection.

STEP-EXIT-CHECKS:
- CHECK-I02-2.2 | STEP: STEP-I02-2.0 | TEST-ID[]: [TEST-I02-2.2]
- CHECK-I02-2.1 | STEP: STEP-I02-2.1 | TEST-ID[]: [TEST-I02-2.1]

- [x] STEP-I02-2.0: Vendor and build the Q28-pinned HEV source/dependencies through the app's existing CMake/NDK seam; prove packaged ABI linkage and the exact runtime smoke-selector. This is a prerequisite only and does not claim a working VPN or TUN. EXIT-CHECK: CHECK-I02-2.2. CI run `46130467855` passed the new fail-closed mutation sequence before invoking the unchanged full acceptance runner: baseline smoke PASS, HEV producer-removal assertion kill, JNI stats caller-edge bypass assertion kill, byte-for-byte source restoration and restored smoke PASS. The mutation phase logs are in the uploaded artifact but could not be retrieved in this session (Actions artifact download returned EOF); the wrapper's `set -e` sequence and observed subsequent full-selector execution establish that all internal exact-JUnit/reason/restoration checks completed successfully. The same run's API 37 smoke selector passed in the full collection; prior build/package evidence covers configured `arm64-v8a` and `x86_64`. This closes only CHECK-I02-2.2; it does not imply VPN/TUN behavior, physical-device efficacy, or Slice 2/I02 completion.
- [ ] STEP-I02-2.1: Wire VPN consent, start, traffic observation and revoke behavior through the real app path. EXIT-CHECK: CHECK-I02-2.1. Run `46130467855` collected all 14 exact selectors: 13 PASS, 1 FAIL, 0 ERROR/SKIP/mismatch. The sole FAIL is the known expected-red app-owned `VpnService` assertion in `startHevVpnExcludeTelegramAndRelayAndRevoke`; the selector stops before consent, TUN, routed fixture request, revoke, cleanup or Proxy independence. The full gate therefore remains red and CHECK-I02-2.1 is open.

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
