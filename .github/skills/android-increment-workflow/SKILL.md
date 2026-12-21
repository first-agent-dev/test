---
name: android-increment-workflow
description: End-to-end guide for planning, implementing, refactoring, and verifying Android increments in ByeZapret using AI-NATIVE-PLAN-V2, JVM TDD, headless instrumentation, and USB dogfooding on Nothing Phone (3a).
---

# Android Increment Workflow (ByeZapret)

Use this skill for all planning, implementation, refactoring, and testing work in this repository. For GitHub Actions workflow edits, also consult `.github/skills/github-actions-runners/SKILL.md`.

**Adapting to another Android project:** the normative parts are the Testing
Pyramid (§2), the Engineering Contract and architecture patterns (§3), and the
discipline sections (§5–§7). The project-specific parts are the planning-file
paths (§1), device/PowerShell commands (§4), and named scripts (§6) — swap those
per project. Do not import another app's paths, features, or architecture.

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

   - **Layer 1.5 — Robolectric (sanctioned on triggers only):** real Android
     classes on the JVM (service lifecycle, PendingIntent, notification
     building) test platform wiring in seconds instead of emulator minutes.
     Install it only when a trigger fires: a UI-heavy increment needs render
     regression without a device (e.g. a behavioral UI refactor), >5–8 glue
     tests would otherwise land on the device layer, screenshot testing arrives
     (Roborazzi/Paparazzi), or a project has no headless seams yet. A handful
     (3–4) of glue smokes does NOT pay the framework tax (android-all jars,
     sandbox startup, version matrix) — cover them with pure-JVM fakes/seams or
     the remaining device smoke instead. Doctrine: *Robolectric proves logic;
     device/emulator proves platform* — real effects (sockets, TUN, engine
     processes) never move to Robolectric.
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
   - **Oracle ranking** (pick the strongest oracle that can see the contract;
     justify a weaker pick in KDoc): real effect > product SSOT re-observe >
     semantic UI text > log line > existence. Unranked choice degrades new
     tests toward the convenient oracle.
   - **Stateful UI actions need contract-specific preconditions.** Before each
     action, establish the observable state required by the scenario being
     tested; the control merely appearing or re-rendering is not proof that the
     command is admissible. Do not always wait for a settled/READY state: a
     Busy or in-flight state may itself be the contract. Name the precondition
     and use a bounded state-based await, not a fixed sleep.
   - Short-lived one-shot/event feedback (accepted/busy/stale notices): never
     screen-sample transient text. Pin the producing policy on JVM (§3); on the
     device, observe through the product's SSOT read path or a thin event-latch.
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
3. **Pin contract policy on the JVM first (layer placement).** Before writing a
   device test for a contract: if the contract involves POLICY — timing, queuing,
   coalescing, composition, ownership, admission — that policy must live in a
   headless Kotlin class with JVM pins (`:app:testDebugUnitTest`), and the device
   test is a thin smoke that the policy survives the real platform.
   ALARM: if the device test needs instrumentation machinery (sampling threads,
   time windows, multi-surface witnesses) — the policy is in the wrong layer.
   Stop, extract it, pin it on the JVM. The regression pin for a policy bug is a
   JVM test; a device witness is a last resort and must be justified in KDoc + ledger.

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

**Test harnesses are code.** Any non-trivial test helper (fake surfaces, clocks,
sampling, windows) is split: pure logic behind interfaces with its OWN JVM
tests, plus a thin Android adapter that binds real APIs. A harness grown inline
inside a device test is the anti-pattern where the oracle becomes more complex
than the code under test (worked example: five device runs to debug one harness
— E461–E468, 2026-12-19).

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

### Complex behavior: designed testable first (AI-age)

Avoid complex test cases at CODE-writing time; do not solve them at
test-writing time. Before implementing behavior whose proof is not obvious:
1. **Name the proving test.** If you cannot name the JVM test that proves the
   behavior, the policy (timing, queuing, one-shot, ownership) is not yet
   separated from the platform — design the seam first (headless state machine
   or owner over a thin Android adapter), then implement.
