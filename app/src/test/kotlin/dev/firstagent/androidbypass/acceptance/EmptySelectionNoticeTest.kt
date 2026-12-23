package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.EmptySelectionNotice
import io.github.firstagentdev.byezapret.SessionMaterializeResult
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStateStore
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-1.6 (INV13): the notice follows what the engine really receives. */
class EmptySelectionNoticeTest {
    private fun arguments(line: String, vararg domains: String): List<String> = (
        SessionStateStore.materialize(SessionState(line, domains.toList()), ByedpiEngineClient.neutralDefaultArguments())
            as SessionMaterializeResult.Materialized
        ).argv

    @Test
    fun asksToChooseServicesOnlyWhenNothingIsSelected() {
        assertEquals("nothing selected", true, EmptySelectionNotice.isNeeded(arguments("-o1 -s3+s")))
        assertEquals("a service is selected", false, EmptySelectionNotice.isNeeded(arguments("-o1 -s3+s", "youtube.com")))
        assertEquals("the strategy has its own list", false, EmptySelectionNotice.isNeeded(arguments("-H :discord.com -s1")))
        assertEquals("no strategy yet", true, EmptySelectionNotice.isNeeded(ByedpiEngineClient.neutralDefaultArguments()))
    }
}
