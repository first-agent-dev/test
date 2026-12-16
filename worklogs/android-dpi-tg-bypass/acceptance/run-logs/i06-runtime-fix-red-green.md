# I06 Slice 1 fix batch — RED/GREEN transcript

Execution used `/home/user/tools/i06_build.sh` because the Android SDK is absent. These are intentional pre-fix RED outcomes; each behavior was subsequently restored/implemented and the exact existing CI selector passed. Temporary test methods for shade and Clear were folded into the existing plan-listed selectors before the final run.

## RED, then GREEN

- `ShadeActionRouterTest#voteWithoutVerifiedAttributionIsDroppedEvenWhenRunIdMatches` — RED: expected `Drop`, got `Vote(group=youtube, vote=CONFIRMED)`. The assertion was folded into `ShadeActionRouterTest#freshVoteIsRoutedWithGroupAndKind`, which passed in the final 151-selector run.
- `DpiTelemetryJournalTest#clearWaitsForInFlightWriterAndLeavesDurableJournalEmpty` — RED: `clear must fence the in-flight older snapshot`. It was folded into `DpiTelemetryJournalTest#enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites`, which passed in the final 151-selector run.
- `RxZeroWindowDetectorTest#requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx` — RED: packet-only RX/zero bytes failed to open the window. Final selector passed.
- `TelemetryAttributionCoordinatorTest#neverMixesStartingRunOldLineOrSwitchGapVotes` — RED with a no-op accumulator: expected totals, got zero. Final selector passed, including late-segment rejection.
- `DpiFeedbackStoreTest#togglingSameVoteClearsAndSwitchingReplaces` — RED: expected `CLEARED`, got requested `CONFIRMED`. Final selector passed.
- `EngineOrchestratorTest#switchRunsValidateStopExitPersistStartAndPromotesOnReady` — RED: expected `[STARTED, TARGET_SELECTED, GAP_OPEN, COMMITTED]`, got `[]`. Final selector passed.

## Final GREEN

- Focused changed owner classes: **54/54 tests passed**.
- Exact selectors from `.github/scripts/summarize_jvm_test_results.py`: **151/151 passed**.
- Python acceptance suite: **154 passed, 18 subtests passed**; focused plan consistency: **34 passed, 5 subtests passed**.
- Final `git diff --check` and `git diff --cached --check`: clean.

The restored producer and caller-bypass mutation checks are in the adjacent `i06-runtime-fix-mutations.log`; all 8 were killed. Android/SDK/device/native/hosted-CI gates remain not run or blocked; see the fix follow-up report.
