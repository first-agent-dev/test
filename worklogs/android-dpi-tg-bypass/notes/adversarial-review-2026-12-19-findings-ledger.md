# Adversarial review — findings ledger 2026-12-19 (switch ownership, durability, shade identity)

- **Mode:** `/android-adversarial-review` source audit of `arena/1a6b86a9-test` (base `6f20d98`), consolidated from the 2026-12-17 review notes (switch telemetry, engine start refusal, notification vote PendingIntent) plus the Q64 root-cause trace. `Confirmed` = source-level fact; nothing here diagnoses a device incident without device evidence.
- **Contracts touched:** CT-I05-3.2, CT-I06-1.5/2.1 (INV7), A18 shared-shade witness. Supersessions are recorded in `invariants-and-contracts.md` / `open-questions.md` (Q64 amended).

## Findings

### F-A — [P1 · Confirmed · FIXED] Q64 watch never settled after a successful switch

`promoteSwitch` committed the target (COMMITTED, `switchPromoted=true`) but never settled the switch owner (`switchActive` + `startGate` stayed held; `clearSwitchState` ran only from failure/cancel paths). Every later shade Next returned `Busy(POST_READY_ROLLBACK_WATCH_ACTIVE)` until Stop — the on-device «Следующая стратегия» bug. Old tests pinned the buggy contract.

**Fix (Q64-v2):** the guard window covers the whole transaction (GAP_OPEN→SETTLED); the 12 s guard timer (`VpnModeService.gapTimeoutTask → onSwitchGuardWindowElapsed()`) settles a promoted healthy run (`settleSwitchSuccess`); a fresh Next retires the watch atomically (SETTLED via=advance) and advances; typed Busy stays for non-retire-eligible owners. Amended pins: `switchRunsValidateStopExitPersistStartAndPromotesOnReady`, `switchStopTerminalProceedsThroughExitWaitToTargetStart`, `shadeNextAdmissionKeepsQ64OwnerVisibleAfterTargetReady` (product-contract decision). New witnesses: `q64v2FreshNextAfterPromotedRunRetiresWatchAndAdvancesAgain`, `q64v2GuardWindowElapsedSettlesPromotedSwitchWithoutHiddenRollback`, `q64v2PromotedButUnhealthyWatchStaysBusyUntilRollbackSettles`.

### F-B — [P2 · Confirmed · FIXED] hidden rollback from a stale terminal (subclass of F-A)

A late terminal for a promoted run after an unrelated advance could not be attributed (owner overwritten). Retire-on-advance snapshots the promoted state as the new rollback target transaction-atomically; unmatched terminals stay fenced by run-id/ticket discipline.

### F-C — [P2 · Confirmed · FIXED] terminal receipt left the spent dispatch context in place

After `RESULT_STOPPED/FAILED` the `pendingDispatchTicket`/`pendingRunContext` of the dead run stayed installed, so a bare READY of a *newer* run was rejected as unidentified. Device failure: `readyCallbackCannotOverwriteNewerStopState`. Fix: terminal receipts clear the spent context (including the switch-stop→exit-wait path); witness `terminalReceiptClearsDispatchContextSoNewerBareReadyApplies`.

### F-D — [P2 · Confirmed · FIXED] failure detail did not survive Activity recreation

Device failure: `statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation` — proxy status retained FAILED but `validation_error` was empty after `scenario.recreate()`. Two contributors: (1) the status-query path was purely observational and dropped the stored failure message; (2) view-state restore fires `previewInvalidatingWatcher`, which cleared the rendered error. Fix: terminal status snapshots materialize phase+detail into the sticky render state (still no lifecycle effects, no journal writes — `statusObservationDoesNotAppendJournalEntry` holds), and `onRestoreInstanceState` re-asserts authoritative state. Witness `statusSnapshotMaterializesTerminalFailureDetailWithoutLifecycleEffects`.

### F-E — [P3 · Open] engine-only shared shade has no Next action