2. **Transient behavior must be observable as STATE** — events, counters,
   explicit transitions in the owner — never only as a screen flash or a
   notification blip. State can be re-observed and pinned; a flash can only be
   sampled.
3. **If a case is genuinely platform-bound and needs an instrument anyway**,
   build it as a product: interfaces for clock/surfaces, pure core with its own
   JVM tests (blocking, short-lived events, race windows are test cases), thin
   adapter, one integration smoke. Never grow a sampler inline in a test body.
   Prefer framework sync (IdlingResource, test orchestrator, Robolectric
   shadows) over hand-rolled sampling.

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
7. SSOT producer: every contract value (user-visible text, ids, timeouts, op/state names, schemas, exit codes) has exactly one producer layer. Consumers must reference the producer's accessor/resource/constant; a duplicated value in a consumer is a defect, and cross-language consumers are pinned to the producer by a CI parity check (see "SSOT Producer Invariant" below).

### SSOT Producer Invariant (added 2026-12-19 after the E463 two-writers/coalescer defect)

**Rule.** Forbidden: duplicating contract values, rules, and constants in consumer layers. Everything must be inherited from the producer where the toolchain allows it, and pinned by an automated divergence check where it does not.

**Operationalization.** "Inheritance" is only literal within one language. Across languages/processes the contract is enforced by a parity check, never by prose:

1. Each contract family names its producer: UI/projection texts → `strings.xml` (consumers call `getString`, tests call `context.getString` — never literals); IPC extras/op names → one Kotlin const object; evidence-bundle schemas → the validating script; handshake exit codes → `await_device_evidence.sh`; harness timeouts → their defining const.
2. Cross-language families carry a JVM/python parity test asserting both sides equal (the `test_plan_consistency.py` meta-pin pattern). CI runs these; a drift fails the gate.
3. Review checkpoint: grep for fresh literals (Cyrillic strings, magic numbers, copied ids) outside the producer layer; any hit is a finding.

**Scope guard (anti-over-centralization).** The invariant bans duplication of contract VALUES, not multiple renderers: a state→view mapper may format freely, but two renderers of the same state claim must derive that claim from one producer accessor. Test fixture data (arbitrary sample inputs) is not a contract claim. Docs necessarily restate contracts — doc restatements are pinned by the same parity checks or left unnumbered as prose.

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
- Keep test-only helpers in test source sets or test-support modules. Do not put code in
  production `main` solely to make test code JVM-testable; promote a helper only when
  production has a real use for that responsibility. Add interfaces/modules only where
  they enforce a dependency boundary or isolate a real effect, not by template.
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
  their feature). Name the proving JVM test for each behavior in the delta; if a
  proof can only run on a device, extract the policy first (Contract rule 3).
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

