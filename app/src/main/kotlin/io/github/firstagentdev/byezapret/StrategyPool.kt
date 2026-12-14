package io.github.firstagentdev.byezapret

/**
 * CT-I05-3.1: one audited pool preset. The list is static; only the stepping
 * position derives from [RunJournal] (Phase C, CT-I05-6.4).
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
 * [ByedpiCliImporter] under INV4 numeric caps (asserted by DpiStrategyLadderTest).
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

