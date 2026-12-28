package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigEnvelope
import io.github.firstagentdev.byezapret.TgConfigFileStorage
import io.github.firstagentdev.byezapret.TgConfigHolder
import io.github.firstagentdev.byezapret.TgConfigOwnerSources
import io.github.firstagentdev.byezapret.TgConfigSave
import io.github.firstagentdev.byezapret.TgConfigMigration
import io.github.firstagentdev.byezapret.TgConfigNotice
import io.github.firstagentdev.byezapret.TgConfigState
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigText
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgStartConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-23 + rc13 + rc14 + rc15: one TG secret, one file, one owner - and an old secret that cannot be
 * processed.
 *
 * History matters here, because the rules are answers to specific found defects:
 *  - rc12 kept a backup copy and restored it before rotating (a second owner that could resurrect an
 *    older secret);
 *  - rc13 deleted the copy (one owner, but nothing survived an uninstall);
 *  - rc14 added a durable anchor and compared two locations by revision - and the cross-audit of
 *    2026-12-27 found the hole: "highest *decodable* revision" still returns an older value when the
 *    newest bytes are damaged;
 *  - rc15 keeps **one** storage and never falls back. A damaged value is a lost value, and a lost value
 *    rotates the secret *and* the port.
 *
 * The owner's scenarios are the test names: first run after install, uninstall + reinstall, update,
 * damaged value, another schema, and the one case where a new secret is unavoidable.
 */
class TgConfigLoadTest {

    private val oldSecret = "0123456789abcdef0123456789abcdef"
    private val newSecret = "ffffffffffffffffffffffffffffffff"

    private class MemoryStorage(var stored: String? = null) : TgConfigStorage {
        val writes = mutableListOf<String>()
        val reads = mutableListOf<String?>()
        override fun read(): String? {
            reads += stored
            return stored
        }

        override fun write(raw: String) {
            writes += raw
            stored = raw
        }
    }

    /** rc16 (D-rc16-2): a storage whose write fails - the device's "no space / unmounted" case. */
    private class FailingStorage(var stored: String? = null) : TgConfigStorage {
        val writes = mutableListOf<String>()
        override fun read(): String? = stored
        override fun write(raw: String) {
            writes += raw
            throw java.io.IOException("no space left on device")
        }
    }

    /** A broken storage can acknowledge a write without retaining any bytes. */
    private class SilentWriteStorage(var stored: String? = null) : TgConfigStorage {
        val writes = mutableListOf<String>()
        override fun read(): String? = stored
        override fun write(raw: String) {
            writes += raw
            // Deliberately do not assign stored: this models a lost write, not an exception.
        }
    }

    private class ReadFailOnceStorage(var stored: String?) : TgConfigStorage {
        var reads = 0
        val writes = mutableListOf<String>()
        override fun read(): String? {
            reads += 1
            if (reads == 2) throw java.io.IOException("injected read failure")
            return stored
        }
        override fun write(raw: String) {
            writes += raw
            stored = raw
        }
    }

    private class AlwaysFailReadStorage(var stored: String? = null) : TgConfigStorage {
        var reads = 0
        val writes = mutableListOf<String>()
        override fun read(): String? {
            reads += 1
            throw java.io.IOException("injected read failure")
        }
        override fun write(raw: String) {
            writes += raw
            stored = raw
        }
    }

    private fun store(storage: TgConfigStorage, kind: String = TgConfigStore.STORE_ANCHOR) =
        TgConfigStore(storage = storage, storeKind = kind)

    private fun ownerSources(
        local: TgConfigStorage,
        anchor: TgConfigStorage?,
        prefs: String? = null,
        clearPrefs: () -> Unit = {},
        deleteCopies: () -> Unit = {},
        deleteLocal: () -> Boolean = { true },
    ) = TgConfigOwnerSources(
        local = local,
        anchor = anchor,
        readPrefs = { prefs },
        clearPrefs = clearPrefs,
        deleteRc12Copies = deleteCopies,
        deleteLocal = deleteLocal,
    )