- **Single branch:** Always work, commit, and push only on the current session branch. Never switch, create, rename, or force-push branches. For local rollback anchors, use non-branch refs under `refs/arena/rescue/`.
- **Sync before editing:** If the user ran local tests that pushed `[skip ci]` log commits, `git fetch` and integrate cleanly before making new source commits.
- **Push rejected (`non-fast-forward`) because harness logs moved ahead — guarded fast path:** use only after every remote-ahead commit is verified to have the log-publisher subject *and* to change only files under `worklogs/android-dpi-tg-bypass/acceptance/run-logs/`. Fill `ALLOWED_FILES` with the exact current-step paths before running. If any guard stops, do not stage or commit; use the full recovery below.

  ```bash
  (
  set -euo pipefail
  BR=$(git branch --show-current)   # ANY current session branch — NEVER hardcode a branch name here
  [ -n "$BR" ] || { echo "STOP: detached HEAD — diagnose instead"; exit 1; }
  git fetch origin
  REMOTE_REF="refs/remotes/origin/$BR"
  git show-ref --verify --quiet "$REMOTE_REF" || { echo "STOP: no origin/$BR — diagnose before recovery"; exit 1; }
  REMOTE_COMMITS=$(git rev-list "HEAD..$REMOTE_REF")
  [ -n "$REMOTE_COMMITS" ] || { echo "STOP: origin is not ahead; diagnose the push rejection"; exit 1; }
  MERGES=$(git rev-list --merges "HEAD..$REMOTE_REF")
  [ -z "$MERGES" ] || { echo "STOP: merge commit ahead; use the full recovery below"; exit 1; }
  while IFS= read -r commit; do
    subject=$(git show -s --format=%s "$commit")
    case "$subject" in
      "test logs: "*"[skip ci]") ;;
      *) echo "STOP: remote-ahead commit is not a harness log commit: $commit"; exit 1 ;;
    esac
    files=$(git diff-tree --no-commit-id --name-only --no-renames -r "$commit")
    [ -n "$files" ] || { echo "STOP: empty/unverifiable remote commit $commit"; exit 1; }
    while IFS= read -r path; do
      case "$path" in
        worklogs/android-dpi-tg-bypass/acceptance/run-logs/*) ;;
        *) echo "STOP: log commit also changes $path"; exit 1 ;;
      esac
    done <<< "$files"
  done <<< "$REMOTE_COMMITS"

  ALLOWED_FILES=(
    # Replace with the exact relative paths changed by this step.
  )
  [ "${#ALLOWED_FILES[@]}" -gt 0 ] || { echo "STOP: populate ALLOWED_FILES before resetting"; exit 1; }
  LOCAL_SHA=$(git rev-parse HEAD)
  RESCUE_BASE="refs/arena/rescue/push-$(date -u +%Y%m%dT%H%M%SZ)-${LOCAL_SHA:0:12}"
  RESCUE_REF="$RESCUE_BASE"
  RESCUE_SUFFIX=1
  ZERO_OID="${LOCAL_SHA//?/0}"
  while git show-ref --verify --quiet "$RESCUE_REF"; do
    RESCUE_REF="${RESCUE_BASE}-${RESCUE_SUFFIX}"
    RESCUE_SUFFIX=$((RESCUE_SUFFIX + 1))
  done
  git update-ref --create-reflog "$RESCUE_REF" "$LOCAL_SHA" "$ZERO_OID" || { echo "STOP: cannot create non-branch recovery ref"; exit 1; }
  git reset --mixed "$REMOTE_REF" # index+HEAD := origin; working tree is not discarded

  CHANGED_PATHS=$( { git diff --name-only --no-renames; git diff --cached --name-only --no-renames; git ls-files --others --exclude-standard; } | sort -u )
  UNEXPECTED=()
  while IFS= read -r path; do
    [ -n "$path" ] || continue
    case "$path" in
      worklogs/android-dpi-tg-bypass/acceptance/run-logs/*) continue ;;
    esac
    allowed=0
    for candidate in "${ALLOWED_FILES[@]}"; do
      [ "$path" = "$candidate" ] && allowed=1
    done
    [ "$allowed" = "1" ] || UNEXPECTED+=("$path")
  done <<< "$CHANGED_PATHS"
  if [ "${#UNEXPECTED[@]}" -gt 0 ]; then
    printf 'STOP: unexpected post-reset path: %s\n' "${UNEXPECTED[@]}" >&2
    echo "Recovery ref: $RESCUE_REF. Do not stage/commit; inspect and use full recovery." >&2
    exit 1
  fi
  git status --short
  git add -- "${ALLOWED_FILES[@]}"
  git commit -m "<same message as before>"
  git push origin "$BR"
  )
  ```

  The branch is auto-detected and the snippet runs in a subshell. It checks commit contents rather than trusting subjects, rejects empty `HEAD..origin/$BR` and merge commits, creates a non-branch recovery ref under `refs/arena/rescue/` without overwriting an existing ref, and compares post-reset paths to the explicit allowlist. `reset --mixed` leaves working-tree bytes untouched. Covers both shapes: (a) an unpushed local commit whose content remains in the worktree; (b) uncommitted edits with HEAD already on origin's old tip. If the block stops after creating the recovery ref, inspect the tree and continue with the full recovery; never stage unexpected paths. Never `--hard`, never force-push.
