package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigMigration
import io.github.firstagentdev.byezapret.TgConfigNotice
import io.github.firstagentdev.byezapret.TgConfigState
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgConfigValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-23 + rc13: a TG config that cannot be read is not the same as a TG config that was never written,
 * and - the rc13 rule - a config has exactly **one** storage and one owner.
 *
 * The rc12 witnesses pinned the backup-copy contract ("restore before rotate"). rc13 deleted that copy
 * on purpose: it was a second owner of the secret, so a damaged primary could resurrect an *older*
 * secret while the app kept using a newer one, and Telegram kept knocking with the resurrected one.
 * These witnesses now pin the single-owner contract instead: one write per save, no second location,
 * a damaged file yields a named rotation rather than an old value, and the one-time migration from
 * rc12's locations adopts the value, then deletes them.
 */
class TgConfigLoadTest {

    private val oldSecret = "0123456789abcdef0123456789abcdef"

    /** A storage that counts writes and keeps every value it was ever given. */
    private class MemoryStorage(var stored: String? = null) : TgConfigStorage {
        val writes = mutableListOf<String>()
        override fun read(): String? = stored
        override fun write(raw: String) {
            writes += raw
            stored = raw
        }
    }

    private class Fixture {
        val storage = MemoryStorage()
        val store = TgConfigStore(storage = storage)
    }

    private fun json(secret: String = "0123456789abcdef0123456789abcdef", version: Int = 1) = """
        {"schemaVersion":$version,"host":"127.0.0.1","port":1443,"secretHex":"$secret",
         "fakeTlsDomain":null,"h2MediaEnabled":true,"cfDomains":["cf-edge.example.com"]}
    """.trimIndent()

    private fun accepted(raw: String?) = (TgRelayConfigCodec.decode(raw) as TgConfigValidation.Accepted).config

    @Test
    fun firstRunCreatesASecretAndWritesItOnce() {
        val f = Fixture()
        val load = f.store.load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertTrue(load.notices.isEmpty())
        val config = requireNotNull(load.config)
        assertEquals(32, config.secretHex.length)
        assertEquals(1443, config.port)
        assertEquals("one owner means one write, not a primary plus a copy", 1, f.storage.writes.size)
        assertEquals(TgRelayConfigCodec.encode(config), f.storage.stored)
    }

    @Test
    fun aStoredConfigIsLoadedWithoutWritingAnything() {
        val f = Fixture()
        f.storage.stored = json()

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertTrue(load.notices.isEmpty())
        assertEquals(oldSecret, load.config?.secretHex)
        assertTrue("reading must not rewrite: no second owner, no surprise rotation", f.storage.writes.isEmpty())
    }

    /**
     * The rc13 contract change, stated as a witness: a damaged file is *named* and rotated, and no
     * stored copy - of this secret or of the previous one - is left anywhere for a later load to find.
     */
    @Test
    fun aDamagedConfigIssuesANewSecretAndKeepsNoOldCopy() {
        val f = Fixture()
        val damaged = "{\"schemaVersion\":1,\"host\":\"127.0.0.1\",\"port\":1443"
        f.storage.stored = damaged

        val load = f.store.load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals(listOf(TgConfigNotice.SECRET_REGENERATED), load.notices)
        assertNotEquals(oldSecret, load.config?.secretHex)
        assertTrue("the reason reaches the screen as shape, not as truth-claim", load.detail!!.isNotBlank())
        assertEquals("exactly one write replaces the damaged value", 1, f.storage.writes.size)
        assertFalse("the damaged text is not kept as a second secret location", f.storage.writes.contains(damaged))

        // A later load sees the new secret, never the old damaged text.
        assertEquals(load.config, f.store.load().config)
    }

    @Test
    fun anotherSchemaVersionStopsTheLoadAndNeverRotatesTheSecret() {
        val f = Fixture()
        f.storage.stored = json(version = 99)

        val load = f.store.load()

        assertEquals(TgConfigState.OLD_SCHEMA, load.state)
        assertEquals(listOf(TgConfigNotice.OLD_SCHEMA), load.notices)
        assertNull("there is nothing safe to start with", load.config)
        assertFalse(load.canStartRelay)
        assertEquals("the stored secret must survive untouched", json(version = 99), f.storage.stored)
        assertTrue("no silent rotation", f.storage.writes.isEmpty())
    }