    private fun withConfigFile(block: (java.io.File) -> Unit) {
        val directory = java.nio.file.Files.createTempDirectory("tg-config-test").toFile()
        try {
            block(java.io.File(directory, "config.json"))
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun configJson(secret: String = "0123456789abcdef0123456789abcdef", port: Int = 1443, version: Int = 1) = """
        {"schemaVersion":$version,"host":"127.0.0.1","port":$port,"secretHex":"$secret",
         "fakeTlsDomain":null,"h2MediaEnabled":true,"cfDomains":["cf-edge.example.com"]}
    """.trimIndent()

    private fun storedConfig(raw: String?): TgRelayConfig {
        val entry = TgConfigEnvelope.decode(raw)
        return (TgRelayConfigCodec.decode(entry?.rawConfig) as TgConfigValidation.Accepted).config
    }

    // ---- first launch after install ------------------------------------------------------------

    @Test
    fun theFirstRunAfterInstallCreatesOneSecretInOneFile() {
        val storage = MemoryStorage()
        val load = store(storage).load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertTrue(load.notices.isEmpty())
        val config = requireNotNull(load.config)
        assertEquals(32, config.secretHex.length)
        assertEquals("a first run keeps the documented port", 1443, config.port)
        assertTrue(load.canHandoff)
        assertEquals("one value, one write", 1, storage.writes.size)
        assertEquals(1, TgConfigEnvelope.decode(storage.stored)?.rev)
    }

    @Test
    fun aLoadThatFindsAValueWritesNothing() {
        val storage = MemoryStorage()
        store(storage).load()
        val writesBefore = storage.writes.size

        val again = store(storage).load()

        assertEquals(TgConfigState.LOADED, again.state)
        assertTrue(again.notices.isEmpty())
        assertEquals("reading is not writing", writesBefore, storage.writes.size)
    }

    // ---- uninstall / reinstall, update --------------------------------------------------------

    /**
     * Uninstall deletes the app data directory. The store is then constructed on the anchor, which is
     * outside it, so the same value is read straight back - same secret, same link, nothing minted. The
     * *durability itself* is a platform question measured on the device (journal line `config`); this
     * witness pins the store side: an anchor that holds a value is used as it is.
     */
    @Test
    fun anAnchorThatHoldsAValueIsUsedWithoutMintingAnything() {
        val before = MemoryStorage()
        val original = requireNotNull(store(before).load().config)

        val afterUninstall = MemoryStorage(before.stored)
        val load = store(afterUninstall).load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals("the link in Telegram keeps working", original, load.config)
        assertEquals("nothing is minted and nothing is rewritten", 0, afterUninstall.writes.size)
    }

    @Test
    fun anUpdateKeepsTheSecretAndItsPort() {
        val storage = MemoryStorage(TgConfigEnvelope.encode(rev = 4, configJson(port = 1447)))
        val load = store(storage).load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        assertEquals(1447, load.config?.port)
        assertTrue("a current file is read, not rewritten", storage.writes.isEmpty())
    }

    // ---- a value that does not decode: no fallback, rotation, and a moved port -----------------

    /**
     * rc15 answers the cross-audit's counter-example: with two files rc14 could return an older value
     * when the newest bytes were damaged. There is only one file now, and damaged bytes are a **lost**
     * config: a new secret, a different port, and no fallback anywhere.
     */
    @Test
    fun damagedBytesRotateTheSecretAndMoveTheListener() {
        val storage = MemoryStorage("not json at all")

        val load = store(storage).load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals(listOf(TgConfigNotice.SECRET_REGENERATED), load.notices)
        val rotated = requireNotNull(load.config)
        assertNotEquals("a damaged config is replaced, never restored", 1443, rotated.port)
        assertTrue("the rotated port stays inside the documented spread", rotated.port in 1444..1483)
        assertEquals(1, TgConfigEnvelope.decode(storage.stored)?.rev)
        assertFalse("the damaged text is not kept anywhere", storage.stored!!.contains("not json at all"))
    }

    /** An envelope whose inner config is damaged is the same case - and it must not fall back. */
    @Test
    fun aDamagedEnvelopeRotatesAndKeepsTheRevisionGoingUp() {
        val storage = MemoryStorage(TgConfigEnvelope.encode(rev = 7, "{\"schemaVersion\":1,\"port\":\"x\"}"))

        val load = store(storage).load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals("the revision only goes up", 8, TgConfigEnvelope.decode(storage.stored)?.rev)
        assertEquals(load.config, store(storage).load().config)
    }

    /** A rotated config (and its port) is what a later reinstall finds - the pair stays together. */
    @Test
    fun aRotatedConfigSurvivesTheNextReinstallWithItsPort() {
        val damaged = MemoryStorage("damaged")
        val rotated = requireNotNull(store(damaged).load().config)
        assertNotEquals(1443, rotated.port)

        val afterUninstall = MemoryStorage(damaged.stored)
        val load = store(afterUninstall).load()
        assertEquals(rotated, load.config)
        assertEquals(rotated.port, load.config?.port)
    }

    // ---- legacy shapes ------------------------------------------------------------------------

    @Test
    fun aLegacyBareConfigIsUpgradedInPlaceWithoutTouchingTheSecret() {
        val storage = MemoryStorage(configJson())

        val load = store(storage).load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        assertEquals("the revision is added, the secret is not", 1, TgConfigEnvelope.decode(storage.stored)?.rev)
        assertEquals(oldSecret, storedConfig(storage.stored).secretHex)
    }

    @Test
    fun anotherSchemaVersionStopsTheLoadAndNeverRotatesTheSecret() {
        val storage = MemoryStorage(configJson(version = 99))

        val load = store(storage).load()

        assertEquals(TgConfigState.OLD_SCHEMA, load.state)
        assertEquals(listOf(TgConfigNotice.OLD_SCHEMA), load.notices)
        assertNull("there is nothing safe to start with", load.config)
        assertFalse(load.canStartRelay)
        assertTrue("nothing is written", storage.writes.isEmpty())
        assertTrue("the stored secret must survive untouched", storage.stored!!.contains("\"schemaVersion\":99"))
    }

    @Test
    fun aLegacyFakeTlsDomainIsDroppedOnceWithANotice() {
        val storage = MemoryStorage(
            """
            {"schemaVersion":1,"host":"127.0.0.1","port":1443,"secretHex":"$oldSecret",
             "fakeTlsDomain":"example.com","h2MediaEnabled":true,"cfDomains":[]}
            """.trimIndent(),
        )

        val load = store(storage).load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(listOf(TgConfigNotice.FAKE_TLS_DROPPED), load.notices)
        assertNull(load.config?.fakeTlsDomain)
        assertTrue("the link is dd", load.config!!.toTelegramProxyUri().endsWith("secret=dd$oldSecret"))
        assertFalse("the legacy field is not written back", storage.stored!!.contains("example.com"))
        assertTrue(store(storage).load().notices.isEmpty())
    }

    // ---- one writer, no second owner ----------------------------------------------------------

    @Test
    fun savingRaisesTheRevisionAndLeavesTheOldSecretUnreadable() {
        val storage = MemoryStorage()
        val first = requireNotNull(store(storage).load().config)
        val rotated = first.copy(secretHex = newSecret)
        store(storage).save(rotated)

        assertEquals(rotated, storedConfig(storage.stored))
        assertFalse("the previous secret is not readable anywhere", storage.stored!!.contains(first.secretHex))
        assertEquals(2, TgConfigEnvelope.decode(storage.stored)?.rev)
    }

    @Test
    fun peekNeverTouchesAnything() {
        val storage = MemoryStorage()
        assertNull(store(storage).peek())
        assertTrue("looking must not create a secret", storage.writes.isEmpty())

        val loaded = requireNotNull(store(storage).load().config)
        val writes = storage.writes.size
        assertEquals(loaded, store(storage).peek())
        assertEquals("peek writes nothing", writes, storage.writes.size)

        storage.stored = "damaged"
        assertNull(store(storage).peek())
        assertEquals("damaged", storage.stored)
        assertEquals(writes, storage.writes.size)
    }

    /**
     * rc15 (the cross-audit's finding): the service must not be able to start from an intent. No store,
     * no run - even when a valid config arrives in the intent.
     */
    @Test
    fun aRunNeedsTheStoreAndNothingElseAuthorisesIt() {
        val fromIntent = (TgRelayConfigCodec.decode(configJson(secret = newSecret)) as TgConfigValidation.Accepted).config
        assertNull("an intent config is not a reason to run", TgStartConfig.resolve(stored = null))
        assertNotEquals(fromIntent.secretHex, "00")

        val stored = (TgRelayConfigCodec.decode(configJson()) as TgConfigValidation.Accepted).config
        assertEquals("the store's value is what runs", stored, TgStartConfig.resolve(stored))
    }

    // ---- migrations: rc12 -> rc13, rc13/rc14 -> rc15 ------------------------------------------

    @Test
    fun thePrefsMigrationAdoptsTheLegacyValueAndDeletesTheOtherOwners() {
        val storage = MemoryStorage()
        var legacy: String? = configJson()
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { legacy },
            clearLegacy = { legacy = null; legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.ADOPTED, outcome)
        assertNull("the value is moved verbatim - an old schema must stay recognisable", legacy)
        assertEquals(configJson(), storage.stored)
        assertTrue("the prefs owner is removed", legacyCleared)
        assertTrue("rc12's copy and its sidecar are removed", copiesDeleted)
    }

    /** rc15: rc13/rc14's local copy is moved into the anchor and then deleted - one file afterwards. */
    @Test
    fun theLocalCopyIsMovedIntoTheAnchorAndThenDeleted() {
        val local = MemoryStorage(configJson(port = 1447))
        val anchor = MemoryStorage()
        var localDeleted = false

        val outcome = TgConfigMigration(
            storage = anchor,
            readLegacy = { local.stored },
            clearLegacy = { localDeleted = true; local.stored = null },
            deleteLegacyCopies = {},
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.ADOPTED, outcome)
        assertEquals(configJson(port = 1447), anchor.stored)
        assertTrue("the second file is gone, not kept as a copy", localDeleted)
        assertNull(local.stored)
    }

    @Test
    fun aMigrationNeverOverwritesAnAnchorThatAlreadyHoldsAValue() {
        val storage = MemoryStorage(configJson())
        var legacyCleared = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { "{\"schemaVersion\":1,\"secretHex\":\"$newSecret\"}" },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = {},
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.SINGLE_ALREADY, outcome)
        assertEquals(configJson(), storage.stored)
        assertEquals("nothing is written", 0, storage.writes.size)
        assertTrue("the stale legacy owner is still removed", legacyCleared)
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
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.EMPTY, outcome)
        assertFalse("a first run must not delete anything", legacyCleared)
        assertFalse(copiesDeleted)
    }

