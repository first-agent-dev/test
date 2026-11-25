# Acceptance test index and execution state

## Current state: JVM build passes; emulator boots; instrumentation selector fix pending CI verification

The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Runs `45669649837` and `45669956965` first failed because `android-actions/setup-android@v3` invokes removed SDK package `tools`; run `45672787318` then exposed the incorrect `platforms;android-37` package ID. Those are fixed using the hosted SDK directly and Android 17's minor-versioned `android-37.0` platform. The app selects `compileSdkMinor = 0`/Build Tools `37.0.0`; CI uses emulator-runner `api-level: 37.0`. In run `45673918672`, the JVM/lint/debug APK job passed, while KVM was unavailable. After adding KVM permissions, run `45675635767` confirms the JVM job passes and emulator launches. The actual Gradle test invocation then failed before collection because `connectedDebugAndroidTest` does not accept Gradle's `--tests` option (`Unknown command-line option '--tests'`). The workflow and planned instrumentation selectors now use the documented `-Pandroid.testInstrumentationRunnerArguments.class=Class#method` interface with comma-separated exact tests; these corrections await a fresh CI run. No Android tests have yet been collected/executed; I02 DPI production work remains blocked until selector collection and expected-red assertions are verified.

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
