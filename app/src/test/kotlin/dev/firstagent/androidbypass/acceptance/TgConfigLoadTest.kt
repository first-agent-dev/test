package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigLoad
import io.github.firstagentdev.byezapret.TgConfigNotice
import io.github.firstagentdev.byezapret.TgConfigState
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-23: a TG config that cannot be read is not the same as a TG config that was never written.
 * The store restores from its local copy before it rotates the secret, names every state, and never
 * touches the secret for another schema version.
 */
class TgConfigLoadTest {

    private val oldSecret = "0123456789abcdef0123456789abcdef"

    private class Fixture {
        val dir: File = Files.createTempDirectory("tgconfig").toFile()
        val backup: File = File(dir, TgConfigStore.BACKUP_FILE)
        var stored: String? = null
        val store = TgConfigStore(
            readStored = { stored },
            writeStored = { stored = it },
            backupFile = backup,
        )
    }

    private fun json(secret: String = "0123456789abcdef0123456789abcdef", version: Int = 1) = """
        {"schemaVersion":$version,"host":"127.0.0.1","port":1443,"secretHex":"$secret",
         "fakeTlsDomain":null,"h2MediaEnabled":true,"cfDomains":["cf-edge.example.com"]}
    """.trimIndent()

    @Test
    fun firstRunCreatesASecretAndWritesBothCopies() {
        val f = Fixture()
        val load = f.store.load()

        assertEquals(TgConfigState.CREATED, load.state)
        assertTrue(load.notices.isEmpty())
        val config = requireNotNull(load.config)
        assertEquals(32, config.secretHex.length)
        assertEquals(1443, config.port)
        assertEquals(TgRelayConfigCodec.encode(config), f.stored)
        assertEquals(f.stored, f.backup.readText())
    }

    @Test
    fun aStoredConfigIsLoadedAsIsAndGetsACopyItDidNotHaveYet() {
        val f = Fixture()
        f.stored = json()
        assertFalse(f.backup.exists())

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertTrue(load.notices.isEmpty())
        assertEquals(oldSecret, load.config?.secretHex)
        assertTrue("a readable config must leave a copy behind for the next load", f.backup.isFile)
        assertEquals(oldSecret, TgRelayConfigCodec.decode(f.backup.readText()).let {
            (it as io.github.firstagentdev.byezapret.TgConfigValidation.Accepted).config.secretHex
        })
    }

    /** The whole point of the backup: a damaged preference must not cost the owner his link. */
    @Test
    fun aDamagedPreferenceIsRestoredFromTheCopyWithoutRotatingTheSecret() {
        val f = Fixture()
        f.backup.writeText(json())
        f.stored = "{\"schemaVersion\":1,\"host\":\"127.0.0.1\",\"port\":1443"

        val load = f.store.load()

        assertEquals(TgConfigState.RESTORED, load.state)
        assertEquals(listOf(TgConfigNotice.RESTORED_FROM_BACKUP), load.notices)
        assertEquals(oldSecret, load.config?.secretHex)
        assertEquals("the restored config is written back to the primary storage", oldSecret, TgRelayConfigCodec.decode(f.stored).let {
            (it as io.github.firstagentdev.byezapret.TgConfigValidation.Accepted).config.secretHex
        })
        // The damaged text is kept for a postmortem instead of vanishing.
        assertEquals("{\"schemaVersion\":1,\"host\":\"127.0.0.1\",\"port\":1443", File(f.dir, TgConfigStore.BACKUP_FILE + TgConfigStore.CORRUPT_SUFFIX).readText())
    }

    @Test
    fun aDamagedPreferenceWithNoCopyIssuesANewSecretAndSaysSo() {
        val f = Fixture()
        f.stored = "not json at all"

        val load = f.store.load()

        assertEquals(TgConfigState.CORRUPT, load.state)
        assertEquals(listOf(TgConfigNotice.SECRET_REGENERATED), load.notices)
        assertNotEquals(oldSecret, load.config?.secretHex)
        assertTrue("the reason reaches the screen as shape, not as truth-claim", load.detail!!.isNotBlank())
        assertTrue("the damaged text is preserved", File(f.dir, TgConfigStore.BACKUP_FILE + TgConfigStore.CORRUPT_SUFFIX).isFile)
    }

    @Test
    fun anotherSchemaVersionStopsTheLoadAndNeverRotatesTheSecret() {
        val f = Fixture()
        f.stored = json(version = 99)

        val load = f.store.load()

        assertEquals(TgConfigState.OLD_SCHEMA, load.state)
        assertEquals(listOf(TgConfigNotice.OLD_SCHEMA), load.notices)
        assertNull("there is nothing safe to start with", load.config)
        assertFalse(load.canStartRelay)
        assertEquals("the stored secret must survive untouched", json(version = 99), f.stored)
        assertFalse("no silent rotation, no new copy", f.backup.exists())
    }

    @Test
    fun anotherSchemaVersionStillFallsBackToACurrentCopy() {
        val f = Fixture()
        f.stored = json(version = 99)
        f.backup.writeText(json())

        val load = f.store.load()

        assertEquals(TgConfigState.RESTORED, load.state)
        assertEquals(oldSecret, load.config?.secretHex)
        val rewritten = TgRelayConfigCodec.decode(f.stored)
        assertTrue("the current-schema copy is written back", rewritten is io.github.firstagentdev.byezapret.TgConfigValidation.Accepted)
        assertEquals(load.config, (rewritten as io.github.firstagentdev.byezapret.TgConfigValidation.Accepted).config)
    }

    @Test
    fun aLegacyFakeTlsDomainIsDroppedOnceWithANotice() {
        val f = Fixture()
        f.stored = """
            {"schemaVersion":1,"host":"127.0.0.1","port":1443,"secretHex":"$oldSecret",
             "fakeTlsDomain":"example.com","h2MediaEnabled":true,"cfDomains":[]}
        """.trimIndent()

        val load = f.store.load()

        assertEquals(TgConfigState.LOADED, load.state)
        assertEquals(listOf(TgConfigNotice.FAKE_TLS_DROPPED), load.notices)
        assertNull(load.config?.fakeTlsDomain)
        assertTrue("the link is dd", load.config!!.toTelegramProxyUri().endsWith("secret=dd$oldSecret"))
        assertFalse("the legacy field is not written back", f.stored!!.contains("example.com"))

        // Second load: nothing left to report.
        val again = f.store.load()
        assertTrue(again.notices.isEmpty())
    }

    @Test
    fun savingRefreshesTheCopySoTheNextLoadRestoresTheNewValue() {
        val f = Fixture()
        val first = f.store.load()
        val changed = requireNotNull(first.config).copy(h2MediaEnabled = false, cfDomains = listOf("relay.example.net"))
        f.store.save(changed)
        assertEquals(changed, TgRelayConfigCodec.decode(f.backup.readText()).let {
            (it as io.github.firstagentdev.byezapret.TgConfigValidation.Accepted).config
        })

        f.stored = "broken"
        val restored: TgConfigLoad = f.store.load()
        assertEquals(TgConfigState.RESTORED, restored.state)
        assertEquals(changed, restored.config)
    }
}
