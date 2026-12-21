Í'
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevokeØ$
¸java.lang.AssertionError: Baseline first Espresso check failed at scenarioState=STARTED; window=[      screenState=SCREEN_STATE_ON
  mCurrentFocus=Window{ab2737f u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity}
  mFocusedApp=ActivityRecord{5bd9016 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t29}
    mAwake=true mScreenOnEarly=true mScreenOnFully=true] top=[<top activity dump unavailable>] trail=[12-21 06:29:19.019   561   582 I ActivityTaskManager: Displayed com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity for user 0: +669ms] timings: grant=0ms launch=1868ms check=33180ms
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:199)
	... 33 trimmed
Caused by: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:1841)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:163)
	... 34 more
java.lang.RuntimeExceptionþjava.lang.RuntimeException: java.lang.AssertionError: Baseline first Espresso check failed at scenarioState=STARTED; window=[      screenState=SCREEN_STATE_ON
  mCurrentFocus=Window{ab2737f u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity}
  mFocusedApp=ActivityRecord{5bd9016 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t29}
    mAwake=true mScreenOnEarly=true mScreenOnFully=true] top=[<top activity dump unavailable>] trail=[12-21 06:29:19.019   561   582 I ActivityTaskManager: Displayed com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity for user 0: +669ms] timings: grant=0ms launch=1868ms check=33180ms
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:199)
	... 33 trimmed
Caused by: androidx.test.espresso.NoActivityResumedException: No activities in stage RESUMED. Did you forget to launch the activity. (test.getActivity() or similar)?
	at dalvik.system.VMStack.getThreadStackTrace(Native Method)
	at java.lang.Thread.getStackTrace(Thread.java:1841)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:34)
	at androidx.test.espresso.base.EspressoExceptionHandler.handleSafely(EspressoExceptionHandler.java:26)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.check(ViewInteraction.java:366)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:163)
	... 34 more

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"ö

logcatandroidà
Ý/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt*‹

device-infoandroidq
o/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/device-info.pb