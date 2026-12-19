ç
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpn¢
ùjava.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=a5c93d6a-078d-44ca-a5cd-fd40f1671d63 waitMs=15000 launchOutput=Stopping: io.github.firstagentdev.byezapret.test Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1063 WaitTime: 1071 Complete resultPresent=false
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.runTestUidHttpProbe(DpiVpnAcceptanceTest.kt:867)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.preflightTestPackageUidReachesFixtureWithoutVpn(DpiVpnAcceptanceTest.kt:115)
java.lang.RuntimeException„java.lang.RuntimeException: java.lang.AssertionError: The visible test-UID Activity must return bounded fixture evidence; path=/not-vpn-check requestId=a5c93d6a-078d-44ca-a5cd-fd40f1671d63 waitMs=15000 launchOutput=Stopping: io.github.firstagentdev.byezapret.test Starting: Intent { cmp=io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity (has extras) } Status: ok LaunchState: COLD Activity: io.github.firstagentdev.byezapret.test/dev.firstagent.androidbypass.acceptance.VpnTrafficProbeActivity TotalTime: 1063 WaitTime: 1071 Complete resultPresent=false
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
"Ò

logcatandroid€
ÿ/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt*ã

device-infoandroidq
o/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/device-info.pb