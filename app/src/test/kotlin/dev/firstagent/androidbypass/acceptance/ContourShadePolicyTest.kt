package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Contour
import io.github.firstagentdev.byezapret.ContourSections
import io.github.firstagentdev.byezapret.ContourShadePolicy
import io.github.firstagentdev.byezapret.FeedbackSection
import io.github.firstagentdev.byezapret.FeedbackRowView
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.ShadeRenderOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I05-3.5 N1 (Q56-B, decided 2026-12-13): the three foreground contours
 * share ONE notification. Pure policy answers, for every configuration:
 *  - renderOp: who posts content now (engine idles while a main renderer owns
 *    the shade; main services always render merged content);
 *  - stopOp: DETACH while any contour remains, REMOVE only as the last one;
 *  - buildContent: ordered lines (engine → vpn → tg, nulls dropped) + the
 *    feedback block (anchor/rows/step) when the VPN contour deposits it.
 */
class ContourShadePolicyTest {
    @Test
    fun engineRendersOwnLineOnlyWithoutMainRenderer() {
        assertEquals(
            ShadeRenderOp.RENDER,
            ContourShadePolicy.renderOp(Contour.ENGINE, mainRendererAlive = false),
        )
        val content = ContourShadePolicy.buildContent(ContourSections(engineLine = "ByeDPI работает в локальном режиме"))
        assertEquals(listOf("ByeDPI работает в локальном режиме"), content.lines)
        assertNull(content.anchor)
        assertTrue(content.rows.isEmpty())
    }

    @Test
    fun engineIdlesWhileMainRendererOwnsNotification() {
        assertEquals(
            ShadeRenderOp.IDLE,
            ContourShadePolicy.renderOp(Contour.ENGINE, mainRendererAlive = true),
        )
        // Main services render regardless of who else is alive.
        assertEquals(ShadeRenderOp.RENDER, ContourShadePolicy.renderOp(Contour.VPN, mainRendererAlive = true))
        assertEquals(ShadeRenderOp.RENDER, ContourShadePolicy.renderOp(Contour.TG, mainRendererAlive = false))
    }

    @Test
    fun mergedLinesDropNullsAndKeepContourOrder() {
        val content = ContourShadePolicy.buildContent(
            ContourSections(tgLine = "TG-прокси активен", engineLine = "ByeDPI работает"),
        )
        assertEquals(listOf("ByeDPI работает", "TG-прокси активен"), content.lines)
        assertTrue("no contour lines yet → empty", ContourShadePolicy.buildContent(ContourSections()).lines.isEmpty())
    }

    /** CT-I07-3.4: the trouble of a service reaches the shade, and leaves it together with the reason. */
    @Test
    fun theProposalRidesAlong() {
        assertEquals("YouTube", ContourShadePolicy.buildContent(ContourSections(vpnLine = "VPN", proposal = "YouTube")).proposal)
        assertNull(ContourShadePolicy.buildContent(ContourSections(vpnLine = "VPN")).proposal)
    }

    @Test
    fun lastContourStopCancelsSharedNotification() {
        assertEquals(
            ShadeRenderOp.REMOVE,
            ContourShadePolicy.stopOp(Contour.ENGINE, ContourSections(), mainRendererAlive = false),
        )
        assertEquals(
            ShadeRenderOp.REMOVE,
            ContourShadePolicy.stopOp(Contour.VPN, ContourSections(), mainRendererAlive = false),
        )
        assertEquals(
            ShadeRenderOp.REMOVE,
            ContourShadePolicy.stopOp(
                Contour.TG,
                ContourSections(engineLine = null, vpnLine = null, tgLine = null),
                mainRendererAlive = false,
            ),
        )
    }

    @Test
    fun survivingContourStopDetachesInsteadOfRemoving() {
        // Engine stops while a main renderer owns the shade → DETACH, main re-renders.
        assertEquals(
            ShadeRenderOp.DETACH,
            ContourShadePolicy.stopOp(Contour.ENGINE, ContourSections(vpnLine = "VPN активен"), mainRendererAlive = true),
        )
        // VPN stops with the engine line still synced → DETACH (engine keeps the notification).
        assertEquals(
            ShadeRenderOp.DETACH,
            ContourShadePolicy.stopOp(Contour.VPN, ContourSections(engineLine = "ByeDPI работает"), mainRendererAlive = false),
        )
        // TG stops with another contour remaining → DETACH.
        assertEquals(
            ShadeRenderOp.DETACH,
            ContourShadePolicy.stopOp(Contour.TG, ContourSections(engineLine = "ByeDPI работает"), mainRendererAlive = false),
        )
    }

    @Test
    fun feedbackSectionRidesIntoMergedContent() {
        val rows = listOf(
            FeedbackRowView(
                group = "youtube",
                label = "YouTube",
                vote = FeedbackVote.CONFIRMED,
                upSelected = true,
                downSelected = false,
            ),
        )
        val content = ContourShadePolicy.buildContent(
            ContourSections(
                vpnLine = "VPN активен; HEV инициализирован",
                feedback = FeedbackSection(anchor = "#1 -f-1", rows = rows, stepAction = true),
            ),
        )
        assertEquals("#1 -f-1", content.anchor)
        assertEquals(rows, content.rows)
        assertTrue(content.stepAction)
        assertEquals(listOf("VPN активен; HEV инициализирован"), content.lines)
        // No feedback deposited → content still renders the lines alone.
        val bare = ContourShadePolicy.buildContent(ContourSections(vpnLine = "VPN активен"))
        assertNull(bare.anchor)
        assertTrue(bare.rows.isEmpty())
    }
}
