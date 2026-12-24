package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.ServiceHealth
import io.github.firstagentdev.byezapret.Stall
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-3.6 (INV10.6): the numbers come from the logs of the phone, ADR-0001 §17.3. */
class ServiceHealthTest {
    private var now = 1_000_000L
    private var changes = 0
    private val health = ServiceHealth({ now }) { changes++ }.apply { restart("a", "line-a") }

    private fun tried(service: String?, host: String, vararg outcomes: Outcome, strategy: String = "a", network: String = "cellular", ms: Long = 40) =
        outcomes.forEach {
            now += 1_000
            health.decided(service, host, strategy, network, it, ms)
        }

    private fun video(vararg outcomes: Outcome, strategy: String = "a") = tried("youtube", VIDEO, *outcomes, strategy = strategy)

    private fun works(network: String = "cellular") = health.read(network).associate { it.service to it.works }

    @Test
    fun countsDecidedAttemptsOfTheCurrentStrategyOnly() {
        video(SILENT, SILENT, SILENT, strategy = "b")
        video(Outcome.DNS, Outcome.NO_TCP, Outcome.CANCELLED, Outcome.UNKNOWN)
        tried("youtube", API, OK)
        assertEquals("another strategy and the network are not to blame it for", emptyMap<String, Boolean>(), works())
        video(SILENT, Outcome.RESET)
        tried("youtube", API, OK)
        assertEquals("two failures may be a chance", emptyMap<String, Boolean>(), works())
        video(Outcome.HELLO_LOST)
        assertEquals(mapOf("youtube" to false), works())
        assertEquals("the app has several networks", emptyMap<String, Boolean>(), works("wifi"))
        health.read("cellular").single().let {
            assertEquals(Triple(3, 3, "line-a"), Triple(it.failed, it.tried, it.line))
        }

        health.restart("b", "line-b")
        assertEquals("the next strategy starts anew", emptyMap<String, Boolean>(), works())
        video(SILENT, SILENT, SILENT, strategy = "a")
        tried("youtube", API, OK, strategy = "b")
        assertEquals("connections of the last one end late", emptyMap<String, Boolean>(), works())
    }

    @Test
    fun badNeedsMostOfOneSiteAndSomethingElseThatWorks() {
        tried("youtube", API, OK)
        video(SILENT, SILENT, SILENT, SILENT)
        assertEquals("nothing has answered since: it may be the network", emptyMap<String, Boolean>(), works())
        tried(null, "bank.example", SILENT)
        assertEquals(emptyMap<String, Boolean>(), works())
        tried(null, "bank.example", OK)
        assertEquals("the video fails while other sites open", mapOf("youtube" to false), works())
        video(OK, OK)
        assertEquals("four of six", mapOf("youtube" to false), works())
        video(OK)
        assertEquals("four of seven: it is coming back", emptyMap<String, Boolean>(), works())

        video(SILENT, SILENT, SILENT)
        assertEquals("and is gone again", mapOf("youtube" to false), works())
        now += 11 * 60_000
        assertEquals("old failures say nothing", emptyMap<String, Boolean>(), works())
    }

    @Test
    fun iconsDoNotProveTheVideo() {
        tried("youtube", "i.ytimg.com", OK, OK, OK, OK, OK, OK)
        tried("youtube", "redirector.googlevideo.com", OK, OK)
        tried("youtube", API, OK, ms = 300)
        assertEquals(emptyMap<String, Boolean>(), works())
        video(OK)
        assertEquals(mapOf("youtube" to true), works())
        assertEquals("the slowest site", 300L, health.read("cellular").single().ms)
        video(SILENT)
        assertEquals("half of the videos is not good", emptyMap<String, Boolean>(), works())

        tried("instagram", "i.instagram.com", OK, OK, OK, OK)
        assertEquals("four are not enough", emptyMap<String, Boolean>(), works())
        tried("instagram", "scontent.cdninstagram.com", OK)
        assertEquals(mapOf("instagram" to true), works())
    }

    /** A connection that has answered and then broke off is no success. */
    @Test
    fun anAnswerThatBreaksOffIsTakenBack() {
        fun ended(stall: Stall?, strategy: String = "a") = health.ended(
            ConnectionRecord(
                1L, "cellular", "youtube", VIDEO, "tcp", 1500, listOf(Attempt(strategy, "192.0.2.1", OK, 40)), 40, 0, 0, stall, 6_000, ConnectionEnd.APP,
            ),
        )
        video(OK, OK, OK)
        ended(null)
        ended(Stall.IDLE)
        ended(Stall.RECORD)
        ended(Stall.ANSWER)
        tried("youtube", API, OK)
        ended(Stall.RECORD, strategy = "b")
        assertEquals("two of three", emptyMap<String, Boolean>(), works())
        ended(Stall.RECORD)
        assertEquals(mapOf("youtube" to false), works())
        assertEquals("they are not counted twice", 3, health.read("cellular").single().tried)
    }

    @Test
    fun saysSoOnlyWhenTheAnswerChanges() {
        val start = changes
        assertEquals("a new strategy clears what was said about the last one", 1, start)
        video(SILENT, SILENT, SILENT)
        val before = changes
        tried("youtube", API, OK)
        assertEquals(before + 1, changes)
        tried("youtube", API, OK)
        video(SILENT)
        assertEquals("nothing new", before + 1, changes)
        tried("youtube", API, OK, network = "wifi")
        assertEquals("another network", before + 2, changes)
    }

    /** The journal hears of a connection when it closes. A video that plays for minutes must count at once. */
    @Test
    fun anOpenConnectionCountsFromItsFirstByte() {
        RelayBench().use { bench ->
            val (video, code) = bench.connect(VIDEO)
            assertEquals(0, code)
            video.getOutputStream().write(RelayBench.hello(VIDEO))
            assertEquals(22, video.getInputStream().read())
            assertEquals("youtube $VIDEO pool-11 wifi ok", bench.decided.poll(5, TimeUnit.SECONDS))
            assertTrue("it is still open", bench.records.isEmpty())
            video.close()
            bench.record()
            assertTrue("and does not count again at the end", bench.decided.isEmpty())

            val (other, _) = bench.connect("bank.example")
            other.getOutputStream().write(RelayBench.hello("bank.example"))
            other.getInputStream().read()
            assertEquals("other sites are not named", "null  none wifi ok", bench.decided.poll(5, TimeUnit.SECONDS))
        }
    }

    private companion object {
        const val VIDEO = "rr1---sn-gvnuxaxjvh-axqe.googlevideo.com"
        const val API = "youtubei.googleapis.com"
        val OK = Outcome.OK
        val SILENT = Outcome.SILENT
    }
}