    @Test
    fun anUnreadableMigrationTargetPreservesEveryOwner() {
        val storage = AlwaysFailReadStorage("unreadable target")
        var legacyReads = 0
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = {
                legacyReads += 1
                configJson()
            },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.UNREADABLE, outcome)
        assertEquals("an uncertain target must not trigger adoption", 0, legacyReads)
        assertFalse(legacyCleared)
        assertFalse(copiesDeleted)
        assertTrue(storage.writes.isEmpty())
        assertEquals("unreadable target", storage.stored)
    }

    @Test
    fun anUnreadableLegacyOwnerPreventsMigrationCleanup() {
        val storage = MemoryStorage(configJson())
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = storage,
            readLegacy = { throw java.io.IOException("injected legacy read failure") },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.UNREADABLE, outcome)
        assertFalse(legacyCleared)
        assertFalse(copiesDeleted)
        assertTrue(storage.writes.isEmpty())
        assertEquals(configJson(), storage.stored)
    }

    // ---- D-rc16-3 (RC14-05): a file is a value only when it decodes --------------------------

    @Test
    fun aMigrationOverGarbageStillMovesTheRealCleanValue() {
        val anchor = MemoryStorage("not json at all")
        var legacy: String? = configJson(port = 1447)
        var legacyCleared = false

        val outcome = TgConfigMigration(
            storage = anchor,
            readLegacy = { legacy },
            clearLegacy = { legacy = null; legacyCleared = true },
            deleteLegacyCopies = {},
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals("garbage is not already-migrated", TgConfigMigration.Outcome.ADOPTED, outcome)
        assertEquals(configJson(port = 1447), anchor.stored)
        assertTrue("the legacy owner goes away only after the move", legacyCleared)
        assertNull(legacy)
    }

    @Test
    fun aMigrationWhereNothingDecodesDeletesNothing() {
        val anchor = MemoryStorage("not json at all")
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = anchor,
            readLegacy = { "{not json either" },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.EMPTY, outcome)
        assertFalse("no readable value anywhere: every byte stays for diagnosis", legacyCleared)
        assertFalse(copiesDeleted)
        assertEquals("the garbage is not overwritten either", "not json at all", anchor.stored)
    }

    @Test
    fun aMigrationNeverOverwritesAValueOfAnotherSchema() {
        val anchor = MemoryStorage("{\"schemaVersion\":99,\"secretHex\":\"" + newSecret + "\"}")
        var legacyCleared = false

        val outcome = TgConfigMigration(
            storage = anchor,
            readLegacy = { configJson() },
            clearLegacy = { legacyCleared = true },
            deleteLegacyCopies = {},
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(
            "another schema is a value: the store refuses to rotate it, the screen asks the owner",
            TgConfigMigration.Outcome.SINGLE_ALREADY,
            outcome,
        )
        assertTrue(legacyCleared)
    }

    @Test
    fun aReadFailureDuringLoadDoesNotMintOrWrite() {
        val originalRaw = TgConfigEnvelope.encode(rev = 4, configJson())
        val storage = AlwaysFailReadStorage(originalRaw)
        var generated = 0
        val subject = TgConfigStore(
            storage = storage,
            generateSecret = {
                generated += 1
                newSecret
            },
        )

        val load = subject.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull("an uncertain read has no config to authorize", load.config)
        assertFalse(load.canStartRelay)
        assertFalse(load.persisted)
        assertEquals(listOf(TgConfigNotice.READ_FAILED), load.notices)
        assertEquals("the failed read is not retried as a write", 1, storage.reads)
        assertTrue(storage.writes.isEmpty())
        assertEquals("no secret was generated", 0, generated)
        assertEquals("the in-memory revision is unchanged", 0, subject.revision())
        assertEquals(originalRaw, storage.stored)
    }

    // ---- D-rc16-2 (RC14-13, owner decision): a write failure is reported, not fatal --------------

    @Test
    fun aFirstRunThatCannotBeWrittenStillRunsAndSaysSo() {
        val storage = FailingStorage()

        val load = store(storage).load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertFalse("the caller is told the value did not land", load.persisted)
        assertFalse("an ephemeral config must not be handed to Telegram", load.canHandoff)
        assertEquals(listOf(TgConfigNotice.PERSIST_FAILED), load.notices)
        assertEquals("the run continues with the secret it has", 1443, load.config?.port)
        assertEquals(32, load.config?.secretHex?.length)
        assertEquals(1, storage.writes.size)
    }

    @Test
    fun aDamagedConfigThatCannotBeRewrittenStillRotatesAndSaysSo() {
        val storage = FailingStorage("not json at all")

        val load = store(storage).load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals(
            listOf(TgConfigNotice.SECRET_REGENERATED, TgConfigNotice.PERSIST_FAILED),
            load.notices,
        )
        assertFalse(load.persisted)
        assertFalse(load.canHandoff)
        assertTrue(load.config!!.port in 1444..1483)
    }

    @Test
    fun anUpgradeThatCannotBeWrittenKeepsTheSecretAndSaysSo() {
        val storage = FailingStorage(configJson())
        val subject = store(storage)

        val load = subject.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        assertFalse(load.persisted)
        assertEquals(listOf(TgConfigNotice.PERSIST_FAILED), load.notices)
        // Same instance on purpose: the in-memory revision must not advance past bytes that never landed.
        assertEquals("the revision is not raised when the bytes did not land", 0, subject.revision())
    }

    /** RC18-N1: a successful explicit save is the only outcome that may drive UI success/restart. */
    @Test
    fun anExplicitSaveDistinguishesSavedFromPersistFailed() {
        val storage = MemoryStorage()
        val subject = store(storage)
        val original = requireNotNull(subject.load().config)
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val saved = TgConfigSave.save(subject, updated)

        assertEquals(TgConfigSave.Saved(updated), saved)
        assertEquals(updated, subject.peek())
    }

    /** A failed write returns the retained value, never a false Saved result. */
    @Test
    fun aFailedExplicitSaveReturnsTheRetainedConfig() {
        val storage = FailingStorage(TgConfigEnvelope.encode(rev = 4, configJson()))
        val subject = store(storage)
        val original = requireNotNull(subject.load().config)
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val failed = TgConfigSave.save(subject, updated)

        assertTrue(failed is TgConfigSave.PersistFailed)
        assertEquals(original, (failed as TgConfigSave.PersistFailed).current)
        assertEquals(original, subject.peek())
        assertEquals(1, storage.writes.size)
    }

    @Test
    fun anAcknowledgedButMissingWriteIsNotReportedAsSaved() {
        val originalRaw = TgConfigEnvelope.encode(rev = 4, configJson())
        val storage = SilentWriteStorage(originalRaw)
        val subject = store(storage)
        val original = requireNotNull(subject.load().config)
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val result = TgConfigSave.save(subject, updated)

        assertTrue(result is TgConfigSave.PersistFailed)
        assertEquals(original, (result as TgConfigSave.PersistFailed).current)
        assertEquals(originalRaw, storage.stored)
        assertEquals(1, storage.writes.size)
        assertEquals("a lost write must not advance the in-memory revision", 4, subject.revision())
    }

    @Test
    fun aReadFailureDuringSaveDoesNotOverwriteTheLastGoodConfig() {
        val originalRaw = TgConfigEnvelope.encode(rev = 4, configJson())
        val storage = ReadFailOnceStorage(originalRaw)
        val subject = store(storage)
        val original = requireNotNull(subject.load().config)
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val result = TgConfigSave.save(subject, updated)

        assertTrue(result is TgConfigSave.PersistFailed)
        assertEquals(original, (result as TgConfigSave.PersistFailed).current)
        assertEquals(originalRaw, storage.stored)
        assertTrue("a failed read must not become a write", storage.writes.isEmpty())
    }

    /** RC18 durability: an fsync failure must not become a false Saved result or replace the old bytes. */
    @Test
    fun aFailedFileSyncRetainsTheLastGoodConfig() = withConfigFile { target ->
        val originalRaw = TgConfigEnvelope.encode(rev = 4, configJson())
        target.writeText(originalRaw)
        val original = storedConfig(originalRaw)
        val storage = TgConfigFileStorage(
            target,
            sync = { throw java.io.IOException("injected fsync failure") },
            replace = { next, destination -> next.renameTo(destination) },
        )
        val subject = store(storage)
        assertEquals(original, requireNotNull(subject.load().config))
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val result = TgConfigSave.save(subject, updated)

        assertTrue(result is TgConfigSave.PersistFailed)
        assertEquals(original, (result as TgConfigSave.PersistFailed).current)
        assertEquals(originalRaw, target.readText())
    }

    /** A failed replacement must not delete the previous value before reporting the failure. */
    @Test
    fun aFailedFileReplacementRetainsTheLastGoodConfig() = withConfigFile { target ->
        val originalRaw = TgConfigEnvelope.encode(rev = 4, configJson())
        target.writeText(originalRaw)
        val original = storedConfig(originalRaw)
        val storage = TgConfigFileStorage(
            target,
            sync = {},
            replace = { _, _ -> false },
        )
        val subject = store(storage)
        assertEquals(original, requireNotNull(subject.load().config))
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))

        val result = TgConfigSave.save(subject, updated)

        assertTrue(result is TgConfigSave.PersistFailed)
        assertEquals(original, (result as TgConfigSave.PersistFailed).current)
        assertEquals(originalRaw, runCatching { target.readText() }.getOrNull())
    }

    @Test
    fun aFilePathThatCannotBeReadIsNotTreatedAsFirstRun() = withConfigFile { target ->
        assertTrue("the fixture makes the existing path unreadable as a regular file", target.mkdir())

        val load = store(TgConfigFileStorage(target)).load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull(load.config)
        assertEquals(listOf(TgConfigNotice.READ_FAILED), load.notices)
        assertFalse(load.persisted)
    }

    /** The production file operations retain a checked success path as well as the failure witnesses. */
    @Test
    fun fileStorageReplacesTheConfigAndLeavesNoTempFile() = withConfigFile { target ->
        target.writeText("old")

        TgConfigFileStorage(target).write("new")

        assertEquals("new", target.readText())
        assertFalse(java.io.File(target.path + ".tmp").exists())
    }

    @Test
    fun peekReadFailureIsNotConfirmedAbsence() {
        val storage = AlwaysFailReadStorage()
        val subject = store(storage)

        val peek = runCatching { subject.peek() }

        assertTrue("an I/O failure must remain visible to the caller", peek.isFailure)
        assertEquals(1, storage.reads)
        assertTrue(storage.writes.isEmpty())
        assertEquals(0, subject.revision())
    }

    @Test
    fun aFailedExplicitSaveReportsAnUnreadableRetainedValue() {
        val original = (TgRelayConfigCodec.decode(configJson()) as TgConfigValidation.Accepted).config
        val updated = original.copy(cfDomains = listOf("new-edge.example.com"))
        val storage = AlwaysFailReadStorage(TgConfigEnvelope.encode(rev = 4, configJson()))

        val result = TgConfigSave.save(store(storage), updated)

        assertTrue(result is TgConfigSave.PersistFailed)
        val failure = result as TgConfigSave.PersistFailed
        assertTrue("null must not be presented as a confirmed absent owner", failure.readFailed)
        assertNull(failure.current)
        assertTrue("neither the save nor its recovery read may write", storage.writes.isEmpty())
    }

    @Test
    fun aFailedMigrationWritePreservesTheLegacyOwner() {
        val target = FailingStorage()
        var legacy: String? = configJson()
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = target,
            readLegacy = { legacy },
            clearLegacy = { legacy = null; legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.UNREADABLE, outcome)
        assertEquals("the valid legacy value was not deleted after a failed adoption", configJson(), legacy)
        assertFalse(legacyCleared)
        assertFalse(copiesDeleted)
        assertNull(target.stored)
        assertEquals(1, target.writes.size)
    }

    @Test
    fun anUnreadableAnchorMigrationSelectsAStoreThatCannotMint() {
        val local = MemoryStorage(configJson())
        val anchor = AlwaysFailReadStorage()
        var localDeleted = false
        val selected = TgConfigHolder.buildForTests(
            ownerSources(local, anchor, deleteLocal = { localDeleted = true; true }),
        )

        val load = selected.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull(load.config)
        assertFalse(load.persisted)
        assertEquals(TgConfigStore.STORE_ANCHOR, selected.storeKind)
        assertFalse("the legacy local owner must remain", localDeleted)
        assertEquals(configJson(), local.stored)
        assertTrue(anchor.writes.isEmpty())
    }

    @Test
    fun anUnreadableLocalMigrationDoesNotTouchTheAnchor() {
        val local = AlwaysFailReadStorage(configJson())
        val anchor = MemoryStorage(configJson(secret = newSecret))
        val selected = TgConfigHolder.buildForTests(ownerSources(local, anchor))

        val load = selected.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertEquals(TgConfigStore.STORE_LOCAL, selected.storeKind)
        assertTrue("the anchor migration must not start after the local owner is uncertain", anchor.reads.isEmpty())
        assertEquals(configJson(secret = newSecret), anchor.stored)
        assertEquals(configJson(), local.stored)
    }

    @Test
    fun aFailedAnchorAdoptionDoesNotDeleteTheLocalOwnerOrMint() {
        val local = MemoryStorage(configJson())
        val anchor = FailingStorage()
        var localDeleted = false
        val selected = TgConfigHolder.buildForTests(
            ownerSources(local, anchor, deleteLocal = { localDeleted = true; true }),
        )

        val load = selected.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull(load.config)
        assertFalse(localDeleted)
        assertEquals(configJson(), local.stored)
        assertNull(anchor.stored)
        assertEquals(1, anchor.writes.size)
    }

    @Test
    fun aFailedMigrationCleanupIsReportedWithoutDeletingTheLegacyValue() {
        val target = MemoryStorage(configJson())
        var legacy: String? = configJson(secret = newSecret)
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = target,
            readLegacy = { legacy },
            clearLegacy = { throw java.io.IOException("injected cleanup failure") },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.CLEANUP_FAILED, outcome)
        assertEquals(configJson(secret = newSecret), legacy)
        assertFalse(copiesDeleted)
        assertEquals(configJson(), target.stored)
    }

    @Test
    fun aMismatchedMigrationWritePreservesTheLegacyOwner() {
        val target = object : TgConfigStorage {
            var stored: String? = null
            override fun read(): String? = stored
            override fun write(raw: String) {
                // Acknowledge the write but replace it with a different valid value.
                stored = configJson(secret = newSecret)
            }
        }
        var legacy: String? = configJson()
        var legacyCleared = false
        var copiesDeleted = false

        val outcome = TgConfigMigration(
            storage = target,
            readLegacy = { legacy },
            clearLegacy = { legacy = null; legacyCleared = true },
            deleteLegacyCopies = { copiesDeleted = true },
            isUsable = TgConfigText::isConfigValue,
        ).run()

        assertEquals(TgConfigMigration.Outcome.UNREADABLE, outcome)
        assertEquals(configJson(), legacy)
        assertFalse(legacyCleared)
        assertFalse(copiesDeleted)
        assertEquals(configJson(secret = newSecret), target.stored)
    }

    @Test
    fun aFailedHolderCleanupDoesNotAuthorizeAnotherMigrationOrHandoff() {
        val local = MemoryStorage(configJson())
        val anchor = MemoryStorage(configJson(secret = newSecret))
        val selected = TgConfigHolder.buildForTests(
            ownerSources(
                local = local,
                anchor = anchor,
                clearPrefs = { throw java.io.IOException("injected cleanup failure") },
            ),
        )

        val load = selected.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull("a cleanup failure is not permission to authorize a handoff", load.config)
        assertFalse(load.canHandoff)
        assertFalse(load.persisted)
        assertTrue("the local owner remains for diagnosis", local.stored == configJson())
        assertTrue("the anchor migration must not start after uncertain local cleanup", anchor.reads.isEmpty())
        assertTrue(anchor.writes.isEmpty())
    }

    @Test
    fun readOnlyHolderPeekDoesNotRunMigrationCallbacks() {
        val local = MemoryStorage(configJson())
        val anchor = MemoryStorage()
        var prefsReads = 0
        var prefsCleared = false
        var copiesDeleted = false
        var localDeleted = false
        val sources = TgConfigOwnerSources(
            local = local,
            anchor = anchor,
            readPrefs = {
                prefsReads += 1
                configJson(secret = newSecret)
            },
            clearPrefs = { prefsCleared = true },
            deleteRc12Copies = { copiesDeleted = true },
            deleteLocal = { localDeleted = true; true },
        )

        val peeked = TgConfigHolder.peekForTests(sources)

        assertNull("an empty anchor is not a reason to adopt the local secret during a peek", peeked)
        assertEquals(0, prefsReads)
        assertFalse(prefsCleared)
        assertFalse(copiesDeleted)
        assertFalse(localDeleted)
        assertTrue("the non-selected local owner is not read or changed", local.reads.isEmpty())
        assertEquals(1, anchor.reads.size)
        assertTrue(anchor.writes.isEmpty())
    }
}
