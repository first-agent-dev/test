package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.STRATEGY_ID_CUSTOM
import io.github.firstagentdev.byezapret.feedbackRecordFor
import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.DpiFeedbackStore
import io.github.firstagentdev.byezapret.FeedbackNotificationContent
import io.github.firstagentdev.byezapret.FeedbackPersistence
import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackRowSpec
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.acceptedUserVoteEvent
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.strategyHashOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I05-3.3 (amendment 2026-12-13, `strategy_only`): 👍/👎 votes are keyed by
 * `(strategyHash, group)` for display and toggling — visible across ladder
 * cycles, app restarts and context changes (BUG-F1: the old `sessionRunId`
 * key hid votes because every ladder step mints a new engine runId).
 * `sessionRunId` stays in the record as provenance for telemetry.
 * Absence of a vote IS UNTESTED (no explicit state row); plus the pure
 * FeedbackNotificationContent builder with the 6-row cap.
 * CT-I05-3.5 (TEST-I05-3.5): shade anchor `#N <flags>` + per-row selected
 * sides for the N2/N4 shade UX.
 */
class DpiFeedbackStoreTest {
    private class FakePersistence(var payload: String? = null) : FeedbackPersistence {
        override fun read(): String? = payload

        override fun write(rawJson: String): Boolean {
            payload = rawJson
            return true
        }
    }

    private fun record(
        vote: FeedbackVote,
        group: String = "youtube",
        runId: Long = 42L,
        timestamp: Long = 1_000L,
        hash: String = strategyHashOf("-f-1 -Qr"),
    ) = FeedbackRecord(
        sessionRunId = runId,
        timestamp = timestamp,
        group = group,
        vote = vote,
        strategyId = "pool-01",
        strategyHash = hash,
        networkType = NetworkType.WIFI,
        activeDomainSetHash = "scope-hash",
        engineRevision = ByedpiCliImporter.ENGINE_REVISION,
    )

    @Test
    fun voteRoundTripsAcrossStoreInstancesThroughPersistence() {
        val persistence = FakePersistence()
        assertTrue(DpiFeedbackStore(persistence).toggle(record(FeedbackVote.CONFIRMED)))
        val reloaded = DpiFeedbackStore(persistence)
        assertEquals(
            mapOf("youtube" to FeedbackVote.CONFIRMED),
            reloaded.votesForStrategy(strategyHashOf("-f-1 -Qr")),
        )
        assertEquals(1, reloaded.recordsForStrategy(strategyHashOf("-f-1 -Qr")).size)
        // Another strategy never sees these votes: absence IS UNTESTED.
        assertTrue(reloaded.votesForStrategy(strategyHashOf("-f-1")).isEmpty())
    }

    /** CT-I06-1.5 / TEST-I06-1.5: telemetry uses persisted SET/REPLACED/CLEARED, never requested vote. */
    @Test
    fun togglingSameVoteClearsAndSwitchingReplaces() {
        val persistence = FakePersistence()
        val store = DpiFeedbackStore(persistence)
        val set = store.toggleTyped(record(FeedbackVote.CONFIRMED))
        val setEvent = acceptedUserVoteEvent(42L, "youtube", FeedbackVote.CONFIRMED, set, "abcdef012345", 1_100L, "tx-set")
        assertEquals("SET", setEvent.payload["mutation"])
        assertEquals("abcdef012345", setEvent.payload["configAlias"])
        val cleared = store.toggleTyped(record(FeedbackVote.CONFIRMED)) // same vote again → back to UNTESTED
        assertEquals("CLEARED", acceptedUserVoteEvent(42L, "youtube", FeedbackVote.CONFIRMED, cleared, "abcdef012345", 1_200L, "tx-clear").payload["voteKind"])
        assertTrue(store.votesForStrategy(strategyHashOf("-f-1 -Qr")).isEmpty())
        store.toggleTyped(record(FeedbackVote.CONFIRMED))
        val replaced = store.toggleTyped(record(FeedbackVote.REJECTED)) // switching replaces in place
        assertEquals("REPLACED", acceptedUserVoteEvent(42L, "youtube", FeedbackVote.REJECTED, replaced, "abcdef012345", 1_300L, "tx-replace").payload["mutation"])
        assertEquals(
            mapOf("youtube" to FeedbackVote.REJECTED),
            store.votesForStrategy(strategyHashOf("-f-1 -Qr")),
        )
        assertEquals(
            "no duplicate rows per (strategyHash, group)",
            1,
            DpiFeedbackStore(persistence).recordsForStrategy(strategyHashOf("-f-1 -Qr")).size,
        )
    }

