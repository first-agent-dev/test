package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiConfiguration
import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.ImportResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ByedpiConfigurationTest {
    @Test
    fun appliesTheSameValidatedHostlistToEveryFallbackGroup() {
        val preset = (ByedpiCliImporter.parse("-s 3 --auto c -f 4") as ImportResult.Accepted).preset
        val hostlist = (ByedpiHostlist.parse("example.com\nexample.org") as HostlistResult.Accepted).hostlist
        val configuration = ByedpiConfiguration(preset, hostlist)

        assertEquals(
            listOf(
                "--hosts", ":example.com\nexample.org",
                "--split", "3",
                "--auto", "c",
                "--hosts", ":example.com\nexample.org",
                "--fake", "4",
            ),
            configuration.toNativeArgv(),
        )
        val json = JSONObject(configuration.toCanonicalJson())
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals("example.com", json.getJSONArray("hostlist").getString(0))
        assertEquals("example.org", json.getJSONArray("hostlist").getString(1))
    }

    @Test
    fun rejectsCompositionThatExceedsNativeArgumentTransportLimit() {
        // With the CT-I05-1.2 caps (320 / 24576) a single-group composition of an
        // in-contract hostlist always fits; only a multi-group preset repeating the
        // full hostlist per desync group can still trip the last-resort guard.
        val preset = (ByedpiCliImporter.parse("-s-20000:17:20000+nmh -A t,r,s,c -d-1 -Qr -M h,d,r -a1 -t8") as ImportResult.Accepted).preset
        val raw = (0 until 256).joinToString("\n") { index -> "${"x".repeat(44)}%03d.example.com".format(index) }
        val hostlist = (ByedpiHostlist.parse(raw) as HostlistResult.Accepted).hostlist

        assertTrue(runCatching { ByedpiConfiguration(preset, hostlist).toNativeArgv() }.isFailure)
    }

    @Test
    fun emptyHostlistPreservesStrategyArgvAndCanonicalEmptyList() {
        val preset = (ByedpiCliImporter.parse("-s 3") as ImportResult.Accepted).preset
        val hostlist = (ByedpiHostlist.parse("") as HostlistResult.Accepted).hostlist
        val configuration = ByedpiConfiguration(preset, hostlist)

        assertEquals(listOf("--split", "3"), configuration.toNativeArgv())
        assertTrue(JSONObject(configuration.toCanonicalJson()).getJSONArray("hostlist").length() == 0)
    }
}