- **Ref-reset incident (Arena, happens often):** local HEAD intermittently drops back to the base commit (mixed — working tree keeps your content; committed work reappears as modified/deleted) while remote keeps the pushed history and may lag your unpushed commits.
- **Recovery (never `--hard`, never force-push):** prefer `./scripts/restore.sh` (Section 6); it refuses unpushed commits and preserves tracked edits in a named stash before materializing the fetched branch. It keeps the pre-reset commit alive with a local non-branch ref under `refs/arena/rescue/`, so the Arena session branch remains the only branch. Manual fallback: (1) inspect `git reflog -10`, then create a unique recovery ref under `refs/arena/rescue/` at the last good SHA with `git update-ref --create-reflog` (never overwrite an existing ref); (2) `git fetch` and inspect `git rev-list --left-right --count HEAD...origin/<branch>`; if behind-only, `git reset --mixed origin/<branch>` is allowed because it preserves working-tree bytes; if ahead/diverged, preserve dirty/untracked work first and rebase only after the tree is clean—never reset away unpushed commits; (3) inspect `git status` and reconcile each changed path before staging; (4) remove an untracked file that duplicates remote content only after `git show origin/<branch>:<path> | diff - <path>` proves it identical or disposable run-log output. If there are more than ~10 candidates, STOP and diagnose the index (a 2026-12-11 incident deleted 47 tracked files because the index check lied); (5) re-verify pin anchors before continuing. If an attempted recovery must be undone, first preserve all current edits and inspect the recovery-ref/working-tree diff; do not use `git reset --hard` as an automatic undo.
- **No binary log bloat in root:** Keep `.zip` archives out of the repository root; structured run logs belong under `worklogs/android-dpi-tg-bypass/acceptance/run-logs/`.
- **Honest reporting:** Every handoff report must clearly separate:
  1. What changed (files + commit SHA).
  2. Exact PASS/FAIL evidence by layer (JVM / Instrumentation / Device).
  3. Gates still open (never claim Device/Carrier/Telegram/YouTube from JVM or emulator).
  4. Exact next copy/paste PowerShell command for the user.

## 6. Standard Ops: env restore → CI → results → mutations

### Agent verification loop (normative — AI-age development)

Your fast loop is the local gate: JVM tests + python suites (seconds — you run
them yourself). A device/emulator run is ACCEPTANCE EVIDENCE, never a debugging
loop. Before any change that can only be verified on a device, ask: what policy
can I extract and pin in the fast loop now? Nothing without a fast-loop check
leaves for a human-run gate. This is the standard operating model for
agent-driven Android development: agents iterate on JVM/python evidence, humans
and devices provide acceptance.

The documented agent entrypoints are `restore.sh`, `test_local.sh`,
`git_actions_ci.sh`, `gate_add.py`, `mutate.py`, `await_device_evidence.sh`,
and `triage_ci_run.py`. Underscore-prefixed
`_setup_local_jvm_env.sh` and `_local_jvm_run.py` are implementation helpers;
invoke them through the public wrappers below. `run_usb_dogfood.ps1` and
`run_acceptance.ps1` are **user-side** PowerShell (the user executes them on
their machine; agents prepare commands and read results, never run them).
Keep the user's Gradle wrapper, VS Code tasks, and PowerShell/USB workflow
separate and untouched.

