---
name: android-increment-workflow
description: End-to-end guide for planning, implementing, refactoring, and verifying Android increments in ByeZapret using AI-NATIVE-PLAN-V2, JVM TDD, headless instrumentation, and USB dogfooding on Nothing Phone (3a).
---

# Android Increment Workflow (ByeZapret)

Use this skill for all planning, implementation, refactoring, and testing work in this repository. For GitHub Actions workflow edits, also consult `.github/skills/github-actions-runners/SKILL.md`.

---

## 1. How the Planning System Works

This repository uses **AI-NATIVE-PLAN-V2** with strict separation between **living specs** and **append-only logs**:

| File | Role | Growth rule |
|---|---|---|
| `worklogs/android-dpi-tg-bypass/roadmap.md` | High-level goal, settled constraints (API 29+ / targetSdk 35), ordered increment table, active increment pointer | Keep concise (~1–2 pages). Never paste CI failure diaries here. |
| `worklogs/android-dpi-tg-bypass/increments/increment-NN-*.md` | **One major feature = one increment.** Owns all contracts, invariants, architectural rules, TDD test specs, and slices for that feature | Keep clean and readable as an actionable spec. |
| `worklogs/android-dpi-tg-bypass/notes/invariants-and-contracts.md` | Cross-cutting product invariants (`INV1`–`INV8`) | Normative; update only on explicit product decision. |
| `worklogs/android-dpi-tg-bypass/notes/open-questions.md` | Open blockers and settled decisions (`Q#`, `RK#`) | Grows over time by design. |
| `worklogs/android-dpi-tg-bypass/ledger.md` | Append-only chronological record of decisions, test runs, and milestones | Grows over time by design. Never rewrite history. |
| `worklogs/android-dpi-tg-bypass/e2e/` | Real-device checklists and Nothing Phone (3a) evidence | Append per-device test records. |

### How to write a great Increment (`increment-NN-*.md`)
When activating a new major feature (e.g., Telegram contour, Auto-pick):
1. **Define clear Goal & Exit Criteria** — observable user outcomes, not "code compiles".
2. **State Scope & Non-goals** — explicitly exclude adjacent features to prevent scope creep.
3. **List Architectural & Product Invariants** — link to `INV#` and add concrete structural rules (e.g., *"Activity stays ≤ 250 lines with no timers or business logic"*, *"Persisted config includes `schemaVersion` + `engineRevision`"*).
4. **Write the TDD Traceability Table** — every contract (`CT-I<nn>-*`) maps to at least one concrete `TEST-ID` and its exact test layer (`JVM TDD`, `Headless Instrumentation`, or `Device USB`).
5. **Break into 2–4 vertical Slices** — each slice has `INTENT`, `PRODUCTION PRODUCER`, `REAL CALLER / EDGE`, typed `CONTRACTS`, and ordered `STEPS`.

---

## 2. Hybrid Android Testing Pyramid

Do **not** fight fragile Espresso UI tests or run APK-rebuild mutation loops on slow CI emulators. Use the right test layer for the right risk:

1. **Layer 1 — JVM Unit & Contract TDD (`:app:testDebugUnitTest`) [~75% of tests]**
   - **Workflow:** Fix contract in increment → write failing (RED) JVM test → implement code → verify GREEN → run targeted **JVM mutation check** (temporarily break producer/edge, confirm test fails, restore).
   - **What lives here:** CLI/config parsers (`ByedpiCliImporter`), typed persistence (`PresetStore`), state machines & orchestration (`DpiController`, recovery timers, cooldowns), HTTP response classifiers.
   - **CI Gate:** Mandatory on every push/PR alongside `:app:lintDebug` and `:app:assembleDebug`. Fast (~2 min), deterministic, zero emulator flakiness.

2. **Layer 2 — Headless Instrumentation (`:app:connectedDebugAndroidTest`) [~20% of tests]**
   - **Where:** Local Windows API 35 emulator or USB-attached device (and manual `workflow_dispatch` in CI).
   - **What lives here:** JNI `.so` loading, `:engine` process start/stop, SOCKS5 handshake, HEV config/TUN integration, `VpnService` lifecycle.
   - **Rule:** Test services/bridges **directly (headless)** without clicking through Espresso UI. UI-interaction tests exist **only** where the user-visible path itself is the contract (journeys / Q34-style oracles) and must obey the Test-Writing Contract below. Pure launch smokes: at most 1–2.