FeedbackSection with Next is deposited only by `VpnModeService.depositVpn` — an engine-only run shows a shared shade without «Следующая стратегия». Decide wiring (deposit engine-only shade with Next) or document the scope. Not touched by this increment.

### F-F — [P3 · Open] `stepActionLabel` hardcodes the Next label

Label ignores the step semantics (first step vs advance vs rollback pending). Cosmetic; keep.

### F-G — [P3 · Needs validation] RESULT_FAILED conflates request refusal and lifecycle terminal

`ByedpiEngineService.sendResult` refusal paths carry the *current process* run/dispatch identity, not the rejected intent's; a duplicate dispatch refusal can masquerade as the live run's engine death (rollback trigger). Recommendation on file: typed refusal vs terminal results before touching production. Left unfixed (out of increment scope); re-test first.

## Recon leads (2026-12-19 external recon, folded into the Q67 convergence plan)

- **F-H [P2 · Probable]** `saveDomainSet`/imports re-read persisted `SessionState` bypassing the owner — a staged selection can be silently ignored or a stale confirmed line repersisted. → Fix with owner-side selection routing (Phase C).
- **F-I [P2 · Probable]** shade composition reads state multiple times (`StrategySnapshot` → `uiState` → `shadeNotification`) — feedback rows and the Next `PendingIntent` can theoretically render from different runs. → One `ShadeRenderModel` per composition pass (Phase D).
- **F-J [P3 · Partial]** staged/admitted selection duplicated across parallel fields maintained by hand. → `stagedSessionState`/`pendingStartSessionState` staging adopted 2026-12-19 (E449, commit-on-READY discipline); consolidation into one immutable SelectedConfiguration remains Phase C (LOC reducer).
- **F-K [P3 · Partial]** Next admission checks duplicated between the typed shade path and the Boolean internal path. → Partially fixed 2026-12-19 (E449): `requestNextFromShade` and `selectStrategy` share `requestNextInternal` (one owner); the remaining typed-admit consolidation is Phase C.
- **F-L [P3 · Fixed]** `setPreset` silently no-oped on busy/mismatch. → Fixed 2026-12-19 (E449): `setPreset` is restore-only (guarded, returns Boolean applied); live selection goes through `selectStrategy` with visible typed rejections.
- **F-M [P3 · Fixed]** `StrategySnapshot.capture` aliased caller lists. → Fixed 2026-12-19 (E449): defensive `toList()` at the capture boundary.
- **F-N [P3 · Fixed]** `ContourShadeState` deposits were unguarded read-modify-write. → Fixed 2026-12-19 (E449): `@Synchronized` deposits; volatile snapshot readers unchanged.

## Note on F-A fix shape (2026-12-19)

The interim Q64-v2 bounded-canary fix (guard-timer settle, `SETTLED via=…`, gap spanning the whole transaction) is superseded by the Q67 owner-handoff model (product-owner decision): no timer on the watch; explicit command handoff (`CANCELLED`, `EXPLICIT_SUPERSESSION`); health-gap closes at promote and reopens on rollback. The F-A root cause and its witnesses remain valid; the pin amendments converge to Q67 (see `q67-convergence-plan-2026-12-19.md` §2).


## Second-agent review note triage (2026-12-19, baseline 8a2745a of `arena/eada209d-test`)

Source-level findings (verified against THIS tree, all confirmed here too; fixed in E450):