    @Test
    fun aLegacyFakeTlsDomainIsDroppedOnceWithANotice() {
        val f = Fixture()
        f.storage.stored = """
            {"schemaVersion":1,"host":"127.0.0.1","port":1443,"secretHex":"$oldSecret",
             "fakeTlsDomain":"example.com","h2MediaEnabled":true,"cfDomains":[]}
        """.trimIndent()

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(listOf(TgConfigNotice.FAKE_TLS_DROPPED), load.notices)
        assertNull(load.config?.fakeTlsDomain)
        assertTrue("the link is dd", load.config!!.toTelegramProxyUri().endsWith("secret=dd$oldSecret"))
        assertFalse("the legacy field is not written back", f.storage.stored!!.contains("example.com"))

        // Second load: nothing left to report.
        assertTrue(f.store.load().notices.isEmpty())
    }

    /** rc13: rotation overwrites the one storage, so the previous secret is not readable afterwards. */
    @Test
    fun savingReplacesTheValueAndLeavesTheOldSecretUnreadable() {
        val f = Fixture()
        val first = requireNotNull(f.store.load().config)
        val rotated = first.copy(secretHex = "ffffffffffffffffffffffffffffffff")
        f.store.save(rotated)

        assertEquals("one write for the new value", 2, f.storage.writes.size)
        assertEquals(rotated, accepted(f.storage.stored))
        assertFalse("the rotated secret is not readable anywhere", f.storage.stored!!.contains(first.secretHex))
        assertEquals(rotated, f.store.load().config)
    }

    /** `peek` is the reader for everybody who is not the owner: no state, no write, no secret minted. */
    @Test
    fun peekNeverTouchesAnything() {
        val f = Fixture()
        assertNull(f.store.peek())
        assertTrue("looking must not create a secret", f.storage.writes.isEmpty())

        f.storage.stored = json()
        assertEquals(oldSecret, f.store.peek()?.secretHex)
        assertTrue(f.storage.writes.isEmpty())

        f.storage.stored = "damaged"
        assertNull(f.store.peek())
        assertEquals("damaged", f.storage.stored)
        assertTrue(f.storage.writes.isEmpty())
    }

    /**
     * rc13 migration: rc12 kept the secret in SharedPreferences and in a backup copy next to the
     * journal. Both are adopted into the one storage and then deleted - the secret moves, it is not
     * duplicated, and the old locations stop being owners.
     */
    @Test
    fun theMigrationAdoptsTheLegacyValueAndDeletesTheOtherOwners() {
        val storage = MemoryStorage()
        var legacy: String? = json()
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { legacy },
            clearLegacy = { legacy = null; legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
        ).run()

        assertEquals(TgConfigMigration.Outcome.ADOPTED, outcome)
        assertNull("the value is moved verbatim - an old schema must stay recognisable", legacy)
        assertEquals(json(), storage.stored)
        assertTrue("the prefs owner is removed", legacyCleared)
        assertTrue("rc12's copy and its sidecar are removed", copiesDeleted)
    }

    @Test
    fun aMigrationNeverOverwritesAConfigThatIsAlreadyInTheNewPlace() {
        val storage = MemoryStorage(json())
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { "{\"schemaVersion\":1,\"secretHex\":\"ffffffffffffffffffffffffffffffff\"}" },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
        ).run()

        assertEquals(TgConfigMigration.Outcome.SINGLE_ALREADY, outcome)
        assertEquals(json(), storage.stored)
        assertEquals("the stale legacy owner is still removed", 0, storage.writes.size)
        assertTrue(legacyCleared)
        assertTrue(copiesDeleted)
    }

    @Test
    fun aMigrationWithNothingToAdoptDeletesNothing() {
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = MemoryStorage(),
            readLegacy = { null },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
        ).run()

        assertEquals(TgConfigMigration.Outcome.EMPTY, outcome)
        assertFalse("a first run must not delete anything", legacyCleared)
        assertFalse(copiesDeleted)
    }
}