3. **Layer 3 — Real-Device USB Dogfooding (Nothing Phone 3a) [~5% of tests, 100% of real-world truth]**
   - **Rule (Tracer Bullet):** Install `app-debug.apk` via USB (`adb install -r`) as soon as a vertical slice compiles and passes Layer 1 JVM tests.
   - **What lives here:** Real Wi-Fi + cellular networks, Nothing OS background/Recents survival, Android VPN consent & Settings revoke, official Telegram messages/media, manual YouTube playback.
   - **Logging:** Capture bounded `logcat` + run summary and commit to the branch with `[skip ci]` when recording device runs.

### Test-Writing Contract (anti-rot — added 2026-12-15 after the E383–E385 week)

One day of CI was burned on poisoned shared state, dead storage pins, ghost
selectors and geometry asserts. Every new or reworked test MUST obey this
contract. Background, assertion vocabulary and the migration matrix live in
`worklogs/android-dpi-tg-bypass/notes/testing-methodology.md` (PROPOSED); this
Skill is normative and wins if the note differs.

1. **Own a contract.** Every test cites its `CT-*` / `INV*` / `TEST-*` id in the
   KDoc. No id → the test is a dump candidate. Contract with no test → backlog gap.
2. **Assert behavior, not memory of implementation.**
   - Allowed: `R.string` references (product and test share ONE copy source);
     re-observe ("vote survived restart", "label restored after re-apply"); the
     product's own SSOT read path; real effects (SOCKS greeting, port closed,
     fixture received the request); accessibility semantics; contract negatives
     (Q34 regex); poll-await with a deadline; `isDisplayed()` when visibility is
     itself part of the contract.
   - Storage reads only through the product's exported constants
     (`SessionStateStore.KEY_*`), never string literals — a rename must break
     compilation, not the run.
   - Forbidden: hardcoded copy literals; legacy/dead storage keys (vacuous
     asserts); orchestrator/sentinel internals — except a documented
     interposition seam, which MUST restore state in `finally`; geometry
     (coverage %, coordinates, scroll offsets — `scrollTo` is navigation, never
     an assert); `findViewById != null` as a value; exact JSON/argv strings when
     behavior proves the same thing; fixed sleeps; pins on test counts/names
     inside the suite.

### UI Journey Gate (mandatory for every Espresso/Compose UI test)

A UI test is a **thin boundary check**, not a second implementation of the
feature. Before writing or changing one, put this in its KDoc (in addition to
the contract ID):

```text
UI boundary: the UI-specific behavior this test proves
Actions: the shortest user path needed to reach it
Oracle: the observable result the user gets
Seeded/bypassed edges: producer/caller paths not exercised, or NONE
```

- **Justify the layer.** If no user-visible interaction, accessibility
  semantics, rendering, lifecycle, or Android system boundary is part of the
  contract, test at the lowest layer instead. Put reducer/state matrices,
  exporter rules, storage mutations, and intent construction in JVM/headless
  tests when those layers can prove them. Do not combine them into a long UI
  journey just to accumulate coverage.
- **Keep one primary user task and the shortest path to its outcome.** Every
  extra UI action and behavior assertion must map to a planned invariant or
  contract clause; otherwise remove it or move it to a lower-layer test. Direct
  helper/API calls may seed input through a documented seam, but MUST be named
  in `Seeded/bypassed edges` and must not replace the UI action under test.
  Cross-contract journeys require explicit ownership in the plan. A test that
  seeds data past a producer edge proves only the downstream UI boundary, not
  the full end-to-end path.
- **Select actions by accessible semantics, not layout.** For a text-labelled
  View, match its localized visible/accessibility name (`withText(R.string…)`),
  adding a clickable-role matcher if that name is not unique; for an icon-only
  View, use its localized, human-meaningful `contentDescription`
  (`withContentDescription(R.string…)`). In Compose, prefer semantics matchers
  for role/action plus text or content description. Never add a fake
  `contentDescription` solely as a test ID — it is an accessibility
  promise to users. Use a stable View ID or Compose `testTag` only as a last
  resort when no suitable user-facing semantic selector exists, and document
  why. Do not select by coordinates, child index, parent/sibling chain, or
  incidental view-class/layout structure; the semantic selector must identify
  exactly one actionable target.
- **Navigate; do not assert geometry.** Espresso `click()` does not guarantee
  that an off-screen target was brought into view. If needed, explicitly use
  `scrollTo()`/a user-equivalent gesture before clicking; this is navigation
  only. Never assert position, dimensions, scroll offset, or that a particular
  layout container exists merely to reach the control. For a dialog contract,
  scope title/action to the dialog root and assert the confirmation outcome;
  do not use a dialog-root matcher as a generic way to find duplicate text.
- **Assert the user outcome, not that a control exists.** `isDisplayed()` is
  sufficient only when visibility is itself the contract. Otherwise re-observe
  the resulting state or real effect (for example, the updated semantic status,
  clipboard contents, or persisted state through the product SSOT path). No
  screenshot/pixel/layout snapshot is a substitute for a behavioral oracle.

Concise View/Espresso pattern (resource names are illustrative):

```kotlin
onView(withText(R.string.clear_diagnostics)) // unique actionable control
    .perform(scrollTo(), click()) // only when needed to reach an off-screen control
onView(withText(R.string.clear_confirmation_title))
    .inRoot(isDialog())
    .check(matches(isDisplayed()))
onView(withText(R.string.confirm_clear))
    .inRoot(isDialog())           // only because confirmation is in the contract
    .perform(click())
onView(withText(R.string.diagnostics_empty_state))
    .check(matches(isDisplayed())) // assert the user-visible result

// For an icon-only action, select its real, localized accessibility label instead:
onView(withContentDescription(R.string.copy_report)).perform(click())
```

3. **Isolate or it does not land.** No residue in shared singletons/prefs/stores;
   restore in `finally`; no UNDOCUMENTED order dependence (explicit setup inside
   a test is fine — undocumented residue is not). E383: sentinel runIds bricked
   the shared orchestrator for every later test. **Seams are designed upfront:**
   when a critical invariant needs an interposition seam, declare it
   deliberately (`@VisibleForTesting` + the contract comment) instead of
   discovering an incidental public method under test pressure.
4. **Ghosts die with their feature.** Before landing, grep every referenced copy/
   seam against `app/src/main`. If the product no longer has it, rewrite or
   delete the test in the SAME commit that removed the feature — STEP-I05-1.3
   left 4 ghost selectors behind and the test lived on a corpse until analysis.
5. **Prove sensitivity (adversarial self-check).** Before trusting a new or
   rewritten test: temporarily break the producer / bypass the caller, confirm
   the test goes RED, restore the exact source. A green test that cannot detect
   a representative defect is weak evidence — improve the test before believing it.
6. **Never weaken a gate to go green.** Changing an assert/pin is a
   product-contract decision, recorded in the ledger. Meta-pins
   (`test_plan_consistency.py`: selectors, counts, message literals) move in the
   SAME commit as the test they pin.
7. **Triage every failure — classify the OUTCOME first, then the bucket.**
   Outcome: product assertion vs infrastructure/setup (preflight, AVD, adb
   devices) vs instrumentation (focus/window/geometry) vs skipped/missing
   selector (always gate-failure, never PASS) vs not-run (say "not run").
   A completed `perform(click())` is not proof that the intended control was
   visible or that its listener ran. For interaction/window failures, record
   the exact action and matcher/root and inspect available hierarchy/screenshot/
   logs to establish linkage before changing product code or broadening a
   selector. Instrumentation/geometry failures are not product evidence until a
   concrete linkage is shown (screenshot, state trace — E385a linkage was proven
   by the failure screenshot). Then the bucket: product bug → fix product;
   contract drift → contract and test change together (3 sources of truth = bug);
   pin-rot → dump/rewrite.
