---
name: android-pstack
description: Android increment workflow — plan in increments, pin the domain contract, prove behavior on the JVM first, treat the device as acceptance evidence, and encode every lesson as a rule with an enforcer. Use for any planning, implementation, refactoring, or verification work in this Android repo. Composes with `android-adversarial-review` for standalone review and `github-actions-runners` for CI mechanics.
---

# Android Increment Workflow

Assume the next agent sees only the files it opened, copies the nearest example, and takes the shortest path that compiles. Design the workflow so that path is also the right one: one owner per state, one supported way per task, every rule paired with the thing that enforces it. Prose is the last resort — **if the fix is structural, only use the structural fix; the instruction is the symptom.**

This skill is a template. §11 Instance wiring is the only project-specific part — swap it per repo; the methodology and CI pipeline travel with the skill. Never import another app's paths, features, or architecture.

Defer where another skill owns the job: `android-adversarial-review` for standalone code review, `github-actions-runners` for CI runner mechanics. This skill owns the dev loop and run-outcome classification.

## 1. Pipeline (ordered — never prove below your layer)

Work one increment at a time through fixed phases. Each phase ends in evidence, not narration.

- **A — Frame.** Write the increment file (§2). Unresolved blocking `Q#`, or a decision the plan did not settle → stop and escalate to `open-questions.md` with options. Do not guess.
- **B — Shape.** Name the domain contract and sketch *two* shapes for anything non-trivial (types, seams, owners); pick the one where each piece of state has one owner, each task has one way, callers know least. Redesign instead of patching when workarounds repeat. For a contested design, run parallel candidates and graft (arena-style) rather than averaging.
- **C — Build on the JVM.** Red test → green implementation → mutation check kills it. This is the fast loop; it is the only place debugging happens. **Per edit:** before — read the source, then state traceability ids (`CT/INV/TEST`), the proving JVM test for each behavior, allowed files, current-vs-target behavior, mechanism + safeguards; after — targeted JVM tests + static checks (`:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`), positive **and** negative proof (rejection, mismatch, error paths), mutation kill then restore source, minimal `git diff` within allowed files. Prefer no new test over a bad test (mock-heavy, implementation-encoding, or needing expensive infrastructure for a small fix).
- **D — Platform evidence.** Headless instrumentation, then device acceptance via the user handshake (§9). A device run is acceptance evidence, never a debugging loop. Before any change verifiable only on a device, ask: what policy can I extract and pin in the fast loop now?
- **E — Land.** Minimal-diff arrival: one coherent change → gates green → ledger entry → commit → push. Batched multi-concern commits make failures undiagnosable. For reduction work, keep an examined-and-rejected table so "nothing more is safely removable" is auditable.
- **F — Reflect.** Mine the session (§10). Every repeated mistake becomes structure, not another paragraph.

## 2. Frame the increment (planning system)

Use **AI-NATIVE-PLAN-V2**: living specs are rewritten as understanding grows; append-only logs are never rewritten.

| File | Role | Growth rule |
|---|---|---|
| `roadmap.md` | Goal, settled constraints, ordered increment table, active pointer | ~1–2 pages. No CI diaries. |
| `increments/increment-NN-*.md` | One major feature = one increment: contracts, invariants, TDD specs, slices | Clean, actionable. |
| `notes/invariants-and-contracts.md` | Cross-cutting `INV1`–`INVn` | Update only on explicit decision. |
| `notes/open-questions.md` | Blockers / decisions (`Q#`, `RK#`) | Grows by design. |
| `ledger.md` | Append-only decisions, runs, milestones | Never rewrite. |
| `e2e/` | Real-device checklists and evidence | Append per-device records. |

An increment states, in order: (1) **Goal & Exit Criteria** — observable user outcomes, not "code compiles"; (2) **Scope & Non-goals** — adjacent features explicitly excluded; (3) **Invariants** — `INV#` links plus structural rules ("Activity ≤ 250 lines, no timers", "persisted config carries `schemaVersion` + `engineRevision`"); (4) **TDD Traceability Table** — every contract `CT-*` → ≥1 `TEST-ID` + layer (`JVM` / `Headless` / `Device USB`); (5) **2–4 vertical Slices** — `INTENT`, `PRODUCTION PRODUCER`, `REAL CALLER / EDGE`, typed `CONTRACTS`, `STEPS`.

**Domain contract.** The contracts are the domain language. When a term conflicts with `notes/invariants-and-contracts.md`, call it out ("contract says X, this code implies Y — which is it?"); sharpen fuzzy terms to one canonical word. Write an ADR only when all three hold: hard to reverse, surprising without context, result of a real trade-off. Every test cites its `CT-*` / `INV*` / `TEST-*` id — no id is a dump candidate; a contract with no test is a backlog gap.

## 3. Rule table (rule → enforcer → killed mistake)

A rule with no enforcer is prose. Prose rots. Every row was paid for by a real mistake; each enforcer must be able to fail on that mistake again. When the operator corrects you twice, fix the class at the highest level that works — eliminate with architecture, then types, then a lint whose error names the fix, then a test; docs last. Drop a row once its mistake can no longer happen.

| # | Rule | Enforcer | Killed mistake |
|---|---|---|---|
| R1 | Every test cites `CT-*`/`INV*`/`TEST-*` in KDoc | land-time id audit | orphan tests, contract drift |
| R2 | Assert behavior, not memory of implementation (vocabulary §4) | oracle ranking + sensitivity proof | vacuous dead-key pins (E384) |
| R3 | Stateful UI actions need named, contract-specific preconditions | bounded state-await review | READY-wait misses Busy contracts |
| R4 | Isolate or it does not land: restore in `finally`, seams declared (`@VisibleForTesting` + contract comment) | residue review before land | sentinel runId bricked the orchestrator (E383) |
| R5 | Ghosts die with their feature: grep `app/src/main` before land | same-commit deletion rule | 4 ghost selectors rode a corpse (STEP-I05-1.3) |
| R6 | Prove sensitivity before trusting a test: break producer → RED → restore | `mutate.py` kill + failure witness | green-but-blind tests |
| R7 | Never weaken a gate to go green | ledger decision + meta-pins move in the same commit | gate erosion |
| R8 | Classify the OUTCOME before the bucket | taxonomy §7 | "missing XML = product bug" fallacy |
| R9 | Walking skeleton: spikes are JVM-only, promoted to a CT test or deleted at slice close | slice-close checklist | spike tests riding the gate |
| R10 | Test harnesses are code: pure core behind interfaces with its OWN JVM tests + thin adapter | harness unit tests | oracle outgrew the subject (E461–E468) |
| R11 | Transient feedback is observable STATE (events, counters, transitions), never screen-sampled | policy JVM pins | one-shot notice sampling |
| R12 | SSOT producer: one producer per contract *value*; renderers are free, values are not | cross-language parity checks + literal grep at review | two writers, coalescer defect (E463) |
| R13 | Encode lessons in structure; prose only for irreducible judgment | this table + enforcer backlog (§10) | prose rot |
| R14 | Never hand-edit expected test sets | JVM summarizer discovers `@Test` from source; instrumentation manifest gate | incomplete-run-made-green |
| R16 | Truncated capture ⇒ "absence undetermined", never "absent" / PASS | capture `completed/truncated/timedOut/error` metadata (until shipped: treat missing metadata as inconclusive) | false ABSENT/PASS on 64 KiB truncation |
| R17 | Intentional stop ≠ crash: set the flag before recovery may act | explicit stop flag | recovery loops on deliberate stop |
| R18 | One degraded run is noise; two runs failing the SAME assertion with healthy logs is signal | forensics ladder §7 | false regression calls |
| R19 | PowerShell: quote `--project-prop=…` in single quotes; `throw`, never `exit`, in interactive blocks | user-side command prep | arg splitting; dead terminal |
| R20 | >~10 untracked dedup candidates → STOP and diagnose the index | `git show origin/… \| diff` identity proof | 47 tracked files deleted on a lying index check |
| R21 | Never `--hard`, never force-push; single session branch only | `restore.sh` + `refs/arena/rescue/` refs | lost work |
| R22 | Suites sharing fixtures/ports/emulator sessions run back to back, never parallel; no push while a required *push* run is in flight | `gh run list` check | fixture poisoning; `cancel-in-progress` kills. The group is split by event name, so a push no longer cancels a manual acceptance run |
| R23 | A release build never claims device acceptance, and its `versionCode` must exceed every published release | `assert_release_version_code.sh` in the release workflow; separate same-SHA acceptance gate | false release confidence; an APK Android refuses to upgrade to |
| R24 | Every confirmed bug becomes a *named* minimal reproduction at the lowest layer that can see it, landed with the fix | regression corpus (JVM test or ordered scenario/seed) | the same bug returning (amnesia) |

