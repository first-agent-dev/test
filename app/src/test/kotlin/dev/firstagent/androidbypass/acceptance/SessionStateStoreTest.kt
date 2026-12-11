package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiConfiguration
import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.PresetStore
import io.github.firstagentdev.byezapret.SessionLoadResult
import io.github.firstagentdev.byezapret.SessionMaterializeResult
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStateStore
import io.github.firstagentdev.byezapret.StoredPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateStoreTest {
    private val neutral = listOf("--ip", "127.0.0.1", "--port", "1080")

    @Test
    fun roundTripsLineAndHostlistAndMaterializesDeterministicArgv() {
        val state = SessionState("-S -f-1", listOf("ads.youtube.com", "cloudflare.com"))

        val decoded = SessionStateStore.decode(SessionStateStore.encode(state))
        assertTrue("encoded session state must decode as Valid", decoded is SessionLoadResult.Valid)
        assertEquals(state, (decoded as SessionLoadResult.Valid).state)

        val materialized = SessionStateStore.materialize(decoded.state, neutral)
        assertTrue("valid state must materialize", materialized is SessionMaterializeResult.Materialized)
        val result = materialized as SessionMaterializeResult.Materialized

        val preset = (ByedpiCliImporter.parse(state.strategyLine) as ImportResult.Accepted).preset
        val hostlist = (ByedpiHostlist.parse(state.hostlistDomains.joinToString("\n")) as HostlistResult.Accepted).hostlist
        val configuration = ByedpiConfiguration(preset, hostlist)
        assertEquals(
            "materialized argv must equal the validated composition + neutral",
            configuration.toNativeArgv() + neutral,
            result.argv,
        )
        assertEquals(configuration.summary(), result.label)
        assertEquals(preset, result.preset)
        assertTrue("hosts must survive the roundtrip by construction", result.argv.contains("--hosts"))
    }

    @Test
    fun deriveFromLegacyExtractsStructuredStateFromFlattenedArgv() {
        val line = "-S -f-1"
        val domains = listOf("ads.youtube.com", "cloudflare.com")
        val preset = (ByedpiCliImporter.parse(line) as ImportResult.Accepted).preset
        val hostlist = (ByedpiHostlist.parse(domains.joinToString("\n")) as HostlistResult.Accepted).hostlist
        val argv = ByedpiConfiguration(preset, hostlist).toNativeArgv() + neutral
        val legacy = StoredPreset(
            schemaVersion = PresetStore.SCHEMA_VERSION,
            engineRevision = "test-revision",
            label = "legacy label",
            canonicalArgv = argv,
            sourceProvenance = line,
        )

        assertEquals(SessionState(line, domains), SessionStateStore.deriveFromLegacy(legacy))
    }

    @Test
    fun legacyWithoutProvenanceNeverYieldsState() {
        val legacy = StoredPreset(
            schemaVersion = PresetStore.SCHEMA_VERSION,
            engineRevision = "test-revision",
            label = "legacy label",
            canonicalArgv = listOf("--ip", "127.0.0.1"),
            sourceProvenance = "",
        )

        assertNull(
            "blank provenance must invalidate instead of trusting flattened argv",
            SessionStateStore.deriveFromLegacy(legacy),
        )
    }

    @Test
    fun corruptSchemaAndUntrustedLinesNeverYieldWorkingState() {
        assertTrue(SessionStateStore.decode(null) is SessionLoadResult.Absent)
        assertTrue(SessionStateStore.decode("") is SessionLoadResult.Absent)
        assertTrue(SessionStateStore.decode("{broken") is SessionLoadResult.Corrupt)
        assertTrue(
            SessionStateStore.decode("""{"schemaVersion":99,"strategyLine":"-S","hostlistDomains":[]}""")
                is SessionLoadResult.Corrupt,
        )
        assertTrue(
            "blank line must invalidate, never silently fall back to neutral",
            SessionStateStore.materialize(SessionState("", emptyList()), neutral) is SessionMaterializeResult.Invalid,
        )
        assertTrue(
            "untrusted line must be rejected by the typed importer",
            SessionStateStore.materialize(SessionState("rm -rf /", emptyList()), neutral)
                is SessionMaterializeResult.Invalid,
        )
    }
}
