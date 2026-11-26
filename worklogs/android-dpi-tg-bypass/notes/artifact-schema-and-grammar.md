---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
document-role: PLAN-SCHEMA
status: NORMATIVE
---

# Planning artifact schema

This project uses the user's `AI-NATIVE-PLAN-V2` rules. The full project-specific working memo is `agent-planning-v2.md`; it does not weaken or replace the user's rules.

## Artifact ownership

```text
worklogs/android-dpi-tg-bypass/
  roadmap.md                     one roadmap / dependency order / current status
  increments/increment-NN-*.md   one document per increment
  acceptance/                    acceptance specifications and execution records
    tests/                       test index, IDs and evidence policy
  notes/                         invariant registry, decisions, research, agent memo
  e2e/                           target-device/provider run plans and run evidence
  ledger.md                      append-only project decision/activity/evidence record
```

Increment CT/TEST-ID tables are authoritative for requirement traceability. The invariant registry is authoritative for INV wording. Acceptance/run records never silently redefine a CT.

## Roadmap metadata

```yaml
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-<unique-project-id>
slug: <workspace-slug>
date: YYYY-MM-DD
status: PLANNING | IN_PROGRESS | BLOCKED | COMPLETE
active-increment: RM-<project>-I<nn>
```

The roadmap includes goal, non-goals, constraints, measurable completion gates, ordered increment IDs/goals/status/dependencies/links, and a deep link to the next increment. Later increments remain high-level until rolling-wave activation.

## Increment metadata and sections

```yaml
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-<project>-I<nn>
Roadmap-ID: RM-<project>
status: PLANNED | OUTLINED | IN_PROGRESS | BLOCKED | COMPLETE
dependencies: [RM-<project>-I<nn>]
```

An active increment defines goal, scope, non-goals, constraints, inspected baseline/admission, exit gates, stable INV entries, optional explicit scenarios, and slices. Each slice has intent, dependencies, production producer, real caller/EDGE, typed contracts, acceptance tests, kill-targets, step-exit checks, ordered steps with observable EXIT-CHECK, negative cases and DoD. Do not use a slice name or existence of code as evidence of closure.

### Traceability rules

- A CT ID is stable and unique; exactly one type (`FUNCTIONAL`, `CONSTRAINT`, `PRESERVATION`) and exactly one primary `INV:`.
- A TEST-ID maps to exactly one CT and one exact executable runner selector/nodeid. A CT may have several tests. A scenario only links the CT IDs explicitly listed in its `CT-ID[]`.
- Every slice step has a CHECK-ID linked to one or more TEST-IDs; each step appears once in the step list, not duplicated under check definitions.
- Producer removal and caller/EDGE bypass must cause the relevant acceptance to fail. Include the SITE (production seam/edge), negative witness and expected failure.

## Android test selector convention

Use the Android project's actual Gradle wrapper (if present), module, plugin and configured runner; never assume they exist. This checkout currently has an Android `:app` Gradle module and GitHub Actions runner, but no checked-in Gradle wrapper. The shell acceptance evidence does not cover DPI engine behavior: there is no integrated ByeDPI/HEV runtime. Current platform policy is minSdk 29 (Android 10+), with compile/target API 37 at implementation start; Android 9/API 28 is no longer in scope. Q24's selected-SHA importer and Q25/Q28 runtime gates remain blocked. A selector, after verified package/class/method names, should be concrete, for example:

```text
./gradlew :<verified-module>:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class='fully.qualified.acceptance.ClassName#exactMethodName'
```

or the corresponding configured JVM test task. For the present shell, CI invoked the `:app` connected Android test task with AndroidJUnitRunner's class filter; consult the workflow and acceptance index for the recorded command. The three shell-level selectors passed in run `45690027635` before the minSdk increase to 29; rerun CI against the current configuration. The six Q24 selectors in `45744948591` were still tied to a provisional v0.17.3 contract (three PASS, three expected assertion failures). These are historical evidence only; replan exact Q24 selectors for the selected SHA/importer through TEST-DEFECT before implementation admission, recollect, execute and establish sensitivity. No wildcard-only mapping; no Python/pytest assumption. Hardware/manual tests need explicit run instructions and authoritative observed effects, a named reviewer where required, and an evidence record; they do not become executable merely by being written down.

## Status and evidence

Use `PASS`, `FAIL`, `NOT RUN`, `BLOCKED`, and `ERROR` distinctly. Skip, timeout, collection/setup/runner error or zero tests is ERROR, not proof. Expected assertion failure for not-yet-implemented behavior is acceptable only after selector/setup/sensitivity are confirmed. `NON_EXECUTABLE` is not allowed absent explicit authorized user permission. Unit tests do not imply Android composition, device, provider, host or deployment success. A status changes only with the evidence required by that increment.

If an accepted test is found defective, open a `TEST-DEFECT`: preserve prior selector and result, version the replacement, explain why, and rerun affected gates. Append decisions/actions/results to the ledger; do not rewrite historical evidence.
