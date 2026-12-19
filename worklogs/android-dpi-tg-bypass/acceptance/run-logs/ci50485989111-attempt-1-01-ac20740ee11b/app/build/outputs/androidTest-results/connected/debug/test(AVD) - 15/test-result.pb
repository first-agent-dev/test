£
y
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance2recreatedShadeAndActivityRejectStaleRunAndGapVotes¦
ßjava.lang.AssertionError: Android must expose the VpnService consent action by its framework button ID or localized label
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at org.junit.Assert.assertNotNull(Assert.java:713)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.approveSystemVpnConsentIfNeeded(DpiTelemetryAcceptanceTest.kt:681)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.startRealVpnRenderer(DpiTelemetryAcceptanceTest.kt:670)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig(DpiTelemetryAcceptanceTest.kt:448)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.recreatedShadeAndActivityRejectStaleRunAndGapVotes(DpiTelemetryAcceptanceTest.kt:337)
java.lang.RuntimeException¥java.lang.RuntimeException: java.lang.AssertionError: Android must expose the VpnService consent action by its framework button ID or localized label
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at org.junit.Assert.assertNotNull(Assert.java:713)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.approveSystemVpnConsentIfNeeded(DpiTelemetryAcceptanceTest.kt:681)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.startRealVpnRenderer(DpiTelemetryAcceptanceTest.kt:670)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig(DpiTelemetryAcceptanceTest.kt:448)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.recreatedShadeAndActivityRejectStaleRunAndGapVotes(DpiTelemetryAcceptanceTest.kt:337)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"ú

logcatandroidä
á/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/logcat-dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest-recreatedShadeAndActivityRejectStaleRunAndGapVotes.txt*‹

device-infoandroidq
o/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/device-info.pb