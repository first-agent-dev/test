# Python-string-pins → JVM/instrumentation migration (skill android-increment-workflow, rule 6)

Rule: behavior belongs in JVM (or instrumentation for android-only caller edges);
string pins on `.kt`/`test` sources are witnesses, not behavior. Migration order per
pin: (1) find/​add real covering test, (2) remove the pin in the same change, (3)
ledger the contract decision. Never remove a pin without a covering test (gate
weakening).

## Tranche-1 — DONE (E406): `test_i06_runtime_metrics_and_vote_outcomes_reach_their_real_producers`
Removed pins → covering JVM tests (all green in the same change):
| pin | covering test |
|---|---|
| `closedTotals[closed.segmentId] = currentTotals` | TelemetryAttributionCoordinatorTest (takeClosedTotals asserts, F1/F2/F12 blocks) |
| `"mutation" to outcome.kind.name`, CLEARED mapping | DpiFeedbackStoreTest#acceptedUserVoteEvent (SET/CLEARED/REPLACED) |
| `SWITCH_TRANSITION` type + 6 phase pins | EngineOrchestratorTest (phases STARTED→…→COMMITTED + ROLLBACK_STARTED/ROLLED_BACK) |
Kept (no JVM layer yet — instrumentation candidates): VpnModeService HEV caller-edge pins ×3, close-row payload keys loop, recordAcceptedVote guard pins, `record.strategyHash.take(12)` caller pins ×2.

## Tranche-2 — TODO (I02-era mutation-witness tests, same rule)
Candidates (static witnesses of test/source content; each needs a real mutation run
or an instrumentation replacement BEFORE removal):
- `test_unsupported_cli_rejection_and_hostlist_rejection_are_witnessed_by_the_tests` (mutant witness)
- `test_persist_failure_fault_seam_is_witnessed` / `test_lifecycle_persistence_failures_are_witnessed`
- `test_proxy_acceptance_observes_the_exact_local_fixture` / `test_proxy_stop_dispatch...`
- `test_engine_stop_retries_then_fails_closed` / `test_vpn_stop_timeout...`
- `test_vpn_socks_readiness_probe...` / `test_vpn_ui_acceptance...`
- `test_service_owner_cleanup...` / `test_vpn_mutation_gate...` / `test_android_entrypoints_fail_closed...`
- `test_vpn_service_uses_android_active_vpn_foreground_type` → convert to MANIFEST structural check (parse AndroidManifest.xml, not source strings)
Keep (structural by nature): ledger/roadmap/ADR/template/gate-selector pins, gradle wrapper pin, workflow exact-selector pins, runner-adapter E2E (python machinery testing itself), hash pins (i05 frozen), hev native pin, prebuild order.

mypy: gate covers `.github/scripts` (mypy.ini `files`); test modules join as they are rewritten.
