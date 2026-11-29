�7
�
DpiDataAcceptanceTest'dev.firstagent.androidbypass.acceptanceCmanualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback�4
�androidx.test.espresso.PerformException: Error performing 'single click' on view 'view.getContentDescription() is "Я проверил: сработало"'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.reportCandidateOutcome(DpiDataAcceptanceTest.kt:138)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback(DpiDataAcceptanceTest.kt:86)
	... 32 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and view.getGlobalVisibleRect() covers at least <90> percent of the view's area)
Target view: "Button{id=2130771984, res-name=report_candidate_success_button, desc=Я проверил: сработало, visibility=VISIBLE, width=272, height=48, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=false, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=570.0, text=Я проверил: сработало, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(ViewInteraction.java:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:328)
	at android.os.Handler.handleCallback(Handler.java:1095)
	at android.os.Handler.dispatchMessageImpl(Handler.java:135)
	at android.os.Handler.dispatchMessage(Handler.java:125)
	at android.os.Looper.loopOnce(Looper.java:296)
	at android.os.Looper.loop(Looper.java:397)
	at android.app.ActivityThread.main(ActivityThread.java:9523)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:575)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:939)
java.lang.RuntimeException�java.lang.RuntimeException: androidx.test.espresso.PerformException: Error performing 'single click' on view 'view.getContentDescription() is "Я проверил: сработало"'.
	at androidx.test.espresso.PerformException$Builder.build(PerformException.java:86)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:56)
	at androidx.test.espresso.base.PerformExceptionHandler.handleSafely(PerformExceptionHandler.java:31)
	at androidx.test.espresso.base.DefaultFailureHandler$TypedFailureHandler.handle(DefaultFailureHandler.java:158)
	at androidx.test.espresso.base.DefaultFailureHandler.handle(DefaultFailureHandler.java:120)
	at androidx.test.espresso.ViewInteraction.waitForAndHandleInteractionResults(ViewInteraction.java:385)
	at androidx.test.espresso.ViewInteraction.desugaredPerform(ViewInteraction.java:212)
	at androidx.test.espresso.ViewInteraction.perform(ViewInteraction.java:140)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.reportCandidateOutcome(DpiDataAcceptanceTest.kt:138)
	at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest.manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback(DpiDataAcceptanceTest.kt:86)
	... 32 trimmed
Caused by: java.lang.RuntimeException: Action will not be performed because the target view does not match one or more of the following constraints:
(view has effective visibility <VISIBLE> and view.getGlobalVisibleRect() covers at least <90> percent of the view's area)
Target view: "Button{id=2130771984, res-name=report_candidate_success_button, desc=Я проверил: сработало, visibility=VISIBLE, width=272, height=48, has-focus=false, has-focusable=true, has-window-focus=true, is-clickable=true, is-enabled=true, is-focused=false, is-focusable=true, is-layout-requested=false, is-selected=false, layout-params=android.widget.LinearLayout$LayoutParams@YYYYYY, tag=null, root-is-layout-requested=false, has-input-connection=false, x=0.0, y=570.0, text=Я проверил: сработало, input-type=0, ime-target=false, has-links=false}"
	at androidx.test.espresso.ViewInteraction.doPerform(ViewInteraction.java:287)
	at androidx.test.espresso.ViewInteraction.-$$Nest$mdoPerform(ViewInteraction.java:0)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:193)
	at androidx.test.espresso.ViewInteraction$1.call(ViewInteraction.java:182)
	at java.util.concurrent.FutureTask.run(FutureTask.java:328)
	at android.os.Handler.handleCallback(Handler.java:1095)
	at android.os.Handler.dispatchMessageImpl(Handler.java:135)
	at android.os.Handler.dispatchMessage(Handler.java:125)
	at android.os.Looper.loopOnce(Looper.java:296)
	at android.os.Looper.loop(Looper.java:397)
	at android.app.ActivityThread.main(ActivityThread.java:9523)
	at java.lang.reflect.Method.invoke(Native Method)
	at com.android.internal.os.RuntimeInit$MethodAndArgsCaller.run(RuntimeInit.java:575)
	at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:939)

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
�D:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\logcat-dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest-manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback.txt*�

device-infoandroidi
gD:\Github\test\app\build\outputs\androidTest-results\connected\debug\i02-api37(AVD) - 17\device-info.pb