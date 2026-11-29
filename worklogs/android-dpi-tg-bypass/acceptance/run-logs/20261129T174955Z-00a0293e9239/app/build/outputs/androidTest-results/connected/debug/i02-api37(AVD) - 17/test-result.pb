Ö
k
DpiDataAcceptanceTest'dev.firstagent.androidbypass.acceptance)composeDomainsAndRejectUnsupportedEntries"ä

logcatandroidÎ
ËD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest-composeDomainsAndRejectUnsupportedEntries.txtÏ(
Y
DpiRecoveryAcceptanceTest'dev.firstagent.androidbypass.acceptanceinitializationErrorš&
•java.lang.RuntimeException: Failed loading specified test class 'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest'
	at androidx.test.internal.runner.DirectTestLoader.doCreateRunner(DirectTestLoader.java:50)
	at androidx.test.internal.runner.TestLoader.getRunnersFor(TestLoader.java:64)
	at androidx.test.internal.runner.TestRequestBuilder.build(TestRequestBuilder.java:842)
	at androidx.test.runner.AndroidJUnitRunner.buildRequest(AndroidJUnitRunner.java:672)
	at androidx.test.runner.AndroidJUnitRunner.onStart(AndroidJUnitRunner.java:453)
	at android.app.Instrumentation$InstrumentationThread.run(Instrumentation.java:2637)
Caused by: java.lang.ClassNotFoundException: dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest
	at java.lang.Class.classForName(Native Method)
	at java.lang.Class.forName(Class.java:591)
	at androidx.test.internal.runner.DirectTestLoader.doCreateRunner(DirectTestLoader.java:44)
	... 5 more
Caused by: java.lang.ClassNotFoundException: Didn't find class "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest" on path: DexPathList[[zip file "/data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/base.apk", zip file "/data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/base.apk"],nativeLibraryDirectories=[/data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/lib/x86_64, /data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/lib/x86_64, /data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/base.apk!/lib/x86_64, /data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/base.apk!/lib/x86_64, /system/lib64, /system_ext/lib64]]
	at dalvik.system.BaseDexClassLoader.findClass(BaseDexClassLoader.java:259)
	at java.lang.ClassLoader.loadClass(ClassLoader.java:644)
	at java.lang.ClassLoader.loadClass(ClassLoader.java:580)
	... 8 more
java.lang.RuntimeExceptionãjava.lang.RuntimeException: java.lang.RuntimeException: Failed loading specified test class 'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest'
	at androidx.test.internal.runner.DirectTestLoader.doCreateRunner(DirectTestLoader.java:50)
	at androidx.test.internal.runner.TestLoader.getRunnersFor(TestLoader.java:64)
	at androidx.test.internal.runner.TestRequestBuilder.build(TestRequestBuilder.java:842)
	at androidx.test.runner.AndroidJUnitRunner.buildRequest(AndroidJUnitRunner.java:672)
	at androidx.test.runner.AndroidJUnitRunner.onStart(AndroidJUnitRunner.java:453)
	at android.app.Instrumentation$InstrumentationThread.run(Instrumentation.java:2637)
Caused by: java.lang.ClassNotFoundException: dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest
	at java.lang.Class.classForName(Native Method)
	at java.lang.Class.forName(Class.java:591)
	at androidx.test.internal.runner.DirectTestLoader.doCreateRunner(DirectTestLoader.java:44)
	... 5 more
Caused by: java.lang.ClassNotFoundException: Didn't find class "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest" on path: DexPathList[[zip file "/data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/base.apk", zip file "/data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/base.apk"],nativeLibraryDirectories=[/data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/lib/x86_64, /data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/lib/x86_64, /data/app/~~r007CdjsF1qy4jr4FTt_uA==/io.github.firstagentdev.byezapret.test-2RXQtVOtUK1S4jeACVLTQw==/base.apk!/lib/x86_64, /data/app/~~cJyWkHFq2kvhiDjKPOXE3Q==/io.github.firstagentdev.byezapret-CmC8fyfEh-Jqeg7ncL3BvA==/base.apk!/lib/x86_64, /system/lib64, /system_ext/lib64]]
	at dalvik.system.BaseDexClassLoader.findClass(BaseDexClassLoader.java:259)
	at java.lang.ClassLoader.loadClass(ClassLoader.java:644)
	at java.lang.ClassLoader.loadClass(ClassLoader.java:580)
	... 8 more

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"Ò

logcatandroid¼
¹D:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest-initializationError.txt*ƒ

device-infoandroidi
gD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb