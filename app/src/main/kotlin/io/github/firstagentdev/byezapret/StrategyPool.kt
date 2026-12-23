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

/** How a line hides the site name from DPI; the declaration order is the order of the groups in the app. */
internal enum class StrategyMethod {
    /** A line the user added or edited. */
    OWN,

    /** An OOB byte at the very start, then the name cut by a TLS record or a segment. */
    OOB_AND_RECORD,

    /** Splits and disorder only. */
    SPLIT,

    /** A fake ClientHello that dies on the way to the server. */
    FAKE,

    /** An OOB byte inside the name. */
    OOB_IN_NAME,
}

/**
 * Standard strategy list, revision 3 (INV12, 2026-12-24).
 * Every line was run through `tools/dpi-bench/strategies.py`; the rules that can be
 * checked without the bench are asserted by DpiStrategyLadderTest:
 * - at most [MAX_ENTRIES] lines; one group, no `-A`, no `-S`, no `-H`;
 * - at most one OOB byte per line (`-o`/`-q`): a second one races with the server's
 *   read and corrupts the stream;
 * - `-f` always has its own `-t`: the engine default (8) can reach the server;
 * - positions ascend, otherwise the engine silently drops the rest of the line.
 *
 * An id belongs to one exact line for good: a changed line gets a new id, so votes
 * and journal rows never move to another strategy. Lines are grouped by method, the
 * best line of a group first: "Next" starts with the first line of every group ([NextShortlist]).
 *
 * YouTube needs two names at once: `googlevideo` for the video and `youtubei` for the API,
 * so [StrategyMethod.OOB_AND_RECORD] lines cut both (E498; the bench prints `whole: none`).
 * Only pool-16 leaves `youtubei` whole; it stays because the owner's phone played video with it.
 */
internal object StrategyPool {
    const val REVISION = 3
    const val MAX_ENTRIES = 20

