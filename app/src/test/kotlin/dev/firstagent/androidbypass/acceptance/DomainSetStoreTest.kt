package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiConfiguration
import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.ComposeError
import io.github.firstagentdev.byezapret.ComposeResult
import io.github.firstagentdev.byezapret.CompileResult
import io.github.firstagentdev.byezapret.DomainEntryKind
import io.github.firstagentdev.byezapret.DomainGroup
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetError
import io.github.firstagentdev.byezapret.DomainSetRead
import io.github.firstagentdev.byezapret.DomainSetSaveResult
import io.github.firstagentdev.byezapret.DomainSetSelection
import io.github.firstagentdev.byezapret.DomainSaveAdmission
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.NormalizeResult
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainSetStoreTest {
    private fun tempStore(): Pair<DomainSetStore, java.io.File> {
        val dir = Files.createTempDirectory("domainset").toFile()
        val file = dir.resolve("domain-sets.json")
        return DomainSetStore(FileDomainSetPersistence(file)) to file
    }

    private fun entryKind(raw: String): DomainEntryKind = when (val result = DomainSetStore.normalize(raw)) {
        is NormalizeResult.Normalized -> error("expected rejection for <$raw>, got ${result.domain}")
        is NormalizeResult.Rejected -> result.error.kind
    }

    private fun maxCapacitySelection(): DomainSetSelection {
        val entries = (0 until ByedpiHostlist.MAX_ENTRIES).map { index ->
            "${"x".repeat(44)}%03d.example.com".format(index)
        }
        return DomainSetStore.selectionOf(
            listOf(DomainGroup("big", "Big", enabled = true, includeDomains = entries)),
        )
    }

    @Test
    fun saveRejectsEmptyGroupListSelection() {
        // Q62: сохранение пустого списка групп недостижимо через легальный UI
        // (выключенные группы остаются в списке с enabled=false) — это всегда
        // следствие неинициализированного черновика, поэтому save обязан отказать.
        val store = tempStore().first
        val result = store.save(DomainSetStore.selectionOf(emptyList()))
        assertTrue("empty group list must be rejected, got $result", result is DomainSetSaveResult.Rejected)
    }

    @Test
    fun emptyGroupPayloadLoadsAsCorrupt() {
        // Q62: если на устройстве уже лежит payload с groups=[] (самопоследовательный
        // хеш!) — лечить как Corrupt: built-in группы вернутся, поле hostlist очистится.
        val (store, file) = tempStore()
        val payload = JSONObject()
            .put("schemaVersion", DomainSetStore.SCHEMA_VERSION)
            .put("hash", DomainSetStore.hashOf(DomainSetStore.SCHEMA_VERSION, emptyList(), emptyList()))
            .put("groups", org.json.JSONArray())
            .put("customDomains", org.json.JSONArray())
        file.writeText(payload.toString(), Charsets.UTF_8)
        assertEquals("empty groups payload must recover as corrupt", DomainSetRead.Corrupt, store.load())
    }

    @Test
    fun normalizesEntriesLowercaseTrimTrailingDotsDedupeWithSuffixSemantics() {
        assertEquals(
            NormalizeResult.Normalized("example.com"),
            DomainSetStore.normalize("  Example.COM.  "),
        )
        assertEquals(
            NormalizeResult.Normalized("sub.example.com"),
            DomainSetStore.normalize("SUB.Example.Com..."),
        )
        assertEquals(DomainSetStore.normalize("example.com"), DomainSetStore.normalize("EXAMPLE.com."))

        val store = tempStore().first
        val selection = DomainSetStore.selectionOf(
            listOf(
                DomainGroup(
                    "g",
                    "G",
                    enabled = true,
                    includeDomains = listOf("example.com", "EXAMPLE.com.", "example.com."),
                ),
            ),
        )
        val compiled = store.compile(selection) as CompileResult.Compiled
        assertEquals(listOf("example.com"), compiled.scope.effectiveDomains)
    }

    @Test
    fun rejectsIpCidrUrlWildcardAndInvalidEntriesWithTypedReasons() {
        assertEquals(DomainEntryKind.EMPTY, entryKind("   "))
        assertEquals(DomainEntryKind.IP_ADDRESS, entryKind("192.168.0.1"))
        assertEquals(DomainEntryKind.IP_ADDRESS, entryKind("::1"))
        assertEquals(DomainEntryKind.CIDR, entryKind("10.1.2.0/24"))
        assertEquals(DomainEntryKind.URL, entryKind("https://example.com/path"))
        assertEquals(DomainEntryKind.URL, entryKind("example.com/path"))
        assertEquals(DomainEntryKind.WILDCARD, entryKind("*.example.com"))
        assertEquals(DomainEntryKind.INVALID_HOSTNAME, entryKind("localhost"))
        assertEquals(DomainEntryKind.INVALID_HOSTNAME, entryKind("exa mple.com"))
        assertEquals(DomainEntryKind.INVALID_HOSTNAME, entryKind("example.com:8080"))

        val store = tempStore().first
        val selection = DomainSetStore.selectionOf(
            listOf(
                DomainGroup("bad", "Bad", enabled = true, includeDomains = listOf("10.1.2.0/24")),
            ),
        )
        val rejected = store.compile(selection) as CompileResult.Rejected
        assertTrue(
            "typed entry error expected: ${rejected.errors}",
            rejected.errors.any { it is DomainSetError.Entry && it.error.kind == DomainEntryKind.CIDR },
        )
    }

    @Test
    fun suffixCoveredExcludeFailsValidationWithExplanationNeverSilentlyDropped() {
        val store = tempStore().first
        val selection = DomainSetStore.selectionOf(
            listOf(
                DomainGroup(
                    "g",
                    "G",
                    enabled = true,
                    includeDomains = listOf("example.com"),
                    excludeDomains = listOf("shop.example.com"),
                ),
            ),
        )
        val errors = store.validate(selection)
        val covered = errors.filterIsInstance<DomainSetError.SuffixCoveredExclude>()
        assertEquals("exactly one suffix-covered reject, got $errors", 1, covered.size)
        assertTrue(covered.single().message.contains("shop.example.com"))
        assertTrue(covered.single().message.contains("example.com"))
        assertTrue("message must explain the cover: ${covered.single().message}", covered.single().message.contains("покрывает"))
        assertTrue("compile must reject too, never silently drop", store.compile(selection) is CompileResult.Rejected)

        val legitimate = DomainSetStore.selectionOf(
            listOf(
                DomainGroup(
                    "g",
                    "G",
                    enabled = true,
                    includeDomains = listOf("shop.example.com"),
                    excludeDomains = listOf("example.com"),
                ),
            ),
        )
        assertTrue("parent exclude of a child include is executable", store.validate(legitimate).isEmpty())
    }

    @Test
    fun compileUnionsEnabledGroupsMinusExcludesAndKeepsProbeTargetsOutOfHostlist() {
        val store = tempStore().first
        val selection = DomainSetStore.selectionOf(
            listOf(
                DomainGroup(
                    "a",
                    "A",
                    enabled = true,
                    includeDomains = listOf("shop.example.com", "keep.example.org", "KEEP.Example.ORG."),
                    excludeDomains = listOf("example.com"),
                    probeTargets = listOf("probe.a.example"),
                    controlDomains = listOf("control.a.example"),
                ),
                DomainGroup("b", "B", enabled = false, includeDomains = listOf("disabled.example.com")),
                DomainGroup("c", "C", enabled = true, includeDomains = listOf("keep.example.org")),
            ),
            customDomains = listOf("custom.example.org"),
        )
        val compiled = store.compile(selection) as CompileResult.Compiled
        assertEquals(
            listOf("custom.example.org", "keep.example.org"),
            compiled.scope.effectiveDomains,
        )
        assertEquals(listOf("example.com"), compiled.scope.excludesApplied)
        val joined = compiled.scope.hostlist.domains.joinToString("\n")
        assertTrue("probe targets must not leak into --hosts", !joined.contains("probe.a.example"))
        assertTrue("control domains must not leak into --hosts", !joined.contains("control.a.example"))
        assertTrue("disabled groups must not contribute", !joined.contains("disabled.example.com"))
        assertTrue("excluded subtree must be subtracted", !joined.contains("shop.example.com"))
        assertEquals(2, compiled.scope.hostlist.domains.size)
    }

    @Test
    fun toggleChangesActiveDomainSetHashWhileOrderAndCasingDoNot() {
        val groupA = DomainGroup("a", "A", enabled = true, includeDomains = listOf("Example.COM."))
        val groupB = DomainGroup("b", "B", enabled = true, includeDomains = listOf("sub.example.net"))
        val base = DomainSetStore.selectionOf(listOf(groupA, groupB))
        val reordered = DomainSetStore.selectionOf(listOf(groupB, groupA.copy(includeDomains = listOf("example.com"))))
        assertEquals("hash must be order- and casing-invariant", base.activeDomainSetHash, reordered.activeDomainSetHash)

        val toggled = DomainSetStore.selectionOf(listOf(groupA, groupB.copy(enabled = false)))
        assertNotEquals("toggling a group must change the composite hash", base.activeDomainSetHash, toggled.activeDomainSetHash)

        val extended = DomainSetStore.selectionOf(listOf(groupA, groupB), customDomains = listOf("extra.example.com"))
        assertNotEquals("custom domains participate in the hash", base.activeDomainSetHash, extended.activeDomainSetHash)
    }

    @Test
    fun emptySelectionCompilesToLegalEmptyHostlistForAllTrafficWarning() {
        val store = tempStore().first
        val defaults = DomainSetDefaults.groups()
        assertTrue("opt-in defaults keep the pre-I05 all-traffic behaviour", defaults.none { it.enabled })
        val selection = DomainSetStore.selectionOf(defaults)
        val compiled = store.compile(selection) as CompileResult.Compiled
        assertTrue(compiled.scope.isEmptySelection)
        assertTrue(compiled.scope.hostlist.domains.isEmpty())
        val preset = (ByedpiCliImporter.parse("-s 3") as ImportResult.Accepted).preset
        assertEquals(
            "empty hostlist must preserve the strategy argv (canonical empty list)",
            listOf("--split", "3"),
            ByedpiConfiguration(preset, compiled.scope.hostlist).toNativeArgv(),
        )
    }

    @Test
    fun builtInDefaultsPersistAndReloadVersionedJsonWithTypedCorruptRead() {
        val (store, file) = tempStore()
        assertEquals(DomainSetRead.Absent, store.load())
        assertEquals(
            listOf("youtube", "instagram", "discord", "cloudflare", "general"),
            DomainSetDefaults.groups().map { it.id },
        )

        val selection = DomainSetStore.selectionOf(
            DomainSetDefaults.groups().map { it.copy(enabled = it.id == "youtube") },
            customDomains = listOf("custom.example.com"),
        )
        assertTrue("save must succeed for a valid selection", store.save(selection) is DomainSetSaveResult.Saved)
        assertTrue(
            "atomic write must not leave a temp file",
            !java.io.File(file.parentFile, file.name + ".tmp").exists(),
        )

        val loaded = store.load()
        assertTrue("roundtrip must be Valid, got $loaded", loaded is DomainSetRead.Valid)
        assertEquals(selection, (loaded as DomainSetRead.Valid).selection)

        file.writeText("{broken", Charsets.UTF_8)
        assertEquals(DomainSetRead.Corrupt, store.load())

        val wrongVersion = JSONObject().put("schemaVersion", 99).put("hash", "x").put("groups", org.json.JSONArray()).put("customDomains", org.json.JSONArray())
        file.writeText(wrongVersion.toString(), Charsets.UTF_8)
        assertEquals("unknown schemaVersion must be Corrupt, never silent defaults", DomainSetRead.Corrupt, store.load())

        store.save(selection)
        val tampered = JSONObject(file.readText(Charsets.UTF_8)).put("hash", "deadbeef")
        file.writeText(tampered.toString(), Charsets.UTF_8)
        assertEquals("hash mismatch must be Corrupt", DomainSetRead.Corrupt, store.load())
    }

    @Test
    fun importDiffClassifiesAddedRemovedInvalidEntries() {
        val store = tempStore().first
        val previous = DomainSetStore.selectionOf(emptyList(), customDomains = listOf("alpha.example", "beta.example"))
        val diff = store.computeDiff(previous, listOf("beta.example", "gamma.example", "10.0.0.0/8"))
        assertEquals(listOf("gamma.example"), diff.added)
        assertEquals(listOf("alpha.example"), diff.removed)
        assertEquals(1, diff.invalid.size)
        assertEquals(DomainEntryKind.CIDR, diff.invalid.single().kind)
    }

    @Test
    fun maxCapacitySelectionComposesWithinRaisedNativeCaps() {
        assertEquals("ByedpiHostlist entry cap stays the contract value", 256, ByedpiHostlist.MAX_ENTRIES)
        assertEquals("ByedpiHostlist input cap stays the contract value", 16_384, ByedpiHostlist.MAX_INPUT_CHARS)

        val store = tempStore().first
        val preset = (ByedpiCliImporter.parse("-s 3") as ImportResult.Accepted).preset
        val composed = store.compose(maxCapacitySelection(), preset)
        assertTrue("max-capacity single-group composition must fit, got $composed", composed is ComposeResult.Composed)
        val argv = (composed as ComposeResult.Composed).argv
        assertTrue("argv ${argv.size} must stay within the raised argument cap", argv.size <= 320)
        assertTrue("argv chars must stay within the raised char cap", argv.sumOf(String::length) <= 24_576)
    }

    @Test
    fun composeRejectsOversizeAsTypedErrorAndKeepsLastGood() {
        val store = tempStore().first
        val singleGroup = (ByedpiCliImporter.parse("-s 3") as ImportResult.Accepted).preset
        val first = store.compose(maxCapacitySelection(), singleGroup)
        assertTrue(first is ComposeResult.Composed)
        val good = store.lastGood
        assertTrue("successful compose must publish last-good", good != null)

        val multiGroup = (
            ByedpiCliImporter.parse("-s-20000:17:20000+nmh -A t,r,s,c -d-1 -Qr -M h,d,r -a1 -t8") as ImportResult.Accepted
            ).preset
        val oversize = store.compose(maxCapacitySelection(), multiGroup)
        assertTrue("oversize must be a typed rejection, got $oversize", oversize is ComposeResult.Rejected)
        assertTrue(
            "native transport limit must be the typed reason",
            (oversize as ComposeResult.Rejected).error is ComposeError.NativeTransportExceeded,
        )
        assertEquals("last-good must survive a failed compose", good, store.lastGood)
    }
    /**
     * CT-I07-16.9 (INV9.13, adversarial CZ-05): the domain draft reaches the file only after the
     * switch owner admitted the recomposed target — a Busy answer must not move the saved list.
     */
    @Test
    fun draftPersistenceWaitsForOwnerAdmission() {
        assertFalse(DomainSaveAdmission.persist(false))
        assertTrue(DomainSaveAdmission.persist(true))
    }

}
