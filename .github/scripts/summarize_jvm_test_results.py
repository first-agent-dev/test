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
    ("dev.firstagent.androidbypass.acceptance.ByedpiConfigurationTest", "appliesTheSameValidatedHostlistToEveryFallbackGroup"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiConfigurationTest", "rejectsCompositionThatExceedsNativeArgumentTransportLimit"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiConfigurationTest", "emptyHostlistPreservesStrategyArgvAndCanonicalEmptyList"),
    ("dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest", "manifestKeepsEngineAliveOnTaskRemoval"),
    ("dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest", "engineServiceOnTaskRemovedDoesNotStopActiveEngine"),
    ("dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest", "upstreamHealthTrackerTriggersLossAfterConsecutiveFailures"),
    ("dev.firstagent.androidbypass.acceptance.EngineVpnSurvivalTest", "upstreamHealthTrackerResetsCounterAfterRecovery"),
    ("dev.firstagent.androidbypass.acceptance.HevVpnConfigTest", "usesFixedVpnAddressesAndExistingLocalByeDpiSocksEndpoint"),
    ("dev.firstagent.androidbypass.acceptance.HevVpnConfigTest", "doesNotAcceptOrReferenceUserControlledCommandsOrFilesystemPaths"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "splitsCoalescedPaddedIntermediatePacketsIntoIndividualFrames"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "buffersFragmentedPacketAcrossReadsUntilComplete"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "splitsAbridgedShortAndExtendedLengthPackets"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "invalidZeroLengthDisablesSplitterAndPassesThroughWithoutDroppingData"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "oversizedHeaderDisablesSplitterInsteadOfBufferingUnboundedly"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "flushReturnsIncompleteTailOnEof"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoMsgSplitterTest", "relaySessionSplitsCoalescedPacketsOverDirectWsIntoSeparateFrames"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoObf2Test", "parsesValidMainDcHandshakeAndStreamsBidirectionally"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoObf2Test", "detectsNegativeMediaDcAndSupportsAllProtocolTags"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoObf2Test", "rejectsWrongSecretCorruptedTagAndWrongLength"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoObf2Test", "rejectsForbiddenSeedPrefixesAndGeneratesSafeSeed56"),
    ("dev.firstagent.androidbypass.acceptance.MtprotoObf2Test", "packetFramerRoundTripsAbridgedIntermediateAndPaddedIntermediate"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "roundTripsValidVersionedPresetWithMatchingRevision"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "rejectsMismatchedEngineRevisionAndFallsBack"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "rejectsUnknownSchemaVersionAndFallsBack"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "rejectsCorruptJsonAndEmptyArgv"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "rejectsLegacyUnversionedPreferencesAndSurfacesWarning"),
    ("dev.firstagent.androidbypass.acceptance.PresetStoreTest", "returnsEmptyWhenNoPresetStored"),
    ("dev.firstagent.androidbypass.acceptance.TgBridgeLoopbackTest", "relaysBidirectionalMtprotoStreamByteExactOverLoopbackAndTearsDownCleanly"),
    ("dev.firstagent.androidbypass.acceptance.TgBridgeLoopbackTest", "rejectsMalformedHandshakeWithoutConnectingUpstream"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "generatesValid32HexSecretAndBuildsDdProxyUri"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "buildsEeProxyUriWhenFakeTlsDomainIsProvided"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "rejectsOutOfRangePortInvalidSecretAndBadDomains"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "roundTripsVersionedJsonAndRejectsSchemaOrHostTampering"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "decodesBase64AndPlainUpstreamDomainsFilteringInvalidEntries"),
    ("dev.firstagent.androidbypass.acceptance.TgConfigAndLinkTest", "decodesUpstreamCfProxyDefaultDomainsWithDdDecoder"),
    ("dev.firstagent.androidbypass.acceptance.TgControllerTest", "replaysLiveStateOnReattachAndRejectsStaleCallbacks"),
    ("dev.firstagent.androidbypass.acceptance.TgControllerTest", "startingOrRunningNeverOverwritesActiveStopping"),
    ("dev.firstagent.androidbypass.acceptance.TgControllerTest", "manifestDeclaresTgRelayServiceAndTgSchemeQueries"),
    ("dev.firstagent.androidbypass.acceptance.TgControllerTest", "vpnModeServiceExcludesBothPlayAndDirectTelegramPackages"),
    ("dev.firstagent.androidbypass.acceptance.TgControllerTest", "syncWithServiceActiveReconcilesDeadBackgroundServiceAndRejectsStaleFailure"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "cfWsFanoutIsCappedAtFiveAttemptsAcrossTwentyDomains"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "clientCancellationStopsFurtherDialsAndReturnsCancelledReason"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "tcpBackoffSkipsSecondDialInsideWindowAndRetriesAfterExpiry"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "directTcpHonoursDcIpOverridesAndUpstreamDcTable"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "validateTelegramDcMaps203To2AndRejectsInvalidIndices"),
    ("dev.firstagent.androidbypass.acceptance.TgDialBudgetTest", "directMediaHostsIncludeBothDash1AndPlainWhileCfMediaHasNoDash1"),
    ("dev.firstagent.androidbypass.acceptance.TgFrontingTest", "frontingSocketFactoryOverridesSniToSprinthost"),
    ("dev.firstagent.androidbypass.acceptance.TgFrontingTest", "telegramHostnameVerifierRejectsNonTelegramHostsAndNullSession"),
    ("dev.firstagent.androidbypass.acceptance.TgFrontingTest", "transportResourcesProvidesFrontingWsClientWithStrictHostnameVerifier"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "hungPostCompletesWithinCallTimeout"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "redirect301OnPostIsNotFollowed"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "html200BodyIsRejectedAndCounted"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "oversizeMisalignedAndNegative4ByteMtprotoRepliesAreRejected"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "http429SurfacesNativeErrorWithoutCoolingWhile520CoolsRoute"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "preflight405IsAcceptedWhilePost405FailsAndHttp11PlainReplyIsAcceptedAndCounted"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "productionH2ClientHasNoCallTimeoutAndHas65sReadWriteTimeouts"),
    ("dev.firstagent.androidbypass.acceptance.TgH2ValidationTest", "slowChunkedStreamOutlives400msReadTimeoutWithoutCallTimeoutButFailsWithCallTimeout"),
    ("dev.firstagent.androidbypass.acceptance.TgLogCensorTest", "redactsRawDdAndEeSecrets"),
    ("dev.firstagent.androidbypass.acceptance.TgLogCensorTest", "redactsUrlAndDeepLinkQueryStrings"),
    ("dev.firstagent.androidbypass.acceptance.TgLogCensorTest", "redactsConfiguredSensitiveDomainsCaseInsensitively"),
    ("dev.firstagent.androidbypass.acceptance.TgLogCensorTest", "redactsBareSecretWhenPrefixedDdSecretWasConfigured"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "vpnTransportEventIsIgnoredEvenWhenValidated"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "unvalidatedNonVpnEventIsIgnored"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "burstWithinDebounceWindowYieldsOneNewGenerationAndOneDebounce"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "eventsBeyondDebounceWindowYieldDistinctGenerations"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "newGenerationResetsSchemePreflightAndDirectWsOnlyWhilePreservingDomainCooldowns"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "sameNetworkHandleCapabilitiesJitterIsIgnoredWhileSwitchTriggersNewGeneration"),
    ("dev.firstagent.androidbypass.acceptance.TgNetworkGenerationTrackerTest", "debouncedSwitchStillRecordsHandleSoLaterJitterIsIgnored"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "h2SuccessDoesNotEraseCfWsCooldownOnSameDomain"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "h2FailureCoolsOnlyH2HealthAndLeavesCfWsBalancerUntouched"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "sharedSchemePreferenceFlipsOnlyOnTlsClassFailure"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "establishedH2ChannelFailureMidTransferReportsErrorWithoutThrowawayCfWsProbe"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors"),
    ("dev.firstagent.androidbypass.acceptance.TgRouteHealthIsolationTest", "wsFailureDescriptionNamesExceptionClassWhenMessageIsNull"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "streamUpstreamFailureReportsUpstreamErrorAndNonNullMessage"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "drainTimeoutPreservesAccumulatedDownstreamBytesInsteadOfZero"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "builtInDefaultCfDomainsAreRedactedWhenUserDomainListIsEmpty"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "tgStatsKeysNeverContainDomainsOrUrls"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "closingFullH2ReplyQueueDeliversEofWithoutStrandingReceive"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "terminationKeepsErrorWhenPumpsRaceAndNeverDowngradesAnErrorCause"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "h2SlotTimeoutReportsLocalCapacityWithoutCoolingRoute"),
    ("dev.firstagent.androidbypass.acceptance.TgSessionOutcomeTest", "abruptClientDisconnectReportsClientGoneInsteadOfLocalErrorOrClientEof"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "domainBalancerRotatesAppliesCooldownAndRecoversAfterExpiry"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "mainDcFallsBackFromDirectWsToCfBalancerThenToDirectTcp"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "mediaDcAttemptsH2ThenDirectWsThenCfWsOnFailure"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "mediaDcPrefersH2MediaOverDirectWsWhenH2Succeeds"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "connectStopsStartingNewRungsWhenMaxConnectBudgetIsExhausted"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "fullFailureFallsBackToTcpOrReturnsCensoredErrorWithoutLeakingSecretsOrDomains"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "h2MediaFailureDoesNotPoisonCfBalancerForCfWsFallback"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "rejectsUnsupportedTelegramDcIndices"),
    ("dev.firstagent.androidbypass.acceptance.TgTransportFallbackTest", "buildsUpstreamCompatibleKwsEndpointUrlsForDirectAndCfProxy"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "warmupAndAcquireReturnsPooledConnectionWithZeroDialElapsedMsAndIncrementsStats"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "expiredPooledConnectionIsDiscardedAndClosed"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "serverClosedPooledConnectionIsDiscardedAndClosed"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "resetForNetworkChangeClosesPooledSocketsAndRejectsStaleInFlightRefill"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "closeClosesAllPooledSocketsAndPreventsFurtherRefills"),
    ("dev.firstagent.androidbypass.acceptance.TgWsPoolTest", "refillFailureAppliesExponentialBackoff"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "canonicalizesIdnAndDeduplicatesWithoutChangingDomainOrder"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "emptyHostlistDoesNotAddNativeOptionsAndOversizedDataRejects"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "parsedDomainsAreImmutableAndCannotBeRebuiltThroughGeneratedCopy"),
    ("dev.firstagent.androidbypass.acceptance.ByedpiHostlistTest", "rejectsUrlIpCidrWildcardAndMalformedLabelsAtomically"),
    ("dev.firstagent.androidbypass.acceptance.DpiTelemetryJournalTest", "coalescesPersistsIntoTheWindowAndFlushesTerminalRowsPromptly"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "chainExpandsSubAttemptsAndCensorsEveryError"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "chainFallsBackToExceptionClassificationForUntypedConnectors"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "chainKeepsPriorAttemptsOfTheWinningConnection"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "chainRecordsElapsedStageAndRouteOfTypedFailure"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "cloudflareWebSocketKeepsFailedTlsDialAndReportsPlainRouteOnSuccess"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "directMediaHostPinningSelectsOnlyPinnedHostAndLabelsRouteAccurately"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "directMediaWebSocketRecordsOneAttemptPerMediaHost"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "failureStagesAreClassifiedConservativelyFromExceptionClasses"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "h2PreflightRecordsAnsweredStageAndSkipsDialWhenEndpointIsCached"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "h2PreflightRecordsTcpStageForBothSchemesWhenNothingListens"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "httpStageTrackerFollowsDnsTcpTlsUpgradeReadyAndKeepsStageOnFailure"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "sessionLogLineCarriesAttemptsAndNeverLeaksDomainsOrSecrets"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "sessionSummaryCarriesAttemptsWhenEveryDialFails"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "sessionSummaryCarriesAttemptsWhenUpstreamConnects"),
    ("dev.firstagent.androidbypass.acceptance.TgAttemptTelemetryTest", "webSocketStageIsUpgradeWhenEdgeAnsweredAndUnknownWithoutEvidence"),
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
    # Diagnostics channel: the sandbox cannot read job logs (blob storage is
    # outside the egress allowlist), so surface every non-PASS case and gate
    # error as a workflow annotation.
    def _one_line(s: str) -> str:
        return s.replace("%", "%25").replace("\r", "").replace("\n", "%0A")[:1500]

    for (classname, method), outcome, detail in outcomes:
        if outcome != "PASS":
            print(f"::error title=JVM test {outcome}::{classname}#{method} {_one_line(detail)}")
    for gate_error in errors:
        print(f"::error title=JVM gate::{_one_line(gate_error)}")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
