ô
z
DpiProxyAcceptanceTest'dev.firstagent.androidbypass.acceptance7startProxyWithImportedPresetAndCompleteRealSocksRequest"ó

logcatandroidÝ
ÚD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest-startProxyWithImportedPresetAndCompleteRealSocksRequest.txtÐ
h
DpiProxyAcceptanceTest'dev.firstagent.androidbypass.acceptance%startProxyAndCompleteRealSocksRequest"á

logcatandroidË
ÈD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest-startProxyAndCompleteRealSocksRequest.txtÒ
i
DpiConfigAcceptanceTest'dev.firstagent.androidbypass.acceptance%rejectMalformedCliLineAndKeepLastGood"â

logcatandroidÌ
ÉD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest-rejectMalformedCliLineAndKeepLastGood.txtö
{
DpiPresetAcceptanceTest'dev.firstagent.androidbypass.acceptance7importPresetAndNativeDryValidateWithoutStartingListener"ô

logcatandroidÞ
ÛD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest-importPresetAndNativeDryValidateWithoutStartingListener.txtò
y
DpiPresetAcceptanceTest'dev.firstagent.androidbypass.acceptance5rejectIpSetAndUnknownFlagsWithoutChangingActivePreset"ò

logcatandroidÜ
ÙD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest-rejectIpSetAndUnknownFlagsWithoutChangingActivePreset.txtÿ:
p
DpiPresetAcceptanceTest'dev.firstagent.androidbypass.acceptance,importBoundedCommunityLineAndShowTypedGroupsœ8
–androidx.test.espresso.PerformException: Error performing 'scroll to' on view 'view.getId() is <2130772011/io.github.firstagentdev.byezapret:id/strategy_editor_add_clipboard_button>'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.submitFromEditor(DpiPresetAcceptanceTest.kt:181)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.submit(DpiPresetAcceptanceTest.kt:170)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.importBoundedCommunityLineAndShowTypedGroups(DpiPresetAcceptanceTest.kt:41)
	... 32 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and is descendant of a view matching (is assignable from class <class android.widget.ScrollView> or is assignable from class <class android.widget.HorizontalScrollView> or is assignable from class <class android.widget.ListView> or  or  or ))
Target view: "Button{id=2130772011, res-name=strategy_editor_add_clipboard_button, visibility=VISIBLE, width=0, height=0, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=true, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=0.0, text=Ð”Ð¾Ð±Ð°Ð²Ð¸Ñ‚ÑŒ Ð¸Ð· Ð±ÑƒÑ„ÐµÑ€Ð° Ð¾Ð±Ð¼ÐµÐ½Ð°, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(ViewInteraction.java:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:328)
	at android.os.Handler.handleCallback(Handler.java:1095)
	at android.os.Handler.dispatchMessageImpl(Handler.java:135)
	at android.os.Handler.dispatchMessage(Handler.java:125)
	at android.os.Looper.loopOnce(Looper.java:296)
	at android.os.Looper.loop(Looper.java:397)
	at android.app.ActivityThread.main(ActivityThread.java:9523)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:575)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:939)
java.lang.RuntimeExceptionäjava.lang.RuntimeException: androidx.test.espresso.PerformException: Error performing 'scroll to' on view 'view.getId() is <2130772011/io.github.firstagentdev.byezapret:id/strategy_editor_add_clipboard_button>'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.submitFromEditor(DpiPresetAcceptanceTest.kt:181)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.submit(DpiPresetAcceptanceTest.kt:170)
	at dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest.importBoundedCommunityLineAndShowTypedGroups(DpiPresetAcceptanceTest.kt:41)
	... 32 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and is descendant of a view matching (is assignable from class <class android.widget.ScrollView> or is assignable from class <class android.widget.HorizontalScrollView> or is assignable from class <class android.widget.ListView> or  or  or ))