8. **Walking-skeleton lifecycle.** Spike/exploratory tests are JVM-only, clearly
   named or marked, and must be promoted to a CT-owned test or deleted when the
   slice closes — they never ride the gate into the next increment. Instrumented
   (Layer-2) tests require an existing contract: no contract, no instrumented test.

### Platform Baseline
- `minSdk = 29` (Android 10+ — matches HEV upstream floor; supports legacy devices for OSS).
- `compileSdk = 35` / `targetSdk = 35` (Android 15 — stable OSS/GitHub-APK target).
- Release ABI: `arm64-v8a`; CI/emulator ABI: `x86_64`.

---

## 3. Required Engineering Contract

Apply this contract to every implementation step:

```text
Act as a senior engineer accountable for this code in production.
Start by grounding all task-related context in roadmap.md, the active increment, invariants, ledger, and current source code.
Prefer updating existing seams or creating clean, testable seams (headless controllers/stores) rather than piling logic into Activity or Services.

Decision and Engineering Rules:
1. Treat the increment's contracts, invariants, and DoD as authoritative; maintain dependency order.
2. Prefer the simplest mechanism that fully satisfies the target behavior and handles main edge cases.
3. Keep Android UI thin: MainActivity only renders state and forwards user actions. Orchestration, timers, and state machines belong in headless Kotlin classes testable on JVM.
4. For every lifecycle or asynchronous path, carry and validate the owning run ID/generation; serialize state transitions at the owner and reject stale callbacks. Never let READY/STARTING overwrite a newer STOPPING/terminal state.
5. Check and explicitly handle every storage, dispatch, native-cleanup, callback, and recovery result. Never report READY/STOPPED when persistence or cleanup failed; logging alone is not error handling.
6. Never build speculative abstractions or add CI/infrastructure scripts to paper over flaky tests — fix the root cause or move the test to the proper layer.

### Android Architecture Patterns (design from target behavior — senior production practice)

Before writing code for any Android feature, answer two questions in this order:
1. **What is the target behavior when the UI does not exist?** (app closed, screen off, process killed, reboot, airplane mode)
2. **Who owns the truth for that behavior?** If the answer is "MainActivity" for anything that must outlive the screen, stop and redesign.

**The four platform building blocks and their jobs:**

| Component | Job | Rules |
|---|---|---|
| Activity | Render state + forward user actions | NO timers, NO business logic, NO long work. ≤250 lines. It can be killed at any moment — design as if it dies after every action. |
| Service (foreground) | Sustained background work the system must not kill (VPN, playback, downloads) | Owns orchestration for background tasks; shows a persistent notification; never has UI logic. |
| BroadcastReceiver | Entry point for external/system intents (notification buttons, tiles, boot) | Pure forwarder to the owner — no logic, validate sender/`sourcePid`, strip extras. |
| Notification + PendingIntent | Buttons that live outside the process | Every action button must route to the same owner as the UI routes to. |

**Unidirectional entry-point unification (non-negotiable for background-first apps):**
```text
UI click ─┐
Shade action / tile ─┤→ PendingIntent/BroadcastReceiver ─┐
Boot / VPN consent restore ─┤                            ↓
App-scoped owner (single component / Service)   ← единственный владелец логики
        ↓ state changed (single source of truth)
