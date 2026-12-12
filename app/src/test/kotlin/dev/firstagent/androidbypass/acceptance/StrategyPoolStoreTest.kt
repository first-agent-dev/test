package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.PoolSteppingState
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolPersistence
import io.github.firstagentdev.byezapret.StrategyPoolStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I05-3.1: a static audited TCP-only pool (8–12 presets, curation bans
 * `-a`/udp-fake, `-A` fallback groups, `-S`, listener/file options) plus
 * stepping state keyed by `(NetworkType, activeDomainSetHash, engineRevision)`
 * and persisted atomically; a profile change starts a fresh position.
 */
class StrategyPoolStoreTest {
    private class FakePersistence(
        var payload: String? = null,
        var failWrites: Boolean = false,
    ) : StrategyPoolPersistence {
        override fun read(): String? = payload

        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            payload = rawJson
            return true
        }
    }

    private val profile = PoolProfileKey(
        networkType = NetworkType.WIFI,
        activeDomainSetHash = "scope-hash-a",
        engineRevision = ByedpiCliImporter.ENGINE_REVISION,
    )

    private fun curationBanned(token: String): Boolean = when {
        token == "-A" || token.startsWith("-A") || token == "--auto" -> true
        token == "-a" || Regex("-a\\d*").matches(token) || token.startsWith("--udp-fake") -> true
        token == "-S" || token == "--md5sig" ||
            token == "-u" || token == "-y" || token == "-L" ||
            token == "-j" || token == "--ipset" -> true
        else -> false
    }

    @Test
    fun poolShipsEightToTwelveAuditedPresetsThatAllImportCleanly() {
        val entries = StrategyPool.entries
        assertTrue("pool size must be 8..12, got ${entries.size}", entries.size in 8..12)
        assertEquals("ids must be unique", entries.size, entries.map { it.id }.toSet().size)
        assertEquals("lines must be unique", entries.size, entries.map { it.sourceLine }.toSet().size)
        entries.forEachIndexed { index, entry ->
            assertEquals("pool id must be pool-NN in order", "pool-%02d".format(index + 1), entry.id)
            assertTrue("provenance required for ${entry.id}", entry.provenance.isNotBlank())
            val banned = entry.sourceLine.split(Regex("\\s+")).filter(::curationBanned)
            assertTrue("curation bans (TCP-only, single group) violated in ${entry.id}: $banned", banned.isEmpty())
            when (val result = ByedpiCliImporter.parse(entry.sourceLine)) {
                is ImportResult.Rejected ->
                    throw AssertionError("pool ${entry.id} must import cleanly: ${result.message}")
                is ImportResult.Accepted ->
                    assertTrue(
                        "pool ${entry.id} must import without cap warnings: ${result.preset.warnings}",
                        result.preset.warnings.isEmpty(),
                    )
            }
        }
    }

    @Test
    fun networkTypeClassifiesTransportListsDeterministically() {
        // Pure transport-list classification (CT-I05-3.1): wifi wins, else cellular, else OTHER.
        assertEquals(NetworkType.WIFI, NetworkType.classify(listOf("wifi", "cellular")))
        assertEquals(NetworkType.CELLULAR, NetworkType.classify(listOf("cellular")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(listOf("ethernet")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(emptyList()))
        // VPN-active callers pass the *underlying* transports; the VPN transport
        // itself never classifies — an unknown-only list falls back to OTHER.
        assertEquals(NetworkType.WIFI, NetworkType.classify(listOf("vpn", "wifi")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(listOf("vpn")))
    }

    @Test
    fun steppingStateIsProfileKeyedAndProfileChangeStartsFresh() {
        val persistence = FakePersistence()
        assertTrue(
            StrategyPoolStore(persistence).write(
                profile,
                PoolSteppingState(cursor = 5, lastGoodId = "pool-05", lastGoodLine = "-o1"),
            ),
        )
        val reloaded = StrategyPoolStore(persistence).read(profile)
        assertEquals(5, reloaded.cursor)
        assertEquals("pool-05", reloaded.lastGoodId)
        assertEquals("-o1", reloaded.lastGoodLine)

        // A profile change (network flip) starts a fresh position deterministically.
        val flipped = PoolProfileKey(NetworkType.CELLULAR, "scope-hash-a", ByedpiCliImporter.ENGINE_REVISION)
        val fresh = StrategyPoolStore(persistence).read(flipped)
        assertEquals(0, fresh.cursor)
        assertNull(fresh.lastGoodId)
        assertNull(fresh.lastGoodLine)

        // The original profile's committed state stays untouched by the fresh read.
        assertEquals(5, StrategyPoolStore(persistence).read(profile).cursor)
    }

    @Test
    fun steppingStateRoundTripsAtomicallyAndCorruptOrFailedWriteYieldsLastGood() {
        val persistence = FakePersistence()
        val store = StrategyPoolStore(persistence)
        assertTrue(store.write(profile, PoolSteppingState(cursor = 3, lastGoodId = "pool-03", lastGoodLine = "-f-1")))

        // A failed atomic write never clobbers the previously committed state.
        persistence.failWrites = true
        assertFalse(store.write(profile, PoolSteppingState(cursor = 9)))
        persistence.failWrites = false
        assertEquals(3, store.read(profile).cursor)

        // A corrupt payload degrades to a fresh state instead of crashing.
        persistence.payload = "{ not json"
        val fresh = store.read(profile)
        assertEquals(0, fresh.cursor)
        assertNull(fresh.lastGoodId)
        assertNull(fresh.lastGoodLine)
    }
}
