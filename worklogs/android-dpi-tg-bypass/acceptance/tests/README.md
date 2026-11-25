# Acceptance test index and execution state

## Current state: SOCKS5 and malformed-strategy handling implemented; awaiting Actions verification

The app now has an explicit Start/Stop loopback SOCKS5 CONNECT server, and malformed/non-object JSON is surfaced as the localized validation error without replacing the last-good label. The existing acceptance assertions are unchanged. Arena lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the execution runner. Earlier setup defects were corrected: obsolete `sdkmanager tools`, API 37 minor package path (`android-37.0`), and KVM access. The Gradle instrumentation selector was corrected from unsupported `--tests` to AndroidJUnitRunner's `-Pandroid.testInstrumentationRunnerArguments.class=...` filter. Run `45678009268`, attempt 2, collected exactly 3 selected tests, 1 pass, 2 assertion failures, 0 errors and 0 skips. Run `45683879707` reproduced the same two assertion failures; its report is archived in the repository. A CI summarizer prints collected test names/counts and concise failures into the job log and summary. Run `45685298693` on pre-fix commit `a174272` completed with failure in the emulator acceptance step; its report/log download returned EOF during this session. This is the same app source as run `45683879707`, whose archived report identifies the same two assertion failures. Commit `237c1bf` (including implementation `1042ce6`) passed the JVM/lint/build job, but emulator run `45686689137` failed at the exact Android acceptance selector step. Actions artifact/log downloads returned EOF. I added per-test Checks annotations without changing assertions. Run `45688503001` annotations then gave the exact outcome: 3 collected, AppLaunch and malformed-strategy tests passed, and the SOCKS test failed because CONNECT returned reply `5` (connection refused). The test fixture used `InetAddress.getLoopbackAddress()` while the SOCKS request explicitly targets `127.0.0.1`; I changed only the fixture bind to explicit IPv4 to remove emulator IPv4/IPv6 ambiguity. Assertions remain unchanged. CI verification of this correction is pending. I02 DPI production work remains gated on the planned sensitivity/evidence checks.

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
