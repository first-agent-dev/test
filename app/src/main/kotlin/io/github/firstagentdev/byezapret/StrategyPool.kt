package io.github.firstagentdev.byezapret

/**
 * CT-I05-3.1: one standard-list preset. The list is static; only the stepping
 * position derives from [RunJournal] (Phase C, CT-I05-6.4).
 */
internal data class StrategyPoolEntry(
    val id: String,
    val name: String,
    val sourceLine: String,
    val provenance: String,
)

/**
 * Standard strategy list, revision 2 (INV12, 2026-12-23).
 * Every line was run through `tools/dpi-bench/strategies.py`; the rules that can be
 * checked without the bench are asserted by DpiStrategyLadderTest:
 * - at most [MAX_ENTRIES] lines; one group, no `-A`, no `-S`, no `-H`;
 * - at most one OOB byte per line (`-o`/`-q`): a second one races with the server's
 *   read and corrupts the stream;
 * - `-f` always has its own `-t`: the engine default (8) can reach the server;
 * - positions ascend, otherwise the engine silently drops the rest of the line.
 *
 * An id belongs to one exact line for good: a changed line gets a new id, so votes
 * and journal rows never move to another strategy. The first five lines come from
 * different families because they are the default "Next" list ([NextShortlist]).
 */
internal object StrategyPool {
    const val REVISION = 2
    const val MAX_ENTRIES = 20

    val entries: List<StrategyPoolEntry> = listOf(
        StrategyPoolEntry(
            id = "pool-11",
            name = "OOB + record split",
            sourceLine = "-o1 -r-6+se -s3+s",
            provenance = "owner 2026-12-23; WS-R cellular run: YouTube home 3/3, direct 0/3",
        ),
        StrategyPoolEntry(
            id = "pool-12",
            name = "Dense split",
            sourceLine = "-d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1",
            provenance = "owner 2026-12-23; also romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
        ),
        StrategyPoolEntry(
            id = "pool-13",
            name = "Fake with white SNI",
            sourceLine = "-f-1 -t5 -n www.google.com",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list ({sni} = www.google.com, TTL 8 -> 5)",
        ),
        StrategyPoolEntry(
            id = "pool-14",
            name = "Disoob + record split",
            sourceLine = "-q1 -r25+s -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
        ),
        StrategyPoolEntry(
            id = "pool-15",
            name = "OOB + fake + record split",
            sourceLine = "-o1 -f-1 -t6 -r1+s",
            provenance = "pool-03 with one OOB and one fake",
        ),
        StrategyPoolEntry(
            id = "pool-09",
            name = "White-SNI literal (google.com) + fake/TLSREC",
            sourceLine = "-f-1 -n google.com -Qr -r3 -t4",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L31 ({sni} bound to literal google.com)",
        ),
        StrategyPoolEntry(
            id = "pool-16",
            name = "OOB + record split at SNI end",
            sourceLine = "-o1 -a1 -r-5+se",
            provenance = "romanvht/ByeByeDPI 1.8.3 default",
        ),
        StrategyPoolEntry(
            id = "pool-06",
            name = "OOB-data + TLS-minor mix",
            sourceLine = "-d1 -s1+s -r1+s -e1 -m1 -o1+s -f-1 -t2",
            provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L28 (udp-fake/fallback stripped)",
        ),
        StrategyPoolEntry(
            id = "pool-17",
            name = "Disoob in SNI + late splits",
            sourceLine = "-q1+s -s14+s -s29+s -s30+s",
            provenance = "pool-08 without the second OOB",
        ),
        StrategyPoolEntry(
            id = "pool-18",
            name = "OOB in SNI + disorder",
            sourceLine = "-o1+s -d3+s -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
        ),
        StrategyPoolEntry(
            id = "pool-19",
            name = "Random fake + record split",
            sourceLine = "-f-1 -t4 -Qr -r1+s",
            provenance = "pool-01 with an explicit TTL",
        ),
        StrategyPoolEntry(
            id = "pool-20",
            name = "OOB + split, record at 20",
            sourceLine = "-o2 -O4 -s5 -r20+s",
            provenance = "pool-07 without the second OOB",
        ),
        StrategyPoolEntry(
            id = "pool-21",
            name = "Splits + disoob in SNI middle",
            sourceLine = "-s1+sm -s5+sm -q7+sm -r6 -Mh",
            provenance = "pool-05 with positions in order, without the unstable fake",
        ),
        StrategyPoolEntry(
            id = "pool-22",
            name = "Disorder + OOB in SNI + record split",
            sourceLine = "-d1 -o3+s -r-5+se",
            provenance = "own variant",
        ),
        StrategyPoolEntry(
            id = "pool-23",
            name = "OOB + record split + disorder",
            sourceLine = "-o1 -r1+s -s1+s -d3+s -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
        ),
        StrategyPoolEntry(
            id = "pool-24",
            name = "Split + record split + fake",
            sourceLine = "-d1 -s1+s -r1+s -f-1 -t5 -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list (TTL 8 -> 5)",
        ),
        StrategyPoolEntry(
            id = "pool-25",
            name = "Mixed split/disorder + one OOB",
            sourceLine = "-d1 -s4+s -d8+s -s12+s -o16+s -r-5+se",
            provenance = "own variant, replaces pool-02",
        ),
        StrategyPoolEntry(
            id = "pool-26",
            name = "Fake past SNI with white SNI",
            sourceLine = "-f64+se -n www.google.com -t5 -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list ({sni} = www.google.com)",
        ),
        StrategyPoolEntry(
            id = "pool-27",
            name = "Split + disoob + disorder in SNI",
            sourceLine = "-s1 -q3+s -d6+s",
            provenance = "own variant",
        ),
        StrategyPoolEntry(
            id = "pool-28",
            name = "Fake + TLS minor version",
            sourceLine = "-f-1+sm -t5 -m2 -a1",
            provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list (TTL 7 -> 5)",
        ),
    )

    /** Revision 1 lines that were replaced; [UserStrategyListStore] removes them from saved lists. */
    val retiredLines: Set<String> = setOf(
        "-f-1 -Qr -r1+s -d8+s", // pool-01
        "-d1 -s1+s -d3+s -s6+s -d9+s -s12+s -s15+s -s20+s -s25+s -s30+s -s35+s", // pool-02
        "-o1 -f-1 -o1 -r1+s -f-1 -t6", // pool-03
        "-r-1+s -o20+sm -s3:7+sm -d5:3+sm -f300+s -Qr -f-1", // pool-04
        "-f1+nm -t6 -s1+sm -s5+sm -d3 -q7 -r6 -Mh", // pool-05
        "-o2 -O4 -s5 -o1+s -r20+s", // pool-07
        "-q1+s -s29+s -s30+s -s14+s -o5+s -f-1", // pool-08
        "-n google.com -n youtube.com -Qr -f-1 -r1+s", // pool-10
    )
}
