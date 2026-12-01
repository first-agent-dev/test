package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.PresetLoadResult
import io.github.firstagentdev.byezapret.PresetStore
import io.github.firstagentdev.byezapret.StoredPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetStoreTest {
    private val expectedRevision = ByedpiEngineClient.REVISION

    @Test
    fun roundTripsValidVersionedPresetWithMatchingRevision() {
        val original = StoredPreset(
            schemaVersion = PresetStore.SCHEMA_VERSION,
            engineRevision = expectedRevision,
            label = "byedpi:$expectedRevision · 1 группа",
            canonicalArgv = listOf("-s", "1", "-i", "127.0.0.1", "-p", "10808"),
            sourceProvenance = "-s1",
        )

        val encoded = PresetStore.encode(original)
        val decoded = PresetStore.decode(encoded, expectedEngineRevision = expectedRevision)

        assertTrue("Expected Valid preset, got $decoded", decoded is PresetLoadResult.Valid)
        assertEquals(original, (decoded as PresetLoadResult.Valid).preset)
    }

    @Test
    fun rejectsMismatchedEngineRevisionAndFallsBack() {
        val stale = StoredPreset(
            schemaVersion = PresetStore.SCHEMA_VERSION,
            engineRevision = "0000000000000000000000000000000000000000",
            label = "old-preset",
            canonicalArgv = listOf("-s", "1"),
        )

        val encoded = PresetStore.encode(stale)
        val decoded = PresetStore.decode(encoded, expectedEngineRevision = expectedRevision)

        assertTrue("Expected Invalidated on revision mismatch, got $decoded", decoded is PresetLoadResult.Invalidated)
        assertTrue((decoded as PresetLoadResult.Invalidated).reason.contains("Ревизия движка"))
    }

    @Test
    fun rejectsUnknownSchemaVersionAndFallsBack() {
        val raw = """{"schemaVersion":99,"engineRevision":"$expectedRevision","label":"x","canonicalArgv":["-s","1"]}"""

        val decoded = PresetStore.decode(raw, expectedEngineRevision = expectedRevision)

        assertTrue("Expected Invalidated on schemaVersion mismatch, got $decoded", decoded is PresetLoadResult.Invalidated)
        assertTrue((decoded as PresetLoadResult.Invalidated).reason.contains("версия схемы"))
    }

    @Test
    fun rejectsCorruptJsonAndEmptyArgv() {
        val corrupt = PresetStore.decode("{not-json", expectedEngineRevision = expectedRevision)
        assertTrue(corrupt is PresetLoadResult.Invalidated)

        val emptyArgv = PresetStore.decode(
            """{"schemaVersion":1,"engineRevision":"$expectedRevision","label":"x","canonicalArgv":[]}""",
            expectedEngineRevision = expectedRevision,
        )
        assertTrue(emptyArgv is PresetLoadResult.Invalidated)
    }

    @Test
    fun rejectsLegacyUnversionedPreferencesAndSurfacesWarning() {
        val decoded = PresetStore.decode(
            rawJson = null,
            expectedEngineRevision = expectedRevision,
            hasLegacyUnversionedData = true,
        )

        assertTrue("Expected Invalidated for legacy unversioned data, got $decoded", decoded is PresetLoadResult.Invalidated)
        assertTrue((decoded as PresetLoadResult.Invalidated).reason.contains("neutral-default"))
    }

    @Test
    fun returnsEmptyWhenNoPresetStored() {
        val decoded = PresetStore.decode(
            rawJson = null,
            expectedEngineRevision = expectedRevision,
            hasLegacyUnversionedData = false,
        )

        assertEquals(PresetLoadResult.Empty, decoded)
    }
}