Target view: "Button{id=2130772011, res-name=strategy_editor_add_clipboard_button, visibility=VISIBLE, width=0, height=0, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=true, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=0.0, text=Ð”Ð¾Ð±Ð°Ð²Ð¸Ñ‚ÑŒ Ð¸Ð· Ð±ÑƒÑ„ÐµÑ€Ð° Ð¾Ð±Ð¼ÐµÐ½Ð°, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(ViewInteraction.java:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:328)
	at android.os.Handler.handleCallback(Handler.java:1095)
	at android.os.Handler.dispatchMessageImpl(Handler.java:135)
	at android.os.Handler.dispatchMessage(Handler.java:125)
	at android.os.Looper.loopOnce(Looper.java:296)
	at android.os.Looper.loop(Looper.java:397)
	at android.app.ActivityThread.main(ActivityThread.java:9523)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:575)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:939)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"é

logcatandroidÓ
ÐD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest-importBoundedCommunityLineAndShowTypedGroups.txtî
w
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance*readyCallbackCannotOverwriteNewerStopState"ð

logcatandroidÚ
×D:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-readyCallbackCannotOverwriteNewerStopState.txtƒ

 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance4occupiedPortAndStartupCancellationDoNotReportRunning"ú

logcatandroidä
áD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-occupiedPortAndStartupCancellationDoNotReportRunning.txt
€
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance3immediateRestartAfterStopWaitsForOneShotProcessExit"ù

logcatandroidã
àD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-immediateRestartAfterStopWaitsForOneShotProcessExit.txt‰
„
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance7engineReportsReadyAfterSocksGreetingAndStopReleasesPort"ý

logcatandroidç
äD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-engineReportsReadyAfterSocksGreetingAndStopReleasesPort.txtì
v
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance)invalidNativeArgumentsNeverReportAccepted"ï

logcatandroidÙ
ÖD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-invalidNativeArgumentsNeverReportAccepted.txtü
~
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance1repeatedStopAfterTerminalGetsFreshAcknowledgement"÷

logcatandroidá
ÞD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-repeatedStopAfterTerminalGetsFreshAcknowledgement.txt¯
—
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptanceJstatusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation"

logcatandroidú
÷D:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation.txtò
y
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance,validateInFreshProcessWithoutBindingListener"ò

logcatandroidÜ
ÙD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-validateInFreshProcessWithoutBindingListener.txtä
r
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance1hevNativeBridgeLoadsPinnedRevisionAndExposesStats"ë

logcatandroidÕ
ÒD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-hevNativeBridgeLoadsPinnedRevisionAndExposesStats.txtà
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpn"é

logcatandroidÓ
ÐD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txtä
r
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance1repeatedStopAfterTerminalGetsFreshAcknowledgement"ë

logcatandroidÕ
ÒD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-repeatedStopAfterTerminalGetsFreshAcknowledgement.txtê
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke"î

logcatandroidØ
ÕD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt‹
…
DpiDataAcceptanceTest'dev.firstagent.androidbypass.acceptanceCmanualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback"þ

logcatandroidè
åD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest-manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback.txtÖ
k
DpiDataAcceptanceTest'dev.firstagent.androidbypass.acceptance)composeDomainsAndRejectUnsupportedEntries"ä