UI re-renders from truth on next frame   +   notification re-rendered
```
All entry points forward; only the owner mutates. Activity death is harmless because truth lives in
the owner + persistent store, and the UI re-reads it on return. Reference implementations:
BBD `ServiceManager` (object + single-flight command queue), DPIMech `BypassVpnService`
(single-worker serialization, engine-only restart at live TUN, `stopping` flag = intentional stop ≠ crash).

**Layering (dependency direction downward only):**
```text
UI (Activity)  →  owner/orchestrator (Service or app-scoped object)  →  pure Kotlin (stores, state machines, ladders)  →  executors (:engine, JNI, HEV)
```
- Pure Kotlin layers are JVM-testable — that is where contracts (`CT-*`) get proven (pyramid Layer 1).
- Carry runId/generation through every async hop; the owner serializes transitions and rejects stale callbacks (rule 4).
- Isolate native/crash-prone code in a separate process (`:engine`) so a native crash never kills the app or VPN.
- Distinguish "intentional stop" from "crash" with an explicit flag before recovery logic acts.

**Choosing the mechanism from target behavior:**
- Work must survive UI death → owner in a Service/app-scoped object (not Activity, not ViewModel).
- Work must survive process death → persist truth (`Store` + `schemaVersion`), re-read on start; never keep the only copy in memory.
- Event arrives from outside the app → `PendingIntent` → receiver → owner.
- Deferrable/batch work (telemetry upload, lab runs) → `WorkManager` or a bounded background worker under the same single-flight discipline; never spawn parallel workers mutating the same state.
- Sustained traffic work (VPN) → foreground service with a notification — the only Android-sanctioned way to stay alive.

**Code-quality guardrails (production-grade, senior-team norms):**
- **One-way dependency:** Activity/Compose → components → pure Kotlin → executors. Components never import UI types; if a class needs an `Activity`/`Context` beyond the entry seam, it is in the wrong layer (the sole allowed exception: starting a `PendingIntent`/consent flow at the owner's boundary).
- **State as data:** model screen state as a sealed interface/sealed class (`Loading/Up/Down/Error`) held by the owner; UI renders it exhaustively. No booleans scattered across views that together imply a state.
- **Observation, not polling:** expose owner state as `StateFlow`/`SharedFlow`; UI collects with lifecycle-aware scopes (`repeatOnLifecycle`). Never `Handler.postDelayed` chains in UI for business timing — timers live in the owner with runId-guarded callbacks.
- **Structured concurrency with scope ownership:** every coroutine scope belongs to exactly one owner (owner object, service, ViewModel). Cancelling the owner cancels all work; a callback from a cancelled generation must be rejected by runId, not by hope.
- **Constructor injection over statics:** pass stores/executors as constructor parameters so JVM tests can substitute fakes. Deliberate process-level singletons (orchestrator entry) are allowed only when they are the documented single source of truth — and they must still accept injected dependencies.
- **Click listeners forward, never decide:** a listener's whole body is "send intent/event to owner". If a listener contains `if (state) …` branching, the decision belongs to the owner.
- **Survive recreation explicitly:** after rotation/process death the UI must rebuild purely from persisted truth + owner state. If a screen cannot be reconstructed from (store, owner state) alone, the design has hidden state in the UI — fix the design, not the symptom.
- **Make invariants grep-able:** structural rules (line caps, "no timers in Activity", runId guards) belong in the increment's invariants and, where they are mechanically checkable, in gate tests — prose alone rots.

Stop and Escalation Rules:
Stop immediately and do not guess if:
- an existing blocking question (Q#) remains unresolved, or
- implementation reveals a new policy, contract, or product choice not settled by the plan.
Promote any new blocker to open-questions.md (Q#) with context, impact, and senior-engineer options.

Execution Loop (Repeat for Each Step):
Before Editing — Read the relevant source code first, then state concisely:
- Traceability: Increment ID, Invariant(s), Contract(s), TEST-ID(s).
- Tests: for anything you write or change — its contract id and which Test-Writing
  Contract rules apply; for Espresso/Compose tests include the UI boundary, shortest
  actions, user-visible oracle, and seeded/bypassed edges required by the UI Journey
  Gate; grep every selector/copy you touch against `app/src/main` (ghosts die with
  their feature).
- Allowed Files: Exact files permitted to change (existing and new).
- Concrete Intent & Behavior Delta: Current behavior vs. target behavior.
- Code Mechanism & Production Safeguards: Key edge cases and failure behavior.
- TDD Verification Plan: Red JVM test first → green implementation → targeted JVM mutation check (producer removal + caller/edge bypass) → restore.

After Editing — Verify the Step:
- Run targeted JVM tests and static checks (:app:testDebugUnitTest, :app:lintDebug, :app:assembleDebug).
- Adversarial check for new/changed tests: a producer-break mutation must turn them red; never weaken an assert, pin, or gate to go green without a contract decision recorded in the ledger (Test-Writing Contract §2).
- Verify both positive behavior and negative proof (rejection, mismatch, error paths).
- Run targeted JVM mutation check on the new logic to prove test sensitivity, then restore source.
- Inspect git diff to confirm minimal, clean changes within Allowed Files.
- Append concise evidence to ledger.md if a milestone/gate closed.
- Commit and push to the current branch.
```