### 3-turn cold start (clean context → env → gate → analysis)
1. `./scripts/restore.sh` — fetches and creates a non-branch recovery ref for
   the current tip, then uses `reset --mixed origin/<branch>` only when the
   fetched branch exists and local `HEAD` is behind. It aborts if local
   commits are unpushed and never resets those away. Tracked worktree edits are
   stashed, not reapplied; the printed
   stash entry is a recovery copy, so the fetched tree does **not** include those
   edits and must not be reported as testing them. If no `origin/<branch>` exists,
   it aborts rather than guessing a base; use `./scripts/restore.sh --env-only`
   when the goal is only to rebuild tools. The setup rebuilds kotlinc/JDK/stubs/
   mypy in `/tmp` (assume `/tmp` is wiped on session reset). `--env-only` performs
   no Git operation. Unknown argument combinations fail before Git is touched.
2. `./scripts/test_local.sh` — full local gate: Python `unittest discover`,
   `mypy --config-file mypy.ini` over `.github/scripts` and `scripts/`, and the
   exact journal JVM subset. Only this default mode prints `LOCAL GATE OK`;
   skipped JVM cases fail the subset.
3. `./scripts/gradle.sh <tasks...>` — project Gradle entrypoint for Android
   compilation/acceptance. It adopts the toolchain JDK rebuilt by
   `./scripts/restore.sh --env-only` when `JAVA_HOME` is unset, then delegates
   to the pinned wrapper. If the wrapper distribution host is unreachable, a
   pre-provisioned Gradle 9.6.0 may be selected with `ANDROID_GRADLE_HOME` or
   `ANDROID_GRADLE_BIN`; project-scoped names avoid CI action variables. The
   launcher verifies its version against the wrapper before
   running. `GRADLE_GITHUB_FALLBACK=1` opts into downloading the same pinned
   distribution from Gradle's GitHub release; the SHA-256 is checked before
   extraction, and a failed fallback returns to the standard wrapper URL. Do
   not weaken the pinned version or checksum to work around network failures.
4. `./scripts/git_actions_ci.sh` — hosted CI for the current committed `HEAD`:
   refuses tracked edits or untracked non-run-log files, pushes the current
   branch (including a first push when `origin/<branch>` does not exist), waits
   for the matching full `android-ci` run, and reports its conclusion/SHA/branch
   plus failure annotations. It ignores the non-gating Q29 diagnostic run and
   fails if gate-relevant changes produce no full run; only paths excluded by the
   workflow's explicit filters may report `NOT TRIGGERED`.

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

### Device evidence handshake (agent ⇄ user phone)

Physical-device truth is produced by the USER and consumed by ANY agent through
one protocol — no agent ever executes code on the user's machine. Provenance
beats trust: evidence that does not prove the requested commit is stale, not
"close enough".

1. **Request (agent):** give the user exactly one PowerShell line
   (`.\\.github\\scripts\\run_acceptance.ps1 -RunId <device-…Z> -ExpectSha <FULL_SHA>`)
   and immediately start the watcher:
   `./scripts/await_device_evidence.sh <RUN_ID> --expect-sha <FULL_SHA>`
   (background it and wait for the `EVIDENCE READY` log line; the watcher polls
   the remote, validates provenance via `scripts/validate_device_evidence.py`).
2. **Produce (user):** `run_acceptance.ps1` pins the adb serial, refuses a
   mismatched HEAD unless `-Force`, builds from source (APK sha256 recorded),
   runs the instrumented suite (plus optional manual items via `-ManualFile`),
   writes `worklogs/android-dpi-tg-bypass/acceptance/run-logs/<RUN_ID>/acceptance-result.json`,
   and commits/pushes with subject `test logs: <RUN_ID> [skip ci]` (log
   territory only — the realign guard accepts it unchanged).
3. **Consume (agent):** the watcher exit code IS the verdict —
   `0` PASS, `1` FAIL (product signal), `2` STALE (wrong commit/run), `3` TIMEOUT,
   `4` SCHEMA-ERROR, `5` INCONCLUSIVE. STALE/TIMEOUT/SCHEMA ⇒ the device gate
   stays **OPEN** and the request is repeated; never reinterpret a code as a
   softer verdict. Fallback if the user cannot push: they paste
   `acceptance-result.json` into the chat; validate it with
   `scripts/validate_device_evidence.py <file> --expect-sha … --run-id …`.

