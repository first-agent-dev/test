---
name: android-increment-workflow
description: Plan, implement, verify, and hand off Android increments using this repository's roadmap, schema-v2 planning, Windows PowerShell test workflow, and published log bundles.
---

# Android Increment Workflow

Use this skill for implementation and acceptance work in this repository. For GitHub Actions runner changes, also follow `.github/skills/github-actions-runners/SKILL.md`.

## Planning map (quick reference)

1. `roadmap.md` defines product scope, release gates, increment order, and the active increment.
2. An **increment** owns its admission criteria, CTs, dependencies, and exit evidence.
3. A **slice** groups related contracts and behavior inside an increment.
4. A **step** is the smallest independently traceable implementation/verification unit.
5. Preserve the chain: `Roadmap → Increment → Slice → Step`; do not skip dependencies.
6. Map every step to plan IDs, invariants, contracts, selectors, and DoD before editing.
7. `notes/agent-planning-v2.md` is the planning/schema authority; do not invent a parallel format.
8. `notes/invariants-and-contracts.md` defines cross-cutting invariants and contract ownership.
9. `notes/open-questions.md` is authoritative for unresolved/decided Q# decisions.
10. Stop for an unresolved blocker or new product/policy/contract choice; do not infer a decision.
11. Append evidence and decisions to `ledger.md`; never rewrite history or turn a run into a broader claim.
12. Keep E2E scenarios/selectors in `acceptance/` and device/release evidence in `e2e/`.
13. Add/update E2E coverage for ledger-worthy behavior and link its TEST-ID, CT, and invariant.
14. Acceptance tests must exercise the real production caller and preserve negative oracles.
15. Mutation tests must prove the planned producer and caller-edge kill targets, then restore source.
16. Host, JVM, instrumentation, full-gate, emulator, and target-device evidence are distinct.
17. Keep the current branch, use the smallest allowed file set, then commit and push each finished round.

## Required engineering contract

Apply the following execution contract to every implementation step:

```text
Act as a senior engineer accountable for this code in production.
Start with grounding all task related context in plan documents, notes and ledgers + current code surface;
Start with updating existing seams in code or creating new ones if there is nothing to reuse. That way the follow-up work will be tied to existing seam.

Decision and Engineering Rules

Treat the plan's specifications and DoD as authoritative, maintain dependency order.

Prefer the simplest mechanism that fully satisfies the target behavior and handles main edge cases;

Reuse existing project infrastructure; reuse established or Industry-standard production-grade implementation patterns;

Build robust, maintainable implementations without speculative abstractions or out-of-scope changes;

Where the plan leaves room for engineering judgment, choose the approach an experienced real-world production team would take.

For every lifecycle or asynchronous path, carry and validate the owning run ID/generation and request/query ID; serialize state transitions at the owner and propagate each accepted status change to the real caller/UI. Reject stale callbacks and never let READY/STARTING overwrite a newer STOPPING/terminal state.

Check and explicitly handle every storage, dispatch, native-cleanup, callback and recovery result. Return bounded actionable errors, perform safe cleanup, and never report READY/STOPPED when persistence or authoritative cleanup failed; logging alone is not error handling.

Plan new E2E tests for ledger appends to verify features work as intended.

Stop and Escalation Rules

Stop immediately and do not guess if:

an existing blocking question remains unresolved, or

implementation reveals a new policy, contract, or product choice not settled by the plan or recent documents.

Promote any new or unresolved blocker to Q# with clear context, impact, and resolution options - a senior engineer take.

Execution Loop (Repeat for Each Step)

Before Editing — Read the relevant source code first, then state concisely:

Traceability: Plan Invariants, contract(s) addressed by this slice;

Allowed Files: Exact files permitted to change, both existing and new ones.

Concrete Intent: The specific idea/change being implemented now;

Behavior Delta: Source-verified current behavior vs. specified target behavior;

Code Mechanism: Exact implementation mechanism;

Production Safeguards: Critical production best practices, invariants, and edge-case protections required for this mechanism;

Failure Behavior: Error handling, failure modes, and state/fallback guarantees;

Verification Plan: DoD, negative proof, tests writing per planning schema v2, and producer kill-check target + EDGE KILL-CHECK.

After Editing — Verify the Steps:

Run targeted tests for affected code;

Run static checks relevant to the changed files;

Inspect git diff to confirm minimal, clean changes within the allowed files;

Never treat "no exception raised" as proof of completion; verify both target behavior and negative proof against the DoD and Invariants in plan;

After completing a task, run targeted mutation testing before proceeding;

Send back a report.

Work methodically, focus on correctness and verifiability.

after each round make a commit and push changes.
```

