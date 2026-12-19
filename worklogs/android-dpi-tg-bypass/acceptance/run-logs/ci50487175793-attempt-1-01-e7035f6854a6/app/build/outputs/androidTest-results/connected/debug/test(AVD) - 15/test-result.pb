Å
y
DpiTelemetryAcceptanceTest'dev.firstagent.androidbypass.acceptance2recreatedShadeAndActivityRejectStaleRunAndGapVotesÈ
ð	java.lang.AssertionError: old row must not reattribute to Instagram, and old run/config must not mutate either run; groupReplacement=FeedbackRecord(sessionRunId=1, timestamp=1797683435533, group=instagram, vote=CONFIRMED, strategyId=pool-01, strategyHash=bf28a424ded1843287bee53f762cc420b78ffa57f5363d2393a3e4bb28e4da20, networkType=WIFI, activeDomainSetHash=424e7d2440a07c7c0ef532f72294c46839947d1869919bed7fb0c5e01e0e0e79, engineRevision=e2684772fbda45f2ff4fc220922a010370534216) staleRun=[FeedbackRecord(sessionRunId=2, timestamp=1797683438220, group=discord, vote=CONFIRMED, strategyId=pool-02, strategyHash=f892431fa10e4d6a8065a21c7a2d6c442d3fddaa200a26795cf2b798c8c33f6e, networkType=WIFI, activeDomainSetHash=84e713519bcef13007ac03a4323567eea5c9726844850758be47a4a79d82ffbf, engineRevision=e2684772fbda45f2ff4fc220922a010370534216)]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig(DpiTelemetryAcceptanceTest.kt:588)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.recreatedShadeAndActivityRejectStaleRunAndGapVotes(DpiTelemetryAcceptanceTest.kt:341)
java.lang.RuntimeException¶java.lang.RuntimeException: java.lang.AssertionError: old row must not reattribute to Instagram, and old run/config must not mutate either run; groupReplacement=FeedbackRecord(sessionRunId=1, timestamp=1797683435533, group=instagram, vote=CONFIRMED, strategyId=pool-01, strategyHash=bf28a424ded1843287bee53f762cc420b78ffa57f5363d2393a3e4bb28e4da20, networkType=WIFI, activeDomainSetHash=424e7d2440a07c7c0ef532f72294c46839947d1869919bed7fb0c5e01e0e0e79, engineRevision=e2684772fbda45f2ff4fc220922a010370534216) staleRun=[FeedbackRecord(sessionRunId=2, timestamp=1797683438220, group=discord, vote=CONFIRMED, strategyId=pool-02, strategyHash=f892431fa10e4d6a8065a21c7a2d6c442d3fddaa200a26795cf2b798c8c33f6e, networkType=WIFI, activeDomainSetHash=84e713519bcef13007ac03a4323567eea5c9726844850758be47a4a79d82ffbf, engineRevision=e2684772fbda45f2ff4fc220922a010370534216)]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig(DpiTelemetryAcceptanceTest.kt:588)
	at dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest.recreatedShadeAndActivityRejectStaleRunAndGapVotes(DpiTelemetryAcceptanceTest.kt:341)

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