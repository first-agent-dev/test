package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgNetworkResetPolicy
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgTransportKind
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-35, the two decisions of batch 6, both taken from the owner's rc8 journals:
 *
 *  N1 - `fault` describes what the *transport* broke on, so a session the client ended itself must not
 *       carry one (the rc8 file had 20+ finished downloads labelled `RESET`, and that mislabel is what
 *       sent the register after a blackholed edge that never existed).
 *  N2 - a generation flap on the same network must not forget that TLS is cut and `KWS_MAIN` is dead,
 *       because re-learning it costs 2.5-4 s of setup on the next dial.
 */
class TgNetworkResetPolicyTest {

    @Test
    fun aFlapOnTheSameNetworkKeepsWhatTheDialsProved() {
        assertTrue(TgNetworkResetPolicy.keepsRouteMemory("cellular", "cellular"))
        assertFalse("a different network may revive a route", TgNetworkResetPolicy.keepsRouteMemory("cellular", "wifi"))
        assertFalse("nothing is known yet on a cold start", TgNetworkResetPolicy.keepsRouteMemory("unknown", "cellular"))
        assertFalse(TgNetworkResetPolicy.keepsRouteMemory(null, "cellular"))
    }

    @Test
    fun aSessionTheClientEndedCarriesNoTransportFault() {
        val dir = Files.createTempDirectory("tg-journal").toFile()
        val journal = TgJournal(dir)
        journal.record(
            TgSessionSummary(
                dcIdx = -2,
                transportKind = TgTransportKind.DIRECT_WS,
                bytesClientToUpstream = 1000,
                bytesUpstreamToClient = 43_000_000,
                error = "c2u-local: Socket closed",
                closedBy = TgSessionCloseCause.CLIENT_GONE,
            ),
        )
        journal.record(
            TgSessionSummary(
                dcIdx = -2,
                transportKind = TgTransportKind.DIRECT_WS,
                bytesClientToUpstream = 100,
                bytesUpstreamToClient = 0,
                error = "u2c: Connection reset",
                closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
            ),
        )
        journal.flush()
        val lines = TgJournal.read(dir).map { JSONObject(it) }.filter { it.has("down") }
        assertEquals(2, lines.size)
        assertNull("a finished download is not a transport fault", lines[0].opt("fault"))
        assertEquals("a real upstream reset still names its class", "RESET", lines[1].optString("fault"))
        dir.deleteRecursively()
    }
}