## Repository planning and evidence procedure

Before source work, inspect at least:

- `worklogs/android-dpi-tg-bypass/roadmap.md`
- `worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md` for I02
- `worklogs/android-dpi-tg-bypass/notes/agent-planning-v2.md`
- `worklogs/android-dpi-tg-bypass/notes/invariants-and-contracts.md`
- relevant sections of `worklogs/android-dpi-tg-bypass/notes/open-questions.md`
- `worklogs/android-dpi-tg-bypass/ledger.md`
- `worklogs/android-dpi-tg-bypass/acceptance/tests/README.md`
- the relevant acceptance selectors and existing E2E/device records under `acceptance/` and `e2e/`

For I02 Slice 3, preserve Q22/Q34/Q35: candidate input is a validated structured strategy+hostlist draft, not promoted to last-good by testing or reporting; both manual choices are user reports and both enter recovery; no automatic network probe; no YouTube playback claim without the official YouTube app; restore prior runtime and persisted last-good on every terminal path; candidate/recovery timing values are adjustable targets, not guarantees. Stay in ByeDPI scope; do not start TG/I03. Never alter a selector/oracle or acceptance contract without a versioned replanning decision.

For every source round, state the exact allowed paths before editing. Keep artifacts/logs out of source commits unless the plan requires them. Do not reset, restore, delete, or stage pre-existing tracked log/artifact deletions without explicit authorization. Commit source/documentation changes to the current branch only and push only that branch. User-side run-log commits may advance the same branch; inspect them and integrate safely without force-push.

## Windows VS Code PowerShell test workflow

The user's local runner is Windows VS Code's integrated PowerShell. Give copy/paste-ready PowerShell commands, not bare Bash commands. In particular, do **not** tell the user to run `bash .github/scripts/run_i02_hev_acceptance.sh` directly unless Bash is known to be on `PATH`. Command blocks must use concrete paths already provided or discovered from the user's environment—never runnable-looking `<placeholder>` paths—and should be organized as small, ordered, self-contained blocks. For multi-step device flows, wrap each block in `& { ... }`, set `$ErrorActionPreference = 'Stop'`, check `$LASTEXITCODE` immediately after every native command, and gate later phases on prior success; never install or test APKs after a failed build.

### Full local I02 gate (preferred when ready)

Start the PowerShell bootstrap, not `python` directly. It execution-probes Python >=3.10 and searches an explicitly supplied `GATE_PYTHON`, registered installs from `py -0p`, common install roots, and PATH; WindowsApps Store aliases and non-executable shims are rejected before any device action. The selected absolute Python path is passed to the orchestrator and Gradle child processes. The bootstrap then discovers Git for Windows Bash, starts the fixture, runs the I02 VPN mutation/full acceptance sequence, and publishes one sanitized log bundle to the current branch:

```powershell
.\.github\scripts\run_i02_hev_acceptance.ps1 --adb "D:\Android\Sdk\platform-tools\adb.exe"
```

Replace only the `--adb` value if the user's Android SDK is elsewhere. If their working Python installation is in a custom location that is not returned by `py -0p`, a common install root, or PATH, pin its executable explicitly; do not rely on a bare `python` command or Store alias:

```powershell
$env:GATE_PYTHON = "C:\Tools\Python314\python.exe"
.\.github\scripts\run_i02_hev_acceptance.ps1 --adb "D:\Android\Sdk\platform-tools\adb.exe"
```

If Bash auto-discovery fails but Git for Windows is installed, pass its real path explicitly:

```powershell
.\.github\scripts\run_i02_hev_acceptance.ps1 --adb "D:\Android\Sdk\platform-tools\adb.exe" --bash "C:\Program Files\Git\bin\bash.exe"
```

If the bootstrap reports `SETUP_ERROR[python]`, inspect the selected path/version and set `GATE_PYTHON` to the actual `python.exe`; the script prints searched sources and starts no Android/device phase on setup failure. If Bash cannot be found, configure Git for Windows or supply its real `bash.exe` path. These are setup failures, not Android results. Do not classify them as Android assertions or run the `.sh` file directly from PowerShell.

### Focused Windows commands

These can be used for faster iteration before the full gate:

```powershell
.\gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath'
```

For another exact Android instrumentation selector, replace the class/method after `class=` while keeping the entire property in one PowerShell single-quoted argument. This avoids PowerShell/Gradle splitting the property or treating `#` as shell syntax. Prefer class-level runs when they cover the intended slice; do not invoke the same class once per test without a reason.

The direct `connectedDebugAndroidTest` task does **not** start the repository's host VPN HTTP fixture. Do not use it as the complete VPN acceptance gate: tests that require `10.0.2.2:18080` will fail setup if the fixture is absent. The Python full-gate orchestrator owns that fixture and must be used for VPN data-path and full-I02 evidence.

### Keep test levels distinct

- Python `unittest` host suite: runner/planning/summarizer/source harness only; not Kotlin compilation or Android runtime.
- `:app:testDebugUnitTest`: Gradle/JVM tests; not Android instrumentation.
- `:app:compileDebugKotlin :app:compileDebugAndroidTestKotlin`: app/test source compilation only.
- `:app:connectedDebugAndroidTest`: real test APK on the attached emulator/device; direct invocation still lacks the full-gate host fixture/mutation orchestration.
- `run_i02_hev_acceptance.py`: complete local I02 gate with VPN fixture, mutation sequence, strict full Android selector suite, cleanup, and one log publication.
- Emulator evidence is not Nothing Phone (3a), carrier/DPI efficacy, Telegram transfer, YouTube playback, or release evidence.

Optional host suite from PowerShell:

```powershell
$env:PYTHONPATH = ".github/scripts;worklogs/android-dpi-tg-bypass/acceptance/tests"
python -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests
```

## User run → agent analysis loop

1. Before asking for a run, commit and push the source SHA being tested; give one optimal PowerShell command (or a small ordered set) and state exactly what it covers and what it does not.
2. The log wrapper publishes on the current branch. After the user reports a run, `git fetch origin <current-branch>`; inspect branch divergence and identify new `[skip ci]` log-only commits before changing source. Never force-push or accidentally bundle unrelated local deletions.
3. Locate `worklogs/android-dpi-tg-bypass/acceptance/run-logs/<run-id>/run-manifest.json`. Check `source_commit`, exact command, exit code, `omitted`, and selector XML before reading per-test logcat/screenshots. A bundle can include a passed compile and a failed selector; classify them separately.
4. Read the exact JUnit XML failure/error and the matching per-test log/screenshot. Correlate timestamps, view hierarchy, target device/API, fixture requests and Gradle console. Name each failed selector and its actual assertion/phase.
5. Distinguish product FAIL, instrumentation/test-oracle failure, runner/setup failure, missing fixture, cancellation, and log-publisher failure. Do not infer cause from the top-level `BUILD FAILED` line alone.
6. If tests fail, update the traceability and allowed-file plan, make the smallest evidence-based correction, then rerun the narrowest relevant Windows selectors. Do not weaken visibility, timeout, state oracles to make tests green.
7. After focused tests pass, run planned producer/caller mutations and restored-source tests, then the full gate. Record exact results and residual unknowns in the ledger/E2E record.
8. After every finished source round, run static checks/diff review, commit and push only the current branch. Report commit, pushed branch, exact next PowerShell command, and gates still open.

## Mutation and negative-proof expectations

Follow the exact CT/TEST-ID/SITE/KILL-CHECK schema in the active increment and planning v2. For every implementation seam, identify: the production producer, the actual caller/edge, the assertion expected to fail when each is removed/bypassed, and the restored-source proof. A mutant that fails to compile or fails in an unrelated setup phase is not a valid kill. Record baseline → targeted mutant(s) killed at their intended assertion → byte/source restoration → restored baseline pass. Host structural mutation proof is not Android runtime proof, and Slice 2/VPN mutations do not close Slice 3 candidate lifecycle mutations.

## Git and reporting

- Always check current branch/status/diff first; never switch, rename, or push another branch.
- Log publishing can add remote commits while source edits are local. Fetch and inspect paths/parents; integrate only after confirming they are log-only and non-conflicting.
- Stage the explicitly allowed paths; preserve pre-existing tracked deletions and unrelated edits.
- Run `git diff --check`; relevant Python compilation/tests; Bash syntax when scripts change; resource XML parsing when resources change; Gradle/JVM/instrumentation tests as available.
- Commit and push after each completed round. If a gate is unavailable, say so and keep its status OPEN; do not label the whole task complete.
- Final reports separate what changed, exact PASS/FAIL evidence, unrun gates, current commit/branch, and the next copy/paste PowerShell command.
