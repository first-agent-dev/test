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
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetRead
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.RuntimeScope
import io.github.firstagentdev.byezapret.StrategyScope
import java.nio.file.Files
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

    @Test
    fun materializePrefersStrategyHostlistOverSessionSelection() {
        val state = SessionState("-t8 -H:s1.example -H:s2.example", listOf("session.example"))
        val materialized = SessionStateStore.materialize(state, neutral)
        assertTrue("strategy scope must materialize", materialized is SessionMaterializeResult.Materialized)
        val result = materialized as SessionMaterializeResult.Materialized

        assertEquals(listOf("s1.example", "s2.example"), result.configuration.hostlist.domains)
        val hostsIndex = result.argv.indexOf("--hosts")
        assertTrue("strategy hosts must reach the argv", hostsIndex >= 0)
        assertEquals(":s1.example\ns2.example", result.argv[hostsIndex + 1])
        assertTrue(
            "session domains must never leak into a strategy-scoped composition",
            result.argv.none { it.contains("session.example") },
        )
        assertTrue(result.preset.warnings.any { it.contains("область стратегии: 2 доменов") })

        // effective scope: strategy domains and hash replace the session scope entirely
        val sessionScope = RuntimeScope(
            hostlist = (ByedpiHostlist.parse("session.example") as HostlistResult.Accepted).hostlist,
            activeDomainSetHash = "session-hash",
            effectiveDomains = listOf("session.example"),
            excludesApplied = emptyList(),
        )
        val effective = StrategyScope.effective(sessionScope, state.strategyLine)
        assertEquals(listOf("s1.example", "s2.example"), effective.hostlist.domains)
        assertEquals(listOf("s1.example", "s2.example"), effective.effectiveDomains)
        assertEquals(StrategyScope.hashOf(listOf("s1.example", "s2.example")), effective.activeDomainSetHash)
        assertTrue(
            "strategy hash must differ from the session hash",
            effective.activeDomainSetHash != sessionScope.activeDomainSetHash,
        )
        assertEquals(
            effective.activeDomainSetHash,
            StrategyScope.effectiveHash(sessionScope.activeDomainSetHash, state.strategyLine),
        )
        // a line without -H keeps the session scope untouched
        val plain = StrategyScope.effective(sessionScope, "-t8 -f-1")
        assertEquals(sessionScope, plain)
        assertEquals(
            sessionScope.activeDomainSetHash,
            StrategyScope.effectiveHash(sessionScope.activeDomainSetHash, "-t8 -f-1"),
        )
    }

    @Test
    fun strategyScopeNeverEntersDomainSetStore() {
        val dir = Files.createTempDirectory("strategy-scope").toFile()
        val store = DomainSetStore(FileDomainSetPersistence(dir.resolve("domain-sets.json")))
        val baseline = when (val read = store.load()) {
            is DomainSetRead.Valid -> read.selection
            else -> DomainSetStore.selectionOf(DomainSetDefaults.groups())
        }

        val state = SessionState("-t8 -H:s1.example -H:s2.example", listOf("session.example"))
        val result = SessionStateStore.materialize(state, neutral)
        assertTrue("strategy scope must materialize", result is SessionMaterializeResult.Materialized)
        assertEquals(
            "persisted session state must stay untouched",
            state,
            (result as SessionMaterializeResult.Materialized).state,
        )

        val after = when (val read = store.load()) {
            is DomainSetRead.Valid -> read.selection
            else -> baseline
        }
        assertEquals("materializing a strategy scope must not touch DomainSetStore", baseline, after)
        val flattened = after.groups.flatMap { it.includeDomains } + after.customDomains
        assertTrue(
            "strategy domains must never enter DomainSetStore",
            flattened.none { it == "s1.example" || it == "s2.example" },
        )
    }
}