---

## 4. Windows VS Code PowerShell & USB Workflow

The user's local machine runs **Windows VS Code PowerShell**. Always provide copy/paste-ready PowerShell commands (never bare Bash unless Git Bash is explicitly invoked).

### Fast JVM TDD & Build (Layer 1)
```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:testDebugUnitTest --tests 'dev.firstagent.androidbypass.acceptance.PresetStoreTest'
.\gradlew.bat :app:lintDebug :app:assembleDebug
```

### Headless Instrumentation on Local Emulator / USB Device (Layer 2)
```powershell
.\gradlew.bat :app:connectedDebugAndroidTest '--project-prop=android.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest'
```
*(Always wrap `--project-prop=...` in single quotes in PowerShell so `#` and `=` are not split.)*

### USB Dogfooding on Nothing Phone (3a) (Layer 3)
```powershell
$Adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
.\.github\scripts\run_usb_dogfood.ps1 -Adb $Adb -Launch
```
The existing PowerShell entrypoint builds the APK by default, validates/pins the USB device, installs and optionally launches the app, records source/APK provenance, and captures bounded logcat. Pass `-Serial <id>` when device selection is ambiguous. `-CommitLogs` is opt-in and commits/pushes the log bundle only; it does not commit source changes. See the script's help/examples before using `-CleanInstall`, which wipes app data.

*(Never use `exit $LASTEXITCODE` inside interactive `& { ... }` blocks — in PowerShell `exit` terminates the entire VS Code `pwsh.exe` terminal. Always use `throw` instead.)*

---

## 5. Git & Reporting Discipline

- **Single branch:** Always work, commit, and push only on the current session branch. Never switch, rename, or force-push.
- **Sync before editing:** If the user ran local tests that pushed `[skip ci]` log commits, `git fetch` and integrate cleanly before making new source commits.
- **Push rejected (`non-fast-forward`) because harness logs moved ahead — FAST PATH, try FIRST:** the log publisher constantly pushes `test logs: … [skip ci]` commits; when those are the ONLY commits ahead on origin, do not run the full recovery — run this block verbatim. It is fail-safe by construction: the guard aborts on any non-log commit ahead, and the post-reset status check aborts on any unexpected file, so both fall through to the full recovery below instead of guessing.

  ```bash
  BR=$(git branch --show-current)   # ANY current session branch — NEVER hardcode a branch name here (it changes every session)
  [ -n "$BR" ] || { echo "STOP: detached HEAD — diagnose instead"; exit 1; }
  git fetch origin
  git rev-parse --verify --quiet "origin/$BR" >/dev/null || { echo "STOP: no origin/$BR — first push, nothing to recover"; exit 1; }
  # GUARD 1: fast path applies only if EVERY commit we're missing is a harness log commit
  git log --format=%s HEAD..origin/$BR | grep -v '^test logs: .* \[skip ci\]$' | grep -q . \
    && { echo "STOP: origin ahead with NON-log commits — use the full recovery below"; exit 1; }
  git branch -f rescue-push-$(date +%H%M%S) HEAD   # anchor any unpushed commit (cheap insurance)
  git reset --mixed origin/$BR     # index+HEAD := origin; WORKING TREE UNTOUCHED (all edits survive)
  # GUARD 2: after the reset, tracked changes must be ONLY this step's files (run-logs noise excluded)
  git status --short | grep -v '^??' | grep -v 'run-logs'
  git add <this step's files> && git commit -m "<same message as before>"
  git push origin $BR
  ```

  The branch is auto-detected from the checked-out session branch — the branch name changes every session, so this block (and any future git instruction you write) must stay branch-agnostic. Covers both shapes: (a) an unpushed local commit — its content stays in the working tree after the reset, so re-stage and re-commit it (same message, new SHA is fine); (b) uncommitted edits with HEAD already on origin's old tip — just stage and commit. If `HEAD..origin/$BR` is empty the push failed for another reason (auth/hook): diagnose, do not run this block. Never `--hard`, never force-push.
- **Ref-reset incident (Arena, happens always):** local HEAD intermittently drops back to the base commit (mixed — working tree keeps your content; committed work reappears as modified/deleted) while remote keeps the pushed history and may lag your unpushed commits.
- **Recovery (never --hard, never force-push):** prefer `./scripts/restore.sh` (Section 6) — it automates steps (1)–(2) plus the local env rebuild; the manual procedure below is the fallback. (1) `git reflog -10` → `git branch rescue <last-good-sha>`; (2) `git fetch` + `git rev-list --left-right --count HEAD...origin/<branch>` → behind: `git reset --mixed origin/<branch>`; ahead/diverged (unpushed commits): `git rebase origin/<branch>` — never reset those away; (3) `git status` must show only the current step's edits → commit/push; (4) untracked files duplicating remote ones: `rm` only after `git show origin/<branch>:<path> | diff - <path>` proves identical or disposable (run-logs) — **and if the candidate set exceeds ~10 files, STOP: your HEAD/index is corrupt (the tracked-vs-untracked check lies), re-run step 1 instead of removing** (2026-12-11: a corrupt index made step 4 delete47 tracked files — all restorable via `git diff --diff-filter=D | xargs git checkout --`, but the cap prevents it); (5) re-verify pin anchors, continue — `git reset --hard rescue` is the undo.
- **No binary log bloat in root:** Keep `.zip` archives out of the repository root; structured run logs belong under `worklogs/android-dpi-tg-bypass/acceptance/run-logs/`.
- **Honest reporting:** Every handoff report must clearly separate:
  1. What changed (files + commit SHA).
  2. Exact PASS/FAIL evidence by layer (JVM / Instrumentation / Device).
  3. Gates still open (never claim Device/Carrier/Telegram/YouTube from JVM or emulator).
  4. Exact next copy/paste PowerShell command for the user.

## 6. Standard Ops: env restore → CI → results → mutations

The five documented agent entrypoints are `restore.sh`, `test_local.sh`,
`git_actions_ci.sh`, `gate_add.py`, and `mutate.py`. Underscore-prefixed
`_setup_local_jvm_env.sh` and `_local_jvm_run.py` are implementation helpers;
invoke them through the public wrappers below. Keep the user's Gradle wrapper,
VS Code tasks, and PowerShell/USB workflow separate and untouched.

### 3-turn cold start (clean context → env → gate → analysis)
1. `./scripts/restore.sh` — fetch + rescue-anchor + `reset --mixed origin/<branch>`
   when needed (ABORTS if you have unpushed commits — push first, never reset
   them away), materializes origin content (tracked edits are stashed, never
   lost), then rebuilds the local toolchain in `/tmp` (kotlinc/JDK/stubs/mypy —
   assume `/tmp` is wiped on every session reset). `./scripts/restore.sh
   --env-only` rebuilds only that toolchain and performs no Git operation; use it
   when `/tmp` needs repair but Git recovery/synchronization is not wanted.
   Arguments are strict: unknown combinations fail before Git is touched.
2. `./scripts/test_local.sh` — full local gate: Python `unittest discover`,
   `mypy --config-file mypy.ini`, and the exact journal JVM subset. Only this
   default mode prints `LOCAL GATE OK`.
3. `./scripts/git_actions_ci.sh` — standard full CI for the current committed
   HEAD: pushes the branch if needed, waits for the android-ci run, prints
   `CI <conclusion> | run <id> | sha <short> | branch <br>` and, on failure, the
   failed-job annotations. It ignores the non-gating Q29 diagnostic run and fails
   if gate-relevant changes produce no full run; only path-filtered commits may
   report `NOT TRIGGERED`. Uncommitted working-tree changes are not sent.

### Local test modes and results
- Full local gate: `./scripts/test_local.sh`.
- Journal-only subset: `./scripts/test_local.sh --jvm-journal`. This runs the
  same fixed three methods and pinned compile subset used inside the full gate;
  it does not claim the Python or mypy gates passed.
- One or more JVM test classes:
  `./scripts/test_local.sh --jvm-class <TestClass...>`. This is a best-effort
  diagnostic closure and runs every discovered `@Test` in those classes; it is
  not the full local gate. The command validates arguments and reports a
  diagnostic verdict distinct from `LOCAL GATE OK`.
- CI: `scripts/git_actions_ci.sh` = conclusion + failure annotations. Manual
  equivalents: `gh run watch <id> --exit-status` →
  `gh api repos/<repo>/actions/runs/<id>` →
  `gh api .../actions/runs/<id>/jobs` →
  `gh api .../check-runs/<job>/annotations`. The JVM summarizer emits every
  non-PASS case and gate error as `::error` annotations — `missing=[…]` and
  failed `Class#method` details come from there. When branch writes are safe,
  `git_actions_ci.sh` also prints repository URLs for durable failure bundles;
  PR/open-PR or denied-push runs keep workflow artifacts as fallback.
  `GITHUB_STEP_SUMMARY` holds the full report (UI only). `gh run view --log` and
  artifact downloads (`gh run download`) are NOT usable from the sandbox (blob
  storage outside the egress allowlist).

### New tests: register in the exact gate (mandatory)
The CI JVM gate is an EXACT three-way set: `--tests` selectors in
`.github/workflows/android-ci.yml` == `@Test` methods under `app/src/test` ==
the `EXPECTED` set in `.github/scripts/summarize_jvm_test_results.py`. A `@Test`
that is not registered NEVER runs in CI. Register each new one with the single
idempotent command (validates the method exists, updates both files in lockstep,
refuses half-registration):

```bash
python3 scripts/gate_add.py 'ClassName#method'   # or 'pkg.ClassName.method'
```

Then run `./scripts/test_local.sh` → `./scripts/git_actions_ci.sh`. The
summarizer fails the build with `::error` on any tree/selector/EXPECTED mismatch
— that is the detector, not a reason to edit EXPECTED by hand.

### JVM diagnostic scope (what it can and cannot prove)
`./scripts/test_local.sh --jvm-class <TestClass...>` resolves a transitive Kotlin
closure via kotlinc unresolved-reference feedback and runs all discovered `@Test`
methods against compile-only stubs (`scripts/local_jvm/stubs/`: Android,
org.json, JUnit, okhttp3/okio). This is the fast local loop for pure/JVM classes.
The closure is heuristic and can fail to compile a class; that is not proof of a
product failure. Classes whose closure reaches Android framework types
(Service/Intent/…) or whose tests drive a REAL OkHttp runtime (loopback HTTP)
are CI-only: stubs may make them compile, never run faithfully. Proof for those
= `./scripts/git_actions_ci.sh`.

### Mutation testing on demand (Test-Writing Contract rule 5)
Built-in F4/CT-I06-1.7 preset (M1–M3):

```bash
python3 scripts/mutate.py --preset journal-f4
```

Custom mutation mode remains available:

```bash
python3 scripts/mutate.py --cmd './scripts/test_local.sh --jvm-journal' \
    --mut 'path/File.kt|||exact old text|||replacement' [--mut ...]
```

The engine first verifies the baseline is GREEN (a red baseline would make every
mutation look killed), requires git-tracked targets (crash recovery = git), then
each mutation must go RED; a final run must be GREEN; exit 0 = all killed.

### Rules
- Standard full CI on every big commit = `scripts/git_actions_ci.sh`; do not
  invent a new observation path per commit.
- Never touch the user's VS Code / USB workflow (Section 4:
  `run_usb_dogfood.ps1`, device log publishing) — it has its own logic and its
  own log-commit flow.
- `restore.sh` never `--hard`/force-pushes; untracked superseded-file dedup stays
  manual per Section 5 step 4 (proof via `git show origin/... | diff`, >10
  candidates → STOP).