logcatandroidÎ
ËD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest-composeDomainsAndRejectUnsupportedEntries.txtÞ
o
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance(hevCallbacksRejectStaleTunnelAndGapEpoch"è

logcatandroidÒ
ÏD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-hevCallbacksRejectStaleTunnelAndGapEpoch.txt‹
…
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance>boundedJournalRecoversCorruptionAndReportsMemoryOnlyTruthfully"þ

logcatandroidè
åD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-boundedJournalRecoversCorruptionAndReportsMemoryOnlyTruthfully.txtø
ƒ
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance<ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActiveî
¿java.lang.AssertionError: Timed out waiting for service callback
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest$AwaitReceiver.await(DpiTelemetryAcceptanceTest.kt:67)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive(DpiTelemetryAcceptanceTest.kt:110)
java.lang.RuntimeException	java.lang.RuntimeException: java.lang.AssertionError: Timed out waiting for service callback
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest$AwaitReceiver.await(DpiTelemetryAcceptanceTest.kt:67)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive(DpiTelemetryAcceptanceTest.kt:110)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"ü

logcatandroidæ
ãD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive.txtò
y
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance2recreatedShadeAndActivityRejectStaleRunAndGapVotes"ò

logcatandroidÜ
ÙD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-recreatedShadeAndActivityRejectStaleRunAndGapVotes.txtþ

DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance8hevStatsAreLockFreeAndRebaseAfterFiniAndEngineOnlySwitch"ø

logcatandroidâ
ßD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-hevStatsAreLockFreeAndRebaseAfterFiniAndEngineOnlySwitch.txtÀ.
†
DpiDiagnosticsAcceptanceTest'dev.firstagent.androidbypass.acceptance=telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics°+
àandroidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException: Waited for the root of the view hierarchy to have window focus and not request layout for 10 seconds. If you specified a non default root matcher, it may be picking a root that never takes focus. Root:
Root{application-window-token=android.view.ViewRootImpl$W@70041a5, window-token=android.view.ViewRootImpl$W@70041a5, has-window-focus=false, layout-params-type=1, layout-params-string={(0,0)(fillxfill) sim={forwardNavigation} ty=BASE_APPLICATION wanim=0x103030d
  fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SPLIT_TOUCH HARDWARE_ACCELERATED DRAWS_SYSTEM_BAR_BACKGROUNDS
  pfl=NO_MOVE_ANIMATION EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED
  rh=4
  bhv=DEFAULT
  fitSides=
  frameRateBoostOnTouch=true
  dvrrWindowFrameRateHint=true}, decor-view-string=DecorView{id=-1, visibility=VISIBLE, width=320, height=640, has-focus=false, has-focusable=true, has-window-focus=false, is-clickable=false, is-enabled=true, is-focused=false, is-focusable=false, is-layout-requested=false, is-selected=false, layout-params={(0,0)(fillxfill) sim={forwardNavigation} ty=BASE_APPLICATION wanim=0x103030d
  fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SPLIT_TOUCH HARDWARE_ACCELERATED DRAWS_SYSTEM_BAR_BACKGROUNDS
  pfl=NO_MOVE_ANIMATION EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED
  rh=4
  bhv=DEFAULT
  fitSides=
  frameRateBoostOnTouch=true
  dvrrWindowFrameRateHint=true}, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=0.0, child-count=1}}
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiDiagnosticsAcceptanceTest.telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics(DpiDiagnosticsAcceptanceTest.kt:43)
java.lang.RuntimeException®java.lang.RuntimeException: androidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException: Waited for the root of the view hierarchy to have window focus and not request layout for 10 seconds. If you specified a non default root matcher, it may be picking a root that never takes focus. Root:
Root{application-window-token=android.view.ViewRootImpl$W@70041a5, window-token=android.view.ViewRootImpl$W@70041a5, has-window-focus=false, layout-params-type=1, layout-params-string={(0,0)(fillxfill) sim={forwardNavigation} ty=BASE_APPLICATION wanim=0x103030d
  fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SPLIT_TOUCH HARDWARE_ACCELERATED DRAWS_SYSTEM_BAR_BACKGROUNDS
  pfl=NO_MOVE_ANIMATION EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED
  rh=4
  bhv=DEFAULT
  fitSides=
  frameRateBoostOnTouch=true
  dvrrWindowFrameRateHint=true}, decor-view-string=DecorView{id=-1, visibility=VISIBLE, width=320, height=640, has-focus=false, has-focusable=true, has-window-focus=false, is-clickable=false, is-enabled=true, is-focused=false, is-focusable=false, is-layout-requested=false, is-selected=false, layout-params={(0,0)(fillxfill) sim={forwardNavigation} ty=BASE_APPLICATION wanim=0x103030d
  fl=LAYOUT_IN_SCREEN LAYOUT_INSET_DECOR SPLIT_TOUCH HARDWARE_ACCELERATED DRAWS_SYSTEM_BAR_BACKGROUNDS
  pfl=NO_MOVE_ANIMATION EDGE_TO_EDGE_ENFORCED FIT_INSETS_CONTROLLED
  rh=4
  bhv=DEFAULT
  fitSides=
  frameRateBoostOnTouch=true
  dvrrWindowFrameRateHint=true}, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=0.0, child-count=1}}
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiDiagnosticsAcceptanceTest.telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics(DpiDiagnosticsAcceptanceTest.kt:43)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"ÿ

logcatandroidé
æD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDiagnosticsAcceptanceTest-telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics.txt*ƒ

device-infoandroidi
gD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb