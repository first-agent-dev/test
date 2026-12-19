# Engine start refusal and early startup failure: ownership and callback architecture

**Date:** 2026-12-17
**Status:** Source-grounded design review and unadopted recommendation; not a user incident diagnosis. This is not production code or an adopted contract. If selected for implementation, add its typed command/lifecycle distinction to the active I06 contract and selector mapping first; no new product policy is implied.
**Scope:** `ACTION_START` rejection before `ByedpiEngineService` has accepted a new run, especially while `EngineOrchestrator` is switching and holds its operation owner. This is separate from whether the native run later returns `RESULT_FAILED`.

## Product inputs understood

The user's strategy candidates and DomainSet are the **experiment inputs**. One run uses the selected strategy/arguments and selected domain group, on one explicitly selected underlay (Wi-Fi **or** LTE). They are not an arbitrary URL list and must not be copied into telemetry. The Lab's `ProbeCatalog` is a different, app-owned set of fixed probe destinations plus their expected final HTTP status/redirect contract; it measures a narrow capability and is not the source of strategies or DomainSets.

The repository's current built-in group metadata points initially at `www.youtube.com`, `www.instagram.com`, `discord.com`, `cloudflare.com`, and `medium.com` for YouTube, Instagram, Discord, Cloudflare, and General. `example.com` is the current built-in control entry; the ADR also lists `www.google.com` as a provisional second control. The plan explicitly says these controls are provisional pending device calibration. These are **not calibrated runtime profiles yet**: there is no `ProbeCatalog`, `HttpsProbeClient`, Lab worker, or calibration collector in `app/src` at this point; the app only stores group metadata. So the current installed app cannot produce the requested calibration results, and no result should be requested from the user yet. The plan's G0/LAB-S0 work must first add a test-only device calibration path. The Lab contract expects a pinned HTTPS host/path/port and a versioned response profile. “Expected response” does not mean “must be HTTP 200”: it is a pre-calibrated allowlist of final status codes or an exact allowed redirect status+destination, plus the required body-completion rule. Redirects are never followed; unknown redirects/status/body shape invalidate the provider/catalog measurement rather than count against a strategy. Custom user domains never become probe destinations in this MVP.

A network change during a run invalidates its captured underlay. The final I06 device gate requires separate Wi-Fi and LTE evidence; a development run on one network is only one network's result. The active ADR already resolves concurrency ownership: one main-thread owner, bounded executors, callbacks returned to the owner, no second mutable gate and no coroutines for this path. This review does not reopen that choice.

## Current call path and failure surface

1. `EngineOrchestrator` prepares and persists a `PREPARED` `DispatchTicket`, then calls `EngineClientPort.start(arguments, ticketJson)`.
2. `AndroidEngineClient` uses one app-scoped `ResultReceiver` bound to the main `Handler`; every reply currently enters `onEngineResult(resultCode, runId, error, queryId, dispatchId, argsDigest)` as if it were a lifecycle observation.
3. `ByedpiEngineService.startEngine` validates the request, reads the durable ticket, attempts `IDLE → STARTING`, allocates/persists a run outcome and only then assigns `currentDispatchId/currentArgsDigest` and the accepted-run callback.
4. Several pre-acceptance paths call `sendResult(RESULT_FAILED, ...)`. `sendResult` fills `runId/dispatchId/argsDigest` from **current process fields**, not the rejected intent. So a refusal can be unidentified or carry the preceding run's identity. The CAS-busy branch is more dangerous for a duplicate of the *same* dispatch: it emits lifecycle `RESULT_FAILED` with that still-live run's identity, which can look like a genuine engine death and trigger rollback. For a different attempted dispatch, the old identity is rejected by the orchestrator and the new operation can remain pending. `RESULT_FAILED` is both request refusal and lifecycle terminal; the messages are not distinguished.
5. Invalid-argument/partial-ticket/ticket-mismatch branches run before the CAS and call `stopSelf(startId)`. If that is still the latest service start ID, it can stop the same service that owns a live engine; `onDestroy()` then requests native stop for STARTING/READY. A rejection must not tear down another accepted run. Conversely, once durable STARTING has been written, `startForegroundCompat`, `runner.execute`, and `readiness.execute` are not locally guarded against a startup exception/rejected submission; those failures must not leave an accepted owner stuck at STARTING. The existing native/readiness terminal path and the durable owner-exit mapping already provide recovery primitives, but the admission/lifecycle distinction is missing.

This is a source-level protocol gap. It does not establish that it caused a field incident.

## Options considered

### A. Reuse lifecycle `RESULT_FAILED` and echo the attempted ticket

Low code volume, but still conflates “this command was not admitted” with “the currently owned engine run terminated.” A duplicate `ACTION_START` for the same dispatch can be interpreted as that accepted run's terminal failure; a different busy request instead echoes the old identity and may strand its requester. **Not recommended.**

### B. Add a request-scoped command rejection alongside existing lifecycle results

Use the existing `ResultReceiver`/main-thread owner, but distinguish message kinds. Before engine ownership is acquired, a refusal is a command reply keyed by the attempted ticket's existing `dispatchId` and `operationId`, with a closed reason enum. It has no lifecycle `runId`, does not change the current owner identity, and is never passed to `terminalIdentityMatches`. A repeat of the *same already-accepted* dispatch is an idempotent `ALREADY_ACCEPTED` reply/snapshot; it must not launch native work twice or fail the current run. A different request while an owner is live gets `START_REJECTED(ENGINE_BUSY)` and must not replace or stop that owner. After the service reserves the run and persists STARTING, the existing STARTING/READY/STOPPED/FAILED stream remains lifecycle truth, always carrying the accepted dispatch identity and run ID. Catch startup failures at the foreground-promotion and executor-submission boundaries: if the service still owns the run, persist and emit a genuine terminal failure for that identity; if Android kills the process first, the existing durable STARTING→owner-exited reconciliation stays fail-closed. **Recommended.**