    @Test
    fun recordBindsSessionRunIdStrategyIdentityAndProfileFields() {
        val persistence = FakePersistence()
        DpiFeedbackStore(persistence).toggle(record(FeedbackVote.REJECTED))
        val stored = DpiFeedbackStore(persistence).recordsForStrategy(strategyHashOf("-f-1 -Qr")).single()
        assertEquals(42L, stored.sessionRunId) // sessionRunId := provenance of the vote
        assertEquals("pool-01", stored.strategyId)
        assertEquals(strategyHashOf("-f-1 -Qr"), stored.strategyHash)
        assertEquals(NetworkType.WIFI, stored.networkType)
        assertEquals("scope-hash", stored.activeDomainSetHash)
        assertEquals(ByedpiCliImporter.ENGINE_REVISION, stored.engineRevision)
        assertEquals(1_000L, stored.timestamp)
    }

    @Test
    fun strategyHashIsDeterministicSha256HexOfLine() {
        val first = strategyHashOf("-f-1 -Qr")
        assertEquals(first, strategyHashOf("-f-1 -Qr"))
        assertEquals(64, first.length)
        assertTrue("hex digest expected: $first", first.all { it in "0123456789abcdef" })
        assertNotEquals(first, strategyHashOf("-f-1"))
    }

    @Test
    fun corruptPersistenceYieldsEmptyStore() {
        val store = DpiFeedbackStore(FakePersistence(payload = "{ broken"))
        assertTrue(store.votesForStrategy(strategyHashOf("-f-1 -Qr")).isEmpty())
    }

    /** BUG-F1 oracle: a new engine runId must not hide the strategy's votes. */
    @Test
    fun votesRemainVisibleWhenStrategyRepeatsUnderNewRunId() {
        val persistence = FakePersistence()
        val store = DpiFeedbackStore(persistence)
        store.toggle(record(FeedbackVote.CONFIRMED, runId = 42L))
        // A later ladder step mints a new runId; the same strategy still shows its vote.
        assertEquals(
            mapOf("youtube" to FeedbackVote.CONFIRMED),
            DpiFeedbackStore(persistence).votesForStrategy(strategyHashOf("-f-1 -Qr")),
        )
        // Toggle semantics keep working across runs: same vote again clears…
        store.toggle(record(FeedbackVote.CONFIRMED, runId = 99L))
        assertTrue(store.votesForStrategy(strategyHashOf("-f-1 -Qr")).isEmpty())
        // …switching replaces in place and refreshes the provenance runId.
        store.toggle(record(FeedbackVote.CONFIRMED, runId = 99L))
        store.toggle(record(FeedbackVote.REJECTED, runId = 99L))
        val replaced = store.recordsForStrategy(strategyHashOf("-f-1 -Qr")).single()
        assertEquals(99L, replaced.sessionRunId)
        assertEquals(FeedbackVote.REJECTED, replaced.vote)
    }

