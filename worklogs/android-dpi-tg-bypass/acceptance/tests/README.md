# Acceptance test index and execution state

## Current state: selector collection verified (run 45678009268, attempt 2) — 1 pass / 2 expected-red on inert shell; JVM green; emulator boots; I02 production work remains blocked

Updated 2026-11-25. Run `45678009268` (attempt 2, commit under analysis `992de95568a2c6f1bc2d34e996f47abb3682aae7`) executed exactly the three declared methods on `emulator-5554` (AVD "test(AVD) - 17", API 37.0, google_apis, x86_64, pixel_2, KVM): collected 3 / passed 1 (`AppLaunchAcceptanceTest.mainActivityLaunchesAndShowsProductName`) / failed 2 / errors 0 / skipped 0. Both failures are expected-red feature assertions against the intentionally inert shell (`DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest` — assertion at `DpiProxyAcceptanceTest.kt:40`, no SOCKS5 listener on 127.0.0.1:1080; `DpiConfigAcceptanceTest.rejectInvalidStrategyAndKeepLastGood` — Espresso assertion at `DpiConfigAcceptanceTest.kt:30`, `validation_error` stayed empty), proven assertion-level by source, logcat and the Espresso screenshot. There is no selector mismatch, zero-test collection, skipped test, emulator, runner or setup error; `test-result-exit-code.txt` = 1 is the designed gate state until SLICE-I02-1 lands. Full analysis: `../run-45678009268-attempt-2-instrumentation-analysis.md`; ledger: E65. I02 DPI production work remains blocked until SLICE-I02-1/2 prove sensitivity (kill-target) evidence and the gate-policy question (see run report §10) is decided.

History (superseded 2026-11-25 by the attempt-2 record above): The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Runs `45669649837` and `45669956965` first failed because `android-actions/setup-android@v3` invokes removed SDK package `tools`; run `45672787318` then exposed the incorrect `platforms;android-37` package ID. Those are fixed using the hosted SDK directly and Android 17's minor-versioned `android-37.0` platform. The app selects `compileSdkMinor = 0`/Build Tools `37.0.0`; CI uses emulator-runner `api-level: 37.0`. In run `45673918672`, the JVM/lint/debug APK job passed, while KVM was unavailable. After adding KVM permissions, run `45675635767` confirms the JVM job passes and emulator launches. The actual Gradle test invocation then failed before collection because `connectedDebugAndroidTest` does not accept Gradle's `--tests` option (`Unknown command-line option '--tests'`). The workflow and planned instrumentation selectors now use the documented `-Pandroid.testInstrumentationRunnerArguments.class=Class#method` interface with comma-separated exact tests; selector collection is verified as of run `45678009268` attempt 2 (see above).

The documentation-plan tests remain separate. They do not prove Android behavior, app composition, a device, Telegram, YouTube, provider behavior or release readiness.

## Planning-artifact test

- `TEST-I01-1.1` — historical docs-artifact gate. Selector: `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py PlanConsistency.test_historical_research_artifacts_present`.
- `TEST-PLAN-1.1` — roadmap metadata, increment links and V2 metadata. Selector: `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py PlanConsistency.test_roadmap_metadata_and_increment_links_resolve`.
- `TEST-PLAN-1.2` — I02 unique CT/Test IDs, one-primary-INV contract syntax and explicit CT-to-test mapping. Selector: `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py PlanConsistency.test_i02_ct_and_test_traceability_is_one_to_one`.

Run from the repository root. A green result means only the checked document structure is internally consistent. It does not close the product acceptance closure.

## Product-test admission policy

Before a production slice:

1. Verify actual app repository, Gradle wrapper/module, plugin, test source sets, runner, package and device infrastructure.
2. Resolve the `applicationId` gate before scaffold; verify each exact selector with the actual runner and ensure it collects precisely the intended test.
3. Create/execute acceptance tests before production behavior. A new-feature assertion may fail as expected, but selector collection, setup and sensitivity must work. A known-bad/no-op witness must demonstrate both producer-removal and caller/EDGE-bypass detection; restore witness changes before implementation.
4. Save code revision, plan/test version, exact command, environment/device/network, output/verdict, reviewer and limitations in the ledger/E2E record.
5. Treat skip, timeout, collection/setup/runner error, no tests, inability to prove sensitivity or unavailable required oracle as ERROR/BLOCKED—not PASS and not an implicit waiver.

App acceptance mappings are maintained in the corresponding active increment. Device procedures and their executed evidence belong in `../../e2e/` relative to this file. Do not copy a proposed selector here and imply that it already ran.