- **F-O [P2 · Fixed]** `setPreset()` could erase a terminal failure message during restoration (blank warning overwrote the F-D materialized detail). → Fixed: detail preserved when the projection is FAILED and the warning is blank. JVM pin `setPresetBlankWarningPreservesTerminalFailureDetail`.
- **F-P [P2 · Fixed]** Rejected preset restoration (guard) skipped observer refresh — renderers reading their own persisted inputs (VPN-shade) went stale. → Fixed: `notifyListeners()` re-publishes the unchanged projection. JVM pin `rejectedPresetRestorationNotifiesObserversWithoutChangingProjection`.
- **F-Q [P2 · Fixed]** Ordinary status-query terminal results must reconcile a stale READY projection only when no admitted owner/transition renders its own phase. → Fixed: `applyStatusSnapshot` is owner-guarded (F-D lifecycle-read-only semantics kept). JVM pin `statusSnapshotDoesNotPaintOverAdmittedOwner` + existing F-D pin.
- **F-R [P2 · Fixed]** Stop during VALIDATING (Start not yet dispatched) ran the engine-stop cascade as if a run existed. → Fixed: pre-dispatch plain-start phases cancel locally — no engine Stop, no cascade; late validation/exit callbacks dead by generation. Amended pin `staleValidationAfterNewerStopIsRejected` (product-contract decision).
- **F-S [P2 · Fixed, test-side]** Android expectations predating Q67 staging: (a) immediate `session_state_json` population after a stopped row tap (invalid timing — the tap is a stage), (b) data-feedback argv baseline captured before the selected run reached READY (compared against the wrong run), (c) preset waits keyed on engine revision only (a different strategy sharing the pinned revision could latch). → Fixed in `DpiConfigAcceptanceTest` (contract rewrite), `DpiPresetAcceptanceTest` (source-line waits + staged-timing), `DpiDataAcceptanceTest` (READY-time baseline).

Open suspicions (NOT confirmed defects; dispositions):

- **S1 — RESOLVED by decision (E450):** the persist-fault seam `last-good-persist` premise was stale (the stopped-selection tap has no write path under owner routing). Decision: retire the seam and rewrite `rejectMalformedCliLineAndKeepLastGood` to the stopped-stage + malformed-rejection contract (the reviewed branch left this open; both their options weighed — the write path moved to commit-on-READY inside the owner, which Android tests reach through Start, not through the tap).
- **S2 — needs validation:** `composeDomainsAndRejectUnsupportedEntries` missing hostlist preview — clarify expectation done; rerun + inspect selected row/hostlist parse/UI state before classifying.
- **S3 — needs validation:** `readyCallbackCannotOverwriteNewerStopState` READY-after-STOP ordering — inspect injected run ids and callback sequence before deciding assertion vs product.
- **S4 — pairs with F-R:** `occupiedPortAndStartupCancellationDoNotReportRunning` Start→Stop one-turn settle — the F-R local-cancel is the intended product fix; needs device rerun to confirm.
- **S5 — covered by F-D chain (needs device rerun):** failure detail across owner-process teardown rides `persistOutcome` → `toEngineStatus` → `EXTRA_ERROR` → sticky DTO → `applyStatusSnapshot`; verify the scenario truly kills the process.
- **S6 — RV-PI-01 (unchanged):** stale shade RemoteViews row refresh — same lead as RV-PI-01; no patch before Android-edge evidence.
- **S7 — needs validation:** preset row selection UI-path (new strategies become first) — the source-line waits (F-Sc) expose it if it breaks; do not weaken back to revision-only.

## Prior review leads (kept)

- **RV-PI-01 [P2 · Probable]** stale shade feedback `PendingIntent` is position-based while run/group live in extras; a retained RemoteViews action may rebind votes to another group/run. Regression witness authored (A24), not executed on device. Do not patch before Android-edge evidence.
- **Q65/Q66** budgeted rows and request/admission telemetry rows: unchanged, see `open-questions.md`.

## Contract bullets (preserved from 2026-12-17)

1. No point (tap, shade action, resume, notification action) creates a parallel transaction; refusals reach UI/notification.
2. The gate belongs to one owner; stale tokens never release a new transaction.
3. Status queries are read-only snapshots (except cold-start reconciliation); F-D adds render-only materialization of settled outcomes.
4. Engine echo, commit/last-good promotion and recovery/adoption are distinct facts.
5. Persisted attempt rows cannot prove Android delivered an action the app never saw.
