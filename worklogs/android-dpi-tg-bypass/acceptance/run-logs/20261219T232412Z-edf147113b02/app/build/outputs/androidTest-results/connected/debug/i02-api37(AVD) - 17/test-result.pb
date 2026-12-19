�
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke�
�java.lang.AssertionError: Handoff feedback must project into the shared notification; seen=[ByeDPI работает в локальном режиме SOCKS5 · VPN активен; HEV инициализирован]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:466)
java.lang.RuntimeException�	java.lang.RuntimeException: java.lang.AssertionError: Handoff feedback must project into the shared notification; seen=[ByeDPI работает в локальном режиме SOCKS5 · VPN активен; HEV инициализирован]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:466)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt*�

device-infoandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb