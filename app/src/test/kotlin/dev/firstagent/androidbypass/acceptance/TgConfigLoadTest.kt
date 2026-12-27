package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigEnvelope
import io.github.firstagentdev.byezapret.TgConfigMigration
import io.github.firstagentdev.byezapret.TgConfigNotice
import io.github.firstagentdev.byezapret.TgConfigState
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-23 + rc13 + rc14: a TG config that cannot be read is not the same as a TG config that was never
 * written, and - the rc14 rule (INV16) - a secret that is no longer current must be impossible to
 * process, while the *current* one must survive a reinstall.
 *
 * The rc12 witnesses pinned the backup-copy contract; rc13 deleted the copy (a second owner that could
 * resurrect an older secret). rc14 keeps the single logical value and restores durability the only way
 * that does not resurrect anything: a durable anchor plus a revision, so "which value is current" is a
 * fact about the bytes and not a guess about which file is more important.
 *
 * The scenarios below are the owner's own: first launch after install, uninstall (data directory
 * deleted), reinstall, update, a damaged file, and the one case where a new secret is unavoidable -
 * and must not be reachable by the client that still holds the old one.
 */
class TgConfigLoadTest {

    private val oldSecret = "0123456789abcdef0123456789abcdef"
    private val newSecret = "ffffffffffffffffffffffffffffffff"

    /** A storage that counts writes and remembers everything it was ever given. */
    private class MemoryStorage(var stored: String? = null) : TgConfigStorage {
        val writes = mutableListOf<String>()
        override fun read(): String? = stored
        override fun write(raw: String) {
            writes += raw
            stored = raw
        }
    }

    private class Fixture {
        val local = MemoryStorage()

        /** The durable anchor (`Android/media/<pkg>`). Null models a device without it. */
        val durable = MemoryStorage()
        val store = TgConfigStore(local = local, durable = durable)
    }

    private fun configJson(secret: String = "0123456789abcdef0123456789abcdef", port: Int = 1443, version: Int = 1) = """
        {"schemaVersion":$version,"host":"127.0.0.1","port":$port,"secretHex":"$secret",
         "fakeTlsDomain":null,"h2MediaEnabled":true,"cfDomains":["cf-edge.example.com"]}
    """.trimIndent()

    private fun accepted(raw: String?): TgRelayConfig {
        val entry = TgConfigEnvelope.decode(raw)
        return (TgRelayConfigCodec.decode(entry?.rawConfig) as TgConfigValidation.Accepted).config
    }

    private fun storedSecret(storage: MemoryStorage): String = accepted(storage.stored).secretHex

    // ---- first launch after install ------------------------------------------------------------

    @Test
    fun theFirstRunAfterInstallCreatesOneSecretInBothLocations() {
        val f = Fixture()
        val load = f.store.load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertTrue(load.notices.isEmpty())
        val config = requireNotNull(load.config)
        assertEquals(32, config.secretHex.length)
        assertEquals("a first run keeps the documented port", 1443, config.port)
        assertEquals("one value, written to both locations", 2, f.local.writes.size + f.durable.writes.size)
        assertEquals("both locations agree byte for byte", f.local.stored, f.durable.stored)
        assertEquals(1, TgConfigEnvelope.decode(f.local.stored)?.rev)
    }

    @Test
    fun aLoadThatFindsOneValueWritesNothing() {
        val f = Fixture()
        f.store.load()
        val writesBefore = f.local.writes.size + f.durable.writes.size

        val again = f.store.load()

        assertEquals(TgConfigState.LOADED, again.state)
        assertTrue(again.notices.isEmpty())
        assertEquals("reading is not writing", writesBefore, f.local.writes.size + f.durable.writes.size)
    }

    // ---- uninstall / reinstall: the owner's scenario -------------------------------------------

    /**
     * Uninstall deletes the app data directory, `noBackupFilesDir` included; `Android/media/<pkg>`
     * survives. The next launch must adopt the durable value - same secret, same link, no second key
     * and therefore no second entry in Telegram.
     */
    @Test
    fun afterAnUninstallTheDurableAnchorBringsTheSameSecretBack() {
        val before = Fixture()
        val original = requireNotNull(before.store.load().config)
        val durableBytes = before.durable.stored

        // Uninstall + install: the app's own storage is gone, the anchor is not.
        val after = Fixture()
        after.durable.stored = durableBytes
        val load = after.store.load()

        assertEquals(TgConfigState.ADOPTED, load.state)
        assertEquals(listOf(TgConfigNotice.ADOPTED_FROM_DURABLE), load.notices)
        assertEquals("the link in Telegram keeps working", original, load.config)
        assertEquals("the local copy is filled from the anchor", original, accepted(after.local.stored))
        assertEquals("nothing was minted", false, after.local.writes.any { it.contains(newSecret) })
    }

    /** An update keeps the data directory: the local copy is current and the anchor is healed to it. */
    @Test
    fun anUpdateKeepsTheSecretAndHealsANeglectedAnchor() {
        val f = Fixture()
        val config = requireNotNull(f.store.load().config)
        // The anchor was not written for some reason (a mounted card, a full disk): stale revision.
        f.durable.stored = TgConfigEnvelope.encode(rev = 1, configJson(secret = newSecret))

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(config, load.config)
        assertEquals(
            "the newer revision wins and the stale one is rewritten, never returned",
            config.secretHex,
            storedSecret(f.durable),
        )
    }

    /** The inverse: the anchor holds the newer value. The local copy must not win by seniority. */
    @Test
    fun theNewerRevisionWinsWhereverItLives() {
        val f = Fixture()
        f.local.stored = TgConfigEnvelope.encode(rev = 2, configJson(secret = oldSecret))
        f.durable.stored = TgConfigEnvelope.encode(rev = 3, configJson(secret = newSecret, port = 1444))

        val load = f.store.load()

        assertEquals(TgConfigState.ADOPTED, load.state)
        assertEquals(newSecret, load.config?.secretHex)
        assertEquals(1444, load.config?.port)
        assertEquals("both locations now carry the winner", newSecret, storedSecret(f.local))
        assertFalse(f.local.stored!!.contains(oldSecret))
    }

    // ---- rotation: only when nothing decodes, and then the listener moves ----------------------

    /**
     * The one case a new secret is unavoidable. It comes with a different port on purpose: the client
     * that still holds the old key knocks on a port nobody listens on and never reaches the handshake
     * at all. That is what makes the storm unreachable instead of merely survivable.
     */
    @Test
    fun aRotationIssuesANewSecretAndMovesTheListenerOffTheOldPort() {
        val f = Fixture()
        f.local.stored = "not json at all"
        f.durable.stored = TgConfigEnvelope.encode(rev = 7, "{ \"broken\": true }")

        val load = f.store.load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals(listOf(TgConfigNotice.SECRET_REGENERATED), load.notices)
        val rotated = requireNotNull(load.config)
        assertNotEquals("a damaged config is replaced, not restored", 1443, rotated.port)
        assertTrue("the rotated port stays inside the documented spread", rotated.port in 1444..1483)
        assertEquals("the revision only goes up", 8, TgConfigEnvelope.decode(f.local.stored)?.rev)
        assertEquals("no old secret survives the rotation", rotated.secretHex, storedSecret(f.durable))
        assertFalse("the old text is not kept anywhere", f.local.stored!!.contains("not json at all"))
    }

    /** A reinstall after a rotation must keep the rotated port too - the link includes it. */
    @Test
    fun aRotatedConfigSurvivesTheNextReinstallWithItsPort() {
        val before = Fixture()
        before.local.stored = "damaged"
        val rotated = requireNotNull(before.store.load().config)

        val after = Fixture()
        after.durable.stored = before.durable.stored
        assertEquals(rotated, after.store.load().config)
    }

    // ---- legacy shapes ------------------------------------------------------------------------

    /** An rc13 bare config (no envelope) is upgraded in place; the secret is untouched. */
    @Test
    fun aLegacyBareConfigIsAdoptedAndUpgraded() {
        val f = Fixture()
        f.local.stored = configJson()

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        assertEquals(1, TgConfigEnvelope.decode(f.local.stored)?.rev)
        assertEquals("the anchor is created from it", oldSecret, storedSecret(f.durable))
    }

    @Test
    fun anotherSchemaVersionStopsTheLoadAndNeverRotatesTheSecret() {
        val f = Fixture()
        f.local.stored = configJson(version = 99)

        val load = f.store.load()

        assertEquals(TgConfigState.OLD_SCHEMA, load.state)
        assertEquals(listOf(TgConfigNotice.OLD_SCHEMA), load.notices)
        assertNull("there is nothing safe to start with", load.config)
        assertFalse(load.canStartRelay)
        assertTrue("the stored secret must survive untouched", f.local.stored!!.contains("\"schemaVersion\":99"))
    }

    @Test
    fun aLegacyFakeTlsDomainIsDroppedOnceWithANotice() {
        val f = Fixture()
        f.local.stored = """
            {"schemaVersion":1,"host":"127.0.0.1","port":1443,"secretHex":"$oldSecret",
             "fakeTlsDomain":"example.com","h2MediaEnabled":true,"cfDomains":[]}
        """.trimIndent()

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(listOf(TgConfigNotice.FAKE_TLS_DROPPED), load.notices)
        assertNull(load.config?.fakeTlsDomain)
        assertTrue("the link is dd", load.config!!.toTelegramProxyUri().endsWith("secret=dd$oldSecret"))
        assertFalse("the legacy field is not written back", f.local.stored!!.contains("example.com"))
        assertTrue(f.store.load().notices.isEmpty())
    }

    // ---- one writer, no second owner ----------------------------------------------------------

    @Test
    fun savingRaisesTheRevisionAndLeavesTheOldSecretUnreadable() {
        val f = Fixture()
        val first = requireNotNull(f.store.load().config)
        val rotated = first.copy(secretHex = newSecret)
        f.store.save(rotated)

        assertEquals(rotated, accepted(f.local.stored))
        assertEquals(rotated, accepted(f.durable.stored))
        assertEquals(2, TgConfigEnvelope.decode(f.local.stored)?.rev)
        assertFalse("the previous secret is not readable anywhere", f.local.stored!!.contains(first.secretHex))
        assertFalse(f.durable.stored!!.contains(first.secretHex))
    }

    /** No anchor on this device: the app still works, on the local copy only. */
    @Test
    fun aDeviceWithoutADurableAnchorStillRuns() {
        val local = MemoryStorage()
        val store = TgConfigStore(local = local, durable = null)

        val load = store.load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertEquals(1, local.writes.size)
        assertEquals(load.config, store.load().config)
    }

    @Test
    fun peekNeverTouchesAnything() {
        val f = Fixture()
        assertNull(f.store.peek())
        assertTrue("looking must not create a secret", f.local.writes.isEmpty() && f.durable.writes.isEmpty())

        val loaded = requireNotNull(f.store.load().config)
        val writes = f.local.writes.size + f.durable.writes.size
        assertEquals(loaded, f.store.peek())
        assertEquals("peek writes nothing, heals nothing", writes, f.local.writes.size + f.durable.writes.size)
    }

    // ---- rc13 migration: rc12's owners are still removed --------------------------------------

    @Test
    fun theMigrationAdoptsTheLegacyValueAndDeletesTheOtherOwners() {
        val storage = MemoryStorage()
        var legacy: String? = configJson()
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
        assertEquals(configJson(), storage.stored)
        assertTrue("the prefs owner is removed", legacyCleared)
        assertTrue("rc12's copy and its sidecar are removed", copiesDeleted)
    }

    @Test
    fun aMigrationNeverOverwritesAConfigThatIsAlreadyInTheNewPlace() {
        val storage = MemoryStorage(configJson())
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { "{\"schemaVersion\":1,\"secretHex\":\"$newSecret\"}" },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
        ).run()

        assertEquals(TgConfigMigration.Outcome.SINGLE_ALREADY, outcome)
        assertEquals(configJson(), storage.stored)
        assertEquals("nothing is written", 0, storage.writes.size)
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
