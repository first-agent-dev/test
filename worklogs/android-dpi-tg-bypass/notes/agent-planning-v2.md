# Agent working memo — AI-NATIVE-PLAN-V2

**Applies to:** every future planning and implementation session for `RM-android-bypass` unless the user explicitly versions/replaces it. Read this before editing plans or touching app code. The user's full V2 rules remain authoritative; this file records their application to this Android/Kotlin/NDK project and corrects the old Python/First-Agent assumptions.

## Start every session by grounding

1. Read the current roadmap, active increment, invariant registry, acceptance and E2E files, open questions, ledger, and current git status/diff.
2. Inspect the actual app source, manifest, build configuration, test source sets, dependencies and existing tests before making claims or planning a code change. This checkout contains an Android app shell, Gradle configuration and GitHub Actions workflows, but no integrated ByeDPI/HEV native runtime. Confirm current files and branch state before relying on this snapshot. Do not invent modules, class/function names, current tests, or guarantees. If the implementation repository or Android runner is unavailable, plan/document only and record the blocking boundary.
3. Keep exactly one roadmap and one separate document per increment under `worklogs/android-dpi-tg-bypass/`. Use rolling-wave depth: detail only the active/next increment; keep later increments to goals, scope, non-goals, dependencies and known gates until activation. Execute increments strictly serially: I01 is complete, I02 is active; do not admit I03 until I02 is complete, and preserve the same gate through I04 and I05.
4. Preserve product decisions in the tracker/contracts: Telegram must pass both Wi-Fi and cellular on Nothing Phone (3a); direct TG relay egress by default; last-good or neutral/no-desync + “bypass unconfirmed”; official-app manual YouTube playback; capability gates; safe operational settings editable in-app from V1; no arbitrary executable remote config.

## Plan structure and traceability

- All roadmap/increment metadata uses `Plan-Format: AI-NATIVE-PLAN-V2`, stable unique IDs, date/status/dependencies and the shared `Roadmap-ID`.
- Roadmap states goal, non-goals, constraints, completion gates, increment order/status/dependencies and links. It details only the active increment. Status changes require matching evidence; project completion also requires agreed integration, device/E2E and deployment gates.
- Each active increment states goal/scope/non-goals/constraints/current baseline/admission, stable invariants, scenarios when useful, slices and exit criteria.
- Each CT is exactly one of `FUNCTIONAL`, `CONSTRAINT`, `PRESERVATION` and names exactly one primary `INV`. Many CTs may map to one INV. CT IDs are unique and stable.
- Each TEST-ID maps to exactly one CT and one exact executable selector/nodeid. Each step has an EXIT-CHECK with the TEST-ID(s) that prove the step. No test-to-contract or scenario-to-contract relationship is implied; write it explicitly.
- Each slice states intent, dependencies, actual production producer, real caller/EDGE, contracts, tests, steps, negative cases, producer-removal and caller-bypass kill targets, and observable DoD. Prefer a working user/system seam before internal design; avoid speculative private classes.

## Android-specific acceptance discipline

- Use the actual configured Gradle/JUnit/AndroidX runner and exact fully qualified class+method selectors accepted by that runner. Do not use guessed `pytest`, Python nodeids, wildcard test class selectors as final traceability, or invented `:app` paths as present facts. A proposed selector is not executable evidence until it collects in the real app checkout.
- For physical-device flows, pair executable Android tests with a device/E2E runbook and an authoritative observed effect: Telegram message plus real upload/download; YouTube playback in the official app; actual VPN/TUN traffic and revoke; or completed recovery. A socket accept, mocked transport, unit result or TLS/site probe is not a substitute.
- Before production code for a slice, write and run its acceptance closure against the real project. Establish sensitivity using known-bad/no-op witnesses: remove the producer and bypass the real UI/service caller/EDGE. Restore the witness changes before implementation. Expected assertion failure is acceptable for new behavior; collection/setup/runner errors, skips, timeout and zero tests are ERROR/BLOCKED.
- A unit test that mirrors implementation internals is not enough. Test externally observable behavior and authoritative effects. Negative/failure paths must prove absence of side effects (e.g. last-good remains, no unintended mode starts, rollback continues, invalid settings do not apply).
- `NON_EXECUTABLE` is not a planner escape hatch. If device/hardware or an external app is needed, define the actual run protocol and evidence record; if a mandatory acceptance oracle cannot run, stop the dependent slice and replan/ask instead of calling it complete.
- Before each code slice, state INV → CT → TEST-ID, allowed files, intent, behavior change, failure modes, producer/EDGE and checks. Afterward, run target tests/static checks/mutation/EDGE checks, review diff, append exact commands/results/limits to ledger, and distinguish PASS, FAIL, NOT RUN and unproven levels.

## Test and evidence taxonomy

Record separately: static/doc checks; local unit tests; Android composition/instrumentation; emulator; physical device; external integration/provider; deployment/release; host verdict. No level upgrades itself to another. Skip, timeout, collection/setup error or zero tests is ERROR. Keep evidence tied to plan version, code revision and test version. Device/E2E/host verdicts need environment and reviewer. Append decision/activity entries to `ledger.md`; do not rewrite historical evidence. Change a ratified test only via explicit `TEST-DEFECT` versioning, preserving old evidence and rerunning affected gates.

## Current stop condition

The repository contains an initial Gradle/app shell, acceptance sources and GitHub Actions workflows. Run `45690027635` passed the shell JVM/lint/build and API 37 emulator jobs, including three shell-level acceptance selectors; this is not DPI-engine acceptance and predates the minSdk increase to 29, so CI must be rerun against the current configuration. Q24 run `45744948591` collected six provisional v0.17.3 feature selectors: three passed and three had expected assertion failures against the shell. Those selectors/fixtures are historical and must be replanned for selected ByeDPI SHA `e2684772fbda45f2ff4fc220922a010370534216` and the CLI-line importer. No ByeDPI or HEV native runtime is integrated. User-selected identity is ByeZapret / `io.github.firstagentdev.byezapret`; current policy is minSdk 29 (superseding API 28), compile/target API 37 at implementation start. GitHub-hosted Actions is approved; Arena has no local Android toolchain. Keep I02 blocked until Q24 typed import/dry validation, Q25 safe lifecycle, Q28 HEV build/readiness/data path, exact revised selectors, sensitivity and required device evidence pass. Do not infer feature acceptance from shell tests or workflow-file existence.
