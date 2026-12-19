package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.DispatchCommitState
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val encodedTicket = JSONObject(encodeDispatchTicket(ticket))
        assertEquals("commit proof uses the versioned ticket schema", 2, encodedTicket.optInt("schemaVersion", -1))
        assertEquals("a pre-dispatch ticket is not execution proof", "PREPARED", encodedTicket.getString("commitState"))
        assertTrue("no READY run id exists before the engine receipt", encodedTicket.isNull("committedRunId"))
        assertEquals(ticket, decodeDispatchTicket(encodedTicket.toString()))
        assertTrue(ticket.argsDigest.length == 64)
        assertNull(decodeDispatchTicket("{ broken"))
        assertNull(
            "fractional schema versions are not coerced to a valid proof schema",
            decodeDispatchTicket(JSONObject(encodedTicket.toString()).put("schemaVersion", 2.5).toString()),
        )
        assertNull(
            "fractional creation timestamps are rejected",
            decodeDispatchTicket(JSONObject(encodedTicket.toString()).put("createdAtMs", 1.5).toString()),
        )
        assertNull(
            "fractional committed run ids cannot become a truncated proof",
            decodeDispatchTicket(
                JSONObject(encodedTicket.toString())
                    .put("commitState", "COMMITTED")
                    .put("committedRunId", 2.5)
                    .toString(),
            ),
        )
        val ticketDir = java.nio.file.Files.createTempDirectory("engine-ticket-test").toFile()
        try {
            val store = FileDispatchTicketStore(ticketDir)
            assertTrue("Ticket write must commit successfully", store.write(ticket))
            assertEquals(ticket, store.read())
            assertTrue("repeating the exact prepared write is idempotent", store.write(ticket))
            assertFalse("same dispatch id cannot be rebound to another identity", store.write(ticket.copy(operationId = "other-op")))
            assertTrue(File(ticketDir, FileDispatchTicketStore.FILE_NAME).isFile)
            assertFalse("a stale dispatch cannot commit a different ticket", store.commit("stale-dispatch", 11L))
            assertTrue("matching READY must durably commit the exact run", store.commit(ticket.dispatchId, 11L))
            val committed = ticket.copy(commitState = DispatchCommitState.COMMITTED, committedRunId = 11L)
            assertEquals(committed, store.read())
            assertTrue("repeating the exact commit is idempotent", store.commit(ticket.dispatchId, 11L))
            assertFalse("a committed ticket cannot be rebound to another run", store.commit(ticket.dispatchId, 12L))
            assertFalse("a prepared retry cannot overwrite committed proof", store.write(ticket))
        } finally {
            ticketDir.deleteRecursively()
        }
    }

}
