package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.UserStrategyListStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * STEP-I05-5.4: редактируемый список стратегий — persistence с fallback на пинned-стандарт.
 */
class UserStrategyListStoreTest {
    private class FakePersistence(var payload: String? = null) : JsonPayloadPersistence {
        var failWrites = false
        override fun read(): String? = payload
        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            payload = rawJson
            return true
        }
    }

    @Test
    fun userListRoundtripKeepsTheStandardFirstAndTheOwnLinesAfterThem() {
        val fake = FakePersistence()
        val store = UserStrategyListStore(fake)
        val custom = listOf(
            StrategyPoolEntry(id = "u1", name = "Mine", sourceLine = "-f-1", provenance = "clipboard"),
            StrategyPool.entries.first(),
        )
        val expected = listOf(StrategyPool.entries.first(), custom.first())
        assertTrue(store.save(custom))
        // INV12.7 (владелец, 2026-12-24): порядок задаёт не сохранённый список, а правило —
        // стандартные первыми в своём порядке, свои после них в своём.
        assertEquals(expected, store.load())

        // отказ записи → false, прежнее содержимое цело
        fake.failWrites = true
        assertFalse(store.save(custom.reversed()))
        fake.failWrites = false
        assertEquals(expected, store.load())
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

    /** A list saved by revision 1 loses the broken standard lines, keeps the user's own and gets the new ones. */
    @Test
    fun listSavedWithAnOlderStandardListIsMigratedOnceAndDeletionsStick() {
        val saved = """{"schemaVersion":1,"strategies":[
            {"id":"user-1","name":"Mine","sourceLine":"-s2 -d5","provenance":"clipboard"},
            {"id":"pool-01","name":"Old","sourceLine":"-f-1 -Qr -r1+s -d8+s","provenance":"x"},
            {"id":"pool-03","name":"Edited by user","sourceLine":"-o1 -s7","provenance":"x"},
            {"id":"pool-09","name":"Kept","sourceLine":"-f-1 -n google.com -Qr -r3 -t4","provenance":"x"}]}"""
        val fake = FakePersistence(saved)
        val store = UserStrategyListStore(fake)
        val lines = store.load().map { it.sourceLine }
        val standard = StrategyPool.entries.map { it.sourceLine }
        assertEquals("the standard list first, in its own order", standard, lines.take(standard.size))
        assertEquals("then the user's own lines, in his order", listOf("-s2 -d5", "-o1 -s7"), lines.drop(standard.size))
        assertFalse("-f-1 -Qr -r1+s -d8+s" in lines)

        // Once saved at this revision the list belongs to the user: a deleted line stays deleted.
        val trimmed = store.load().dropLast(1).drop(1)
        assertTrue(store.save(trimmed))
        assertEquals(trimmed, store.load())

        // CT-I07-2.6: a list saved in another order is still shown by method.
        assertTrue(store.save(StrategyPool.entries.reversed()))
        assertEquals(StrategyPool.entries, store.load())
    }
}
