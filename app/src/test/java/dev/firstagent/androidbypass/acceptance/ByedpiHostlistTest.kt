package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.HostlistResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ByedpiHostlistTest {
    @Test
    fun canonicalizesIdnAndDeduplicatesWithoutChangingDomainOrder() {
        val result = ByedpiHostlist.parse("Example.COM\n\nBÜCHER.example\nexample.com\n")

        assertTrue(result is HostlistResult.Accepted)
        val hostlist = (result as HostlistResult.Accepted).hostlist
        assertEquals(listOf("example.com", "xn--bcher-kva.example"), hostlist.domains)
        assertEquals(listOf("--hosts", ":example.com\nxn--bcher-kva.example"), hostlist.toNativeArgv())
    }

    @Test
    fun parsedDomainsAreImmutableAndCannotBeRebuiltThroughGeneratedCopy() {
        // Two entries ensure a toList()-only mutant exposes a mutable multi-element list;
        // Kotlin may optimize a singleton to an immutable singletonList.
        val hostlist = (ByedpiHostlist.parse("good.example\nother.example") as HostlistResult.Accepted).hostlist
        assertFalse(
            "Validated hostlists must not expose a generated data-class copy constructor",
            ByedpiHostlist::class.java.declaredMethods.any { it.name == "copy" },
        )

        try {
            @Suppress("UNCHECKED_CAST")
            (hostlist.domains as MutableList<String>).add("not a valid domain")
            fail("Parsed hostlist domains must reject mutation")
        } catch (_: UnsupportedOperationException) {
            // The backing list is immutable even when viewed through Java/Kotlin casts.
        }
        assertEquals(listOf("good.example", "other.example"), hostlist.domains)
        assertEquals(listOf("--hosts", ":good.example\nother.example"), hostlist.toNativeArgv())
    }

    @Test
    fun rejectsUrlIpCidrWildcardAndMalformedLabelsAtomically() {
        val invalidEntries = listOf(
            "https://example.com",
            "192.168.1.1",
            "127.1",
            "0x7f.1",
            "example.com/24",
            "*.example.com",
            "bad_label.example",
            "-bad.example",
            "example-.com",
        )

        invalidEntries.forEach { entry ->
            assertTrue("Expected rejection for $entry", ByedpiHostlist.parse("good.example\n$entry") is HostlistResult.Rejected)
        }
        assertTrue(ByedpiHostlist.parse("good.example\nexample.net/path") is HostlistResult.Rejected)
    }

    @Test
    fun trailingDotsAreStrippedInsteadOfRejected() {
        val accepted = ByedpiHostlist.parse("Example.COM.\nsub.example.com...\nexample.com") as HostlistResult.Accepted
        assertEquals(
            "trailing dots must be stripped and entries deduplicated",
            listOf("example.com", "sub.example.com"),
            accepted.hostlist.domains,
        )

        val deduped = ByedpiHostlist.parse("example.com.\nEXAMPLE.com") as HostlistResult.Accepted
        assertEquals(listOf("example.com"), deduped.hostlist.domains)

        assertTrue(
            "post-strip validation must still reject single labels",
            ByedpiHostlist.parse("local..") is HostlistResult.Rejected,
        )
        assertTrue(
            "dot-only entries must be rejected after stripping",
            ByedpiHostlist.parse("...") is HostlistResult.Rejected,
        )
    }

    @Test
    fun emptyHostlistDoesNotAddNativeOptionsAndOversizedDataRejects() {
        val empty = ByedpiHostlist.parse(" \n\t\n") as HostlistResult.Accepted
        assertTrue(empty.hostlist.domains.isEmpty())
        assertTrue(empty.hostlist.toNativeArgv().isEmpty())

        assertFalse(ByedpiHostlist.parse(List(300) { "host$it.example" }.joinToString("\n")) is HostlistResult.Accepted)
        assertFalse(ByedpiHostlist.parse("a".repeat(16_385)) is HostlistResult.Accepted)
    }

    @Test
    fun hostlistTextFromArgvRestoresInlineHostsForRestartFieldRestore() {
        val hostlist = (ByedpiHostlist.parse("ads.youtube.com\ncloudflare.com") as HostlistResult.Accepted).hostlist
        val argv = hostlist.toNativeArgv() + listOf("--ip", "127.0.0.1", "--port", "1080")

        assertEquals(
            "ads.youtube.com\ncloudflare.com",
            ByedpiHostlist.hostlistTextFromArgv(argv),
        )
        assertEquals("", ByedpiHostlist.hostlistTextFromArgv(listOf("--ip", "127.0.0.1")))
        assertEquals("", ByedpiHostlist.hostlistTextFromArgv(listOf("--hosts")))
        assertEquals("raw.example", ByedpiHostlist.hostlistTextFromArgv(listOf("--hosts", "raw.example")))
    }
}
