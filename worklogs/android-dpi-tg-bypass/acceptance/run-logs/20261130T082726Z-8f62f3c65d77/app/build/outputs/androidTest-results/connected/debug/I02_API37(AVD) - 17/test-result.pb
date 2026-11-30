Ë
k
DpiDataAcceptanceTest'dev.firstagent.androidbypass.acceptance)composeDomainsAndRejectUnsupportedEntriesÓ

øjava.lang.AssertionError: Hostlist validation must reject unsupported entry: example.com/24
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.composeDomainsAndRejectUnsupportedEntries(DpiDataAcceptanceTest.kt:54)
java.lang.RuntimeExceptionçjava.lang.RuntimeException: java.lang.AssertionError: Hostlist validation must reject unsupported entry: example.com/24
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.composeDomainsAndRejectUnsupportedEntries(DpiDataAcceptanceTest.kt:54)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"Ö

logcatandroidÔ
ÏC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\I02_API37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest-composeDomainsAndRejectUnsupportedEntries.txt*¶

device-infoandroidã
àC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\I02_API37(AVD) - 17\device-info.pb