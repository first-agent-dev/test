package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DomainGroup
import io.github.firstagentdev.byezapret.DomainSetSaveResult
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.ServiceHosts
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-1.2 (INV10): the journal names only sites of the services the user has selected. */
class ServiceHostsTest {
    @Test
    fun onlyDomainsOfSelectedServicesHaveAService() {
        val store = DomainSetStore(FileDomainSetPersistence(Files.createTempDirectory("services").resolve("sets.json").toFile()))
        val groups = listOf(
            DomainGroup("youtube", "YouTube", enabled = true, includeDomains = listOf("googlevideo.com")),
            DomainGroup("discord", "Discord", enabled = false, includeDomains = listOf("discord.com")),
            DomainGroup("video", "Video", enabled = false, includeDomains = listOf("googlevideo.com")),
        )
        val saved = store.save(DomainSetStore.selectionOf(groups, listOf("my.example.com")))
        assertTrue("$saved", saved is DomainSetSaveResult.Saved)
        val services = ServiceHosts.of(listOf("googlevideo.com", "my.example.com"), store)

        assertEquals("youtube", services.serviceOf("rr1---sn-4g5e.GoogleVideo.com."))
        assertEquals(ServiceHosts.CUSTOM, services.serviceOf("my.example.com"))
        for (other in listOf("notgooglevideo.com", "googlevideo.com.example.org", "example.com", "discord.com", "192.0.2.1", "")) {
            assertEquals(other, null, services.serviceOf(other))
        }
        assertFalse(services.isEmpty)
        assertTrue("the start of the strategy decides, not the saved groups", ServiceHosts.of(emptyList(), store).isEmpty)
        assertEquals("a strategy with its own list", "discord", ServiceHosts.of(listOf("discord.com"), store).serviceOf("cdn.discord.com"))
    }
}
