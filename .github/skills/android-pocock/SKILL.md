---
name: android-pocock
description: Android increment workflow — plan in increments, model the domain, build test-first, verify on a fast JVM loop, treat the device as acceptance evidence. Use for any planning, implementation, refactoring, or verification work in this Android repo. Composes with `android-adversarial-review` for standalone review and `github-actions-runners` for CI mechanics.
---

# Android Increment Workflow

The standing guide for how Android work happens here: **plan in increments, model the domain, build test-first, verify on a fast JVM loop, and treat the device as acceptance evidence — not a debugger.** It is a template — [§9 Instance wiring](#9-instance-wiring-swap-per-project) holds repo-specific paths, scripts, and device; replace it for a new project and the rest stays.

Keep the normative parts (§2–§8) and swap only §9. The methodology and CI pipeline travel with the skill. Do not import another app's paths, features, or architecture.

> Where another skill owns a job, defer to it. For a standalone code review, use `android-adversarial-review`. For CI runner mechanics, use `github-actions-runners`. This skill owns the dev loop and the outcome classification of runs.

## 1. Planning system (increments)

Use **AI-NATIVE-PLAN-V2**: strict separation between **living specs** (rewritten as understanding grows) and **append-only logs** (never rewritten).

| File | Role | Growth rule |
|---|---|---|
| `roadmap.md` | Goal, settled constraints, ordered increment table, active pointer | Keep ~1–2 pages. No CI failure diaries. |
| `increments/increment-NN-*.md` | One major feature = one increment: contracts, invariants, TDD specs, slices | Clean, actionable. |
| `notes/invariants-and-contracts.md` | Cross-cutting `INV1`–`INVn` | Update only on explicit decision. |
| `notes/open-questions.md` | Blockers / decisions (`Q#`, `RK#`) | Grows by design. |
| `ledger.md` | Append-only decisions, runs, milestones | Grows; never rewrite. |
| `e2e/` | Real-device checklists and evidence | Append per-device records. |

**Write an increment** (`increment-NN-*.md`) before building:
1. **Goal & Exit Criteria** — observable user outcomes, not "code compiles".
2. **Scope & Non-goals** — exclude adjacent features explicitly.
3. **Invariants** — link `INV#`; add structural rules ("Activity ≤ 250 lines, no timers", "persisted config carries `schemaVersion` + `engineRevision`").
4. **TDD Traceability Table** — every contract (`CT-*`) → at least one `TEST-ID` + its layer (`JVM` / `Headless` / `Device USB`).
5. **2–4 vertical Slices** — each with `INTENT`, `PRODUCTION PRODUCER`, `REAL CALLER / EDGE`, typed `CONTRACTS`, `STEPS`.

**Stop & escalate** if a blocking `Q#` is unresolved, or implementation reveals a contract/decision the plan didn't settle. Promote it to `open-questions.md` with options; do not guess.

## 2. Domain model (domain-driven)

The contracts *are* the domain language. Name them, don't bury them.

- Keep a contracts/glossary doc (`notes/invariants-and-contracts.md`). When a term conflicts with it, call it out: *"Your contract says X, but this code implies Y — which is it?"*
- Challenge fuzzy terms; propose one precise canonical word per concept.
- Record decisions as **ADRs** only when all three hold: hard to reverse, surprising without context, result of a real trade-off. Otherwise skip — a comment or invariant line is enough.
- Every test cites its `CT-*` / `INV*` / `TEST-*` id in its KDoc. No id → dump candidate. Contract with no test → backlog gap.

## 3. Testing pyramid

Don't fight fragile UI tests or burn slow emulators. Put risk at the right layer.

| Layer | Share | What lives here |
|---|---|---|
| **1 — JVM Unit & Contract TDD** (`:app:testDebugUnitTest`) | ~75% | Parsers, stores, state machines, orchestration, classifiers. Fast (~2 min), deterministic, zero emulator flakiness. |
| **1.5 — Robolectric** | on triggers only | Real Android classes on JVM (service lifecycle, PendingIntent). |
| **2 — Headless Instrumentation** (`:app:connectedDebugAndroidTest`) | ~20% | JNI `.so` load, `:engine` start/stop, SOCKS5/HEV/TUN, `VpnService` lifecycle. Test services/bridges **directly**, no Espresso clicking. |
| **3 — Real-Device USB** | ~5%, 100% of real-world truth | Real Wi-Fi/cellular, OS background survival, VPN consent, third-party app flows. |

- **Red → green → mutation check** is the Layer-1 workflow: fix contract in increment → failing JVM test → implement → green → targeted JVM mutation check (§6).
- **Anti-pattern: logic in Activity.** Business rules and state transitions belong in headless Kotlin, testable on JVM (see §5).
- **Anti-pattern: Espresso as a unit tester.** A UI test is a thin boundary check, not a second implementation (see §4 UI Journey Gate).
- **Anti-patterns to kill on sight** (the methodology's four): implementation-coupled asserts (§4.2), tautological tests (§4.6 sensitivity proof), mock drift (real-effect oracles + "harnesses are code", §4), horizontal slicing (vertical slices only — §1 point 5).
- **Robolectric doctrine:** *Robolectric proves logic; device/emulator proves platform.* Real effects (sockets, TUN, engine processes) never move to Robolectric. Install it only when a trigger fires (UI-heavy render regression without a device, >5–8 glue tests otherwise bound for the device layer, screenshot testing, no headless seams yet); 3–4 glue smokes do NOT pay the framework tax (android-all jars, sandbox startup, version matrix).
- **Launch smokes:** at most 1–2 pure launch smokes in Layer 2; the rest prove behavior headlessly.
- **Policy before device.** If a contract involves *policy* (timing, queuing, coalescing, ownership, admission), that policy must live in a headless Kotlin class with JVM pins; the device test is a thin smoke that the policy survives the real platform. A device test needing sampling threads / time windows / multi-surface witnesses means the policy is in the wrong layer — extract it.
- **Layer 3 hygiene:** tracer-bullet `adb install -r` as soon as a slice compiles and passes Layer 1; capture bounded `logcat` + run summary and commit under `run-logs/` with `[skip ci]` when recording device runs.

## 4. Test-Writing Contract

Every new or reworked test obeys this. It is anti-rot, written after a week of CI burned on poisoned shared state, dead storage pins, and geometry asserts. It is normative: background notes (e.g. `testing-methodology.md`) lose ties to it.

1. **Own a contract.** Cite `CT-*` / `INV*` / `TEST-*` in KDoc. No id → dump candidate. Contract with no test → backlog gap.
2. **Assert behavior, not memory of implementation.**
   - *Allowed*: `R.string` references (one copy source); re-observe ("vote survived restart"); product SSOT re-read; real effects (SOCKS greeting, port closed, fixture got the request); accessibility semantics; contract negatives (e.g. a regex-scoped rejection); poll-await with deadline; `isDisplayed()` only when visibility *is* the contract.
   - **Oracle ranking** — pick the strongest oracle that can see the contract; justify a weaker pick in KDoc: **real effect > product SSOT re-observe > semantic UI text > log line > existence.** Unranked choice degrades tests toward the convenient oracle.
   - **Stateful UI actions need contract-specific preconditions.** Before each action, establish the *observable state the tested scenario requires*; a control merely appearing or re-rendering is not proof the command is admissible. **Do not always wait for a settled/READY state — a Busy or in-flight state may itself be the contract.** Name the precondition; use a bounded state-based await, not a fixed sleep.
   - **One-shot / transient feedback** (accepted/busy/stale notices): never screen-sample transient text. Pin the producing policy on JVM; on device observe through the product SSOT read path or a thin event-latch.
   - Storage reads only through the product's exported key constants (e.g. `SessionStateStore.KEY_*`), never string literals — a rename must break compilation, not the run.
   - *Forbidden*: hardcoded copy literals; legacy/dead storage keys (vacuous asserts — E384: a test asserting a key the product deleted proves nothing); orchestrator/sentinel internals except a documented interposition seam that restores in `finally`; geometry (coverage %, coordinates, scroll offsets); `findViewById != null` as a value; exact JSON/argv when behavior proves the same thing; fixed sleeps; pins on test counts/names inside the suite.
3. **Pin policy on the JVM first.** See §3 "Policy before device". The regression pin for a policy bug is a JVM test; a device witness is a last resort, justified in KDoc + ledger.
4. **Isolate or it does not land.** No residue in shared singletons/prefs/stores; restore in `finally`; no undocumented order dependence (explicit setup inside a test is fine — undocumented residue is not). E383: a sentinel runId bricked the shared orchestrator for every later test. Declare interposition seams deliberately (`@VisibleForTesting` + contract comment), not discovered under test pressure.
5. **Ghosts die with their feature.** Before landing, grep every referenced copy/seam against `app/src/main`. If the product no longer has it, rewrite or delete the test in the *same* commit that removed the feature.
6. **Prove sensitivity (adversarial self-check).** Before trusting a new/rewritten test: temporarily break the producer / bypass the caller, confirm the test goes RED, restore the exact source. A green test that cannot detect a representative defect is weak evidence — improve it before believing it.
7. **Never weaken a gate to go green.** Changing an assert/pin is a product-contract decision, recorded in the ledger. Meta-pins (`test_plan_consistency.py`: selectors, message literals) move in the *same* commit as the test they pin.
8. **Triage every failure — classify the OUTCOME first, then the bucket.** Outcome: product assertion vs infrastructure/setup vs instrumentation (focus/window/geometry) vs skipped/missing selector (always gate-failure, never PASS) vs not-run (say "not run"). A completed `perform(click())` is not proof the intended control was visible or its listener ran. Instrumentation/geometry failures are not product evidence until a concrete linkage is shown (screenshot, state trace). Then the bucket: product bug → fix product; contract drift → contract and test change together (three sources of truth = bug); pin-rot → dump/rewrite.
9. **Walking-skeleton lifecycle.** Spike/exploratory tests are JVM-only, clearly named, and promoted to a CT-owned test or deleted when the slice closes — they never ride the gate into the next increment. No contract → no instrumented test.

### UI Journey Gate (every Espresso/Compose test)

A UI test is a **thin boundary check**, not a second implementation. Put this in the test's KDoc (with the contract id):

```
UI boundary: the UI-specific behavior this test proves
Actions: the shortest user path needed to reach it
Oracle: the observable result the user gets
Seeded/bypassed edges: producer/caller paths not exercised, or NONE
```

- **Justify the layer.** If no user-visible interaction, accessibility semantics, rendering, lifecycle, or Android system boundary is part of the contract, test at the lowest layer. Don't combine reducer/state matrices, exporter rules, storage mutations into a long UI journey just to accumulate coverage.
- **One primary task, shortest path.** Every extra UI action/assertion maps to a planned invariant or contract clause; otherwise remove or move it down a layer. Direct helper calls may seed input through a documented seam but must be named in `Seeded/bypassed edges` and never replace the UI action under test. Cross-contract journeys need explicit ownership in the plan.
- **Select by accessible semantics, not layout.** Text-labeled View → `withText(R.string…)` (+ clickable-role matcher if not unique); icon-only → `withContentDescription(R.string…)`. Never add a fake `contentDescription` solely as a test ID — it is an accessibility promise to users. Stable View ID / Compose `testTag` only as a last resort, documented. Never coordinates, child index, parent/sibling chain, or incidental view-class structure; the semantic selector must identify exactly one actionable target.
- **Navigate; do not assert geometry.** `click()` does not guarantee an off-screen target was brought into view — use `scrollTo()`/a user-equivalent gesture first; navigation only. Never assert position, dimensions, scroll offset, or that a layout container exists merely to reach a control. Dialog contracts: scope title/action to the dialog root and assert the confirmation outcome.
- **Assert the user outcome, not that a control exists.** `isDisplayed()` suffices only when visibility *is* the contract; otherwise re-observe the resulting state or real effect (updated semantic status, clipboard contents, persisted state via SSOT). No screenshot/pixel/layout snapshot substitutes for a behavioral oracle.

Concise View pattern (resource names illustrative):

```kotlin
onView(withText(R.string.clear_diagnostics)).perform(scrollTo(), click())
onView(withText(R.string.confirm_clear)).inRoot(isDialog()).perform(click())
onView(withText(R.string.diagnostics_empty_state)).check(matches(isDisplayed()))
```

**Test harnesses are code.** Any non-trivial test helper (fake surfaces, clocks, sampling, windows) is split: pure logic behind interfaces with its OWN JVM tests, plus a thin Android adapter binding real APIs. A harness grown inline in a device test is the anti-pattern where the oracle outgrows the code under test (five device runs to debug one harness — E461–E468). Prefer framework sync (IdlingResource, test orchestrator, Robolectric shadows) over hand-rolled sampling; never grow a sampler inside a test body.

### Complex behavior: designed testable first

Avoid complex test cases at code-writing time; do not solve them at test-writing time.
1. **Name the proving test.** If you cannot name the JVM test that proves the behavior, the policy (timing, queuing, one-shot, ownership) is not separated from the platform — design the seam first (headless state machine or owner over a thin Android adapter), then implement.
2. **Transient behavior must be observable as STATE** — events, counters, explicit transitions in the owner — never only as a screen flash or a notification blip. State can be re-observed and pinned; a flash can only be sampled.
3. **A platform-bound instrument is built as a product:** interfaces for clock/surfaces, pure core with its own JVM tests (blocking, short-lived events, race windows are test cases), thin adapter, one integration smoke.

## 5. Engineering & architecture contract

Act as a senior engineer accountable for this code in production. Ground every task in roadmap, the active increment, invariants, ledger, and current source before changing code.

1. **Treat contracts/invariants/DoD as authoritative**; maintain dependency order.
2. **Simplest mechanism** that fully satisfies the target behavior and handles main edge cases.
3. **Keep Android UI thin.** `MainActivity` only renders state and forwards user actions. Orchestration, timers, state machines → headless Kotlin, JVM-testable.
4. **Carry run ID / generation** through every async hop; serialize transitions at the owner; reject stale callbacks. Never let `READY`/`STARTING` overwrite a newer `STOPPING`/terminal state.
5. **Handle every result explicitly.** Storage, dispatch, native-cleanup, callback, recovery. Never report `READY`/`STOPPED` when persistence or cleanup failed; logging is not error handling.
6. **No speculative abstraction; no CI scripts papering over flaky tests.** Add interfaces/modules only where they enforce a dependency boundary or isolate a real effect. Fix the root cause or move the test to the proper layer.
7. **SSOT producer.** Every contract value (texts, ids, timeouts, op/state names, schemas, exit codes) has exactly one producer; consumers reference its accessor/constant. A duplicated value in a consumer is a defect; cross-language consumers are pinned by a CI parity check. Ban duplication of contract *values*, not multiple renderers: a mapper may format freely, but two renderers of the same state claim derive it from one producer accessor. Fixture data is not a contract claim.
8. **Encode in structure, not prose.** Structural rules (line caps, "no timers in Activity", runId guards) belong in the increment's invariants and, where mechanically checkable, in gate tests — prose alone rots.

**Deep modules.** Small interface, lots of behavior behind it. Deletion test: delete the module — if its complexity vanishes it was a pass-through; if it reappears across N callers, it earned its keep. Accept dependencies, return results.

### Architecture patterns (design from target behavior)

Answer two questions in order: (1) *What is the target behavior when the UI does not exist?* (app closed, screen off, process killed, reboot, airplane mode) (2) *Who owns the truth for that behavior?* If the answer is "MainActivity" for anything that must outlive the screen, stop and redesign.

| Component | Job | Rule |
|---|---|---|
| Activity | Render state + forward actions | NO timers, NO business logic, ≤250 lines. Dies after every action — design for it. |
| Service (foreground) | Sustained background work the system must not kill | Owns orchestration; persistent notification; no UI logic. |
| BroadcastReceiver | Entry point for external/system intents | Pure forwarder to the owner; validate sender/`sourcePid`; strip extras. |
| Notification + PendingIntent | Buttons outside the process | Every action button routes to the *same* owner as the UI. |

**Unidirectional entry-point unification** (non-negotiable for background-first apps): UI click, shade/tile, boot, VPN-consent-restore → all forward to one app-scoped owner. All entry points forward; only the owner mutates. Activity death is harmless because truth lives in the owner + persistent store.

**Choose the mechanism from target behavior:**
- Must survive UI death → owner in a Service/app-scoped object with a single-flight command queue — **not Activity, not ViewModel**.
- Must survive process death → persist truth (`Store` + `schemaVersion`), re-read on start; never keep the only copy in memory.
- Event from outside the app → `PendingIntent` → receiver → owner.
- Deferrable/batch work (telemetry, lab runs) → `WorkManager` or a bounded worker under the same single-flight discipline; never parallel workers mutating the same state.
- Sustained traffic (VPN) → foreground service with a notification — the only Android-sanctioned way to stay alive.
- Native/crash-prone code → a separate process (`:engine`) so a native crash never kills the app or VPN. Restart the engine only at a live TUN boundary.
- **Intentional stop ≠ crash.** Set an explicit flag before recovery logic may act on a stopped engine.

**Layering (dependency direction downward only):** `UI → owner/orchestrator → pure Kotlin (stores, state machines) → executors (:engine, JNI, HEV)`.

- **One-way dependency.** Components never import UI types; a class needing `Activity`/`Context` beyond the entry seam is in the wrong layer.
- **State as data.** Model screen state as a sealed interface (`Loading/Up/Down/Error`) held by the owner; UI renders exhaustively. No booleans scattered across views.
- **Observation, not polling.** Expose owner state as `StateFlow`/`SharedFlow`; UI collects with `repeatOnLifecycle`. Timers live in the owner with runId-guarded callbacks — never `Handler.postDelayed` chains in UI.
- **Structured concurrency.** Every coroutine scope belongs to exactly one owner; cancelling the owner cancels all work; a callback from a cancelled generation is rejected by runId.
- **Constructor injection over statics.** Pass stores/executors as constructor params so JVM tests substitute fakes. Deliberate process-level singletons allowed only as the documented single source of truth, and they still accept injected dependencies.
- **Click listeners forward, never decide.** A listener's whole body is "send intent/event to owner". An `if (state) …` branch in a listener means the decision belongs to the owner.
- **Survive recreation explicitly.** After rotation/process death the UI rebuilds purely from persisted truth + owner state. Hidden UI state = a design bug.
- **Test-only helpers live in test source sets.** Do not move test infrastructure into `main` just to make a JVM test possible (e.g. a `dumpsys` parser — B5 rejected: it pollutes the production layer and, if the real bug was capture truncation, parser tests don't protect against it). Promote a helper only when production has a real use for it.

## 6. Development loop (TDD + verification)

Red → green → mutation check. One vertical slice at a time.

**Before editing** — read the relevant source, then state concisely: traceability (`CT/INV/TEST` ids), the proving JVM test for each behavior (extract policy first if proof can only run on device, §3), allowed files, current-vs-target behavior, code mechanism + safeguards, TDD plan. Grep every selector/copy you touch against `app/src/main` (§4.5).

**After editing** — run targeted JVM tests + static checks (`:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`). Then:
- Adversarial check: a producer-break mutation must turn new/changed tests red; never weaken an assert/pin/gate to go green without a contract decision in the ledger (§4.7).
- Verify positive behavior **and** negative proof (rejection, mismatch, error paths).
- Run the targeted JVM mutation check (`python3 scripts/mutate.py …`, §7); confirm it kills, then restore source.
- Inspect `git diff` for minimal, clean changes within allowed files.
- Append concise evidence to `ledger.md` on milestone/gate close; commit and push to the current branch.

**Agent verification loop (normative).** Your fast loop is the local gate: JVM tests + python suites (seconds — you run them). A device/emulator run is **acceptance evidence, never a debugging loop.** Before any change verifiable only on a device, ask: what policy can I extract and pin in the fast loop now? Nothing leaves for a human-run gate without a fast-loop check.

**Arrival cadence.** Land work in minimal-diff arrivals: one coherent change → gates green → ledger entry → commit → push. Batched multi-concern commits make failures undiagnosable and reviews hollow. For reduction/consolidation work, keep an **examined-and-rejected table** (why each candidate merge/removal was rejected) — "nothing more is safely removable" must be auditable, not a feeling.

**Regression corpus.** Every confirmed bug becomes a *named* minimal reproduction at the lowest layer that can see it (a JVM test, or an ordered scenario/seed for device journeys), landed in the same change as the fix. The name carries the defect story; the corpus is the anti-amnesia device for future agents.

## 7. CI & runner triage

The documented entrypoints below are the standard operating model. Underscore-prefixed helpers are implementation; invoke them through the public wrappers. Keep the user's Gradle wrapper, VS Code tasks, and PowerShell/USB workflow separate and untouched.

- `scripts/restore.sh` — fetch + create a non-branch recovery ref; refuses unpushed commits; stashed edits are a recovery copy, not part of the fetched tree — never report them as tested. `--env-only` rebuilds tools without Git.
- `scripts/test_local.sh` — local gate in four steps: python `unittest`, `mypy` over scripts, pinned JVM subset, closure gate; only the default mode prints `LOCAL GATE OK`, and that verdict covers the subset only. `--jvm-class` for focus (prints a diagnostic verdict, not the gate verdict); `--closure-gate` proves every name a test imports from the product still exists — instant, no compilation.
- `scripts/git_actions_ci.sh` — hosted CI for the committed `HEAD`; refuses tracked edits; waits for the matching `android-ci` run; reports conclusion/SHA/annotations. It fails if gate-relevant changes produce no full run.
- `scripts/gradle.sh` — project Gradle entrypoint; adopts the toolchain rebuilt by `restore.sh --env-only`. Never weaken the pinned version or checksum to work around network failures.
- `scripts/await_device_evidence.sh` — watcher for user-produced device evidence; exit code is the verdict.
- `scripts/triage_ci_run.py` — ENV vs PRODUCT vs INCONCLUSIVE classifier for a failing hosted run.
- `scripts/mutate.py` — mutation testing (below). `scripts/gate_add.py` — read-only selector validator.

**Red-gate triage (normative).** A red run is not yet a product diagnosis. In order:
1. Compare manifest-expected selectors with runner-attempted selectors and collected XML.
2. Check whether the failing oracle completed a valid, non-truncated observation.
3. Only then classify the evidence as product / test-contract / harness / environment. **Missing XML alone proves none of those causes.** Keep every incomplete/mismatched run red, but label an uncollected result *unresolved* unless evidence proves the selector was not launched. A plausible explanation without evidence is a hypothesis, not a root cause.

**Outcome taxonomy (kept here, not in review).** Separate three facts — *expected* (manifest), *launched* (runner journal), *reported* (JUnit XML) — then classify:
- not launched (confirmed harness incompleteness),
- launched, no report (incomplete; cause unresolved),
- report present (test PASS/FAIL/SKIP/ERROR),
- report present but profile ≠ manifest (gate-completeness error).

The attempt journal (`android_attempt_journal.py`) records `run_started` → `selector_started` → `selector_finished` → `run_finished` (write-ahead, so a runner timeout yields "launched, no report", not "not launched"). The summarizer (`summarize_android_test_results.py`) derives its expected set from `.github/android-acceptance-manifest.json` and fails on missing/unexpected/duplicate/skipped. Do not re-derive expected sets by hand to make an incomplete run green.

**Selector registration (both gates).** The JVM gate runs `:app:testDebugUnitTest` **without `--tests` filters**; `summarize_jvm_test_results.py` discovers `@Test` methods from source and fails on missing/unexpected/duplicate/failed/skipped. Add a test to its normal source file — never maintain a manual Gradle selector list or hand-edited `EXPECTED` set (`gate_add.py` is a read-only validator against the same inventory). Instrumentation is an exact manifest gate: add each selector to `.github/android-acceptance-manifest.json` + its profile, map it to its plan contract/test ID, update the manifest host tests in the same change. After any test change: `test_local.sh` → `git_actions_ci.sh`.

**Capture completeness.** A shell capture may be truncated (64 KiB limit) without the caller learning it. Until capture reports `completed` / `truncated` / `timedOut` / `error` metadata, treat its content as **inconclusive for absence**:
- truncated/uncollected → "absence undetermined" (never "absent", never PASS),
- completed, record not found → absent,
- record found → present.
"Blind channel" is claimed only with independent proof (another channel sees the expected record; this one does not). A truncated capture is never a success.

**Evidence forensics ladder** (before blaming code, for hosted device/emulator failures): (1) annotations — exact assertion and test ID; (2) durable per-test evidence bundles on the branch — per-test logcat is the richest diagnostic source; (3) the app's own decision logs in that logcat — correct product decision + failing await ⇒ observation/environment; wrong decision ⇒ code; (4) platform-degradation signatures — failing selector *moves* between identical runs, crashed system services, adb transport timeouts, "busy state" warnings, fixture timeouts before product code runs; (5) historical comparison — did this selector pass at a known SHA on this infra with nothing relevant changed? Then "product assertion failure, trace to contract". **One degraded run is noise; two runs failing at the SAME assertion with healthy logs is signal.**

**Environment vs product — triage first.** For any failing hosted run, run `triage_ci_run.py <run-id>` FIRST; it prints `VERDICT: ENV-DEGRADED | PRODUCT | INCONCLUSIVE`. Exit 0 → re-qualify the environment, do not chase product code. `INCONCLUSIVE` is a first-class outcome — gather the durable per-test bundle and product decision logs next. Retries are machine-side policy (≤2 re-qualification attempts, counted in run evidence) — never "retry until green". Keep triage signatures mechanism-level and generic; instance-specific patterns rot.

**Mutation testing (on demand).** `python3 scripts/mutate.py` with `--cmd`, `--expect-failure-regex`, `--mut 'path/File.kt|||old|||new'`. The engine verifies a GREEN baseline first; a mutation counts as killed only when the command exits nonzero **and** emits the expected failure witness — a compile/setup error or timeout is not sensitivity evidence. Prefer witnesses that name the broken behavior. **Layered defenses:** if a mutation to one guard SURVIVES while a second guard covers the same behavior, that is a design fact, not a weak test — prove kill power with a compound mutation disabling both, and record both results in the ledger. If killed without cleanup, run `--restore-pending` and inspect `git diff` first. Concurrent runs are refused; default 600s timeout per command.

**JVM diagnostic scope.** The harness bootstraps in seconds from hosts a sandbox usually allows — Kotlin from npm, JDK from pypi, stubs checked in under `scripts/local_jvm/stubs/`. `--jvm-class` is targeted diagnostic: it compiles only the closure of the test classes you name, so name every affected class explicitly — a class you omit is never compiled at all. `--closure-gate` instantly proves that every name a test imports from the product still exists. `mutate.py` proves a test's effectiveness before you trust it. The runner honours JUnit4 `@Before`/`@After` (since E508). Use `--jvm-class` only for diagnostic pure/JVM classes; **a closure compile failure is not a product failure** (stub-mirror rule: add the missing member to the stub mirroring the real API's shape — never weaken product or test). Classes reaching Android framework types or real OkHttp are CI-only, and so are `:app:assembleDebug` / `lintDebug` / `testDebugUnitTest` wherever Gradle and the Android SDK cannot be downloaded — verify the limit once, then stop trying. Test method names must be javap-friendly — backticked names with spaces are not selected by reflective runners; use camelCase for focus-mode tests.

**Ops guardrails.** Never run suites sharing fixtures, ports, or emulator sessions in parallel — back to back. While a required *push* run is in flight on the session branch, do NOT push (`cancel-in-progress` would kill it); check `gh run list` before pushing when a run matters. The concurrency group is split by event name, so a push no longer cancels a manually dispatched acceptance run. Release flows: immutable releases require the tag to pre-exist — if tag push is refused, the owner creates it in the UI or grants rights; never fabricate tags. A release build does NOT claim device acceptance — same-SHA acceptance evidence is a separate gate. CI blob-storage downloads are outside sandbox egress — hand the user the artifact URL.

**Process metrics.** Track time-to-verdict and the hosted-device false-alarm rate (add mutation kill-rate on touched critical modules and auto-triage share where cheap). Every metric maps to a decision rule: false-alarm rate > 50% ⇒ prioritize environment qualification; growing time-to-verdict ⇒ revisit lanes. A metric without a decision rule is theater — drop it.

## 8. Honest reporting & git discipline

**Report separates four things:** (1) what changed (files + commit SHA); (2) exact PASS/FAIL evidence by layer (JVM / Instrumentation / Device); (3) gates still open (never claim Device/Carrier/Telegram/YouTube from JVM or emulator); (4) the exact next copy/paste command for the user.

**Git:** single branch — work, commit, push only on the current session branch. Never switch/rename/force-push. Recovery is **non-destructive**: `scripts/restore.sh` refuses unpushed commits and preserves edits in a named stash + a `refs/arena/rescue/` ref; never `--hard`, never force-push. Sync before editing: the log publisher pushes `test logs: … [skip ci]` onto the branch **by itself** on any `gradle.sh` / `test_local.sh` run — re-read the remote base immediately before building a tree, or you will silently revert those logs. Landing where the checkout deliberately sits behind `origin/<branch>`: never commit the whole worktree (it can delete thousands of lines); build the commit from a temporary index on the current remote base — `GIT_INDEX_FILE=… git read-tree <base>` → `update-index` an explicit path list → `write-tree` → `commit-tree -p <base>` → `git push origin <commit>:refs/heads/<branch>` — never move the local branch ref, and prove the commit itself (`git archive <commit> | tar -x -C /tmp/x`, run the gate there) before pushing: the worktree can be right while the commit is wrong (E508). If a push is rejected because harness logs moved ahead, use the guarded fast-path that verifies every remote-ahead commit is a `[skip ci]` log commit touching only `run-logs/`. Keep `.zip` archives out of the repo root — structured run logs belong under `run-logs/`. When deduplicating untracked files against remote content, prove identity first (`git show origin/<branch>:<path> | diff - <path>`); **more than ~10 candidates → STOP and diagnose the index** (one incident deleted 47 tracked files on a lying index check).

**Device evidence handshake (agent ⇄ user phone).** Provenance beats trust: evidence that does not prove the requested commit is stale, not "close enough". Give the user exactly one PowerShell line (`.\.github\scripts\run_acceptance.ps1 -RunId <id> -ExpectSha <FULL_SHA>`), start the watcher (`./scripts/await_device_evidence.sh <RUN_ID> --expect-sha <FULL_SHA>`), and treat its exit code as the verdict (`0` PASS / `1` FAIL / `2` STALE / `3` TIMEOUT / `4` SCHEMA-ERROR / `5` INCONCLUSIVE). STALE/TIMEOUT/SCHEMA ⇒ device gate stays OPEN; repeat, never reinterpret a code as a softer verdict. If the user cannot push, they paste `acceptance-result.json` into chat; validate with `scripts/validate_device_evidence.py <file> --expect-sha … --run-id …`.

## 9. Instance wiring (swap per project)

This section is the only project-specific part. For a new project using the same methodology + CI pipeline, replace the values below; the rest of the skill is reusable as-is. Never import another app's paths, features, or architecture.

- **App module / entry:** `:app`; main source `app/src/main`; JVM tests `app/src/test`; instrumentation `app/src/androidTest`.
- **Platform baseline:** `minSdk = 29` (Android 10+), `compileSdk = targetSdk = 35` (Android 15); `abiFilters` builds `arm64-v8a` **and** `x86_64` into every APK, CI/emulator runs `x86_64`.
- **Planning docs root:** `worklogs/android-dpi-tg-bypass/` (roadmap, increments, notes, ledger, `e2e/`).
- **Acceptance manifest:** `.github/android-acceptance-manifest.json` (profile `full` is the gating one and holds every selector; a manifest may declare extra non-gating diagnostic profiles drawn from it). **Never hard-code a selector count here** — it goes stale; read the manifest.
- **CI entrypoints:** `scripts/restore.sh`, `scripts/test_local.sh`, `scripts/git_actions_ci.sh`, `scripts/gradle.sh`, `scripts/await_device_evidence.sh`, `scripts/triage_ci_run.py`, `scripts/mutate.py`, `scripts/gate_add.py`; summarizers `summarize_android_test_results.py`, `summarize_jvm_test_results.py`; journal `android_attempt_journal.py`; manifest CLI `android_test_manifest.py`.
- **User-side (PowerShell, untouched by agent):** `run_usb_dogfood.ps1`, `run_acceptance.ps1`. When preparing PowerShell: wrap `--project-prop=…` in single quotes (`#`/`=` splitting); never `exit $LASTEXITCODE` inside interactive `& { … }` blocks — it kills the terminal; use `throw`. `-CleanInstall` wipes app data — read the script's help first.
- **Device:** Nothing Phone (3a); `adb install -r` tracer-bullet after each vertical slice passes Layer 1.
- **Companion skills:** `android-adversarial-review` (standalone review), `github-actions-runners` (CI runner mechanics).
