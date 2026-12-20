¤

 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance4occupiedPortAndStartupCancellationDoNotReportRunning"›

logcatandroid…
‚C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-occupiedPortAndStartupCancellationDoNotReportRunning.txtª
„
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance7engineReportsReadyAfterSocksGreetingAndStopReleasesPort"ž

logcatandroidˆ
…C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-engineReportsReadyAfterSocksGreetingAndStopReleasesPort.txt“
y
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance,validateInFreshProcessWithoutBindingListener"“

logcatandroidý
úC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-validateInFreshProcessWithoutBindingListener.txtÜ
h
DpiProxyAcceptanceTest'dev.firstagent.androidbypass.acceptance%startProxyAndCompleteRealSocksRequestè
¼
java.lang.AssertionError: HTTP fixture failed while reading the request
	at dev.firstagent.androidbypass.acceptance.HttpFixture.assertObservedExpectedHealthRequest(DpiProxyAcceptanceTest.kt:164)
	at dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest(DpiProxyAcceptanceTest.kt:79)
	... 33 trimmed
Caused by: java.net.SocketTimeoutException: Read timed out
	at java.net.SocketInputStream.socketRead0(Native Method)
	at java.net.SocketInputStream.socketRead(SocketInputStream.java:118)
	at java.net.SocketInputStream.read(SocketInputStream.java:173)
	at java.net.SocketInputStream.read(SocketInputStream.java:143)
	at sun.nio.cs.StreamDecoder.readBytes(StreamDecoder.java:309)
	at sun.nio.cs.StreamDecoder.implRead(StreamDecoder.java:373)
	at sun.nio.cs.StreamDecoder.read(StreamDecoder.java:183)
	at java.io.InputStreamReader.read(InputStreamReader.java:177)
	at java.io.BufferedReader.fill(BufferedReader.java:172)
	at java.io.BufferedReader.readLine(BufferedReader.java:337)
	at java.io.BufferedReader.readLine(BufferedReader.java:403)
	at dev.firstagent.androidbypass.acceptance.HttpFixture.worker$lambda$2(DpiProxyAcceptanceTest.kt:127)
	at dev.firstagent.androidbypass.acceptance.HttpFixture$$ExternalSyntheticLambda0.run(D8$$SyntheticClass:0)
	at java.lang.Thread.run(Thread.java:1572)
java.lang.RuntimeExceptionŠjava.lang.RuntimeException: java.lang.AssertionError: HTTP fixture failed while reading the request
	at dev.firstagent.androidbypass.acceptance.HttpFixture.assertObservedExpectedHealthRequest(DpiProxyAcceptanceTest.kt:164)
	at dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest.startProxyAndCompleteRealSocksRequest(DpiProxyAcceptanceTest.kt:79)
	... 33 trimmed
Caused by: java.net.SocketTimeoutException: Read timed out
	at java.net.SocketInputStream.socketRead0(Native Method)
	at java.net.SocketInputStream.socketRead(SocketInputStream.java:118)
	at java.net.SocketInputStream.read(SocketInputStream.java:173)
	at java.net.SocketInputStream.read(SocketInputStream.java:143)
	at sun.nio.cs.StreamDecoder.readBytes(StreamDecoder.java:309)
	at sun.nio.cs.StreamDecoder.implRead(StreamDecoder.java:373)
	at sun.nio.cs.StreamDecoder.read(StreamDecoder.java:183)
	at java.io.InputStreamReader.read(InputStreamReader.java:177)
	at java.io.BufferedReader.fill(BufferedReader.java:172)
	at java.io.BufferedReader.readLine(BufferedReader.java:337)
	at java.io.BufferedReader.readLine(BufferedReader.java:403)
	at dev.firstagent.androidbypass.acceptance.HttpFixture.worker$lambda$2(DpiProxyAcceptanceTest.kt:127)
	at dev.firstagent.androidbypass.acceptance.HttpFixture$$ExternalSyntheticLambda0.run(D8$$SyntheticClass:0)
	at java.lang.Thread.run(Thread.java:1572)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"‚

logcatandroidì
éC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest-startProxyAndCompleteRealSocksRequest.txt…
r
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance1hevNativeBridgeLoadsPinnedRevisionAndExposesStats"Œ

logcatandroidö
óC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-hevNativeBridgeLoadsPinnedRevisionAndExposesStats.txt
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpn"Š

logcatandroidô
ñC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt‚
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevokeô

Âjava.lang.AssertionError: Proxy must remain independently available before VPN start
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:221)
java.lang.RuntimeExceptionjava.lang.RuntimeException: java.lang.AssertionError: Proxy must remain independently available before VPN start
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:221)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"

logcatandroidù
öC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt®
†
!TgRelayServiceInstrumentationTest!io.github.firstagentdev.byezapret>startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash" 

logcatandroidŠ
‡C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-io.github.firstagentdev.byezapret.TgRelayServiceInstrumentationTest-startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash.txt*¦

device-infoandroid‹
ˆC:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb