package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolPersistence
import io.github.firstagentdev.byezapret.UserStrategyListStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * STEP-I05-5.4: редактируемый список стратегий — persistence с fallback на пинned-стандарт.
 */
class UserStrategyListStoreTest {
    private class FakePersistence(var payload: String? = null) : StrategyPoolPersistence {
        var failWrites = false
        override fun read(): String? = payload
        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            payload = rawJson
            return true
        }
    }

    @Test
    fun userListRoundtripRestoresEntriesInOrder() {
        val fake = FakePersistence()
        val store = UserStrategyListStore(fake)
        val custom = listOf(
            StrategyPoolEntry(id = "u1", name = "Mine", sourceLine = "-f-1", provenance = "clipboard"),
            StrategyPool.entries.first(),
        )
        assertTrue(store.save(custom))
        assertEquals(custom, store.load())

        // отказ записи → false, прежнее содержимое цело
        fake.failWrites = true
        assertFalse(store.save(custom.reversed()))
        fake.failWrites = false
        assertEquals(custom, store.load())
    }

    @Test
    fun absentOrCorruptPayloadFallsBackToPinnedDefaults() {
        assertEquals(StrategyPool.entries, UserStrategyListStore(FakePersistence(null)).load())
        assertEquals(StrategyPool.entries, UserStrategyListStore(FakePersistence("{not json")).load())
        assertEquals(
            StrategyPool.entries,
            UserStrategyListStore(FakePersistence("""{"schemaVersion":99,"strategies":[]}""")).load(),
        )
    }
}
