ç
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpn™
ùjava.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=df81f73f-4986-45f3-841b-634e8d86ebeb waitMs=15000 launchOutput=Stopping: io.github.firstagentdev.byezapret.test Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1269 WaitTime: 1293 Complete resultPresent=false
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:867)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:115)
java.lang.RuntimeExceptionÎjava.lang.RuntimeException: java.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=df81f73f-4986-45f3-841b-634e8d86ebeb waitMs=15000 launchOutput=Stopping: io.github.firstagentdev.byezapret.test Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1269 WaitTime: 1293 Complete resultPresent=false
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:867)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:115)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"È

logcatandroid”
–D:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt*É

device-infoandroidi
gD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb