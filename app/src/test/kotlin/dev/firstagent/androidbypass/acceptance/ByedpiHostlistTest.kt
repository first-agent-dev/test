package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.HostlistResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ByedpiHostlistTest {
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
}
