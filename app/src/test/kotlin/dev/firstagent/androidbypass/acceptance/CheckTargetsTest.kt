package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CheckService
import io.github.firstagentdev.byezapret.CheckTargets
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetStore
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-3.8 (INV11.7): what the check asks: video servers of this network from the journal, the API always. */
class CheckTargetsTest {
    private fun line(host: String, service: String = "youtube", net: String = "cellular", proto: String = "tcp") =
        """{"net":"$net","service":"$service","host":"$host","proto":"$proto","attempts":[{"strategy":"p","ip":"192.0.2.1","outcome":"hello-lost"}]}"""

    private fun selected(vararg ids: String) =
        DomainSetStore.selectionOf(DomainSetDefaults.groups().map { it.copy(enabled = it.id in ids) })

    @Test
    fun videoServersComeFromTheJournalOfThisNetworkMostUsedFirst() {
        val journal = List(2) { line("rr1---sn-a.googlevideo.com") } +
            List(5) { line("rr2---sn-a.googlevideo.com") } +
            List(9) { line("rr9---sn-home.googlevideo.com", net = "wifi") } +
            List(9) { line("rr8---sn-a.googlevideo.com", proto = "udp") } +
            List(9) { line("redirector.googlevideo.com") } +
            List(9) { line("203.0.113.7") } +
            line("rr3---sn-a.googlevideo.com") + line("r4---sn-b.googlevideo.com") + "damaged \"net\":\"cellular\" \"proto\":\"tcp\""
        assertEquals(
            listOf(
                CheckService(
                    "youtube",
                    listOf(
                        listOf("rr2---sn-a.googlevideo.com", "rr1---sn-a.googlevideo.com", "rr3---sn-a.googlevideo.com"),
                        listOf("youtubei.googleapis.com"),
                    ),
                ),
            ),
            CheckTargets.of(selected("youtube"), journal, "cellular"),
        )
        // The servers of last week are not the servers of today.
        val moved = List(400) { line("rr1---sn-old.googlevideo.com") } + List(300) { line("rr1---sn-new.googlevideo.com") }
        assertEquals(listOf("rr1---sn-new.googlevideo.com"), CheckTargets.of(selected("youtube"), moved, "cellular").single().targets[0])
    }

    @Test
    fun youTubeGoesFirstAndOtherServicesAreAskedAtTheSiteThePhoneUses() {
        val journal = List(3) { line("i.instagram.com", "instagram") } + List(2) { line("graph.instagram.com", "instagram") } +
            line("scontent.cdninstagram.com", "instagram") + line("::1", "discord")
        val services = CheckTargets.of(selected("instagram", "youtube", "discord"), journal, "cellular")
        assertEquals(listOf("youtube", "instagram", "discord"), services.map { it.id })
        assertEquals("no journal: the run has to find the video servers", emptyList<String>(), services[0].targets[0])
        assertEquals("the pictures come from another site", listOf(listOf("i.instagram.com"), listOf("scontent.cdninstagram.com")), services[1].targets)
        assertEquals("not used yet: the main site", listOf(listOf("discord.com")), services[2].targets)
        assertEquals(emptyList<CheckService>(), CheckTargets.of(selected(), journal, "cellular"))
    }

    @Test
    fun theAnswerOfYouTubeNamesTheNearestVideoServers() {
        assertEquals(
            listOf("rr1---iad23s53.googlevideo.com", "rr2---iad23s53.googlevideo.com", "rr3---iad23s53.googlevideo.com"),
            CheckTargets.videoNames("5.183.90.214 => iad23s53 (5.183.88.0/22)\n"),
        )
        assertEquals("80 => sn-8ph2xajvh-304l", 3, CheckTargets.videoNames("80.0.0.1 => sn-8ph2xajvh-304l : router: \"x\"").size)
        assertEquals("the end of the name has not arrived yet", emptyList<String>(), CheckTargets.videoNames("80.0.0.1 => sn-8ph2"))
        assertEquals(emptyList<String>(), CheckTargets.videoNames("<html>blocked</html>"))
    }
}