### CI triage tooling (environment vs product, before blaming code)

For any failing hosted run, run `./scripts/triage_ci_run.py <run-id>` FIRST. It
prints `VERDICT: ENV-DEGRADED | PRODUCT | INCONCLUSIVE` with the matched
environment signatures (`scripts/triage_signatures.json`) and quoted product
assertions, and exits `0` / `1` / `2` accordingly (`3` = tool error). Exit 0
means re-run/re-qualify the environment and do NOT chase product code from that
run; exit 1 means trace the assertion to its contract. Retries are machine-side
policy (at most 2 re-qualification attempts, counted in the run evidence) —
never "retry until green". Keep signatures mechanism-level and generic;
instance-specific patterns rot. `INCONCLUSIVE` is a first-class outcome: gather
the durable per-test bundle and the product's own decision logs next.

**Red-gate triage (normative):** a red run is not yet a product diagnosis. In
order: (1) compare manifest-expected selectors with runner-attempted selectors
and collected XML; (2) check whether the failing oracle completed a valid,
non-truncated observation; (3) only then classify the evidence as product,
test-contract, harness, or environment. Missing XML alone proves none of those
causes. Keep every incomplete/mismatched run red, but label an uncollected
result as unresolved unless evidence proves the selector was not launched. Cite
run-specific artifacts or annotations; a plausible explanation without evidence
is a hypothesis, not a root cause.

### JVM and instrumentation selector registration
The JVM CI gate runs `:app:testDebugUnitTest` **without `--tests` filters**.
`.github/scripts/summarize_jvm_test_results.py` discovers JUnit `@Test` methods
from `app/src/test`, reads all Gradle JUnit XML, and fails on missing, unexpected,
duplicate, failed, errored, skipped, or absent results. Add a JVM test to its
normal source file; do not edit a manual Gradle selector list or a maintained
`EXPECTED` selector set. `scripts/gate_add.py` is now a read-only compatibility
validator: it checks a selector against that same source inventory and makes no
changes. Source-count meta-pins live in `test_plan_consistency.py` (search for
the inventory-count assertions); they are inventory sentinels, not per-test
registration. When the source inventory intentionally changes, review and
update those pins in the same commit — never let a stale count rot into a false
gate. Never write the expected count into prose or docs where it will rot.

Android instrumentation is a separate exact manifest gate. The single source of
truth is `.github/android-acceptance-manifest.json` (current full profile: 27
selectors; Q29 diagnostic: 2). Add each new instrumentation selector to the
manifest and correct profile, map it to its plan contract/test ID, and update the
manifest/plan host tests in the same change. The Android summarizer derives its
expected set from the manifest; do not add instrumentation selectors through
Gradle `--tests` or a JVM registration helper.

The existing JVM source-inventory count is an intentional tripwire against
silent test deletion, not a coverage metric or an implementation-shape pin. Keep
it small and explain any count change with the corresponding test-inventory
review; do not add per-class/per-file count pins as a substitute for contract
coverage.

After either kind of test change, run `./scripts/test_local.sh` →
`./scripts/git_actions_ci.sh` for committed changes. The JVM summarizer and
Android manifest summarizer are the runtime detectors; do not edit expected
inventories by hand to make an incomplete run green.

### JVM diagnostic scope (what it can and cannot prove)
`./scripts/test_local.sh --jvm-class <TestClass...>` resolves a transitive Kotlin
closure via kotlinc unresolved-reference feedback and runs discovered `@Test`
methods against the stub classes under `scripts/local_jvm/stubs/`. Those stubs
are on the **runtime** classpath, not merely compile-only; their behavior is
synthetic. The lightweight runner invokes test methods directly and does not
provide Android behavior, a real OkHttp runtime, JUnit rules, or setup/teardown
semantics. Use it only for diagnostic pure/JVM classes with no stubbed runtime
boundary; it is not the full local gate, and a closure compile failure is not
proof of a product failure. Classes reaching Android framework types
(Service/Intent/…) or tests driving real OkHttp loopback behavior are CI-only.
Proof for those = `./scripts/git_actions_ci.sh`.