## 4. Judgment calls (the prose that earns its place)

These need a brain; no script can check them. Keep them short, name the failure mode, and review for them adversarially.

**Assert vocabulary.** *Allowed*: `R.string` references (one copy source); re-observe ("vote survived restart"); product SSOT re-read; real effects (SOCKS greeting, port closed, fixture got the request); accessibility semantics; contract negatives; poll-await with deadline; `isDisplayed()` only when visibility *is* the contract. *Forbidden*: hardcoded copy literals; legacy/dead storage keys; orchestrator/sentinel internals outside a documented seam; geometry (coverage %, coordinates, scroll offsets); `findViewById != null` as a value; exact JSON/argv when behavior proves the same thing; fixed sleeps; pins on test counts/names inside the suite. Storage reads go through exported key constants (e.g. `SessionStateStore.KEY_*`) so a rename breaks compilation, not the run.

**Oracle ranking.** Pick the strongest oracle that can see the contract; justify a weaker pick in KDoc: **real effect > product SSOT re-observe > semantic UI text > log line > existence.** Unranked choice degrades toward the convenient oracle.

**UI Journey Gate** — every Espresso/Compose test carries this in KDoc, with the contract id:

```
UI boundary: the UI-specific behavior this test proves
Actions: the shortest user path needed to reach it
Oracle: the observable result the user gets
Seeded/bypassed edges: producer/caller paths not exercised, or NONE
```

Justify the layer (no user-visible interaction/semantics/lifecycle/system boundary in the contract ⇒ test lower). One primary task, shortest path; every extra action maps to a planned clause or moves down a layer. Helper calls may seed input only through a documented seam, named in `Seeded/bypassed edges`. Select by accessible semantics (`withText(R.string…)`, `withContentDescription(R.string…)`), never coordinates/index/structure; never fake a `contentDescription` as a test ID — it is an accessibility promise; a stable ID/`testTag` is last resort, documented. Navigate (`scrollTo()`), don't assert geometry. Assert the user outcome, not control existence. Dialog contracts scope to the dialog root and assert the confirmation outcome.

```kotlin
onView(withText(R.string.clear_diagnostics)).perform(scrollTo(), click())
onView(withText(R.string.confirm_clear)).inRoot(isDialog()).perform(click())
onView(withText(R.string.diagnostics_empty_state)).check(matches(isDisplayed()))
```

**Complex behavior is designed testable first.** If you cannot name the JVM test that proves the behavior, the policy (timing, queuing, one-shot, ownership) is not separated from the platform — design the seam first. A platform-bound instrument is built as a product: interfaces for clock/surfaces, pure core whose race windows are themselves test cases, thin adapter, one integration smoke. Prefer framework sync (IdlingResource, orchestrator, Robolectric shadows) over hand-rolled sampling.

## 5. Placement (testing pyramid as a decision procedure)

Put each risk at the cheapest layer that can see it.

| Layer | Share | Lives here |
|---|---|---|
| **1 — JVM** (`:app:testDebugUnitTest`) | ~75% | Parsers, stores, state machines, orchestration, classifiers. Fast (~2 min), deterministic. |
| **1.5 — Robolectric** | triggers only | Real Android classes on JVM (service lifecycle, PendingIntent). |
| **2 — Headless** (`:app:connectedDebugAndroidTest`) | ~20% | JNI `.so` load, `:engine` start/stop, SOCKS5/HEV/TUN, `VpnService` lifecycle — tested **directly**, no Espresso clicking. Launch smokes: ≤1–2. |
| **3 — Real device USB** | ~5%, 100% of real-world truth | Real networks, background survival, VPN consent, third-party flows. |

- **Policy before device.** Timing, queuing, coalescing, ownership, admission → headless Kotlin class with JVM pins; the device test is a thin smoke that the policy survives the platform. A device test needing sampling threads/time windows/multi-surface witnesses is in the wrong layer — extract it.
- **Robolectric doctrine:** *Robolectric proves logic; device proves platform.* Real effects (sockets, TUN, engine processes) never move to Robolectric. Install only on a trigger (UI-heavy render regression without device, >5–8 glue tests otherwise bound for the device, screenshot testing, no headless seams yet); 3–4 glue smokes do not pay the framework tax.
- **Layer 3 hygiene:** tracer-bullet `adb install -r` once a slice compiles and passes Layer 1; bounded `logcat` + run summary committed under `run-logs/` with `[skip ci]`.

## 6. Shape the code (engineering contract)

Act as a senior engineer accountable for this code in production. Ground every task in roadmap, active increment, invariants, ledger, and current source first.

1. Contracts/invariants/DoD are authoritative; maintain dependency order.
2. Simplest mechanism that fully satisfies target behavior and main edge cases.
3. UI is thin: Activity renders and forwards. Orchestration, timers, state machines → headless Kotlin, JVM-testable.
4. Carry runId/generation through every async hop; serialize transitions at the owner; reject stale callbacks. Never let `READY`/`STARTING` overwrite a newer `STOPPING`/terminal state.
5. Handle every storage, dispatch, native-cleanup, callback, recovery result explicitly. Logging is not error handling; never report `READY`/`STOPPED` after failed persistence or cleanup.
6. No speculative abstraction; no CI scripts papering over flaky tests. Interfaces/modules only where they enforce a dependency boundary or isolate a real effect. Fix the root cause or move the test down a layer.
7. SSOT producer (R12): texts → `strings.xml`; IPC extras/op names → one Kotlin const object; schemas → the validating script; exit codes → their defining script; timeouts → their defining const. Review checkpoint: grep for fresh literals (Cyrillic strings, magic numbers, copied ids) outside the producer layer. Fixture data is not a contract claim; docs restate contracts and are pinned by the same parity checks or left unnumbered.
8. Structural rules belong in invariants and gate tests where mechanically checkable (R13).

**Design from target behavior.** Ask: (1) what must happen with the UI gone — app closed, screen off, process killed, reboot, airplane mode? (2) who owns the truth? If the answer is "MainActivity" for anything that outlives the screen, stop and redesign.

| Component | Job | Rule |
|---|---|---|
| Activity | Render + forward | No timers, no logic, ≤250 lines. Dies after every action. |
| Service (foreground) | Sustained work the system must not kill | Owns orchestration; persistent notification; no UI logic. |
| BroadcastReceiver | External/system intents | Pure forwarder; validate sender/`sourcePid`; strip extras. |
| Notification + PendingIntent | Buttons outside the process | Route to the *same* owner as the UI. |

Unidirectional entry-point unification is non-negotiable for background-first apps: UI click, shade/tile, boot, consent-restore → one app-scoped owner with a single-flight command queue. Only the owner mutates; Activity death is harmless.

**Mechanism from behavior:** survive UI death → Service/app-scoped owner, **not Activity, not ViewModel**; survive process death → persist truth (`Store` + `schemaVersion`), re-read on start; external event → `PendingIntent` → receiver → owner; deferrable/batch (telemetry, lab runs) → `WorkManager`/bounded worker under the same single-flight discipline, never parallel workers on shared state; sustained traffic (VPN) → foreground service — the only sanctioned way to stay alive; native/crash-prone → separate process (`:engine`) so a crash never kills the app or VPN, restart only at a live TUN boundary.

