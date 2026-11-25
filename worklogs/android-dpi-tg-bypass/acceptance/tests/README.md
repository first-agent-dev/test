# Acceptance test index and execution state

## Current state: SDK manager setup passes; SDK package installation BLOCKED; product acceptance NOT RUN

The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Runs `45669649837` and `45669956965` failed because `android-actions/setup-android@v3` invokes the removed SDK package `tools`, causing `sdkmanager` to exit 1. The user supplied the detailed logs confirming this. The replacement in revision `db29b7a` uses the runner's preinstalled SDK and directly accepts licenses; in run `45672787318`, `Configure Android SDK` succeeded in both jobs, confirming that fix. However, installation of the requested SDK packages failed in both jobs, before Gradle build, selector collection, emulator boot or tests. The SDK-package step logs are needed to diagnose the new blocker. Artifact upload now uses `actions/upload-artifact@v7.0.2` (Node 24), and no-files-found is a warning rather than a masking error. I02 DPI production work remains blocked until package installation and acceptance gates pass.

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
