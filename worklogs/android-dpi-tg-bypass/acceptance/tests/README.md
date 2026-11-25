# Acceptance test index and execution state

## Current state: Actions build/emulator/selector collection verified; two feature assertions are expected-red on inert shell

The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Earlier setup defects were corrected: obsolete `sdkmanager tools`, API 37 minor package path (`android-37.0`), and KVM access. The Gradle instrumentation selector was also corrected from unsupported `--tests` to AndroidJUnitRunner's `-Pandroid.testInstrumentationRunnerArguments.class=...` filter. For run `45678009268`, attempt 2, its uploaded JUnit XML confirms exactly 3 selected tests, 1 pass, 2 assertion failures, 0 errors and 0 skips. `AppLaunchAcceptanceTest` passes. `DpiProxyAcceptanceTest` fails because the minimal shell does not create the SOCKS5 listener after Start; `DpiConfigAcceptanceTest` fails because the shell leaves `validation_error` empty instead of reporting the malformed strategy. These are expected feature failures at this scaffold stage, not Actions setup/selector failures. Added a CI report summarizer to emit the collected test names/counts and concise failure messages into the job log and summary. The JVM job and emulator instrumentation runner are operational, but the workflow remains red until the unfinished app behaviors are implemented; I02 DPI production work is still gated on the planned sensitivity/evidence checks.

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