    private val byMethod: Map<StrategyMethod, List<StrategyPoolEntry>> = linkedMapOf(
        StrategyMethod.OOB_AND_RECORD to listOf(
            StrategyPoolEntry(
                id = "pool-11",
                name = "OOB + record split",
                sourceLine = "-o1 -r-6+se -s3+s",
                provenance = "owner 2026-12-23; WS-R cellular run: YouTube home 3/3, direct 0/3",
            ),
            StrategyPoolEntry(
                id = "pool-29",
                name = "OOB at 2 + record split",
                sourceLine = "-o2 -r-7+se -s3+s",
                provenance = "pool-11 with other positions; E498",
            ),
            StrategyPoolEntry(
                id = "pool-30",
                name = "OOB + two record splits",
                sourceLine = "-o1 -r3+s -r-6+se",
                provenance = "pool-11 with both words cut by TLS records; E498",
            ),
            StrategyPoolEntry(
                id = "pool-31",
                name = "OOB + a record split every 4 bytes",
                sourceLine = "-o1 -r2:8:4+s",
                provenance = "own variant: cuts any site name; E498",
            ),
            StrategyPoolEntry(
                id = "pool-16",
                name = "OOB + record split at SNI end",
                sourceLine = "-o1 -a1 -r-5+se",
                provenance = "romanvht/ByeByeDPI 1.8.3 default",
            ),
            StrategyPoolEntry(
                id = "pool-32",
                name = "Disoob + record split",
                sourceLine = "-q1 -r-6+se -s3+s",
                provenance = "pool-14 without the dependence on the name length; E498",
            ),
        ),
        StrategyMethod.SPLIT to listOf(
            StrategyPoolEntry(
                id = "pool-12",
                name = "Dense split",
                sourceLine = "-d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1",
                provenance = "owner 2026-12-23; also romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
            ),
        ),
        StrategyMethod.FAKE to listOf(
            StrategyPoolEntry(
                id = "pool-09",
                name = "White-SNI literal (google.com) + fake/TLSREC",
                sourceLine = "-f-1 -n google.com -Qr -r3 -t4",
                provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L31 ({sni} bound to literal google.com)",
            ),
            StrategyPoolEntry(
                id = "pool-19",
                name = "Random fake + record split",
                sourceLine = "-f-1 -t4 -Qr -r1+s",
                provenance = "pool-01 with an explicit TTL",
            ),
            StrategyPoolEntry(
                id = "pool-26",
                name = "Fake past SNI with white SNI",
                sourceLine = "-f64+se -n www.google.com -t5 -a1",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list ({sni} = www.google.com)",
            ),
            StrategyPoolEntry(
                id = "pool-28",
                name = "Fake + TLS minor version",
                sourceLine = "-f-1+sm -t5 -m2 -a1",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list (TTL 7 -> 5)",
            ),
            StrategyPoolEntry(
                id = "pool-24",
                name = "Split + record split + fake",
                sourceLine = "-d1 -s1+s -r1+s -f-1 -t5 -a1",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list (TTL 8 -> 5)",
            ),
            StrategyPoolEntry(
                id = "pool-06",
                name = "OOB-data + TLS-minor mix",
                sourceLine = "-d1 -s1+s -r1+s -e1 -m1 -o1+s -f-1 -t2",
                provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L28 (udp-fake/fallback stripped)",
            ),
            StrategyPoolEntry(
                id = "pool-13",
                name = "Fake with white SNI",
                sourceLine = "-f-1 -t5 -n www.google.com",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list ({sni} = www.google.com, TTL 8 -> 5)",
            ),
        ),
        StrategyMethod.OOB_IN_NAME to listOf(
            StrategyPoolEntry(
                id = "pool-21",
                name = "Splits + disoob in SNI middle",
                sourceLine = "-s1+sm -s5+sm -q7+sm -r6 -Mh",
                provenance = "pool-05 with positions in order, without the unstable fake",
            ),
            StrategyPoolEntry(
                id = "pool-25",
                name = "Mixed split/disorder + one OOB",
                sourceLine = "-d1 -s4+s -d8+s -s12+s -o16+s -r-5+se",
                provenance = "own variant, replaces pool-02",
            ),
            StrategyPoolEntry(
                id = "pool-22",
                name = "Disorder + OOB in SNI + record split",
                sourceLine = "-d1 -o3+s -r-5+se",
                provenance = "own variant",
            ),
            StrategyPoolEntry(
                id = "pool-17",
                name = "Disoob in SNI + late splits",
                sourceLine = "-q1+s -s14+s -s29+s -s30+s",
                provenance = "pool-08 without the second OOB",
            ),
            StrategyPoolEntry(
                id = "pool-27",
                name = "Split + disoob + disorder in SNI",
                sourceLine = "-s1 -q3+s -d6+s",
                provenance = "own variant",
            ),
            StrategyPoolEntry(
                id = "pool-18",
                name = "OOB in SNI + disorder",
                sourceLine = "-o1+s -d3+s -a1",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
            ),
        ),
    )

    val entries: List<StrategyPoolEntry> = byMethod.values.flatten()

    private val methods: Map<String, StrategyMethod> =
        byMethod.flatMap { (method, own) -> own.map { it.sourceLine to method } }.toMap()

    fun methodOf(line: String): StrategyMethod = methods[line] ?: StrategyMethod.OWN

    /** Lines of older revisions that were replaced; [UserStrategyListStore] removes them from saved lists. */
    val retiredLines: Set<String> = setOf(
        "-f-1 -Qr -r1+s -d8+s", // pool-01
        "-d1 -s1+s -d3+s -s6+s -d9+s -s12+s -s15+s -s20+s -s25+s -s30+s -s35+s", // pool-02
        "-o1 -f-1 -o1 -r1+s -f-1 -t6", // pool-03
        "-r-1+s -o20+sm -s3:7+sm -d5:3+sm -f300+s -Qr -f-1", // pool-04
        "-f1+nm -t6 -s1+sm -s5+sm -d3 -q7 -r6 -Mh", // pool-05
        "-o2 -O4 -s5 -o1+s -r20+s", // pool-07
        "-q1+s -s29+s -s30+s -s14+s -o5+s -f-1", // pool-08
        "-n google.com -n youtube.com -Qr -f-1 -r1+s", // pool-10
        // Revision 3: an early OOB byte, but some YouTube names stay whole; replaced by pool-29...32.
        "-q1 -r25+s -a1", // pool-14
        "-o1 -f-1 -t6 -r1+s", // pool-15
        "-o2 -O4 -s5 -r20+s", // pool-20
        "-o1 -r1+s -s1+s -d3+s -a1", // pool-23
    )
}
