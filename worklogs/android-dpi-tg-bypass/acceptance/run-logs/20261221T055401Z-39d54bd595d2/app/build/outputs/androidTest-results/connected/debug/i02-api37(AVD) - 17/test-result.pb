�
�
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance4occupiedPortAndStartupCancellationDoNotReportRunning"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-occupiedPortAndStartupCancellationDoNotReportRunning.txt�
�
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance7engineReportsReadyAfterSocksGreetingAndStopReleasesPort"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-engineReportsReadyAfterSocksGreetingAndStopReleasesPort.txt�
y
 DpiNativeLifecycleAcceptanceTest'dev.firstagent.androidbypass.acceptance,validateInFreshProcessWithoutBindingListener"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest-validateInFreshProcessWithoutBindingListener.txt�
h
DpiProxyAcceptanceTest'dev.firstagent.androidbypass.acceptance%startProxyAndCompleteRealSocksRequest"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest-startProxyAndCompleteRealSocksRequest.txt�
r
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance1hevNativeBridgeLoadsPinnedRevisionAndExposesStats"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-hevNativeBridgeLoadsPinnedRevisionAndExposesStats.txt�
p
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance/preflightTestPackageUidReachesFixtureWithoutVpn"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-preflightTestPackageUidReachesFixtureWithoutVpn.txt�>
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke�;
�java.lang.AssertionError: The handoff must re-render a run-bound Next action for its new transaction; owner={op=READY, run=6, stableRun=6, proxy=RUNNING, vpn=RUNNING, attribution=VERIFIED, pending=false, gap=false, admission=Busy(OPERATION_IN_PROGRESS), hasProxyError=false, hasValidationError=false}; renderer={id=3108, text=ByeDPI работает в локальном режиме SOCKS5 · VPN активен; HEV инициализирован · Другая операция выполняется; повторный запрос не поставлен в очередь., nextActions=1, refreshedActions=0}; handoff=[I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17557): Shared notification update run=5 granted=true mainRendererAlive=true renderOp=IDLE | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17630): Starting isolated engine run=6 with 16 native arguments mainRendererAlive=true | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17630): SOCKS5 readiness greeting accepted | I/ByedpiEngine(17630): Shared notification update run=6 granted=true mainRendererAlive=true renderOp=IDLE | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at org.junit.Assert.assertNotNull(Assert.java:713)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:428)
java.lang.RuntimeException� java.lang.RuntimeException: java.lang.AssertionError: The handoff must re-render a run-bound Next action for its new transaction; owner={op=READY, run=6, stableRun=6, proxy=RUNNING, vpn=RUNNING, attribution=VERIFIED, pending=false, gap=false, admission=Busy(OPERATION_IN_PROGRESS), hasProxyError=false, hasValidationError=false}; renderer={id=3108, text=ByeDPI работает в локальном режиме SOCKS5 · VPN активен; HEV инициализирован · Другая операция выполняется; повторный запрос не поставлен в очередь., nextActions=1, refreshedActions=0}; handoff=[I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17557): Shared notification update run=5 granted=true mainRendererAlive=true renderOp=IDLE | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17630): Starting isolated engine run=6 with 16 native arguments mainRendererAlive=true | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/ByedpiEngine(17630): SOCKS5 readiness greeting accepted | I/ByedpiEngine(17630): Shared notification update run=6 granted=true mainRendererAlive=true renderOp=IDLE | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false | I/VpnModeService(17020): Shared notification update run=3 lifecycle=READY uiPhase=RUNNING visible=true stopRequested=false]
	at org.junit.Assert.fail(Assert.java:89)
	at org.junit.Assert.assertTrue(Assert.java:42)
	at org.junit.Assert.assertNotNull(Assert.java:713)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:428)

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
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt�
�
!TgRelayServiceInstrumentationTest!io.github.firstagentdev.byezapret>startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash"�

logcatandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-io.github.firstagentdev.byezapret.TgRelayServiceInstrumentationTest-startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash.txt*�

device-infoandroid�
�C:\Users\r.kolomeichuk.ao\Documents\GitHub\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb