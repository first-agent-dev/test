�8
u
DpiVpnAcceptanceTest'dev.firstagent.androidbypass.acceptance4startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke�5
�androidx.test.espresso.PerformException: Error performing 'scroll to' on view 'view.getId() is <2131034223/io.github.firstagentdev.byezapret:id/start_proxy_button>'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.StartProxyUiKt.startProxyFromUi(StartProxyUi.kt:15)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:356)
	... 33 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and is descendant of a view matching (is assignable from class <class android.widget.ScrollView> or is assignable from class <class android.widget.HorizontalScrollView> or is assignable from class <class android.widget.ListView> or is assignable from class <class androidx.core.widget.NestedScrollView> or  or ))
Target view: "Button{id=2131034223, res-name=start_proxy_button, visibility=VISIBLE, width=954, height=126, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=false, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=177.0, text=Запустить прокси, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(Unknown Source:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:264)
	at android.os.Handler.handleCallback(Handler.java:959)
	at android.os.Handler.dispatchMessage(Handler.java:100)
	at android.os.Looper.loopOnce(Looper.java:232)
	at android.os.Looper.loop(Looper.java:317)
	at android.app.ActivityThread.main(ActivityThread.java:8705)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:580)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)
java.lang.RuntimeException�java.lang.RuntimeException: androidx.test.espresso.PerformException: Error performing 'scroll to' on view 'view.getId() is <2131034223/io.github.firstagentdev.byezapret:id/start_proxy_button>'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.StartProxyUiKt.startProxyFromUi(StartProxyUi.kt:15)
	at dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest.startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke(DpiVpnAcceptanceTest.kt:356)
	... 33 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and is descendant of a view matching (is assignable from class <class android.widget.ScrollView> or is assignable from class <class android.widget.HorizontalScrollView> or is assignable from class <class android.widget.ListView> or is assignable from class <class androidx.core.widget.NestedScrollView> or  or ))
Target view: "Button{id=2131034223, res-name=start_proxy_button, visibility=VISIBLE, width=954, height=126, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=false, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=177.0, text=Запустить прокси, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(Unknown Source:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:264)
	at android.os.Handler.handleCallback(Handler.java:959)
	at android.os.Handler.dispatchMessage(Handler.java:100)
	at android.os.Looper.loopOnce(Looper.java:232)
	at android.os.Looper.loop(Looper.java:317)
	at android.app.ActivityThread.main(ActivityThread.java:8705)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:580)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)

	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:77)
	at com.android.tools.androidtest.testengine.descriptor.AndroidDynamicTestDescriptor.execute(AndroidDynamicTestDescriptor.kt:38)
	at java.base/java.util.concurrent.ForkJoinTask.doExec(ForkJoinTask.java:373)
	at java.base/java.util.concurrent.ForkJoinPool$WorkQueue.topLevelExec(ForkJoinPool.java:1182)
	at java.base/java.util.concurrent.ForkJoinPool.scan(ForkJoinPool.java:1655)
	at java.base/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1622)
	at java.base/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:165)
"�

logcatandroid�
�/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke.txt*�

device-infoandroidq
o/home/runner/work/test/test/app/build/outputs/androidTest-results/connected/debug/test(AVD) - 15/device-info.pb