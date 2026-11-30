©
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpnÆ
ëjava.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=29e62ed9-9f48-4f43-b2b8-2719a2d45e37 waitMs=15000 launchOutput=Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1015 WaitTime: 1033 Complete resultPresent=false
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:454)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:78)
java.lang.RuntimeException¹java.lang.RuntimeException: java.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=29e62ed9-9f48-4f43-b2b8-2719a2d45e37 waitMs=15000 launchOutput=Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1015 WaitTime: 1033 Complete resultPresent=false
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:454)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:78)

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
ÐD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt*ƒ

device-infoandroidi
gD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb