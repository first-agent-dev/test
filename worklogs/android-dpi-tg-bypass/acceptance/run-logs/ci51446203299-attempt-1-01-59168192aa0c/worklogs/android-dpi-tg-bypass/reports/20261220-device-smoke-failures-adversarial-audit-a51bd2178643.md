# Adversarial audit — device smoke failures, run device-20261220T202305Z @ `a51bd2178643`

Scope: the two FAIL items of the E484 post-fix device run (fresh AVD i02-api37, `-Suite full`):
`DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest` and
`DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke`.
Method: full chronology reconstruction from the run bundle (JUnit XML + logcat-dump + engine/validator
lifecycle logs) against the product state machine (`EngineOrchestrator`, `EngineStopTransition`,
`SessionStateStore`, `StrategyPool`) and the acceptance harness. Test-layer/plan/doc fixes applied
(E485); product code untouched per standing constraint — product findings are documented below with
proposed patches and regression tests (awaiting the user's word, cf. the R4-01/R4-02 precedent).

## Proven chronology (device time, one instrumentation process)

| t | event |
|---|---|
| 00:23:20.175 | app process starts; first-run seed `loadLastGoodConfiguration → onPoolRowTap(0)` = **pool-01 `-f-1 -Qr -r1+s -d8+s` (fake + TLSREC + disorder)** (fresh data — AGP uninstalls both APKs at the end of every `connectedDebugAndroidTest`, uid 10234→10264 across sessions proves it) |
| 00:23:31.3–34.7 | `startProxyAndCompleteRealSocksRequest`: engine run=3, **12 native arguments** (pool-01 materialized), greeting OK, SOCKS handshake + CONNECT OK, fixture `accept()`ed; fake machinery delivers "GET /"+junk without a line terminator, the clean delivery is orphaned >2s → `SocketTimeoutException` at `HttpFixture.readLine` → "HTTP fixture failed while reading the request" (same signature as E375's fixture log) |
| 00:23:34.27 | failed test's afterTest cleanup stops the engine **raw** (`ByedpiEngineClient.stop` with the cleanup's own ResultReceiver) — the app-scoped `AndroidEngineClient` receiver never sees the terminal → product orchestrator stays **stale `opState=READY`, `stableAttribution=run-3 VERIFIED`** (status snapshots are read-only per F-D and deliberately do not settle lifecycle state) |
| 00:23:38.889 | `startHevVpn…` taps pool-02 row → `selectStrategy` sees READY+VERIFIED → admits a **switch transaction** (`requestNextInternal`) |
| 00:23:39.00–39.17 | `advanceSwitch`: isolated `ByedpiValidatorService` validates pool-02 argv (26 args, status=0) |
| 00:23:39.18–39.37 | `onSwitchValidationResult` → `engineClient.stop()`; the dead engine spawns a fresh process that logs **"Stop command received in state IDLE"** and self-kills |
| 00:23:39.4–45.6 | the identity-less stop terminal (`runId=0`, no dispatch echo) is **rejected** by `onEngineResult` (guard `switchActive && !terminalIdentityMatches`, and `shouldApplyEngineCallback`: `callbackRunId 0 < activeRunId 3`) → the switch never reaches `beginSwitchExitWait`, never rolls back — it dead-ends in `STOPPING` with the `startGate` ("switch" owner) held |
| 00:23:40.30–40.34 | the test's "Запустить прокси" tap → `requestStart` refused (`opState != IDLE/FAILED`) → **"UI start not admitted by orchestrator"** |
| 00:23:45.6 | `awaitSocks5Greeting` 5s window ends → "Proxy must remain independently available before VPN start" |

## Findings (product code — documented, patches proposed, NOT applied)

### R4-05 — stale admission state after out-of-band engine stop or engine crash
`EngineOrchestrator`'s lifecycle projection (`opState`, `stableAttribution`) settles only on
callback-path terminals through the app-scoped `AndroidEngineClient` receiver. Any terminal the
orchestrator does not observe — a raw `ByedpiEngineClient.stop` (harness), an engine crash/LMK kill,
or a process death — leaves `opState=READY + VERIFIED` indefinitely: `applyStatusSnapshot` is
deliberately read-only (F-D) and `reconcileColdStartResult` runs only once per process. In that state
`selectStrategy` admits a **switch against a dead engine**, feeding R4-06.

Proposed patch: in `applyStatusSnapshot`, when no owner is in flight
(`!startGate.busy && !switchActive && !stopCleanupPending && !switchActive`), a settled terminal
snapshot may also settle the lifecycle projection (`setOpState(IDLE/FAILED)` + `clearStableAttribution`)
— the F-D invariant "never paint over in-flight work" is preserved by the guard.

Proposed test: `EngineOrchestratorTest` (JVM, fake engine client) — READY(run) → out-of-band stop →
status snapshot `ENGINE_STOPPED` with no owner in flight → `selectStrategy` must STAGE (no switch) and
`requestStart` must be admitted.

### R4-06 — stop/switch terminal acceptance dead-ends on identity-less terminals (startGate leak)
`onEngineResult` accepts a TERMINAL during a switch only if `terminalIdentityMatches` (requires
`dispatchId == ticket.dispatchId`, `runId > 0`, argsDigest echo) and `shouldApplyEngineCallback`
rejects `callbackRunId < activeRunId`. A stop terminal produced by a fresh/dead engine process
("Stop command received in state IDLE", runId=0, no echo) satisfies neither, although it IS the
answer to this owner's own dispatched stop. The transaction then never settles: no exit-wait, no
rollback, no gate release — **the Start button is refused until the process restarts**. The same
dead-end applies to a plain `requestStop` cascade whose engine-stop lands on an already-dead engine
(marker `KEY_PROXY_STOP_CASCADE_PENDING` leaks with `stopCleanupPending=true`).

Proposed patch: a TERMINAL with **no dispatch echo** (`dispatchId == null`) that arrives while this
owner's own stop is dispatched (`stopEngineDispatched` / `switchStopDispatched`) settles that stop
edge as engine-down: plain cascade → terminal cleanup (gate release, markers clear); switch →
`beginSwitchExitWait` or the F-01 engine-down rollback. `shouldApplyEngineCallback` admits
identity-less terminals answering an owner-dispatched stop.

Proposed test: `EngineOrchestratorTest` — switch in progress → engine process dies → stop-in-IDLE
terminal without echo → assert bounded settle (exit-wait→start or rollback) and that `requestStart`
is admitted afterwards; second case: `requestStop` against a dead engine must clear its persisted
markers.

## Applied test-layer fixes (E485, this commit)

1. `DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest` pins the stream-safe pool-02 row
   through the product's tap flow before Start (E375 mirror; shared constant
   `DpiPresetFixtures.POOL_STREAM_SAFE_LINE`, `DpiVpnAcceptanceTest` aliases it). The smoke's oracle
   is the SOCKS5 traversal; the seed's fake placement has its own ladders.
2. `AcceptanceServiceCleanup.stopProxy` settles the product orchestrator's own stop owner FIRST
   while the SOCKS listener is up (raw stop alone = the R4-05 poison), waits for the persisted
   cascade marker to clear, then keeps the raw terminal + quiet-port proof. When the engine is
   already down the orchestrator is left alone (an identity-less stop terminal would dead-end a
   fresh cascade — R4-06).

Inventory of the 8 smokes unchanged; pins of `test_device_evidence_scripts` preserved; LOCAL GATE OK.
