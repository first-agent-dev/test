# Acceptance test index and execution state

## Current state: API 37.0 package identifiers corrected; CI verification pending; product acceptance NOT RUN

The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Runs `45669649837` and `45669956965` first failed because `android-actions/setup-android@v3` invokes the removed SDK package `tools`. Replacing that action fixed SDK configuration: run `45672787318` passed `Configure Android SDK` in both jobs, then demonstrated that `platforms;android-37` is not a published package. Android 17 publishes the base platform with a minor version; workflow package IDs and emulator `api-level` now use `37.0`, app Gradle config explicitly selects `compileSdkMinor = 0` and Build Tools `37.0.0`, and the emulator-runner action owns installation of its platform/system image instead of duplicating those package installs. The release workflow was simplified to run lint, JVM and instrumentation checks inside the same emulator action before signing. These config changes are not yet CI-verified. No build, selector collection, emulator boot or acceptance test has completed; I02 DPI production work remains blocked.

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
