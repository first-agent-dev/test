package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigAdopt
import io.github.firstagentdev.byezapret.TgConfigAdoptSources
import io.github.firstagentdev.byezapret.TgConfigEnvelope
import io.github.firstagentdev.byezapret.TgConfigFileStorage
import io.github.firstagentdev.byezapret.TgConfigHolder
import io.github.firstagentdev.byezapret.TgConfigSave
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
 * CZ-23 + rc13-rc15, SLICE-I07-23 (INV16 v2 + INV18): one TG secret, one private file, one owner -
 * and an old secret that cannot be processed.
 *
 * History matters here, because the rules are answers to specific found defects:
 *  - rc12 kept a backup copy and restored it before rotating (a second owner that could resurrect an
 *    older secret);
 *  - rc13 deleted the copy (one owner, but nothing survived an uninstall);
 *  - rc14 added a durable anchor and compared two locations by revision - and the cross-audit of
 *    2026-12-27 found the hole: "highest *decodable* revision" still returns an older value when the
 *    newest bytes are damaged;
 *  - rc15 kept **one** storage (the anchor) and never fell back. A damaged value was a lost value,
 *    and a lost value rotated the secret *and* moved the port inside a small cyclic band;
 *  - SLICE-I07-23 demolishes the two-location mechanism: the anchor's uninstall survival never
 *    materialised on the owner's device, and a reinstall instead minted a new secret on the old
 *    port 1443 - the two-entries-one-port collision. INV16 v2 keeps exactly one private file
 *    (same-key updates preserve it for free; uninstall preservation is abandoned), adopts the exact
 *    rc18 legacy value once into it, and mints fresh ports from a wide range disjoint from the
 *    historical 1443-1483 band (INV18).
 *
 * The owner's scenarios are the test names: first run after install, update, damaged value,
 * another schema, the one-time adoption, and the one case where a new secret is unavoidable.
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

    private fun store(storage: TgConfigStorage) = TgConfigStore(storage = storage)

    private fun adoptSources(
        private: TgConfigStorage,
        legacy: String? = null,
        readLegacy: () -> String? = { legacy },
        cleanupAdopted: () -> Unit = {},
    ) = TgConfigAdoptSources(
        private = private,
        readLegacy = readLegacy,
        cleanupAdopted = cleanupAdopted,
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
        assertTrue("a first run mints a wide-range port (INV18)", config.port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
        assertTrue("a first run never reuses the historical band", config.port !in TgConfigStore.HISTORY_MIN..TgConfigStore.HISTORY_MAX)
        assertTrue(load.canHandoff)
        assertEquals("one value, one write", 1, storage.writes.size)
        assertEquals(1, TgConfigEnvelope.decode(storage.stored)?.rev)
    }

    /** CT-I07-23.5 (INV18): a fresh mint chooses its port outside the historical 1443-1483 band. */
    @Test
    fun freshMintChoosesPortOutsideHistoricalRange() {
        val load = store(MemoryStorage()).load()

        assertEquals(TgConfigState.CREATED, load.state)
        val port = load.config!!.port
        assertTrue("a fresh mint lands in the wide range", port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
        assertTrue("a fresh mint never lands in the historical band", port !in TgConfigStore.HISTORY_MIN..TgConfigStore.HISTORY_MAX)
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
     * SLICE-I07-23 (INV16 v2): a same-key update keeps the private file, so a new store instance on
     * the same file reads the same value straight back - same secret, same link, nothing minted.
     * (The rc15 anchor framing of this witness died with the anchor; the store-side fact is the same:
     * a file that holds a value is used as it is.)
     */
    @Test
    fun anAnchorThatHoldsAValueIsUsedWithoutMintingAnything() {
        val before = MemoryStorage()
        val original = requireNotNull(store(before).load().config)

        val afterUpdate = MemoryStorage(before.stored)
        val load = store(afterUpdate).load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals("the link in Telegram keeps working", original, load.config)
        assertEquals("nothing is minted and nothing is rewritten", 0, afterUpdate.writes.size)
    }

    @Test
    fun validPrivateLoadKeepsSecretAndPortAndWritesNothing() {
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
        assertTrue("the rotated port is minted from the wide range (INV18)", rotated.port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
        assertTrue("the rotated port never recollides with the historical band", rotated.port !in TgConfigStore.HISTORY_MIN..TgConfigStore.HISTORY_MAX)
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
    fun aRotatedConfigKeepsItsPortInANewStoreInstance() {
        val damaged = MemoryStorage("damaged")
        val rotated = requireNotNull(store(damaged).load().config)
        assertNotEquals(1443, rotated.port)

        val afterUpdate = MemoryStorage(damaged.stored)
        val load = store(afterUpdate).load()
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

    // ---- SLICE-I07-23 (INV16 v2): one-time adoption of the exact legacy value ------------------

    /** CT-I07-23.3 (INV16 v2): the one-time adoption fires for an empty AND for a damaged private file. */
    @Test
    fun adoptLegacyValueWhenPrivateIsEmptyOrDamaged() {
        val legacy = configJson(port = 1447)
        val empty = MemoryStorage()
        assertEquals(TgConfigAdopt.Outcome.ADOPTED, TgConfigAdopt(empty) { legacy }.run())
        assertEquals(legacy, empty.stored)
        val damaged = MemoryStorage("not json at all")
        assertEquals(TgConfigAdopt.Outcome.ADOPTED, TgConfigAdopt(damaged) { legacy }.run())
        assertEquals(legacy, damaged.stored)
    }

    @Test
    fun adoptMovesTheLegacyValueVerbatimIntoAnEmptyPrivateFile() {
        val private = MemoryStorage()
        val legacy = configJson(port = 1447)

        val outcome = TgConfigAdopt(private) { legacy }.run()

        assertEquals(TgConfigAdopt.Outcome.ADOPTED, outcome)
        assertEquals("the exact bytes move - secret, port and revision together", legacy, private.stored)
    }

    @Test
    fun adoptNeverOverwritesAUsablePrivateValue() {
        val private = MemoryStorage(configJson())
        var legacyReads = 0

        val outcome = TgConfigAdopt(private) {
            legacyReads += 1
            configJson(secret = newSecret)
        }.run()

        assertEquals(TgConfigAdopt.Outcome.ALREADY_PRIVATE, outcome)
        assertEquals("a usable private value is never even compared with legacy", 0, legacyReads)
        assertTrue(private.writes.isEmpty())
        assertEquals(configJson(), private.stored)
    }

    /** An old-schema private value is still a value: adoption must not overwrite it either. */
    @Test
    fun adoptNeverOverwritesAPrivateValueOfAnotherSchema() {
        val private = MemoryStorage("{\"schemaVersion\":99,\"secretHex\":\"$newSecret\"}")

        val outcome = TgConfigAdopt(private) { configJson() }.run()

        assertEquals(TgConfigAdopt.Outcome.ALREADY_PRIVATE, outcome)
        assertTrue(private.writes.isEmpty())
    }

    @Test
    fun adoptOverwritesCorruptPrivateBytesWithTheLegacyValue() {
        val private = MemoryStorage("not json at all")

        val outcome = TgConfigAdopt(private) { configJson(port = 1447) }.run()

        assertEquals("corrupt private bytes are not a value - the legacy value is adopted", TgConfigAdopt.Outcome.ADOPTED, outcome)
        assertEquals(configJson(port = 1447), private.stored)
    }

    @Test
    fun adoptWithNothingReadableWritesNothing() {
        val private = MemoryStorage("not json at all")

        val outcome = TgConfigAdopt(private) { "{not json either" }.run()

        assertEquals(TgConfigAdopt.Outcome.NOTHING, outcome)
        assertTrue(private.writes.isEmpty())
        assertEquals("the garbage stays for diagnosis; the store will rotate by name", "not json at all", private.stored)
    }

    @Test
    fun adoptOnAnUnreadablePrivateFileTouchesNothing() {
        val private = AlwaysFailReadStorage("unreadable private")
        var legacyReads = 0

        val outcome = TgConfigAdopt(private) {
            legacyReads += 1
            configJson()
        }.run()

        assertEquals("never adopt on an I/O error (INV16 v2)", TgConfigAdopt.Outcome.UNREADABLE, outcome)
        assertEquals("an uncertain private file must not trigger adoption", 0, legacyReads)
        assertTrue(private.writes.isEmpty())
        assertEquals("unreadable private", private.stored)
    }

    @Test
    fun adoptWithAnUnreadableLegacySourceIsUnreadable() {
        val private = MemoryStorage()

        val outcome = TgConfigAdopt(private) { throw java.io.IOException("injected legacy read failure") }.run()

        assertEquals(TgConfigAdopt.Outcome.UNREADABLE, outcome)
        assertTrue(private.writes.isEmpty())
        assertNull(private.stored)
    }

    @Test
    fun ioErrorOnPrivateReadNeitherMintsNorWrites() {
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

    /** CT-I07-23.4 (INV16): an unconfirmed write reports persisted=false and the revision never moves. */
    @Test
    fun unconfirmedWriteReportsPersistedFalseAndKeepsRevision() {
        // Bare legacy bytes need the enveloped upgrade write on load; a storage that loses the
        // write must surface persisted=false instead of a confident save.
        val storage = SilentWriteStorage(configJson())
        val subject = store(storage)

        val load = subject.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        assertFalse("an unconfirmed write is never reported as saved", load.persisted)
        assertFalse(load.canHandoff)
        assertEquals("the revision does not move without read-back", 0, subject.revision())
        assertTrue(load.notices.contains(TgConfigNotice.PERSIST_FAILED))
    }

    @Test
    fun aFirstRunThatCannotBeWrittenStillRunsAndSaysSo() {
        val storage = FailingStorage()

        val load = store(storage).load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertFalse("the caller is told the value did not land", load.persisted)
        assertFalse("an ephemeral config must not be handed to Telegram", load.canHandoff)
        assertEquals(listOf(TgConfigNotice.PERSIST_FAILED), load.notices)
        assertTrue("the run continues with the secret it has, on a minted port", load.config!!.port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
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
        assertTrue(load.config!!.port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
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
    fun aFailedAdoptWritePreservesTheLegacyOwner() {
        val private = FailingStorage()
        var legacy: String? = configJson()

        val outcome = TgConfigAdopt(private) { legacy }.run()

        assertEquals(TgConfigAdopt.Outcome.UNREADABLE, outcome)
        assertEquals("the valid legacy value was not deleted after a failed adoption", configJson(), legacy)
        assertNull(private.stored)
        assertEquals(1, private.writes.size)
    }

    @Test
    fun aMismatchedAdoptWritePreservesTheLegacyOwner() {
        val private = object : TgConfigStorage {
            var stored: String? = null
            override fun read(): String? = stored
            override fun write(raw: String) {
                // Acknowledge the write but replace it with a different valid value.
                stored = configJson(secret = newSecret)
            }
        }
        var legacy: String? = configJson()

        val outcome = TgConfigAdopt(private) { legacy }.run()

        assertEquals(TgConfigAdopt.Outcome.UNREADABLE, outcome)
        assertEquals(configJson(), legacy)
        assertEquals(configJson(secret = newSecret), private.stored)
    }

    // ---- holder selection under INV16 v2 --------------------------------------------------------

    @Test
    fun holderSelectsACannotMintStoreWhenAdoptionIsUncertain() {
        val private = AlwaysFailReadStorage()
        val selected = TgConfigHolder.buildForTests(adoptSources(private, legacy = configJson()))

        val load = selected.load()

        assertEquals(TgConfigState.UNREADABLE, load.state)
        assertNull(load.config)
        assertFalse(load.persisted)
        assertEquals(TgConfigStore.STORE_PRIVATE, selected.storeKind)
        assertTrue(private.writes.isEmpty())
    }

    @Test
    fun holderAdoptsOnceAndCleansUpOnlyAfterConfirmedAdoption() {
        val private = MemoryStorage()
        var cleanups = 0
        val sources = adoptSources(
            private = private,
            legacy = configJson(port = 1447),
            cleanupAdopted = { cleanups += 1 },
        )

        val selected = TgConfigHolder.buildForTests(sources)
        val load = selected.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals("the rc18 link keeps working untouched", 1447, load.config?.port)
        assertEquals(oldSecret, load.config?.secretHex)
        assertEquals("the adopted-from copies are removed once, after the move is confirmed", 1, cleanups)

        // A second selection now finds the private file usable: no re-adoption, no second cleanup.
        TgConfigHolder.buildForTests(sources)
        assertEquals(1, cleanups)
    }

    /**
     * SLICE-I07-23 (deliberate inversion of the rc15 rule): after a **confirmed** adoption the
     * private file holds the value, so a cleanup failure can neither lose it nor resurrect an
     * older one. It is ignored - fail-closed applies to the adoption, not to the tidying.
     */
    @Test
    fun holderIgnoresACleanupFailureAfterAdoption() {
        val private = MemoryStorage()

        val selected = TgConfigHolder.buildForTests(
            adoptSources(
                private = private,
                legacy = configJson(),
                cleanupAdopted = { throw java.io.IOException("injected cleanup failure") },
            ),
        )

        val load = selected.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
    }

    @Test
    fun holderPeekReadsOnlyThePrivateFileAndNeverAdopts() {
        val private = MemoryStorage()
        var legacyReads = 0
        val sources = TgConfigAdoptSources(
            private = private,
            readLegacy = {
                legacyReads += 1
                configJson()
            },
        )

        val peeked = TgConfigHolder.peekForTests(sources)

        assertNull("a peek is read-only: an unadopted legacy value is not peeked into existence", peeked)
        assertEquals(0, legacyReads)
        assertEquals("exactly one read, of the private file", 1, private.reads.size)
        assertTrue(private.writes.isEmpty())
    }

    // ---- INV18: the mint -------------------------------------------------------------------------

    @Test
    fun mintPortNeverLandsInTheHistoricalBand() {
        val random = kotlin.random.Random(42)
        repeat(10_000) {
            val port = TgConfigStore.mintPort(random)
            assertTrue("minted port $port must stay in the wide range", port in TgConfigStore.MINT_MIN..TgConfigStore.MINT_MAX)
            assertTrue("minted port $port must never come from the historical band", port !in TgConfigStore.HISTORY_MIN..TgConfigStore.HISTORY_MAX)
        }
    }

    @Test
    fun aFreshMintUsesTheInjectedPortPicker() {
        val storage = MemoryStorage()
        val subject = TgConfigStore(storage = storage, pickMintPort = { 31_337 })

        val load = subject.load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertEquals(31_337, load.config?.port)
    }
    /**
     * Adversarial F5 fix (INV18.1): a port minted by this very process that turns out busy may be
     * re-picked (same secret, persisted) - but only while the generation is untouched since the
     * mint. Any later save, a mint that never persisted, or a fresh process instance must refuse:
     * shifting a loaded config's port silently would break the link Telegram already holds.
     */
    @Test
    fun freshenMintedPortReplacesPortKeepingTheSecretWhileUntouched() {
        val ports = listOf(21_543, 21_544, 21_545).iterator()
        val storage = MemoryStorage()
        val subject = TgConfigStore(
            storage = storage,
            generateSecret = { oldSecret },
            pickMintPort = { ports.next() },
        )
        val minted = subject.load()
        assertEquals(TgConfigState.CREATED, minted.state)
        assertEquals(21_543, minted.config?.port)

        val freshened = subject.freshenMintedPort()
        assertEquals(oldSecret, freshened?.secretHex)
        assertEquals(21_544, freshened?.port)

        // The re-pick is durable: a fresh instance loads the new port with the same secret.
        val reloaded = TgConfigStore(storage = storage).load()
        assertEquals(TgConfigState.LOADED, reloaded.state)
        assertEquals(oldSecret, reloaded.config?.secretHex)
        assertEquals(21_544, reloaded.config?.port)

        // Still untouched-since-mint for THIS instance: another busy candidate may re-pick again.
        assertEquals(21_545, subject.freshenMintedPort()?.port)
    }

    @Test
    fun freshenMintedPortRefusesAfterAnyLaterSaveOrInANewInstance() {
        val storage = MemoryStorage()
        val subject = TgConfigStore(
            storage = storage,
            generateSecret = { oldSecret },
            pickMintPort = { 22_001 },
        )
        val minted = subject.load().config!!
        check(subject.save(minted.copy(cfDomains = listOf("example.com")))) {
            "the settings save must land for this witness"
        }
        assertNull(
            "a generation saved since the mint may already be handed to Telegram",
            subject.freshenMintedPort(),
        )

        val freshInstance = TgConfigStore(storage = storage, pickMintPort = { 22_002 })
        assertEquals(TgConfigState.LOADED, freshInstance.load().state)
        assertNull(
            "a new process instance minted nothing: LOADED configs never shift silently",
            freshInstance.freshenMintedPort(),
        )
    }

    @Test
    fun freshenMintedPortRefusesAfterAnotherStoreInstanceSaves() {
        val storage = MemoryStorage()
        val subject = TgConfigStore(
            storage = storage,
            generateSecret = { oldSecret },
            pickMintPort = { 22_001 },
        )
        val minted = subject.load().config!!
        val otherInstance = TgConfigStore(storage = storage)
        assertEquals(TgConfigState.LOADED, otherInstance.load().state)
        assertTrue(otherInstance.save(minted.copy(cfDomains = listOf("example.com"))))

        assertNull(
            "the revision observed through peek() must invalidate this instance's mint",
            subject.freshenMintedPort(),
        )
    }

    @Test
    fun freshenMintedPortRefusesWhenTheMintNeverPersisted() {
        val subject = TgConfigStore(
            storage = SilentWriteStorage(),
            generateSecret = { oldSecret },
            pickMintPort = { 23_001 },
        )
        val minted = subject.load()
        assertEquals(TgConfigState.CREATED, minted.state)
        assertFalse("the silent write never confirms", minted.persisted)
        assertNull(
            "an unpersisted (ephemeral) mint has no generation to re-pick for",
            subject.freshenMintedPort(),
        )
    }
}