**Guardrails:** one-way dependency (`UI → owner → pure Kotlin → executors`; a class needing `Activity`/`Context` past the entry seam is in the wrong layer); state as data (sealed `Loading/Up/Down/Error` rendered exhaustively, no scattered booleans); observation not polling (`StateFlow` + `repeatOnLifecycle`; timers in the owner with runId-guarded callbacks); structured concurrency (one owner per scope; cancelled generation rejected by runId); constructor injection over statics (singletons only as documented SSOT, still injected); listeners forward, never decide (`if (state)` in a listener belongs in the owner); recreate from (store, owner state) alone — hidden UI state is a design bug; test-only helpers stay in test source sets (no `dumpsys` parser in `main` — B5: it pollutes production and, if the real bug was capture truncation, parser tests protect against nothing).

## 7. Runner & CI procedures

Documented entrypoints are the operating model; underscore-prefixed helpers are implementation. Never touch the user's Gradle wrapper, VS Code tasks, or PowerShell/USB workflow.

- `scripts/restore.sh` — fetch + non-branch recovery ref; refuses unpushed commits; stashed edits are a recovery copy, not tested content. `--env-only` rebuilds tools without Git.
- `scripts/test_local.sh` — local gate in four steps: python `unittest`, `mypy`, pinned JVM subset, closure gate; only default mode prints `LOCAL GATE OK`, and that verdict covers the subset only. `--jvm-class` prints a diagnostic verdict; `--closure-gate` proves every name a test imports from the product still exists — instant, no compilation.
- `scripts/git_actions_ci.sh` — hosted CI for committed `HEAD`; refuses tracked edits; waits for the matching `android-ci` run; fails if gate-relevant changes produce no full run.
- `scripts/gradle.sh` — Gradle entrypoint adopting the restored toolchain; never weaken the pinned version or checksum to work around network failures.
- `scripts/await_device_evidence.sh` — evidence watcher; exit code is the verdict.
- `scripts/triage_ci_run.py` — `VERDICT: ENV-DEGRADED | PRODUCT | INCONCLUSIVE` for a failing run.
- `scripts/mutate.py` — mutation engine (below). `scripts/gate_add.py` — read-only selector validator.

**Landing without `--hard` (normative).** A sandbox checkout may sit behind `origin/<branch>` on purpose, so committing the whole worktree can delete thousands of lines. Build the commit from a temporary index on the *current* remote base — `GIT_INDEX_FILE=… git read-tree <base>` → `update-index` an explicit path list → `write-tree` → `commit-tree -p <base>` → `git push origin <commit>:refs/heads/<branch>` — and never move the local branch ref. Before pushing, materialise the committed tree (`git archive <commit> | tar -x -C /tmp/x`) and run the gate there: the worktree can be correct while the commit is wrong (E508).

**The log publisher commits by itself.** Any `gradle.sh` / `test_local.sh` run may push `test logs: … [skip ci]` onto the branch. Re-read the remote base immediately before building a tree, or you will silently revert those log files.

**Outcome taxonomy (owned here).** Separate three facts — *expected* (manifest), *launched* (runner journal), *reported* (JUnit XML) — then classify: not launched (confirmed harness incompleteness) / launched, no report (incomplete; cause unresolved) / report present (PASS/FAIL/SKIP/ERROR) / report ≠ manifest profile (gate-completeness error). The attempt journal records `run_started → selector_started → selector_finished → run_finished` write-ahead, so a runner timeout reads "launched, no report", never "not launched". The Android summarizer derives its expected set from `.github/android-acceptance-manifest.json` (R14).

**Red-gate triage (normative).** A red run is not yet a product diagnosis, in order: (1) compare manifest-expected vs runner-attempted vs collected XML; (2) check the failing oracle completed a valid, non-truncated observation; (3) only then classify product / test-contract / harness / environment. Missing XML alone proves none of those. Incomplete/mismatched runs stay red; an uncollected result is *unresolved* unless evidence proves the selector was not launched. A plausible explanation without evidence is a hypothesis, not a root cause. Buckets: product bug → fix product; contract drift → contract and test change together (three sources of truth = bug); pin-rot → dump/rewrite.

**Evidence forensics ladder** (hosted device/emulator failures, before blaming code): (1) annotations — exact assertion and test ID; (2) durable per-test bundles on the branch — per-test logcat is the richest source; (3) the app's own decision logs in that logcat — correct decision + failing await ⇒ observation/environment, wrong decision ⇒ code; (4) platform-degradation signatures — selector *moves* between identical runs, crashed system services, adb timeouts, "busy state" warnings, fixture timeouts before product code runs; (5) historical comparison — did this selector pass at a known SHA with nothing relevant changed? Only then: product assertion → trace to contract. One degraded run is noise (R18).

**Environment vs product first.** For any failing hosted run run `triage_ci_run.py <run-id>` FIRST. Exit 0 ⇒ re-qualify the environment, do not chase product code. `INCONCLUSIVE` is first-class — gather per-test bundle + product decision logs. Retries are machine-side policy (≤2 re-qualification attempts, counted); never "retry until green". Keep triage signatures mechanism-level; instance-specific patterns rot.

**Mutation testing.** `python3 scripts/mutate.py --cmd` + `--expect-failure-regex` + `--mut 'path/File.kt|||old|||new'`. Green baseline first; a kill requires nonzero exit **and** the expected failure witness — compile/setup errors and timeouts are not sensitivity evidence. Layered defenses: a surviving mutation against one guard, with a second guard covering the behavior, is a design fact — prove kill power with a compound mutation disabling both, record both results. If killed without cleanup: `--restore-pending`, inspect `git diff`, rerun. Concurrent runs refused; 600s default timeout.

**Selector registration.** The JVM gate runs `:app:testDebugUnitTest` with **no `--tests` filters**; `summarize_jvm_test_results.py` discovers `@Test` methods from source and fails on missing/unexpected/duplicate/failed/skipped. Add tests to normal source files — never a manual selector list or hand-edited `EXPECTED` set. Instrumentation is an exact manifest gate: add each selector to the manifest + profile, map to its contract/test ID, update manifest host tests in the same change (R14). After any test change: `test_local.sh` → `git_actions_ci.sh`.

**JVM diagnostic scope.** The harness bootstraps in seconds from hosts a sandbox usually allows — Kotlin from npm, JDK from pypi, stubs checked in under `scripts/local_jvm/stubs/`. `--jvm-class` is targeted diagnostic: it compiles only the closure of the test classes you name, so name every affected class explicitly — a class you omit is never compiled at all. `--closure-gate` instantly proves that every name a test imports from the product still exists. `mutate.py` proves a test's effectiveness before you trust it. The runner honours JUnit4 `@Before`/`@After` (since E508). Diagnostic pure/JVM classes only. A closure compile failure is not a product failure — stub-mirror rule: add the missing member to the stub mirroring the real API's shape, never weaken product or test. Android-framework or real-OkHttp classes are CI-only, and so are `:app:assembleDebug` / `lintDebug` / `testDebugUnitTest` wherever Gradle and the Android SDK cannot be downloaded — verify the limit once, then stop trying. Test method names must be javap-friendly: backticked names with spaces are invisible to reflective runners; camelCase for focus-mode tests.

**Process metrics.** Time-to-verdict per layer and hosted-device false-alarm rate (plus mutation kill-rate and auto-triage share where cheap). Every metric maps to a decision rule — false-alarm >50% ⇒ prioritize environment qualification; growing verdict time ⇒ revisit lanes. A metric without a decision rule is theater; drop it.

## 8. Capture completeness

A shell capture can be truncated (64 KiB) without the caller learning it. Until capture reports `completed` / `truncated` / `timedOut` / `error` metadata (R16), treat content as **inconclusive for absence**: truncated/uncollected ⇒ "absence undetermined" (never "absent", never PASS); completed + record not found ⇒ absent; record found ⇒ present. "Blind channel" only with independent proof (another channel sees the expected record; this one does not). A truncated capture is never a success.

## 9. Device evidence protocol + report & git

