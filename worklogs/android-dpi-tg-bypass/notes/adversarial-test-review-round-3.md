# Adversarial review of test code — round 3 (SLICE-I06-5.3/5.4)

Status: source review complete; mode = review+fix limited to tests/pins/plans/docs (product untouched — standing constraint). Reviewed revision: `bd1812f` on `arena/1a6b86a9-test`; review unit = `06e0123..bd1812f` (STEP-I06-5.3 `c2683ca` + map `089d6de` + STEP-I06-5.4 `bd1812f`), plus surrounding plan/invariants and production call paths per `android-adversarial-review` SKILL §2.3/§3.1. Gates run AFTER this review per owner order.

## Five review categories and acceptance criteria

1. **Contract and drift** — every deleted/changed test expectation vs current producer/consumer; plan rows vs real twin methods; manifest/selector counts vs pins.
2. **Oracle strength / false results** — could a realistic wrong implementation pass? Includes the new `TestLayerHygieneTest` allowlist oracle and every re-pointed pin.
3. **Isolation, cleanup, and order dependence** — cleanup-rule hooks for the surviving smokes; orphaned helpers after cuts.
4. **Determinism and environment sensitivity** — walk-up path resolution, user.dir, compile risk of the witness surgery without a local Java toolchain.
5. **Harness and evidence integrity** — selector inventory 7, summarizer/runner contracts, plan-row task formats, mutation kill-power, gate weakening.

## Reduction audit (SKILL §3.1 — each deleted unit vs its semantic guarantee)

5.3 removed 13 JVM-duplicate device tests (DpiConfig×3, DpiData×3, DpiDiagnostics×2, DpiTelemetry×2, DpiPreset×3); 5.4 removed 9 device methods + witness machinery. One-by-one verdicts (semantic, not name-shape):

| Deleted unit (5.4) | Claimed twin (as landed in `bd1812f`) | Semantic verdict |
|---|---|---|
| DpiProxy#startProxyWithImportedPresetAndCompleteRealSocksRequest (TEST-I02-1.5/CI.2) | PresetStoreTest#roundTripsValidVersionedPresetWithMatchingRevision | **HONEST** — preset round-trip + revision match on JVM; the Socks-through-preset path is carried by the kept smoke `startProxyAndCompleteRealSocksRequest` (asserts `DpiPresetFixtures.REVISION` in engine status + exact fixture response). |
| DpiNative#immediateRestartAfterStopWaitsForOneShotProcessExit (1.27) | EngineStopTransitionTest#retriesStopWhenReadinessWinsTheInitialCompareAndSet | **WRONG TARGET (name-similarity trap)** — deleted test asserts restart-after-stop reaches readiness and reattaches a fresh process instance; that is the `staleReadyCannotSupersedeStopOrTerminalButFreshRunCanBecomeReady` fresh-run half. The one-shot process-exit wait is device-only residual (documented). → R3-01 |
| DpiNative#invalidNativeArgumentsNeverReportAccepted (1.17) | EngineStopTransitionTest#readinessTimeoutRemainsFailureButOnlyAsTerminalOutcome | **WRONG TARGET** — deleted test is about malformed-input REJECTION ("never accepted", native parser), not timeout outcomes. Honest home = ByedpiCliImporterTest rejects family (`rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds`). → R3-01 |
| DpiNative#statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation (1.19) | EngineStopTransitionTest#delayedStoppingCannotOverwriteTerminalEngineState | **WRONG TARGET** — deleted test is about querying the PERSISTED terminal outcome after recreation ("not infer from an empty process list"). Honest home = LifecycleOutcomeStoreTest#deadOwnerNeverReplaysRuntimeReadyAndCorruptionNeverDefaultsToStopped. → R3-01 |
| DpiNative#repeatedStopAfterTerminalGetsFreshAcknowledgement (1.20) | EngineStopTransitionTest#stopAgainstAlreadyStoppingStateDoesNotAttemptAnotherTransition | **WRONG TARGET** — that twin is stop-WHILE-stopping (ALREADY_STOPPING, 0 CAS). Deleted test is stop-AFTER-terminal re-ack + no listener recreation. Honest home = VpnLifecycleTransitionTest#everyStopGetsAResultWhileTerminalRepeatsNeverRepeatNativeCleanup (name carries both halves). → R3-01 |
| DpiNative#readyCallbackCannotOverwriteNewerStopState (1.21) | EngineStopTransitionTest#staleReadyCannotSupersedeStopOrTerminalButFreshRunCanBecomeReady | **HONEST** — body drives RESULT_STOPPING then stale RESULT_READY on the same run id (bounded ids); exact stale-READY contract. |
| DpiVpn#repeatedStopAfterTerminalGetsFreshAcknowledgement (1.22) | VpnLifecycleTransitionTest#repeatedStopWhileStoppingOnlyWaitsForExistingTerminalCallback | **WRONG TARGET** — stop-while-stopping ≠ stop-after-terminal. Deleted body pins retained terminal (RESULT_FAILED + same runId + retained failure detail) re-acknowledged by repeats. Honest home = `everyStopGetsAResultWhileTerminalRepeatsNeverRepeatNativeCleanup` (shared with 1.20) + retained-detail half in LifecycleOutcomeStoreTest#codecRoundTripsEveryPhaseAndPreservesBoundedFailureDetail. → R3-01 |
| TgRelay#rejectsMalformedConfigJsonWithoutFgsCrash | TgConfigAndLinkTest malformed-config clause | **HONEST with traced residual** — `TgRelayConfigCodec.decode` catches `JSONObject` failures → `Rejected` (`TgRelayConfig.kt:209-213`), JVM twin asserts `decode("{broken")` is not Accepted (`TgConfigAndLinkTest.kt:88`), and the service parses only via the codec (`TgRelayService.kt:73`). Residual: FGS-boundary exception-safety is source-traced, not device-proven anymore (accepted reduction). |
| witness machinery + transient asserts (DpiVpn :421-443/:461-491) | "coverage = TEST-I06-2.13-A timeline pin + SharedShadeCoalescerTest" | **HONEST** — both homes exist: `increment-06:229` TEST-I06-2.13-A → `EngineOrchestratorTest#admissionMatrixAdmitsSupersessionAfterVerifiedReadyAndKeepsBusyForInFlightCompetitors`; `app/src/test/kotlin/io/github/firstagentdev/byezapret/SharedShadeCoalescerTest.kt` pins feedback renders reaching the shared notification through the quiet-window coalescer. |

5.3 rows sampled (TEST-I02-1.2/1.3→ByedpiCliImporterTest, 1.4/1.6→PresetStoreTest, 1.23→LifecycleOutcomeStoreTest, 3.1→DomainSetStoreTest, 3.2→DiagnosticsUiReducerTest): targets exist, clause families match, class-level targeting is the settled 5.3 format.

**Examined-and-rejected deletion candidates (kept units):** the eight smokes carry device-only guarantees (real FGS start/stop, isolated validator process + JNI parse, engine process lifecycle + port ownership, HEV JNI load + stats, test-UID route without VPN, TUN probe + system revoke cascade, real SOCKS/HTTP fixture path, loopback relay restart on the same port). Helpers kept: `awaitSharedNotification` (base-state notification asserts at DpiVpnAcceptanceTest:222/:241/:333), `collectVisibleText` (used by it — restored in `#I06-5-4-2`), `nextActionPendingIntent`/`awaitNextActionPendingIntent`/`describeNextActionState` (Next-action rebind asserts), `newReceiver`, `HttpFixture`/`Socks5Client`, `DpiPresetFixtures`, `AcceptanceServiceCleanup`, `VpnTrafficProbeActivity`. Safe reserve exhausted: no further deletion candidate carries only JVM-duplicate semantics.

## Findings tracker

| ID | Category | Severity | Location | Finding / evidence | Status |
|---|---|---|---|---|---|
| R3-01 | Contract and drift | Medium | `increment-02-dpi-contour-foundation.md` rows TEST-I02-1.17/1.19/1.20/1.22/1.27 (commands added in `bd1812f`); Amendment paragraph; `ledger.md` E478 twin list | Five of the eight rows moved to JVM twins name existing but semantically WRONG methods (evidence table above): 1.17→readinessTimeout… (should be ByedpiCliImporterTest#rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds), 1.19→delayedStopping… (should be LifecycleOutcomeStoreTest#deadOwnerNeverReplaysRuntimeReadyAndCorruptionNeverDefaultsToStopped), 1.20→stopAgainstAlreadyStopping… and 1.22→repeatedStopWhileStopping… (both should be VpnLifecycleTransitionTest#everyStopGetsAResultWhileTerminalRepeatsNeverRepeatNativeCleanup), 1.27→retriesStop… (should be EngineStopTransitionTest#staleReadyCannotSupersedeStopOrTerminalButFreshRunCanBecomeReady). Amendment also omits 1.20 from its id list. Plan claims false clause homes; a future refactor could delete the real carrier unnoticed. | Confirmed plan/contract drift; fix in this round |
| R3-02 | Oracle strength | Medium | `app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/TestLayerHygieneTest.kt:50,56` | Discovery regex `@Test\s+(?:fun|void)\s+(\w+)\s*\(` does not match `@Test public void foo()` or `@Test(args) fun foo()` (regex probe: NOT MATCHED → invisible to allowlist). A test in those shapes escapes `discovered == allowlist` entirely; there is no total `@Test`-annotation count guard. The "exactly eight smokes" contract is weaker than claimed. | Confirmed false-pass oracle gap; fix + mutation witness in this round |
| R3-03 | Contract and drift (docs) | Low | `worklogs/android-dpi-tg-bypass/e2e/dpi-engine-compatibility.md:22-28` | Q25 gate runbook instructs running `DpiNativeLifecycleAcceptanceTest` selectors including the deleted `invalidNativeArgumentsNeverReportAccepted`, and its mutation kill-target line depends on that test ("the invalid-numeric assertion must fail"). A runner following the runbook fails on a missing selector. Pre-existing staleness surfaced by the 5.4 deletion. | Confirmed doc drift; fix in this round |
| R3-04 | Contract and drift (plan) | Low | `increment-02-dpi-contour-foundation.md:149` (row TEST-I02-1.9) | Row targets `ByedpiCliImporterTest.rejectsIpSetUnknownOptionsAndShellSyntax`, a method renamed to `rejectsShellSyntaxInvalidValuesAndHostlistForms` — ledger E360 fixed the pin tuple but never this row. Stale since v0.6; found while auditing row targets. | Confirmed plan drift (pre-existing); fix in this round |
| R3-05 | Harness and evidence integrity | Informational | `worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py` (plan-row checks) | No pin resolves `testDebugUnitTest --tests 'Class.method'` targets against the `app/src/test` source inventory — exactly why R3-04 survived since E360 and why R3-01-class mis-targets cannot be caught mechanically. | Hardening; add target-resolution pin in this round |
| R3-06 | Isolation/cleanup | Informational | `DpiNativeLifecycleAcceptanceTest.kt` (`awaitExplicitStopResult`, def-only), `DpiVpnAcceptanceTest.kt` (`awaitVpnStopResult`, def-only) | Orphaned private helpers after the 5.4 cuts (0 call sites). Compile warnings at most, but they are dead code that obscures the smoke surface. (`awaitPortClosed` in DpiVpn is the body of the used `awaitSocks5Stopped` wrapper — not an orphan.) | Hardening; removed in this round |

## Suspicion lifecycle (S1–S8)

| S | Suspicion | End state | Evidence |
|---|---|---|---|
| S1 | Malformed-JSON twin claim false (service may crash on garbage) | **Rejected** | `TgRelayConfigCodec.decode` try/catch → `Rejected` (`TgRelayConfig.kt:209-213`); JVM twin asserts `decode("{broken")` not Accepted (`TgConfigAndLinkTest.kt:88`); service parses only via codec (`TgRelayService.kt:73`). |
| S2 | Witness-coverage homes (TEST-I06-2.13-A, SharedShadeCoalescerTest) are phantom | **Rejected** (reviewer error: truncated grep) | Both exist — `increment-06:229` → `EngineOrchestratorTest#admissionMatrixAdmitsSupersessionAfterVerifiedReadyAndKeepsBusyForInFlightCompetitors`; `app/src/test/kotlin/io/github/firstagentdev/byezapret/SharedShadeCoalescerTest.kt`. |
| S3 | Plan §8 same-commit harness updates (run scripts / `test_vpn_acceptance_mutations`) not honored | **Rejected** | `scripts/run_i02_hev_acceptance.sh`/`run_android_acceptance.sh` contain no test-class selectors (manifest-driven); `test_vpn_acceptance_mutations.py:71` pins the KEPT `startHevVpn…` body only; discover 226/226 green. |
| S4 | A deleted-selector row lingers in increment-02 (e.g. TgRelay malformed) | **Rejected** | Exactly 7 `connectedDebugAndroidTest` rows = the 7 kept selectors, one row each; TgRelay test was never a manifest selector (no row needed). |
| S5 | Dangling references after witness surgery (compile risk) | **Deferred to GA** (source audit clean) | Zero references to `captureProjectionWitness`/`ProjectionWitness`/`screenWatcher`/`staleWitness`/`handoffWitness` in kept code; `collectVisibleText` restored and used (`awaitSharedNotification`); flow vars (`originalNextAction` :252, `restartedNextAction` :341, `pressedAction`) coherent. Compile proof = GA `assembleDebugAndroidTest` in the post-review gate run. |
| S6 | Class-level `--tests 'X.Y.Class'` rows are broken targets | **Rejected** (probe artifact) | All five bare-class targets exist (`class ByedpiCliImporterTest` etc.); the earlier probe mis-split dotted targets at the last dot. |
| S7 | 5.3 twin rows carry wrong homes | **Rejected** | Sampled six rows: targets exist and match clause families; class-level targeting is the settled format for composite clauses. |
| S8 | `TgConfigAndLinkTest#roundTripsVersionedJson…` oracle `assertFalse(decode("{broken") is Accepted)` is weak (passes on a third state) | **Rejected as defect / recorded hardening note** | Sealed `TgConfigValidation` has exactly `Accepted`/`Rejected`; no third state exists. Not fixed (would lock nothing new). |

## Changes made (fix summary — details in ledger E479)

- R3-01 → `increment-02…md` (5 rows re-pointed + Amendment corrected with 1.20 and exact twin names) + dated correction appended to E478.
- R3-02 → `TestLayerHygieneTest.kt`: discovery regex broadened (`@Test(args)`, `public/private` modifiers) + total-`@Test`-count guard; mutation witness: hidden-shape `@Test public void` injection killed by the count guard.
- R3-03 → `e2e/dpi-engine-compatibility.md` Q25 section re-pointed to surviving selectors and JVM homes.
- R3-04 → `increment-02…md:149` row target renamed to `rejectsShellSyntaxInvalidValuesAndHostlistForms`.
- R3-05 → `test_plan_consistency.py`: new pin `test_plan_jvm_row_targets_resolve_to_discovered_source_tests` resolving every `testDebugUnitTest --tests '…'` target against `discover_source_test_methods(ROOT/app/src/test)`; RED witnessed exactly on `ByedpiCliImporterTest.rejectsIpSetUnknownOptionsAndShellSyntax`, GREEN after the rename; mutation witness: re-pointing row 1.9 to `rejectsPhantomRenamedMethod` → killed (`row target method not in app/src/test discovery`), restore green.
- R3-02 mutation witness: injecting hidden-shape `@Test protected fun rogueHiddenShape()` into `DpiProxyAcceptanceTest` → killed by the new count guard (`annotations=9 discovered=8 - a hidden shape escapes discovery`) while the allowlist check alone would have stayed green (discovered 8) — the count guard is the operative kill power for hidden shapes.
- R3-06 → orphan helpers `awaitExplicitStopResult`, `awaitPortClosed` (DpiVpn copy) removed.

## Verification evidence

| Layer | Exact command/run | Result | Evidence and limitations |
|---|---|---|---|
| JVM | `bash scripts/test_local.sh` (full local gate, post-review) | see run log in ledger E479 | Harness self-contained (no JDK in sandbox); includes discover 226/226 + JVM-class diagnostics |
| Android instrumentation | NOT RUN locally | NOT RUN | Sandbox has no Java/SDK/emulator; emulator acceptance remains user-run |
| Physical device | NOT RUN | NOT RUN | Device acceptance deferred by owner decision (not cancelled) |
| Build/lint/release artifact | NOT RUN locally | NOT RUN | `gradlew` stages run in GA after review per owner order |
| CI | GA android-ci on the post-review push | pending at review close | Must verify tested SHA == pushed SHA and every required job conclusion (github-actions-runners skill) |

## Open questions and next action

- No product decision pending. Next action: apply fixes R3-01—R3-06 (already authorized: review+fix on the test layer), then run the full local gate and the GA gates per owner order, then STEP-I06-5.5 mutational audit.
