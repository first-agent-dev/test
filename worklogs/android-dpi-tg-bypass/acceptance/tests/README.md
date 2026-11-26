# Acceptance test index and execution state

## Current state: historical shell-level selectors pass; Q24 parser/preview is written but unverified

Historical baseline commit `151210e` had an explicit Start/Stop loopback SOCKS5 CONNECT server, and malformed/non-object JSON was surfaced as a localized validation error without replacing the last-good label. That evidence predates the current Q24 edits and does not describe current import behavior. Arena lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the available execution runner. Earlier setup defects were corrected: obsolete `sdkmanager tools`, API 37 minor package path (`android-37.0`), and KVM access. The Gradle instrumentation selector was corrected from unsupported `--tests` to AndroidJUnitRunner's `-Pandroid.testInstrumentationRunnerArguments.class=...` filter. Run `45678009268`, attempt 2, collected exactly 3 selected tests, 1 pass, 2 assertion failures, 0 errors and 0 skips. Run `45683879707` reproduced the same two assertion failures; its report is archived in the repository. A CI summarizer prints collected test names/counts and concise failures into the job log and summary. Run `45685298693` on pre-fix commit `a174272` completed with failure in the emulator acceptance step; its report/log download returned EOF during this session. This is the same app source as run `45683879707`, whose archived report identifies the same two assertion failures. Run `45688503001` annotations gave the exact outcome: AppLaunch and malformed-strategy tests passed, while SOCKS CONNECT got reply `5` (connection refused). The fixture used ambiguous `InetAddress.getLoopbackAddress()` but requested IPv4 `127.0.0.1`. I changed only the fixture bind to explicit IPv4; all assertions remain unchanged. On commit `151210e`, Actions run `45690027635` passed both jobs (JVM/lint/build and API 37 emulator acceptance). Its per-test annotations report PASS for exactly the three selected tests: AppLaunch, SOCKS5 real HTTP request, and malformed-strategy rejection/last-good preservation. The summarizer completed successfully, so no selector mismatch, duplicate, skip, or instrumentation error was reported. This closes these three acceptance selectors on the CI emulator; it does not claim physical-device or broader I02 readiness. I02 DPI production work remains gated on planned sensitivity/evidence checks.

The documentation-plan tests remain separate. They do not prove Android behavior, app composition, a device, Telegram, YouTube, provider behavior or release readiness.

The six Q24 feature selectors from `45744948591` were tied to the withdrawn v0.17.3 JSON allowlist; three passed and three had expected assertion failures against the shell (E87). They are historical evidence only. TEST-DEFECT-I02-Q24-1 replaces the importer selectors with selected-SHA CLI-line cases: bounded typed operations/groups with warnings, malformed input, and forbidden/unknown-option rejection with last-good preview preservation. The workspace now contains the pure importer, preview UI, JVM grammar/argv tests and strict CI collection guards, but none has run after these edits. The current environment has no local Java/Gradle toolchain; Android/JVM execution and both producer/caller mutations remain pending. Do not infer product acceptance from the historical run, static consistency checks, or workflow edits. No native engine dependency is integrated and no Android NDK build has run.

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
