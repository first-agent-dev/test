package io.github.firstagentdev.byezapret

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * CT-I05-3.1: one audited pool preset. The list is static; only the stepping
 * state (cursor + last-good reference) is keyed by profile and persisted.
 */
internal data class StrategyPoolEntry(
    val id: String,
    val name: String,
    val sourceLine: String,
    val provenance: String,
)

/**
 * Audited TCP-only pool (8–12 presets). Curation rules: no `-a`/udp-fake, no
 * `-A` fallback groups (single desync group), no `-u`/`-y`/`-L` auto-failover,
 * no listener/file/cache options — every line must import cleanly through
 * [ByedpiCliImporter] under INV4 numeric caps (asserted by StrategyPoolStoreTest).
 *
 * Provenance: romanvht/ByeByeDPI @ ee87264e3bab779d3c23e41e11c45d5f8189faec,
 * `app/src/main/assets/proxytest_strategies.list` — community lines adapted
 * (udp-fake/fallback segments stripped; `{sni}` bound to a literal white-SNI
 * host), never adopted verbatim. The pinned corpus lines are audit inputs,
 * not bundled assets; only the adapted entries below ship.
 */
internal object StrategyPool {
    val entries: List<StrategyPoolEntry> = listOf(
        StrategyPoolEntry(
            id = "pool-01",
            name = "Fake + TLSREC + disorder (compact)",
            sourceLine = "-f-1 -Qr -r1+s -d8+s",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L18 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-02",
            name = "Multi split/disorder ladder",
            sourceLine = "-d1 -s1+s -d3+s -s6+s -d9+s -s12+s -s15+s -s20+s -s25+s -s30+s -s35+s",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L11 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-03",
            name = "OOB + fake + TLSREC + TTL",
            sourceLine = "-o1 -f-1 -o1 -r1+s -f-1 -t6",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L13 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-04",
            name = "Offset/repeat/step heavy + fake-TLS mod",
            sourceLine = "-r-1+s -o20+sm -s3:7+sm -d5:3+sm -f300+s -Qr -f-1",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L19 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-05",
            name = "Split + disoob + mod-http",
            sourceLine = "-f1+nm -t6 -s1+sm -s5+sm -d3 -q7 -r6 -Mh",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L10 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-06",
            name = "OOB-data + TLS-minor mix",
            sourceLine = "-d1 -s1+s -r1+s -e1 -m1 -o1+s -f-1 -t2",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L28 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-07",
            name = "Fake-offset + split",
            sourceLine = "-o2 -O4 -s5 -o1+s -r20+s",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L20 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-08",
            name = "Disoob-heavy + fake",
            sourceLine = "-q1+s -s29+s -s30+s -s14+s -o5+s -f-1",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L27 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-09",
            name = "White-SNI literal (google.com) + fake/TLSREC",
            sourceLine = "-f-1 -n google.com -Qr -r3 -t4",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L31 ({sni} bound to literal google.com)",
        ),
        StrategyPoolEntry(
            id = "pool-10",
            name = "Multi-entry white-SNI pool + fake/TLSREC",
            sourceLine = "-n google.com -n youtube.com -Qr -f-1 -r1+s",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L41 ({sni} bound to google.com + youtube.com)",
        ),
    )
}

/** Profile key for stepping state: network × domain-set hash × engine revision. */
internal data class PoolProfileKey(
    val networkType: NetworkType,
    val activeDomainSetHash: String,
    val engineRevision: String,
)

/**
 * Stepping state for one profile. `cursor` is the legacy Int next-target for
 * a custom-line active strategy (default pool[0]); `cursorLine` (Q61,
 * additive — pre-migration payloads stay readable without a schema bump so
 * `lastGood*` survives the upgrade) names the SAME next target by its
 * `sourceLine`, so combined-list reorder/delete never re-points stepping at a
 * foreign strategy. `lastGood*` reference the strategy that last reached READY
 * (rollback source, never overwritten by a failed switch).
 */
internal data class PoolSteppingState(
    val cursor: Int = 0,
    val lastGoodId: String? = null,
    val lastGoodLine: String? = null,
    val cursorLine: String? = null,
)

internal interface StrategyPoolPersistence {
    fun read(): String?

    /** Commit-checked atomic write; `false` must leave prior state intact. */
    fun write(rawJson: String): Boolean
}

/**
 * Profile-keyed stepping state with atomic persistence. A profile change
 * (network flip, scope hash change, engine revision change) starts a fresh
 * position deterministically; corrupt payloads degrade to the fresh state.
 */
internal class StrategyPoolStore(
    private val persistence: StrategyPoolPersistence,
) {
    fun read(profile: PoolProfileKey): PoolSteppingState {
        val raw = persistence.read()
        if (raw.isNullOrBlank()) return PoolSteppingState()
        val json = runCatching { JSONObject(raw) }.getOrElse { return PoolSteppingState() }
        if (json.optInt("schemaVersion", -1) != SCHEMA_VERSION) return PoolSteppingState()
        val profileJson = json.optJSONObject("profile") ?: return PoolSteppingState()
        val storedKey = PoolProfileKey(
            networkType = runCatching {
                NetworkType.valueOf(profileJson.optString("networkType", ""))
            }.getOrDefault(NetworkType.OTHER),
            activeDomainSetHash = profileJson.optString("activeDomainSetHash", ""),
            engineRevision = profileJson.optString("engineRevision", ""),
        )
        if (storedKey != profile) return PoolSteppingState()
        return PoolSteppingState(
            cursor = json.optInt("cursor", 0).coerceIn(0, (StrategyPool.entries.size - 1).coerceAtLeast(0)),
            lastGoodId = if (json.isNull("lastGoodId")) null else json.optString("lastGoodId", "").ifBlank { null },
            lastGoodLine = if (json.isNull("lastGoodLine")) null else json.optString("lastGoodLine", "").ifBlank { null },
            cursorLine = if (json.isNull("cursorLine")) null else json.optString("cursorLine", "").ifBlank { null },
        )
    }

    fun write(profile: PoolProfileKey, state: PoolSteppingState): Boolean {
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put(
                "profile",
                JSONObject()
                    .put("networkType", profile.networkType.name)
                    .put("activeDomainSetHash", profile.activeDomainSetHash)
                    .put("engineRevision", profile.engineRevision),
            )
            .put("cursor", state.cursor)
            .put("cursorLine", state.cursorLine)
            .put("lastGoodId", state.lastGoodId)
            .put("lastGoodLine", state.lastGoodLine)
            .toString()
        return persistence.write(payload)
    }

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/** Commit-checked SharedPreferences-backed stepping-state persistence (STEP-I05-3.2). */
internal class SharedPrefsStrategyPoolPersistence(
    private val prefs: SharedPreferences,
) : StrategyPoolPersistence {
    override fun read(): String? = prefs.getString(KEY_STRATEGY_POOL_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_STRATEGY_POOL_JSON, rawJson).commit()
}

internal const val KEY_STRATEGY_POOL_JSON = "strategy_pool_stepping_json"
