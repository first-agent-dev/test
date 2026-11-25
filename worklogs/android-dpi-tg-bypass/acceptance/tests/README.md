# Acceptance test index and execution state

## Current state: JVM build passes; emulator KVM setup fix pending; instrumentation NOT RUN

The checked-out tree has a minimal Android Gradle app shell, unit and instrumentation acceptance source, plus GitHub Actions CI and tag-release workflows. Arena itself lacks a local JDK/Gradle/Android SDK/emulator; GitHub-hosted Actions is the approved execution runner. Runs `45669649837` and `45669956965` first failed because `android-actions/setup-android@v3` invokes the removed SDK package `tools`. Replacing that action fixed SDK configuration. Run `45672787318` then identified the unpublished package ID `platforms;android-37`; Android 17 publishes minor-versioned platform `android-37.0`. The app now sets `compileSdkMinor = 0`/Build Tools `37.0.0`; CI uses exact package IDs and emulator-runner `api-level: 37.0`. In run `45673918672`, the JVM/lint/debug APK job passed through the exact identity test. Emulator setup installed the API 37.0 image but did not boot: the action detected no accessible `/dev/kvm`, forced `-accel off`, and the emulator rejected software CPU emulation, so instrumentation never ran. Both CI and tag-release workflows now enable KVM udev permissions, assert `/dev/kvm` is readable/writable, require hardware acceleration and suppress emulator metrics. This mitigation awaits a fresh run; emulator boot, selector collection and product acceptance remain unverified, so I02 DPI production work stays blocked.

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