    /** CT-I05-6.3 (D1): `#<catalog number>` (1-based), bare flags outside the catalog. */
    @Test
    fun strategyAnchorShowsCatalogNumberAndLeavesCustomBare() {
        assertEquals("#1 -d1 -s1+s", FeedbackNotificationContent.strategyAnchor("-d1 -s1+s", 1))
        assertEquals("#10 -f-1", FeedbackNotificationContent.strategyAnchor("-f-1", 10))
        assertEquals("-d1 -s1+s", FeedbackNotificationContent.strategyAnchor("-d1 -s1+s", null))
        // Never the full summary: the anchor IS the flags line.
        assertEquals("#3 -s1+s", FeedbackNotificationContent.strategyAnchor("-s1+s", 3))
    }

    /** CT-I05-6.3: vote provenance id comes from the catalog entry — never the pinned pool. */
    @Test
    fun strategyIdComesFromProvidedCatalogEntryNotPinnedPool() {
        val record = feedbackRecordFor(
            sessionRunId = 1L,
            timestamp = 2L,
            strategyLine = "fake-line-not-in-seed",
            entryId = "user-42",
            group = "youtube",
            vote = FeedbackVote.CONFIRMED,
            networkType = NetworkType.values().first(),
            activeDomainSetHash = "scope",
            engineRevision = "r",
        )
        assertEquals("user-42", record.strategyId)
    }

    /** CT-I05-6.3: line outside the catalog → custom fallback. */
    @Test
    fun strategyIdFallsBackToCustomWithoutCatalogEntry() {
        val record = feedbackRecordFor(
            sessionRunId = 1L,
            timestamp = 2L,
            strategyLine = "legacy-line",
            entryId = null,
            group = "youtube",
            vote = FeedbackVote.REJECTED,
            networkType = NetworkType.values().first(),
            activeDomainSetHash = "scope",
            engineRevision = "r",
        )
        assertEquals(STRATEGY_ID_CUSTOM, record.strategyId)
    }

    /** CT-I05-3.5 N4: rows expose which side is selected for the vote state. */
    @Test
    fun feedbackRowsExposeSelectedSidesForVoteState() {
        val model = FeedbackNotificationContent.build(
            "#1 -f-1",
            listOf(
                FeedbackRowSpec("youtube", "YouTube", FeedbackVote.CONFIRMED),
                FeedbackRowSpec("cloudflare", "Cloudflare", FeedbackVote.REJECTED),
                FeedbackRowSpec("custom", "Свои домены", null),
            ),
        )
        val byGroup = model.rows.associateBy { row -> row.group }
        val up = byGroup.getValue("youtube")
        assertTrue("confirmed selects the 👍 side", up.upSelected)
        assertFalse("confirmed leaves the 👎 side unselected", up.downSelected)
        val down = byGroup.getValue("cloudflare")
        assertTrue("rejected selects the 👎 side", down.downSelected)
        assertFalse("rejected leaves the 👍 side unselected", down.upSelected)
        val bare = byGroup.getValue("custom")
        assertFalse("UNTESTED selects neither side", bare.upSelected || bare.downSelected)
    }

    @Test
    fun notificationContentCapsRowsAtSixWithOverflowMessage() {
        val rows = (1..8).map { index ->
            FeedbackRowSpec(
                group = "group-$index",
                label = "Группа $index",
                vote = if (index % 2 == 0) FeedbackVote.CONFIRMED else null,
            )
        }
        val model = FeedbackNotificationContent.build("Стратегия X", rows)
        assertEquals(6, model.rows.size)
        assertEquals(2, model.overflowCount)
        assertTrue(
            "overflow message must count the rest: ${model.overflowMessage}",
            model.overflowMessage!!.contains("ещё 2"),
        )
        assertEquals("Следующая стратегия", model.stepActionLabel)
        assertTrue(model.hint.contains("откройте уведомление"))
        assertEquals(FeedbackVote.CONFIRMED, model.rows[1].vote)
        assertNull(model.rows[0].vote)
        // Exactly at the cap there is no overflow line.
        val atCap = FeedbackNotificationContent.build("Стратегия X", rows.take(6))
        assertEquals(0, atCap.overflowCount)
        assertNull(atCap.overflowMessage)
    }
}
