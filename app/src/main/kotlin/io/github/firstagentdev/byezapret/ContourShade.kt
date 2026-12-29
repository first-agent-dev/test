package io.github.firstagentdev.byezapret

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.widget.RemoteViews

/**
 * CT-I05-3.5 N1 (Q56-B, decided 2026-12-13): the three foreground contours
 * (ByeDPI engine, VPN, TG relay) share ONE notification id + channel.
 *
 * Layer split:
 *  - [ContourShadePolicy] + [ContourSections]/[ShadeContent]: pure decision
 *    and content assembly — JVM-tested, no Android types;
 *  - [ContourShadeState]: main-process shared deposits (VPN + TG services);
 *  - [ContourShadeSync]: same-app broadcast protocol that syncs the separate
 *    `:engine` process with the main-process renderers (line sync, renderer
 *    election, state request);
 *  - [ContourShadeRenderer]: the single Android notification builder.
 */
enum class Contour { ENGINE, VPN, TG }

/** Sections each contour deposits; main services share one instance. */
internal data class ContourSections(
    val engineLine: String? = null,
    val vpnLine: String? = null,
    val tgLine: String? = null,
    val feedback: FeedbackSection? = null,
    /** A service works badly and what to do about it (CT-I07-3.4). */
    val proposal: String? = null,
)

/** VPN-owned feedback block carried into the merged content. */
internal data class FeedbackSection(
    val anchor: String,
    val rows: List<FeedbackRowView>,
    val stepAction: Boolean,
    val overflowMessage: String? = null,
)

/** What a service must do with the shared notification right now. */
internal enum class ShadeRenderOp { RENDER, IDLE, DETACH, REMOVE }

/** Assembled content: ordered contour lines + optional feedback block. */
internal data class ShadeContent(
    val lines: List<String>,
    val anchor: String? = null,
    val rows: List<FeedbackRowView> = emptyList(),
    val stepAction: Boolean = false,
    val overflowMessage: String? = null,
    val proposal: String? = null,
)

/** Pure decision + assembly (TEST-I05-3.5). */
internal object ContourShadePolicy {
    /** A contour changed state: render, or stand down while a main renderer owns the shade. */
    fun renderOp(self: Contour, mainRendererAlive: Boolean): ShadeRenderOp = when {
        self == Contour.ENGINE && mainRendererAlive -> ShadeRenderOp.IDLE
        else -> ShadeRenderOp.RENDER
    }

    /** This contour is stopping: DETACH while any survivor remains, REMOVE as the last one. */
    fun stopOp(self: Contour, remaining: ContourSections, mainRendererAlive: Boolean): ShadeRenderOp =
        when {
            self == Contour.ENGINE ->
                if (mainRendererAlive) ShadeRenderOp.DETACH else ShadeRenderOp.REMOVE
            remaining.engineLine != null || remaining.vpnLine != null || remaining.tgLine != null ->
                ShadeRenderOp.DETACH
            else -> ShadeRenderOp.REMOVE
        }

    /** Engine → VPN → TG line order, nulls dropped, feedback rides along. */
    fun buildContent(sections: ContourSections): ShadeContent {
        val feedback = sections.feedback
        return ShadeContent(
            lines = listOfNotNull(sections.engineLine, sections.vpnLine, sections.tgLine),
            anchor = feedback?.anchor,
            rows = feedback?.rows ?: emptyList(),
            stepAction = feedback?.stepAction == true,
            overflowMessage = feedback?.overflowMessage,
            proposal = sections.proposal,
        )
    }
}

/**
 * Main-process shared deposits (`:engine` keeps its own line locally).
 * Deposits are read-modify-write, so each is [Synchronized] (feedback #7): two services
 * depositing concurrently must never drop one half of the pair. Readers rely on the
 * volatile snapshot; deposits are cheap copy-update and may come from any thread.
 */