**Handshake (agent ⇄ user phone).** Physical truth is produced by the USER and consumed by ANY agent through one protocol; no agent executes code on the user's machine. Provenance beats trust: evidence that does not prove the requested commit is stale, not "close enough". (1) Give exactly one PowerShell line (`.\.github\scripts\run_acceptance.ps1 -RunId <id> -ExpectSha <FULL_SHA>`) and start `./scripts/await_device_evidence.sh <RUN_ID> --expect-sha <FULL_SHA>`; (2) the user's script pins the adb serial, refuses mismatched HEAD unless `-Force`, builds from source (APK sha256 recorded), runs the suite, commits `run-logs/<RUN_ID>/acceptance-result.json` as `test logs: <RUN_ID> [skip ci]`; (3) the watcher exit code IS the verdict — `0` PASS / `1` FAIL / `2` STALE / `3` TIMEOUT / `4` SCHEMA-ERROR / `5` INCONCLUSIVE. STALE/TIMEOUT/SCHEMA ⇒ gate stays OPEN, repeat the request; never reinterpret a code as a softer verdict. If the user cannot push: they paste `acceptance-result.json` into chat; validate with `scripts/validate_device_evidence.py <file> --expect-sha … --run-id …`.

**Report the evidence, not the outcome.** Four lines, every handoff: (1) what changed (files + commit SHA); (2) exact PASS/FAIL per layer (JVM / Instrumentation / Device); (3) gates still open (never claim device/carrier/third-app truths from JVM or emulator); (4) the exact next copy/paste command.

**Git.** Single session branch — commit and push only there; never switch/rename/force-push (R21). Sync before editing: if the user pushed `[skip ci]` log commits, fetch and integrate first. Push rejected because harness logs moved ahead → the guarded fast-path, which verifies every remote-ahead commit is a `[skip ci]` log commit touching only `run-logs/`. `.zip` archives stay out of the repo root (R20 governs recovery dedup). If a next step needs a CI artifact, hand the user the Actions-run URL — blob storage is outside sandbox egress.

## 10. Reflect (session → structure)

After each landed increment, mine the session the way `reflect` prescribes: corrections the user gave, commands and quirks you had to discover, checks that were skipped. Keep a finding only if it will hold in six months and would change what a future agent does; drop one-offs (SHAs, versions, counts). Route each finding:

1. A lint, script, or gate could enforce it → **enforcer backlog**, not prose (R13).
2. A recurring mistake class, already twice → highest-level fix (architecture → types → lint → test), then a **rule-table row** with its killed mistake.
3. Irreducible judgment → one short paragraph in §4 with the failure mode named.

Never add prose beside an existing check that already enforces the rule — that is a repeat. Drop a rule-table row once its mistake cannot happen.

## 11. Instance wiring (swap per project)

The only project-specific part. A new project on the same methodology + CI pipeline replaces these values; nothing else changes.

- **App module / entry:** `:app`; `app/src/main`, `app/src/test`, `app/src/androidTest`.
- **Platform baseline:** `minSdk = 29` (Android 10+), `compileSdk = targetSdk = 35`; `abiFilters` builds `arm64-v8a` **and** `x86_64` into every APK, CI/emulator runs `x86_64`.
- **Planning docs root:** `worklogs/android-dpi-tg-bypass/` (roadmap, increments, notes, ledger, `e2e/`).
- **Acceptance manifest:** `.github/android-acceptance-manifest.json` (profile `full` is the gating one and holds every selector; a manifest may declare extra non-gating diagnostic profiles drawn from it). **Never hard-code a selector count here** — it goes stale; read the manifest.
- **CI entrypoints:** `scripts/restore.sh`, `test_local.sh`, `git_actions_ci.sh`, `gradle.sh`, `await_device_evidence.sh`, `triage_ci_run.py`, `mutate.py`, `gate_add.py`; summarizers `summarize_android_test_results.py`, `summarize_jvm_test_results.py`; journal `android_attempt_journal.py`; manifest CLI `android_test_manifest.py`.
- **User-side (PowerShell, untouched by agent):** `run_usb_dogfood.ps1`, `run_acceptance.ps1`. R19 applies when preparing their commands; `-CleanInstall` wipes app data — read the script's help first.
- **Device:** Nothing Phone (3a); tracer-bullet install after each slice passes Layer 1.
- **Companion skills:** `android-adversarial-review` (standalone review), `github-actions-runners` (CI mechanics).
