package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByeDpiOperation
import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiConfiguration
import io.github.firstagentdev.byezapret.ByeDpiCapability
import io.github.firstagentdev.byezapret.FallbackTrigger
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.OffsetAnchor
import io.github.firstagentdev.byezapret.OffsetRegion
import io.github.firstagentdev.byezapret.PositionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ByedpiCliImporterTest {
    @Test
    fun parsesCommunityLineToTypedOrderedGroupsAndCanonicalArgv() {
        val line = "-s-20000:17:20000+nmh -A t,r,s,c -d-1 -Qr -M h,d,r -a1 -t8"
        val preset = accepted(line)

        assertTrue(preset.summary().contains(ByedpiCliImporter.ENGINE_REVISION))
        val modifierOnly = accepted("-s+nmh")
        val modifierPosition = (modifierOnly.groups.single().operations.single() as ByeDpiOperation.Position).spec
        assertEquals(0, modifierPosition.offset)
        assertEquals(OffsetAnchor.NONE, modifierPosition.anchor)
        assertEquals(OffsetRegion.MIDDLE, modifierPosition.region)
        assertTrue(modifierOnly.warnings.single().contains("h"))
        assertEquals(2, preset.groups.size)
        assertEquals(FallbackTrigger.TORST, preset.groups[1].triggers[0])
        assertEquals(4, preset.groups[1].triggers.size)

        val split = preset.groups[0].operations[0] as ByeDpiOperation.Position
        assertEquals(PositionMode.SPLIT, split.mode)
        assertEquals(-16384, split.spec.offset)
        assertEquals(16, split.spec.repeatCount)
        assertEquals(16384, split.spec.step)
        assertEquals(OffsetAnchor.NONE, split.spec.anchor)
        assertEquals(OffsetRegion.MIDDLE, split.spec.region)

        assertTrue(preset.warnings.any { it.contains("-20000") && it.contains("-16384") })
        assertTrue(preset.warnings.any { it.contains("17") && it.contains("16") })
        assertTrue(preset.warnings.any { it.contains("20000") && it.contains("16384") })
        assertTrue(preset.warnings.any { it.contains("суффикс") && it.contains("h") })

        val argv = preset.toNativeArgv()
        assertEquals(argv, preset.copy(sourceLine = "; arbitrary shell text").toNativeArgv())
        val canonical = preset.toCanonicalJson()
        assertTrue(canonical.contains("\"schemaVersion\":1"))
        assertTrue(canonical.contains("\"revision\":\"${ByedpiCliImporter.ENGINE_REVISION}\""))
        assertTrue(canonical.contains("\"sourceLine\":\"$line\""))
        assertTrue(canonical.contains("\"warnings\""))
        assertEquals(
            listOf(
                "--split", "-16384:16:16384+nm",
                "--auto", "t,r,s,c",
                "--disorder", "-1",
                "--fake-tls-mod", "r",
                "--mod-http", "h,d,r",
                "--udp-fake", "1",
                "--ttl", "8",
            ),
            argv,
        )
    }

    @Test
    fun lowersAuditedTypedOperationsInInputOrder() {
        val preset = accepted("--oob=-1 --disoob=2 --fake-offset=3:2:0+he --tlsrec=4 --oob-data=A --tlsminor=1 --udp-fake=0")
        assertEquals(
            listOf(
                "--oob", "-1",
                "--disoob", "2",
                "--fake-offset", "3:2:0+he",
                "--tlsrec", "4",
                "--oob-data", "A",
                "--tlsminor", "1",
                "--udp-fake", "0",
            ),
            preset.toNativeArgv(),
        )
        assertTrue(ByedpiCliImporter.parse("-eAB") is ImportResult.Rejected)
        assertTrue(ByedpiCliImporter.parse("-e\u0001") is ImportResult.Rejected)
    }

    @Test
    fun rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds() {
        listOf("-s1:0", "-s1:-1", "-s1:2:-1", "-s\u0661").forEach { line ->
            val result = ByedpiCliImporter.parse(line)
            assertTrue("Expected invalid bounds to reject: $line", result is ImportResult.Rejected)
        }
        assertTrue(ByedpiCliImporter.parse("-s1:17:16385").let { it is ImportResult.Accepted })
    }

    @Test
    fun rejectsOutOfRangeNonClampableSourceOptions() {
        listOf("-t256", "-m0", "-m256", "-a17").forEach { line ->
            assertTrue("Expected source-range input to reject: $line", ByedpiCliImporter.parse(line) is ImportResult.Rejected)
        }
        assertTrue(ByedpiCliImporter.parse("-t255 -m255 -a16 -f1") is ImportResult.Accepted)
    }

    /**
     * CT-I05-5.1: hard rejects that survive the skip transition — shell syntax,
     * invalid typed values, and every hostlist/file form (INV4 / slot-B hint).
     * Unknown OPTIONS are NOT here anymore: they skip with a warning.
     */
    @Test
    fun rejectsShellSyntaxInvalidValuesAndHostlistForms() {
        listOf(
            "-s1; cat /etc/passwd",
            "-s1 | tee /tmp/x",
            "-s1 & sleep 5",
            "-s1 \$HOME",
            "-s1 --hosts /tmp/hosts",
            "-s1 -A t",
        ).forEach { line ->
            assertTrue("Expected hard reject: $line", ByedpiCliImporter.parse(line) is ImportResult.Rejected)
        }
        // CT-I05-5.1 flip: unknown options skip pair-wise and land in warnings.
        val skipped = accepted("-t8 -j :127.0.0.1/32 --unknown-option -f-1")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), skipped.toNativeArgv())
        assertTrue(skipped.warnings.any { it.contains("не поддерживаются и пропущены") })
    }

    @Test
    fun preservesExactSniPlaceholderAndRequiresValidatedBindingForLowering() {
        val preset = accepted("-n {sni} -f-1")
        assertTrue(preset.summary().contains("fake-sni({sni})"))
        assertTrue(runCatching { preset.toNativeArgv() }.isFailure)
        assertTrue(runCatching { preset.toNativeArgv("bad host.example") }.isFailure)

        val argv = preset.toNativeArgv("target.example")
        assertEquals(listOf("--fake-sni", "target.example", "--fake", "-1"), argv)
        assertEquals(
            listOf("--fake-sni", "xn--bcher-kva.example", "--fake", "-1"),
            preset.toNativeArgv("b\u00fccher.example"),
        )
        assertTrue(runCatching { preset.toNativeArgv("192.0.2.1") }.isFailure)
        assertTrue(ByedpiCliImporter.parse("-n {other.example} -f1") is ImportResult.Rejected)
    }

    @Test
    fun retainsMd5AsCapabilityRequirementInsteadOfDroppingIt() {
        val preset = accepted("-S -f-1")
        assertEquals(setOf(ByeDpiCapability.TCP_MD5_SIGNATURE), preset.requiredCapabilities)
        assertTrue(preset.toNativeArgv().contains("--md5sig"))
        assertTrue(preset.groups.single().operations.any { it == ByeDpiOperation.Md5Signature })
        assertTrue(preset.toCanonicalJson().contains("\"TCP_MD5_SIGNATURE\""))
    }

    @Test
    fun admitsLiteralWhiteSniPoolAsRepeatedFlagsWithNormalization() {
        // CT-I05-3.4 form (b): literal white-SNI pool — lowercase/strip/dedupe at
        // import, lowered as repeated --fake-sni flags with no target binding.
        val preset = accepted("-n Google.COM. -f-1 -n google.com -n youtube.com")
        val literals = preset.groups.single().operations.filterIsInstance<ByeDpiOperation.FakeSniLiteral>()
        assertEquals(listOf("google.com", "youtube.com"), literals.map { it.host })
        assertTrue(preset.warnings.any { it.contains("Дубликат white-SNI") })
        assertEquals(
            listOf("--fake-sni", "google.com", "--fake", "-1", "--fake-sni", "youtube.com"),
            preset.toNativeArgv(),
        )
        assertTrue(preset.toCanonicalJson().contains("\"fakeSniLiteral\""))
        // Literal pool lowers without any target hostname (unlike the {sni} placeholder).
        assertEquals(listOf("--fake-sni", "google.com"), accepted("-n google.com").toNativeArgv())
    }

    @Test
    fun rejectsInvalidWhiteSniLiteralsAtomically() {
        listOf(
            "-n 192.0.2.1",
            "-n bad_host.example",
            "-n {other.example}",
            "-n .",
            "-n -",
        ).forEach { line ->
            assertTrue("Expected white-SNI rejection: $line", ByedpiCliImporter.parse(line) is ImportResult.Rejected)
        }
        // Atomicity: one bad literal rejects the whole line.
        assertTrue(ByedpiCliImporter.parse("-f1 -n 192.0.2.1") is ImportResult.Rejected)
        // The exact {sni} placeholder keeps its own typed form.
        assertTrue(ByedpiCliImporter.parse("-n {sni} -f1") is ImportResult.Accepted)
    }

    // ---- CT-I05-5.1: partial import (skip + warning) ----

    @Test
    fun skipsUnknownValueOptionPairsAttachedAndDetached() {
        // attached value travels inside the token
        val attached = accepted("-t8 -V853 -f-1")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), attached.toNativeArgv())
        // detached value is consumed by the pair — never re-parsed as an option
        val detached = accepted("-t8 -V 853 -f-1")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), detached.toNativeArgv())
        assertTrue(detached.warnings.any { it.contains("-V") && it.contains("не поддерживаются и пропущены") })
        // engine long with a value: same pair-wise skip
        val longPair = accepted("-t8 --max-conn 4096 -f-1")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), longPair.toNativeArgv())
        assertTrue(longPair.warnings.any { it.contains("--max-conn") })
        // the skipped value never reaches the engine argv
        assertTrue(attached.toNativeArgv().none { it.contains("853") })
    }

    @Test
    fun skipsNoValueUnknownsWithoutEatingNeighbours() {
        // -Y / --drop-sack take no value in the engine: the neighbour token survives.
        val preset = accepted("-Y -t8 -f-1 --drop-sack -a0")
        assertEquals(listOf("--ttl", "8", "--fake", "-1", "--udp-fake", "0"), preset.toNativeArgv())
        val warning = preset.warnings.single { it.contains("не поддерживаются и пропущены") }
        assertTrue(warning.contains("-Y"))
        assertTrue(warning.contains("--drop-sack"))
    }

    @Test
    fun recordsSkippedFlagsAndJunkInWarningsChannel() {
        val preset = accepted("-Y -V853 -t8 Обход DNS")
        val skipped = preset.warnings.single { it.contains("не поддерживаются и пропущены") }
        assertTrue(skipped.contains("-Y"))
        assertTrue(skipped.contains("-V"))
        assertTrue(preset.warnings.any { it.contains("нераспознанный текст пропущен") && it.contains("Обход") })
        // warnings ride the provenance JSON channel
        assertTrue(preset.toCanonicalJson().contains("\"warnings\""))
    }

    @Test
    fun groupsQuotedTokensAndJoinsBackslashContinuations() {
        val doubleQuoted = accepted("-t8 -n \"google.com\" -f-1")
        assertEquals(
            listOf("google.com"),
            doubleQuoted.groups.single().operations.filterIsInstance<ByeDpiOperation.FakeSniLiteral>().map { it.host },
        )
        val singleQuoted = accepted("-t8 -n 'youtube.com' -f-1")
        assertEquals(
            listOf("youtube.com"),
            singleQuoted.groups.single().operations.filterIsInstance<ByeDpiOperation.FakeSniLiteral>().map { it.host },
        )
        // multi-line paste joined on trailing backslash (shell continuation)
        val multiline = accepted("-t8 \\\n-f-1")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), multiline.toNativeArgv())
        // an unclosed quote still rejects
        assertTrue(ByedpiCliImporter.parse("-t8 -n \"google.com") is ImportResult.Rejected)
    }

    @Test
    fun skipsJunkAndCommentTokensWhereOptionExpected() {
        val preset = accepted("-t8 Обход чисто DNS over TLS -f-1 # заметка")
        assertEquals(listOf("--ttl", "8", "--fake", "-1"), preset.toNativeArgv())
        val junk = preset.warnings.single { it.contains("нераспознанный текст пропущен") }
        assertTrue(junk.contains("Обход"))
        assertTrue(junk.contains("заметка"))
    }

    @Test
    fun unionsStrategyHostlistAcrossFormsAndNoticesScope() {
        val attached = accepted("-t8 -H:a.example -H:b.example")
        assertEquals(listOf("a.example", "b.example"), attached.strategyHostlist?.domains)
        assertTrue(attached.warnings.any { it.contains("область стратегии: 2 доменов") })
        // the composition emits the union scope ahead of the native group operations
        val argv = ByedpiConfiguration(attached, attached.strategyHostlist!!).toNativeArgv()
        assertEquals(listOf("--hosts", ":a.example\nb.example"), argv.take(2))
        // detached short and both long forms carry the same inline-only contract
        val detached = accepted("-t8 -H :c.example")
        assertEquals(listOf("c.example"), detached.strategyHostlist?.domains)
        val longInline = accepted("-t8 --hosts=:d.example")
        assertEquals(listOf("d.example"), longInline.strategyHostlist?.domains)
        val longDetached = accepted("-t8 --hosts :e.example")
        assertEquals(listOf("e.example"), longDetached.strategyHostlist?.domains)
        // the union is a set: repeated domains collapse
        val dedup = accepted("-t8 -H:a.example -H:a.example")
        assertEquals(listOf("a.example"), dedup.strategyHostlist?.domains)
        val plain = accepted("-t8 -f-1")
        assertTrue("a line without -H carries no strategy scope", plain.strategyHostlist == null)
    }

    @Test
    fun rejectsHostlistPathsMalformedInlineAndBareFlag() {
        fun messageOf(line: String): String {
            val result = ByedpiCliImporter.parse(line)
            assertTrue("Expected reject: $line", result is ImportResult.Rejected)
            return (result as ImportResult.Rejected).message.orEmpty()
        }
        // non-: value = filesystem path → INV4 hard reject (kept from slot A)
        assertTrue(messageOf("-t8 -H /tmp/hosts").contains("INV4"))
        assertTrue(messageOf("-t8 --hosts=/tmp/hosts").contains("INV4"))
        assertTrue(messageOf("-t8 --hosts /etc/hosts.txt").contains("INV4"))
        // bare -H with no value → typed missing-value error
        assertTrue(messageOf("-t8 -H").contains("требуется значение"))
        // quotes are grouping only: domains stay newline-separated, a space is invalid
        assertTrue(messageOf("-t8 -H:\"a.example b.example\"").contains("Некорректный домен"))
        // one bad domain rejects the whole union atomically
        assertTrue(messageOf("-t8 -H:a.example -H:not_a_domain").contains("Некорректный домен"))
    }

    private fun accepted(line: String) = when (val result = ByedpiCliImporter.parse(line)) {
        is ImportResult.Accepted -> result.preset
        is ImportResult.Rejected -> throw AssertionError("Expected accepted CLI line but got: ${result.message}")
    }
}
