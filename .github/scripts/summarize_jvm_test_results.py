#!/usr/bin/env python3
"""Summarize and enforce exact JVM unit-test collection for the Android app."""
from __future__ import annotations

import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

EXPECTED = {
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "firstStopDuringStartupOrReadyRequestsNativeStop"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "repeatedStopWhileStoppingOnlyWaitsForExistingTerminalCallback"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "stoppedOrTerminalLifecycleDoesNotIssueNativeStop"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "callbacksFromInvalidatedVpnRunCannotReviveNewLifecycle"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "delayedStoppingCannotOverwriteTerminalVpnState"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "stopIntentDoesNotHideNativeCleanupFailure"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "everyStopGetsAResultWhileTerminalRepeatsNeverRepeatNativeCleanup"),
    ("dev.firstagent.androidbypass.acceptance.VpnLifecycleTransitionTest", "proxyCascadeNeverStopsEngineBeforeVpnIsTerminal"),
    ("dev.firstagent.androidbypass.acceptance.EngineStopTransitionTest", "retriesStopWhenReadinessWinsTheInitialCompareAndSet"),
    ("dev.firstagent.androidbypass.acceptance.EngineStopTransitionTest", "readinessTimeoutRemainsFailureButOnlyAsTerminalOutcome"),
    ("dev.firstagent.androidbypass.acceptance.EngineStopTransitionTest", "staleReadyCannotSupersedeStopOrTerminalButFreshRunCanBecomeReady"),
    ("dev.firstagent.androidbypass.acceptance.EngineStopTransitionTest", "delayedStoppingCannotOverwriteTerminalEngineState"),
    ("dev.firstagent.androidbypass.acceptance.EngineStopTransitionTest", "stopAgainstAlreadyStoppingStateDoesNotAttemptAnotherTransition"),
    ("dev.firstagent.androidbypass.acceptance.LifecycleOutcomeStoreTest", "codecRoundTripsEveryPhaseAndPreservesBoundedFailureDetail"),
    ("dev.firstagent.androidbypass.acceptance.LifecycleOutcomeStoreTest", "codecRejectsTruncatedCorruptUnknownVersionAndTrailingBytes"),
    ("dev.firstagent.androidbypass.acceptance.LifecycleOutcomeStoreTest", "nextRunIdIsMonotonicAndFailsClosedAtOverflow"),
    ("dev.firstagent.androidbypass.acceptance.LifecycleOutcomeStoreTest", "deadOwnerNeverReplaysRuntimeReadyAndCorruptionNeverDefaultsToStopped"),
    ("dev.firstagent.androidbypass.acceptance.LifecycleOutcomeStoreTest", "codecBoundsFailureTextAndRejectsInconsistentPhaseDetail"),
    ("dev.firstagent.androidbypass.acceptance.ApplicationIdentityTest", "applicationIdMatchesApprovedIdentity"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "parsesCommunityLineToTypedOrderedGroupsAndCanonicalArgv"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "lowersAuditedTypedOperationsInInputOrder"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "rejectsOutOfRangeNonClampableSourceOptions"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "rejectsShellSyntaxInvalidValuesAndHostlistForms"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "skipsUnknownValueOptionPairsAttachedAndDetached"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "skipsNoValueUnknownsWithoutEatingNeighbours"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "recordsSkippedFlagsAndJunkInWarningsChannel"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "groupsQuotedTokensAndJoinsBackslashContinuations"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "skipsJunkAndCommentTokensWhereOptionExpected"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "unionsStrategyHostlistAcrossFormsAndNoticesScope"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "rejectsHostlistPathsMalformedInlineAndBareFlag"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "preservesExactSniPlaceholderAndRequiresValidatedBindingForLowering"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "retainsMd5AsCapabilityRequirementInsteadOfDroppingIt"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "admitsLiteralWhiteSniPoolAsRepeatedFlagsWithNormalization"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiCliImporterTest", "rejectsInvalidWhiteSniLiteralsAtomically"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "trailingDotsAreStrippedInsteadOfRejected"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "hostlistTextFromArgvRestoresInlineHostsForRestartFieldRestore"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "normalizesEntriesLowercaseTrimTrailingDotsDedupeWithSuffixSemantics"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "rejectsIpCidrUrlWildcardAndInvalidEntriesWithTypedReasons"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "suffixCoveredExcludeFailsValidationWithExplanationNeverSilentlyDropped"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "compileUnionsEnabledGroupsMinusExcludesAndKeepsProbeTargetsOutOfHostlist"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "toggleChangesActiveDomainSetHashWhileOrderAndCasingDoNot"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "emptySelectionCompilesToLegalEmptyHostlistForAllTrafficWarning"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "builtInDefaultsPersistAndReloadVersionedJsonWithTypedCorruptRead"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "importDiffClassifiesAddedRemovedInvalidEntries"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "maxCapacitySelectionComposesWithinRaisedNativeCaps"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "composeRejectsOversizeAsTypedErrorAndKeepsLastGood"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "roundTripsLineAndHostlistAndMaterializesDeterministicArgv"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "deriveFromLegacyExtractsStructuredStateFromFlattenedArgv"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "legacyWithoutProvenanceNeverYieldsState"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "materializePrefersStrategyHostlistOverSessionSelection"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "strategyScopeNeverEntersDomainSetStore"),
    ("dev.firstagent.androidbypass.acceptance.StrategyPoolUiTest", "numbersRowsFromOneAndAnchorsSourceLines"),
    ("dev.firstagent.androidbypass.acceptance.StrategyPoolUiTest", "marksExactlyTheActiveRowAndAnchorsItsStatus"),
    ("dev.firstagent.androidbypass.acceptance.StrategyPoolUiTest", "unknownOrAbsentActiveLineLeavesNoHighlightAndBlankStatus"),
    ("dev.firstagent.androidbypass.acceptance.StrategyPoolUiTest", "tapBuildsSessionStateCarryingCurrentHostlistAndBoundsIndex"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "homeOnlyOpensSettingsAndRejectsDirectSectionEntries"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "editorBackReturnsToSettingsAndSettingsBackReturnsHome"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "clipboardStrategyInsertsAtFirstPositionAndRejectsGarbage"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "resetRestoresPinnedStandardList"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "rowTapOpensPopupOutsideDismissesAndChangeDeleteApply"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "autosaveFiresOnValidCheckboxChangeOnly"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "autosaveSkipsDraftWithEmptyGroupList"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "saveRejectsEmptyGroupListSelection"),
    ("dev.firstagent.androidbypass.acceptance.DomainSetStoreTest", "emptyGroupPayloadLoadsAsCorrupt"),
    ("dev.firstagent.androidbypass.acceptance.UserStrategyListStoreTest", "userListRoundtripRestoresEntriesInOrder"),
    ("dev.firstagent.androidbypass.acceptance.UserStrategyListStoreTest", "absentOrCorruptPayloadFallsBackToPinnedDefaults"),
    ("dev.firstagent.androidbypass.acceptance.SettingsMergeUiTest", "replaceSelectedRejectsInvalidLineAndKeepsPopupOpen"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "startSequenceValidatesPersistsAndStartsInOrder"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "startWithPreValidatedArgumentsSkipsValidation"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "validationFailureAbortsBeforeStopWithTypedReason"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "staleValidationAfterNewerStopIsRejected"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "staleRunIdAndStatusQueryCallbacksAreRejected"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "startingNeverOverwritesActiveStopCascade"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "stopCascadeStopsVpnBeforeEngineAndClearsMarkers"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "stopCascadeSkipsVpnStopWhenVpnAlreadyDown"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "failurePathsSurfaceVerbatimErrors"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "busyStartIsRejectedNotQueued"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "stickyStateReplaysToNewSubscriber"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "setPresetAndVpnPhaseUpdateRenderState"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "coldStartAdoptsRunningEngineFromQueryStatus"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "coldStartReportsDeadProcessAsNotRunning"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "coldStartWithPendingCascadeMarkersResumesCascade"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "nextRequestedWithoutLadderIsIgnored"),
    ("dev.firstagent.androidbypass.acceptance.AppContainerTest", "installRejectedOutsideMainProcessWithoutInvokingFactory"),
    ("dev.firstagent.androidbypass.acceptance.SessionStateStoreTest", "corruptSchemaAndUntrustedLinesNeverYieldWorkingState"),
    ("dev.firstagent.androidbypass.acceptance.AppContainerTest", "factoryInvokedLazilyOnFirstAccessOnly"),
    ("dev.firstagent.androidbypass.acceptance.AppContainerTest", "resetClearsInstalledFactoryAndInstance"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "poolIndexMatchesExactLineAndNullForCustom"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "nextTargetStepsForwardWrapsAndCustomUsesPersistedCursor"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "cursorAdvanceWrapsWithinPool"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "whiteSniConflictRejectsScopeBlockedHostsOnly"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "guardWindowListenerGapNeverStopsVpn"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "staleEpochProbeIsDiscardedAndFreshProbesCountAfterClose"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "outsideWindowTwoRealMissesStopVpn"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "closeExpectedGapIgnoresForeignOpIdAndLeavesMonitorConsistent"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "voteRoundTripsAcrossStoreInstancesThroughPersistence"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "togglingSameVoteClearsAndSwitchingReplaces"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "recordBindsSessionRunIdStrategyIdentityAndProfileFields"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "strategyHashIsDeterministicSha256HexOfLine"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "corruptPersistenceYieldsEmptyStore"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "notificationContentCapsRowsAtSixWithOverflowMessage"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "votesRemainVisibleWhenStrategyRepeatsUnderNewRunId"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "strategyAnchorShowsCatalogNumberAndLeavesCustomBare"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "feedbackRowsExposeSelectedSidesForVoteState"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "engineRendersOwnLineOnlyWithoutMainRenderer"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "engineIdlesWhileMainRendererOwnsNotification"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "mergedLinesDropNullsAndKeepContourOrder"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "lastContourStopCancelsSharedNotification"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "survivingContourStopDetachesInsteadOfRemoving"),
    ("dev.firstagent.androidbypass.acceptance.ContourShadePolicyTest", "feedbackSectionRidesIntoMergedContent"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "switchRunsValidateStopExitPersistStartAndPromotesOnReady"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "switchValidationRejectSkipsToNextCandidateWithNotice"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "switchAdmissionRejectsWhenNotReadyBusyOrCascadePending"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "failedAfterReadyDuringActiveSwitchRollsBackToLastGoodImmediately"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "stoppedAfterReadyDuringActiveSwitchAlsoRollsBack"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "switchStopTerminalProceedsThroughExitWaitToTargetStart"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "guardWindowEdgesFollowSwitchLifecycleAndCancel"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "switchWithNoUsableCandidateAbortsBackToReadyWithNotice"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "staleSwitchValidationAfterCancelIsRejectedWithoutEngineStop"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "rollbackFailureEndsEngineDownWithVisibleErrorAndClearsSwitch"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "stickyStateCarriesActiveRunIdForSessionBinding"),
    ("dev.firstagent.androidbypass.acceptance.ShadeActionRouterTest", "freshNextStrategyIsAdmitted"),
    ("dev.firstagent.androidbypass.acceptance.ShadeActionRouterTest", "staleRenderedRunIdIsDroppedForStepAndVote"),
    ("dev.firstagent.androidbypass.acceptance.ShadeActionRouterTest", "voteWithoutActiveRunIsDropped"),
    ("dev.firstagent.androidbypass.acceptance.ShadeActionRouterTest", "freshVoteIsRoutedWithGroupAndKind"),
    ("dev.firstagent.androidbypass.acceptance.ShadeActionRouterTest", "malformedVoteAndUnknownActionAreDropped"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "nextPoolStepMovesForwardFromActiveLine"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "poolStepWrapsPastLastEntry"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "excludedCandidatesAreSkippedNotReturned"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "whiteSniConflictCandidateIsSkippedAtStepTime"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "exhaustedPoolYieldsNull"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "entriesProviderIsReadLiveOnEachStep"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "emptyEntriesProviderYieldsNullTarget"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "captureRoundTripsRunInputsAndRunId"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "activeNumberComesFromCatalogByLineNotSeed"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "activeNumberAndEntryIdAreNullWithoutLine"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "rowsRenderFromCatalogNotSeed"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "entryIdResolvesFromCatalogForVoteProvenance"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "beginRollbackPublishesPreviousStrategyImmediatelyNotAtCompletion"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "strategyIdComesFromProvidedCatalogEntryNotPinnedPool"),
    ("dev.firstagent.androidbypass.acceptance.DpiFeedbackStoreTest", "strategyIdFallsBackToCustomWithoutCatalogEntry"),
    ("dev.firstagent.androidbypass.acceptance.StrategySnapshotTest", "composePresetComesFromCurrentSessionNotCache"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "poolShipsEightToTwelveAuditedPresetsThatAllImportCleanly"),
    ("dev.firstagent.androidbypass.acceptance.DpiStrategyLadderTest", "networkTypeClassifiesTransportListsDeterministically"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "customActiveStrategyStepsToLastReadyPosition"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "customLineStepResumesAtLastReadyLineAfterReorder"),
    ("dev.firstagent.androidbypass.acceptance.PoolLadderPortTest", "deletedLastReadyLineFallsBackToPoolStart"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "readyAppendsJournalEntryWithPromotedLine"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "failedAppendsEntryWithAttemptedLineBeforeRollback"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "journalWriteFailureSurfacesNotice"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "journalAppendsAndDerivesLastReadyCatalogLine"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "derivationMatchesCurrentProfileOnly"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "derivationSkipsFailedResultsAndLinesOutsideCatalog"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "journalEvictsOldestBeyondBound"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "corruptPayloadFailsClosedAndAppendRecovers"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "identityResolvedFromCatalogAtWriteWithCustomFallback"),
    ("dev.firstagent.androidbypass.acceptance.RunJournalTest", "writeFailureReturnsFalseAndKeepsEntries"),
    ("dev.firstagent.androidbypass.acceptance.EngineOrchestratorTest", "statusObservationDoesNotAppendJournalEntry"),
    ("dev.firstagent.androidbypass.acceptance.NetworkSessionTrackerTest", "publishesCallbackOrderedBasicEpochAndClosesSegmentsOnNetworkChange"),
    ("dev.firstagent.androidbypass.acceptance.HevTunnelAttributionTest", "rejectsStaleGapCallbacksAcrossTunnelAndProcessGenerations"),
    ("dev.firstagent.androidbypass.acceptance.HevTelemetryDeltaTest", "rebasesEachAtomicCounterAcrossFiniResetAndEngineOnlySwitch"),
    ("dev.firstagent.androidbypass.acceptance.EngineRunContextTest", "preservesImmutableAttributionAcrossSessionAndHostlistTransitions"),
    ("dev.firstagent.androidbypass.acceptance.TelemetryAttributionCoordinatorTest", "neverMixesStartingRunOldLineOrSwitchGapVotes"),
    ("dev.firstagent.androidbypass.acceptance.RxZeroWindowDetectorTest", "requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx"),
    ("dev.firstagent.androidbypass.acceptance.DpiTelemetryJournalTest", "enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites"),
    ("dev.firstagent.androidbypass.acceptance.DiagnosticReportExporterTest", "projectsOnlyAllowlistedAliasesWithinClipboardAndFileBudgets"),
    ("dev.firstagent.androidbypass.acceptance.DiagnosticsUiReducerTest", "rendersFreshStaleIncompleteMemoryOnlyAndEngineLayerEvidenceHonestly"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "correlatesTypedAttemptsWithoutFeedbackOrRuntimeControl"),
}


def main() -> int:
    report_root = Path(sys.argv[1] if len(sys.argv) > 1 else "app/build/test-results/testDebugUnitTest")
    xml_files = sorted(report_root.rglob("TEST-*.xml")) if report_root.exists() else []
    outcomes: list[tuple[tuple[str, str], str, str]] = []
    errors: list[str] = []

    for xml_file in xml_files:
        try:
            root = ET.parse(xml_file).getroot()
        except (ET.ParseError, OSError) as exc:
            errors.append(f"Could not parse `{xml_file}`: {exc}")
            continue
        for case in root.findall(".//testcase"):
            key = (case.attrib.get("classname", ""), case.attrib.get("name", ""))
            failure = case.find("failure")
            error = case.find("error")
            skipped_case = case.find("skipped")
            if failure is not None:
                outcome, detail = "FAIL", failure.attrib.get("message", "") or (failure.text or "").strip()
            elif error is not None:
                outcome, detail = "ERROR", error.attrib.get("message", "") or (error.text or "").strip()
            elif skipped_case is not None:
                outcome, detail = "SKIPPED", skipped_case.attrib.get("message", "")
            else:
                outcome, detail = "PASS", ""
            outcomes.append((key, outcome, detail))

    actual = {key for key, _, _ in outcomes}
    passed = sum(outcome == "PASS" for _, outcome, _ in outcomes)
    failed = sum(outcome == "FAIL" for _, outcome, _ in outcomes)
    errored = sum(outcome == "ERROR" for _, outcome, _ in outcomes)
    skipped = sum(outcome == "SKIPPED" for _, outcome, _ in outcomes)
    summary = [
        "### JVM unit-test results",
        f"Collected {len(outcomes)} tests: {passed} passed, {failed} failed, {errored} errors, {skipped} skipped.",
    ]
    for (classname, method), outcome, detail in outcomes:
        summary.append(f"- **{outcome}** `{classname}#{method}`")
        if detail:
            summary.append(f"  - {detail.splitlines()[0]}")

    if not xml_files:
        errors.append(f"No JVM test XML reports found under `{report_root}`.")
    if len(outcomes) != len(EXPECTED) or actual != EXPECTED:
        errors.append(
            "Exact selector collection mismatch; "
            f"missing={sorted(EXPECTED - actual)}, unexpected={sorted(actual - EXPECTED)}."
        )
    if len(actual) != len(outcomes):
        errors.append("Duplicate JVM test cases were reported.")
    if failed:
        errors.append(f"{failed} JVM unit test(s) failed.")
    if errored:
        errors.append(f"{errored} JVM unit test(s) errored.")
    if skipped:
        errors.append(f"{skipped} JVM unit test(s) were skipped.")
    summary.extend(f"\n**CI gate:** {error}" for error in errors)
    text = "\n".join(summary) + "\n"
    print(text, end="")
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as output:
            output.write(text)
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
