Ÿ
Å
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance4occupiedPortAndStartupCancellationDoNotReportRunning≤
·androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest.occupiedPortAndStartupCancellationDoNotReportRunning(DpiNativeLifecycleAcceptanceTest.kt:132)
java.lang.RuntimeExceptionØjava.lang.RuntimeException: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest.occupiedPortAndStartupCancellationDoNotReportRunning(DpiNativeLifecycleAcceptanceTest.kt:132)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"õ

logcatandroidÖ
ÇC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-occupiedPortAndStartupCancellationDoNotReportRunning.txtÂ
Ñ
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance7engineReportsReadyAfterSocksGreetingAndStopReleasesPort∏
‰androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest.engineReportsReadyAfterSocksGreetingAndStopReleasesPort(DpiNativeLifecycleAcceptanceTest.kt:103)
java.lang.RuntimeException≤java.lang.RuntimeException: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest.engineReportsReadyAfterSocksGreetingAndStopReleasesPort(DpiNativeLifecycleAcceptanceTest.kt:103)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"û

logcatandroidà
ÖC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-engineReportsReadyAfterSocksGreetingAndStopReleasesPort.txtì
y
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance,validateInFreshProcessWithoutBindingListener"ì

logcatandroid˝
˙C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-validateInFreshProcessWithoutBindingListener.txtﬁ
h
DpiProxyAcceptanceTest'dev.firstagent.androidbypass.acceptance%startProxyAndCompleteRealSocksRequestÍ
Ωandroidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest(DpiProxyAcceptanceTest.kt:64)
java.lang.RuntimeExceptionãjava.lang.RuntimeException: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest(DpiProxyAcceptanceTest.kt:64)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"Ç

logcatandroidÏ
ÈC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest-startProxyAndCompleteRealSocksRequest.txtÖ
r
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance1hevNativeBridgeLoadsPinnedRevisionAndExposesStats"å

logcatandroidˆ
ÛC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-hevNativeBridgeLoadsPinnedRevisionAndExposesStats.txtå
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpnà
Ãjava.lang.AssertionError: Fixture connection must not fail; phase=socket-connect error=ConnectException:failed to connect to /10.0.2.2 (port 18080) from /10.0.2.16 (port 32820) after 5000ms: isConnected failed: ECONNREFUSED (Connection refused) target=10.0.2.2:18080 testUid=10263 targetUid=10262 vpnBefore=false vpnAfter=false foregroundBefore=true foregroundAfter=true durationMs=2081 expected:<null> but was:<ConnectException:failed to connect to /10.0.2.2 (port 18080) from /10.0.2.16 (port 32820) after 5000ms: isConnected failed: ECONNREFUSED (Connection refused)>
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.failNotEquals(Assert.java:835)
	at org.junit.Assert.assertEquals(Assert.java:120)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:911)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:115)
java.lang.RuntimeExceptionöjava.lang.RuntimeException: java.lang.AssertionError: Fixture connection must not fail; phase=socket-connect error=ConnectException:failed to connect to /10.0.2.2 (port 18080) from /10.0.2.16 (port 32820) after 5000ms: isConnected failed: ECONNREFUSED (Connection refused) target=10.0.2.2:18080 testUid=10263 targetUid=10262 vpnBefore=false vpnAfter=false foregroundBefore=true foregroundAfter=true durationMs=2081 expected:<null> but was:<ConnectException:failed to connect to /10.0.2.2 (port 18080) from /10.0.2.16 (port 32820) after 5000ms: isConnected failed: ECONNREFUSED (Connection refused)>
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.failNotEquals(Assert.java:835)
	at org.junit.Assert.assertEquals(Assert.java:120)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:911)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:115)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"ä

logcatandroidÙ
ÒC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt$
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke‚!
˘java.lang.AssertionError: Baseline first Espresso check failed at scenarioState=STARTED; window=[      screenState=SCREEN_STATE_ON
  mCurrentFocus=Window{66591fe u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity}
  mFocusedApp=ActivityRecord{53915468 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t146}
    mAwake=true mScreenOnEarly=true mScreenOnFully=true] top=[<top activity dump unavailable>] trail=[] timings: grant=149ms launch=564ms check=32998ms
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:197)
	... 33 trimmed
Caused by: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:161)
	... 34 more
java.lang.RuntimeException«java.lang.RuntimeException: java.lang.AssertionError: Baseline first Espresso check failed at scenarioState=STARTED; window=[      screenState=SCREEN_STATE_ON
  mCurrentFocus=Window{66591fe u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity}
  mFocusedApp=ActivityRecord{53915468 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t146}
    mAwake=true mScreenOnEarly=true mScreenOnFully=true] top=[<top activity dump unavailable>] trail=[] timings: grant=149ms launch=564ms check=32998ms
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:197)
	... 33 trimmed
Caused by: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:2852)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:161)
	... 34 more

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"è

logcatandroid˘
ˆC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txtÆ
Ü
!TgRelayServiceInstrumentationTest!io.github.firstagentdev.byezapret>startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash"†

logcatandroidä
áC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-io.github.firstagentdev.byezapret.TgRelayServiceInstrumentationTest-startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash.txt*¶

device-infoandroidã
àC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb