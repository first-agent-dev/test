package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.DispatchTicket
import io.github.firstagentdev.byezapret.FileDispatchTicketStore
import io.github.firstagentdev.byezapret.EngineRunContext
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.argsDigestOf
import io.github.firstagentdev.byezapret.configIdentityToken
import io.github.firstagentdev.byezapret.decodeDispatchTicket
import io.github.firstagentdev.byezapret.encodeDispatchTicket
import io.github.firstagentdev.byezapret.parseConfigIdentityToken
import io.github.firstagentdev.byezapret.strategyHashOf
import java.io.File
import io.github.firstagentdev.byezapret.voteConfigToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.4 / TEST-I06-1.4: the run context is immutable and bound to the dispatched
 * argv/config at dispatch time. Later session/hostlist transitions (setPreset, domain
 * edits, rollback) never rewrite the attribution of an already-dispatched run.
 */
class EngineRunContextTest {

    @Test
    fun preservesImmutableAttributionAcrossSessionAndHostlistTransitions() {
        val profile = PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test")
        val arguments = listOf("--ip", "127.0.0.1", "--port", "1080")
        val context = EngineRunContext.create(
            runId = 11L,
            role = RunRole.NORMAL,
            line = "-f-1 -Qr",
            strategyId = "pool-01",
            profileKey = profile,
            arguments = arguments,
            startedAtMs = 1_000L,
        )
        assertEquals(11L, context.runId)
        assertEquals(RunRole.NORMAL, context.role)
        assertEquals(argsDigestOf(arguments), context.argsDigest)
        val config = context.config as ConfigIdentity.LegacyV1
        assertEquals("pool-01", config.strategyId)
        assertEquals(strategyHashOf("-f-1 -Qr"), config.strategyHash)
        assertEquals(profile, config.profileKey)

        // A later session/hostlist transition builds a different context; the first one
        // is untouched (data-class immutability is the oracle).
        val afterTransition = EngineRunContext.create(
            runId = 11L,
            role = RunRole.NORMAL,
            line = "-f-2 -Qr",
            strategyId = "pool-02",
            profileKey = profile.copy(activeDomainSetHash = "other-scope"),
            arguments = listOf("--ip", "127.0.0.1", "--port", "1080", "-H", "example.com"),
            startedAtMs = 2_000L,
        )
        assertNotEquals(context, afterTransition)
        assertEquals(strategyHashOf("-f-1 -Qr"), (context.config as ConfigIdentity.LegacyV1).strategyHash)
        assertEquals(argsDigestOf(arguments), context.argsDigest)
        assertEquals(1_000L, context.startedAtMs)

        // Config identity round-trips through its opaque token; corrupt tokens fail closed.
        assertEquals(context.config, parseConfigIdentityToken(configIdentityToken(context.config)))
        assertNull(parseConfigIdentityToken("not-a-token"))
        assertEquals(
            voteConfigToken("pool-01", strategyHashOf("-f-1 -Qr")),
            voteConfigToken(context.config),
        )

        // DispatchTicket carries the same identity + digest and survives JSON round-trip.
        val ticket = DispatchTicket(
            dispatchId = "dispatch-1",
            operationId = "op-1",
            role = RunRole.NORMAL,
            config = context.config,
            argsDigest = context.argsDigest,
            createdAtMs = 1_000L,
        )
        assertEquals(ticket, decodeDispatchTicket(encodeDispatchTicket(ticket)))
        assertTrue(ticket.argsDigest.length == 64)
        assertNull(decodeDispatchTicket("{ broken"))
        val ticketDir = java.nio.file.Files.createTempDirectory("engine-ticket-test").toFile()
        try {
            val store = FileDispatchTicketStore(ticketDir)
            assertTrue("Ticket write must commit successfully", store.write(ticket))
            assertEquals(ticket, store.read())
            assertTrue(File(ticketDir, FileDispatchTicketStore.FILE_NAME).isFile)
        } finally {
            ticketDir.deleteRecursively()
        }
    }
}