### Mutation testing on demand (Test-Writing Contract rule 5)
Built-in F4/CT-I06-1.7 preset (M1–M3):

```bash
python3 scripts/mutate.py --preset journal-f4
```

Custom mutation mode remains available; provide a regex that uniquely identifies
a real test assertion failure (example for the local Kotlin runner):

```bash
python3 scripts/mutate.py --cmd './scripts/test_local.sh --jvm-journal' \
    --expect-failure-regex '(?m)^FAIL ' \
    --mut 'path/File.kt|||exact old text|||replacement' [--mut ...]
```

The engine first verifies a GREEN baseline. Each mutation counts as killed only
when the command exits nonzero **and** emits the expected failure witness; a
compile/setup error or timeout is an invalid/incomplete run, not sensitivity
evidence. The built-in preset also requires the Kotlin runner's failing-test
summary. Choose `--expect-failure-regex` to match a real assertion outcome
(`^FAIL `), and prefer witnesses that name the broken behavior (assert message
fragment), not just any failure. **Layered defenses:** when a mutation to one
guard SURVIVES while a second guard covers the same behavior (e.g. a busy check
duplicated in a gate object), that is a design fact, not a weak test — prove
kill power with a compound mutation that disables both guards, and record both
results in the ledger. A survived single-guard mutation with an explained
overlapping defense is acceptable evidence *only* when the compound mutation is
killed. Source snapshots preserve exact bytes and permissions, including the
pre-existing dirty working-tree content; targets must still be Git-tracked. A
final run on restored sources must be GREEN for exit 0. Backups and a lock live
under the repository's Git directory; SIGINT/SIGTERM restore automatically. If
the process or machine is killed without running cleanup, first run
`python3 scripts/mutate.py --restore-pending`, inspect `git diff`, then rerun the
mutation command. Concurrent mutation runs are refused. Each test command has a
600-second default timeout; override only when the planned test justifies it.

### Rules
- Standard full CI on every big commit = `scripts/git_actions_ci.sh`; do not
  invent a new observation path per commit.
- Never touch the user's VS Code / USB workflow (Section 4:
  `run_usb_dogfood.ps1`, device log publishing) — it has its own logic and its
  own log-commit flow.
- `restore.sh` never `--hard`/force-pushes; untracked superseded-file dedup stays
  manual per Section 5 step 4 (proof via `git show origin/... | diff`, >10
  candidates → STOP).

---

## 7. Efficiency Playbook (field-tested agent practice)

Hard-won operating habits that keep long refactors fast and honest. They are
method-level and transfer to other Android projects; adapt paths and tool names.

### 7.1 Arrival cadence (one risk per commit)

- Land work in **minimal-diff arrivals**: one coherent change → gates green →
  ledger entry (what changed, exact evidence, what remains) → commit → push.
  Batched multi-concern commits make failures undiagnosable and reviews hollow.
- Before editing, the step's "Before Editing" statement (Section 3) is the
  contract; after editing, the proof is gate output, not prose.
- For reduction/consolidation work, maintain an **examined-and-rejected table**:
  for each candidate merge/removal, record why it was rejected (e.g. the two
  helpers look similar but carry different semantic guarantees —
  "ok-to-continue vs absent"). This makes "nothing more is safely removable"
  auditable instead of a feeling.
- **Regression corpus rule:** every confirmed bug becomes a *named* minimal
  reproduction at the lowest layer that can see it (a JVM test, or an ordered
  scenario/seed for device journeys), landed in the same change as the fix.
  The name carries the defect story; the corpus is the anti-amnesia device for
  future agents.

### 7.2 Focus verification loop (fast pins)

- The workhorse loop for pin-heavy work is
  `./scripts/test_local.sh --jvm-class <TestClass>` per touched class, then the
  full gate before commit. Journal-only subset for hot loops on journal logic.
- **Stub-mirror rule (fast-path runtime stubs):** if a compiled source needs a
  member the stub lacks, the CLOSURE fails — that is an environment gap, not a
  product failure. Fix by adding the member to the stub mirroring the real
  API's shape and behavior class (e.g. `org.json.JSONObject#optBoolean(key,
  fallback)`), never by weakening the product or the test. The synthetic stub
  behavior is a documented diagnostic boundary (Section 6, JVM diagnostic
  scope).
- Test-class **method names must be javap-friendly** (backticked names with
  spaces are not selected by reflective runners) — name new JVM tests in
  camelCase when they must run in focus mode.

### 7.3 CI evidence forensics (before blaming code)

When a hosted device/emulator run fails, gather evidence in this order and only
then form a hypothesis:

1. **Annotations** (`check-runs/<job>/annotations`): exact assertion and test ID.
2. **Durable per-test evidence bundles**: failed-run bundles published to the
   branch contain per-test logcat — the single richest diagnostic source.
3. **App's own decision logs** inside that logcat: did the product log the
   correct decision on the exercised path (e.g. the exact notify/render/admit
   line)? A correct product decision plus a failing await points at observation
   or environment; a wrong decision points at code.
4. **Platform-degradation signatures** (do not call a regression on one degraded
   run): the failing step/selector MOVES between identical runs; system services
   themselves are broken in the logs (crashed `dumpsys`, notification-manager
   list failures); `adb` transport timeouts / nonzero tool exits; UI thread
   "device might be in a busy state" warnings; test setup fixtures timing out
   before product code runs.
5. **Historical comparison**: did this selector pass at a known SHA on this
   infrastructure? If yes and nothing relevant changed in the diff, environment
   wins.

Only after this ladder: "product assertion failure, trace to contract" (Section
3 triage). One degraded run is noise; two runs failing at the SAME assertion
with healthy logs is signal.

### 7.4 Operational guardrails (CI mechanics)

- **Sequential gates:** never run suites sharing fixtures, ports, or emulator
  sessions in parallel (e.g. the python acceptance suite and the local JVM
  gate) — run them back to back.
- **`cancel-in-progress` concurrency:** while a required run is in flight on
  the session branch, do NOT push (a push cancels it via the concurrency
  group). Dispatch follow-up runs after pushes settle; check
  `gh run list` before pushing when a run matters.
- **Release flows (this project; adapt per repo):** GitHub immutable releases
  require the tag to pre-exist; tag creation may be restricted by repo rules
  for the agent account — if `git push origin vX.Y.Z` is refused, the owner
  creates the tag in the UI or grants rights; never fabricate tags or fight
  the rule with releases (`--target` cannot bypass it). The release workflow
  validates `tag == v{versionName}` and explicitly does NOT claim device
  acceptance — same-SHA acceptance evidence is a separate gate. Artifact
  downloads from CI blob storage are outside the sandbox egress; hand the user
  the Actions-run artifact URL instead.
- **Log-publisher commits:** failed-run bundles land on the branch as
  `[skip ci]` commits; re-align before committing (Section 5 fast path) and
  never include run-log paths in source diffs.

### 7.5 Process metrics (make "improve the process" measurable)

Each ledger milestone entry appends four numbers (a paragraph is enough):
1. **Time-to-verdict** per layer (JVM / hosted device / user device) — median
   for this increment.
2. **False-alarm rate** of the hosted device lane (runs classified
   ENV-DEGRADED or INCONCLUSIVE / all runs).
3. **Mutation kill-rate** on critical modules touched (state machine, shade,
   admission).
4. **Auto-triage share** (failures closed by `triage_ci_run.py` without manual
   forensics / all failures).
Every metric maps to a decision rule: e.g. false-alarm rate > 50% ⇒ prioritize
environment-qualification work; time-to-verdict growing ⇒ revisit lanes. A
metric without a decision rule is theater — drop it.
