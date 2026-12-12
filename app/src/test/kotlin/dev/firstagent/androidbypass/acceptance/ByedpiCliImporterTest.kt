package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByeDpiOperation
import io.github.firstagentdev.byezapret.ByedpiCliImporter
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
        listOf("-s1:0", "-s1:-1", "-s1:2:-1", "-s١").forEach { line ->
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

    @Test
    fun rejectsIpSetUnknownOptionsAndShellSyntax() {
        listOf(
            "-s1 -j :127.0.0.1/32",
            "-s1 --unknown-option",
            "-s1; cat /etc/passwd",
            "-s1 --hosts /tmp/hosts",
            "-s1 -A t",
        ).forEach { line ->
            assertTrue("Expected unsupported input to reject: $line", ByedpiCliImporter.parse(line) is ImportResult.Rejected)
        }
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
            preset.toNativeArgv("bücher.example"),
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

    private fun accepted(line: String) = when (val result = ByedpiCliImporter.parse(line)) {
        is ImportResult.Accepted -> result.preset
        is ImportResult.Rejected -> throw AssertionError("Expected accepted CLI line but got: ${result.message}")
    }
}