### C. Ignore early rejection and rely on status-query/timeout/Stop

Fail-closed, but loses the actual rejection reason and can strand a user-visible operation until manual Stop. A generic retry/timer would be unsafe and would violate Q64. **Not recommended as the normal path.**

## Recommendation

Adopt option B: **separate command admission from engine lifecycle** without a new service, event bus, retry queue, persistent rejection store or coroutine framework.

- Validate arguments and the exact PREPARED ticket before changing accepted-run fields.
- Attempt the existing lifecycle CAS. If validation, ticket verification, CAS, or pre-STARTING persistence rejects the request, emit a typed `START_REJECTED` command reply with the attempted dispatch identity and a closed reason (`INVALID_ARGUMENTS`, `TICKET_MISMATCH`, `ENGINE_BUSY`, `OUTCOME_UNAVAILABLE`, `STARTING_NOT_PERSISTED`). Do not emit lifecycle `RESULT_FAILED` for the current run.
- Only after the service has acquired `IDLE → STARTING` and committed the STARTING owner record should it publish that dispatch as current and send lifecycle STARTING. A later native/readiness/terminal failure is then a genuine lifecycle `RESULT_FAILED` for that accepted run.
- Rejection of an incoming command must not overwrite the accepted callback, current run/dispatch IDs, terminal state, or foreground owner. Call `stopSelfResult(startId)` only when the request has not acquired an owner and the service is demonstrably idle/terminal; a busy/rejected command must never invoke teardown of the live owner.
- The main-thread owner accepts a rejection only when its dispatch identity equals the current pending request. It reports the closed refusal reason, retains Q64's operation owner and expected gap until the existing proof/Stop rules settle it, and never fabricates engine-down. For `ENGINE_BUSY` or otherwise ambiguous live state, use the already-planned read-only status snapshot/reconciliation boundary; if it cannot prove the expected run, remain NotReady and offer explicit Stop. No automatic retry.
- The existing app-scoped `ResultReceiver` is sufficient if every message has an explicit kind and correlation identity; no per-button/per-run receiver registry is needed. Do not put raw strategy lines, domains, error text or an untrusted Intent into diagnostics.

## Why this is the YAGNI-safe field design

The service is already isolated in `:engine`, uses an atomic lifecycle state, a durable run-outcome store, one callback transport and an app-scoped main-thread orchestrator. The missing concept is only one typed request refusal, not a new process/service or general command bus. Keeping request rejection separate prevents an old/busy command from masquerading as the live engine's death. A failed proof remains visible and recoverable by explicit Stop, while healthy accepted-run lifecycle events retain their current protocol.

The test matrix should cover: (1) invalid arguments with no owner; (2) invalid/missing/mismatched PREPARED ticket; (3) CAS busy against a real accepted READY/STARTING owner for both the same dispatch and a different attempted dispatch, proving the live owner and callback stay unchanged and a same-dispatch duplicate is not treated as terminal; (4) outcome/STARTING persistence failure before acceptance; (5) foreground-promotion and executor-submission failure after acceptance; (6) matching rejection routed only to its current pending operation; (7) stale rejection after a newer dispatch; and (8) accepted start followed by a genuine terminal failure, which must still enter rollback. The Android boundary should exercise the real `ResultReceiver`/service start path; reducer and identity cases remain JVM TDD.

## Separate Next-button finding

The Q64 backend guard is partial, not a complete user-action fix. The only production `Next` caller found is `VpnModeService.relayShadeAction`, which discards `requestNext()`'s Boolean. Both compact and expanded notification buttons use a constant request code and `FLAG_UPDATE_CURRENT`; rendered run ID is only an extra, so an old token can inherit updated extras. There is no typed Busy outcome or sticky action notice. This is tracked by active I06 CT-I06-2.1 / TEST-I06-2.1-A; the next implementation slice must fix the caller and real PendingIntent boundary, not just the reducer.

## Source map

- `ByedpiEngineService.kt:116-182`: all pre-acceptance `ACTION_START` checks, `IDLE → STARTING`, durable STARTING write, accepted-run field publication, and the point after which lifecycle STARTING is sent.
- `ByedpiEngineService.kt:369-385`: current result Bundle is populated from service fields, explaining why an early rejection can echo a previous run's identity.
- `ByeZapretApplication.kt:133-165`: one app-scoped engine `ResultReceiver` forwards every result to `EngineOrchestrator.onEngineResult`.
- `EngineOrchestrator.kt:371-400, 519-609`: boolean Next admission and lifecycle callback identity gates.
- `EngineOrchestrator.kt:1304-1435`: rollback restart, persisted incumbent restoration, dispatch ticket and accepted-run start.
- `VpnModeService.kt:123-141, 755-775, 849-930`: shared receiver replacement on each command; shade router → Next; one fixed-identity `PendingIntent`; notification rendering.
- `ContourShade.kt:152-195`: compact action and expanded RemoteViews button use the same intent.
- `ShadeActionRouter.kt:29-69`: stale rendered-run check, but no PendingIntent-generation check exists in the token identity.
- Active plan `increment-06-telemetry-lab-and-staged-apply.md:288-305, 407-408` and ADR §5.4 / §13: the single-gate, typed Next, stale-token, callback and catalog-calibration obligations.

This is a repository-source review; no Android platform reference was fetched and no Android/device execution is claimed. This note is a recommendation; the canonical product contract remains active I06 + ADR v1.3. I05 is unchanged.