internal object ContourShadeState {
    @Volatile
    var sections: ContourSections = ContourSections()
        private set

    @Synchronized
    fun depositEngine(line: String?, proposal: String?) {
        sections = sections.copy(engineLine = line, proposal = proposal)
    }

    @Synchronized
    fun depositVpn(line: String?, feedback: FeedbackSection?) {
        sections = sections.copy(vpnLine = line, feedback = feedback)
    }

    @Synchronized
    fun depositTg(line: String?) {
        sections = sections.copy(tgLine = line)
    }

    /**
     * Adversarial PR-1 fix (INV18.5): the TG rotation notice is pending (port rotated, no
     * accepted parse yet). Mirrored from TgRelayService's collision policy so EVERY contour
     * renderer - TG-owned or VPN-owned - can attach the same connect action to the shared
     * notification; without the mirror the button vanished whenever the VPN contour owned
     * the render while the tgLine text stayed.
     */
    @Volatile
    var tgConnectPending: Boolean = false
        private set

    @Synchronized
    fun depositTgConnectPending(pending: Boolean) {
        tgConnectPending = pending
    }
}

/** Same-app broadcast protocol: line sync + renderer election + state request. */
// ContourShadeSync lives in its own pure-Kotlin file (ContourShadeSync.kt) so the
// JVM diagnostic harness can compile the R4-01 channel contract without Android types.

/** The single Android-side builder shared by all three services. */
internal object ContourShadeRenderer {
    const val SHARED_NOTIFICATION_ID = 3108
    const val SHARED_CHANNEL = "byezapret_contours"

    /** One safe, localized notice is shared by the Activity and the existing shade render. */
    fun nextAdmissionNotice(context: Context, admission: NextAdmission): String = when (admission) {
        is NextAdmission.Accepted -> context.getString(R.string.next_admission_accepted)
        is NextAdmission.Busy -> when (admission.reason) {
            NextBusyReason.OPERATION_IN_PROGRESS -> context.getString(R.string.next_admission_busy)
            NextBusyReason.POST_READY_ROLLBACK_WATCH_ACTIVE ->
                context.getString(R.string.next_admission_rollback_watch)
            NextBusyReason.STOP_CLEANUP_PENDING -> context.getString(R.string.next_admission_stop_pending)
        }
        is NextAdmission.NotReady -> when (admission.reason) {
            NextNotReadyReason.NO_VERIFIED_RUN -> context.getString(R.string.next_admission_no_verified_run)
            NextNotReadyReason.COLD_START_REQUIRES_EXPLICIT_START ->
                context.getString(R.string.next_admission_cold_start)
            NextNotReadyReason.ENGINE_NOT_READY -> context.getString(R.string.next_admission_not_ready)
        }
        NextAdmission.StaleAction -> context.getString(R.string.next_admission_stale)
    }

    /**
     * Task 2026-12-21: the two-state status text every surface renders — the applied
     * strategy (`#N <flags>`, pinned format of [FeedbackNotificationContent.strategyAnchor])
     * or the coarse phase. One mapping so the notification anchor and the Activity top
     * line cannot drift.
     */
    fun projectionText(context: Context, projection: EngineStatusProjection): String = when (projection) {
        is EngineStatusProjection.Strategy ->
            FeedbackNotificationContent.strategyAnchor(projection.line, projection.number)
        EngineStatusProjection.Switching -> context.getString(R.string.projection_switching)
        EngineStatusProjection.Running -> context.getString(R.string.projection_running)
        EngineStatusProjection.Stopped -> context.getString(R.string.projection_stopped)
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(SHARED_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    SHARED_CHANNEL,
                    context.getString(R.string.contour_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    fun build(
        context: Context,
        content: ShadeContent,
        ongoing: Boolean,
        stepIntent: PendingIntent? = null,
        rowIntent: ((index: Int, group: String, vote: FeedbackVote) -> PendingIntent)? = null,
        openIntent: PendingIntent? = null,
        /** CT-I07-23.8 (INV18.5): an extra action riding the shared notification (TG rotation notice). */
        connectAction: Notification.Action? = null,
    ): Notification {
        ensureChannel(context)
        val text = content.lines.joinToString(" · ").ifBlank { context.getString(R.string.app_name) }
        val tap = openIntent ?: PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(context, SHARED_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(content.proposal ?: text)
            .setContentIntent(tap)
            .setOngoing(ongoing)
        if (stepIntent != null) {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_media_next),
                    context.getString(R.string.strategy_pool_next),
                    stepIntent,
                ).build(),
            )
        }
        if (connectAction != null) {
            builder.addAction(connectAction)
        }
        if (content.anchor != null || content.rows.isNotEmpty()) {
            builder.setCustomBigContentView(buildExpanded(context, content, stepIntent, rowIntent))
        } else if (content.proposal != null) { // one line would cut the advice off
            builder.setStyle(Notification.BigTextStyle().bigText("${content.proposal}\n$text"))
        }
        return builder.build()
    }

    private fun buildExpanded(
        context: Context,
        content: ShadeContent,
        stepIntent: PendingIntent?,
        rowIntent: ((index: Int, group: String, vote: FeedbackVote) -> PendingIntent)?,
    ): RemoteViews {
        val lines = content.lines.joinToString(" · ").ifBlank { context.getString(R.string.app_name) }
        val views = RemoteViews(context.packageName, R.layout.notification_feedback)
        views.setTextViewText(R.id.feedback_title, lines)
        val anchor = content.anchor
        if (anchor != null) {
            views.setViewVisibility(R.id.feedback_anchor, android.view.View.VISIBLE)
            views.setTextViewText(R.id.feedback_anchor, anchor)
        } else {
            views.setViewVisibility(R.id.feedback_anchor, android.view.View.GONE)
        }
        views.setViewVisibility(R.id.feedback_proposal, if (content.proposal != null) android.view.View.VISIBLE else android.view.View.GONE)
        views.setTextViewText(R.id.feedback_proposal, content.proposal.orEmpty())
        if (stepIntent != null) {
            views.setViewVisibility(R.id.feedback_step, android.view.View.VISIBLE)
            views.setTextViewText(R.id.feedback_step, context.getString(R.string.strategy_pool_next))
            views.setOnClickPendingIntent(R.id.feedback_step, stepIntent)
        } else {
            views.setViewVisibility(R.id.feedback_step, android.view.View.GONE)
        }
        views.removeAllViews(R.id.feedback_rows)
        content.rows.forEachIndexed { index, row ->
            val rowViews = RemoteViews(context.packageName, R.layout.notification_feedback_row)
            rowViews.setTextViewText(R.id.row_label, row.label)
            rowViews.setInt(
                R.id.row_up,
                "setBackgroundColor",
                if (row.upSelected) 0x6600C853 else context.getColor(android.R.color.transparent),
            )
            rowViews.setInt(
                R.id.row_down,
                "setBackgroundColor",
                if (row.downSelected) 0x66FF5252 else context.getColor(android.R.color.transparent),
            )
            if (rowIntent != null) {
                rowViews.setOnClickPendingIntent(
                    R.id.row_up,
                    rowIntent(index, row.group, FeedbackVote.CONFIRMED),
                )
                rowViews.setOnClickPendingIntent(
                    R.id.row_down,
                    rowIntent(index, row.group, FeedbackVote.REJECTED),
                )
            }
            views.addView(R.id.feedback_rows, rowViews)
        }
        val overflow = content.overflowMessage
        if (overflow != null) {
            views.setViewVisibility(R.id.feedback_overflow, android.view.View.VISIBLE)
            views.setTextViewText(R.id.feedback_overflow, overflow)
        } else {
            views.setViewVisibility(R.id.feedback_overflow, android.view.View.GONE)
        }
        return views
    }
}
