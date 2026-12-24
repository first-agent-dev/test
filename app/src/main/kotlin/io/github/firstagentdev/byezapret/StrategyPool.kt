package io.github.firstagentdev.byezapret

import java.security.MessageDigest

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
    /** An OOB byte at the very start, then the name cut by a TLS record or a segment. */
    OOB_AND_RECORD,

    /** The ClientHello header itself is cut: DPI cannot tell what the first record is. The name is cut too. */
    HEADER_AND_RECORD,

    /** An unusual TLS version in the record header; the name is cut too. */
    VERSION_AND_RECORD,

    /** Splits only, the TLS records stay whole. */
    SPLIT,

    /** A fake ClientHello that dies on the way to the server, the name stays whole. */
    FAKE,

    /** A fake ClientHello, then the real one with the name cut by TLS records. */
    FAKE_AND_RECORD,

    /** Segments out of order, the name cut by TLS records. */
    DISORDER_AND_RECORD,

    /** An OOB byte inside the name. */
    OOB_IN_NAME,

    /** Several of the above in one line. */
    COMBINED,

    /** A line the user added or edited. Last, so the numbers of the standard lines never move (INV12.7). */
    OWN,
}

/**
 * Standard strategy list, revision 4 (INV12, 2026-12-24): fewer lines per method, more methods.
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
 * Methods that worked on a phone go first, the ones never seen working go last.
 *
 * YouTube needs two names at once: `googlevideo` for the video and `youtubei` for the API.
 * [CUT] puts a TLS record border inside both, whatever the length of the name (E498, E502);
 * on LTE nothing worked without such a border, so the `..._AND_RECORD` methods share it and
 * differ only in how they confuse the DPI parser.
 */
internal object StrategyPool {
    const val REVISION = 4
    const val MAX_ENTRIES = 30

    private const val CUT = "-r3+s -r-6+se"

    private fun own(id: String, name: String, line: String, seen: String) =
        StrategyPoolEntry(id, name, line, "own variant; $seen")

    private val byMethod: Map<StrategyMethod, List<StrategyPoolEntry>> = linkedMapOf(
        StrategyMethod.OOB_AND_RECORD to listOf(
            StrategyPoolEntry(
                id = "pool-11",
                name = "OOB + record split",
                sourceLine = "-o1 -r-6+se -s3+s",
                provenance = "owner 2026-12-23; WS-R cellular run: YouTube home 3/3, direct 0/3",
            ),
            own("pool-30", "OOB + two record splits", "-o1 $CUT", "LTE video 10 of 10, E501"),
            own("pool-31", "OOB + a record split every 4 bytes", "-o1 -r2:8:4+s", "LTE video 17 of 17, E501"),
            own("pool-32", "Disoob + record split", "-q1 -r-6+se -s3+s", "LTE video 17 of 17 but slow, E501"),
        ),
        StrategyMethod.HEADER_AND_RECORD to listOf(
            own("pool-33", "Header split by record and segment", "-r3 -s1 $CUT", "LTE video 40 of 40, E502"),
            own("pool-34", "Header split by record", "-r3 $CUT", "half of pool-33"),
            own("pool-35", "Header split by segment", "-s1 $CUT", "half of pool-33"),
        ),
        StrategyMethod.VERSION_AND_RECORD to listOf(
            own("pool-36", "Unknown TLS version", "-m9 $CUT", "LTE video 2 of 2, E502"),
            own("pool-37", "TLS 1.2 in the record header", "-m3 $CUT", "pool-36 with a version that exists"),
        ),
        StrategyMethod.SPLIT to listOf(
            StrategyPoolEntry(
                id = "pool-12",
                name = "Dense split",
                sourceLine = "-d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1",
                provenance = "owner 2026-12-23; also romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
            ),
            own("pool-38", "Three splits, no disorder", "-s1 -s3+s -s-6+se", "no retransmissions, so no delay"),
        ),
        StrategyMethod.FAKE to listOf(
            StrategyPoolEntry(
                id = "pool-09",
                name = "White-SNI literal (google.com) + fake/TLSREC",
                sourceLine = "-f-1 -n google.com -Qr -r3 -t4",
                provenance = "romanvht/ByeByeDPI@ee87264e proxytest_strategies.list:L31 ({sni} bound to literal google.com)",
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
        ),
        StrategyMethod.FAKE_AND_RECORD to listOf(
            own("pool-39", "Fake with white SNI", "-f-1 -t5 -n www.google.com $CUT", "Beeline LTE 0 of 74, E502"),
            own("pool-40", "Near random fake", "-f-1 -t3 -Qr $CUT", "for a DPI close to the user"),
            own("pool-41", "Random fake + header split", "-f-1 -t4 -Qr -r3 $CUT", "pool-09 with the name cut"),
        ),
        StrategyMethod.DISORDER_AND_RECORD to listOf(
            own("pool-42", "First byte late", "-d1 $CUT", "pool-22 without OOB"),
            own("pool-43", "Name out of order + header split", "-d3+s -d-6+se -r3 $CUT", "never seen on a phone"),
        ),
        StrategyMethod.OOB_IN_NAME to listOf(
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
                id = "pool-18",
                name = "OOB in SNI + disorder",
                sourceLine = "-o1+s -d3+s -a1",
                provenance = "romanvht/ByeByeDPI 1.8.3 proxytest_strategies.list",
            ),
        ),
        StrategyMethod.COMBINED to listOf(
            own("pool-44", "OOB + version + header split", "-o1 -m9 -r3 $CUT", "never seen on a phone"),
            own("pool-45", "Version + header split", "-m9 -r3 -s1 $CUT", "pool-33 and pool-36 in one line"),
            own("pool-46", "Fake + version + header split", "-f-1 -t5 -n www.google.com -m9 -r3 $CUT", "never seen on a phone"),
            own("pool-47", "Header split + OOB in the name", "-s1 -o3+s -r3 $CUT", "never seen on a phone"),
        ),
    )

    val entries: List<StrategyPoolEntry> = byMethod.values.flatten()

    private val methods: Map<String, StrategyMethod> =
        byMethod.flatMap { (method, own) -> own.map { it.sourceLine to method } }.toMap()

    fun methodOf(line: String): StrategyMethod = methods[line] ?: StrategyMethod.OWN

    /** Lines of older revisions that were dropped; [UserStrategyListStore] removes them from saved lists. */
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
        // Revision 4: fewer lines per method.
        "-o2 -r-7+se -s3+s", // pool-29, the same as pool-11 one byte later
        "-o1 -a1 -r-5+se", // pool-16, leaves youtubei whole
        "-f-1 -t5 -n www.google.com", // pool-13, failed on Wi-Fi and on LTE; pool-39 cuts the name too
        "-f-1 -t4 -Qr -r1+s", // pool-19, replaced by pool-41
        "-d1 -s1+s -r1+s -f-1 -t5 -a1", // pool-24
        "-d1 -s1+s -r1+s -e1 -m1 -o1+s -f-1 -t2", // pool-06, the server answers with a TLS alert
        "-d1 -s4+s -d8+s -s12+s -o16+s -r-5+se", // pool-25, the same
        "-q1+s -s14+s -s29+s -s30+s", // pool-17
        "-s1 -q3+s -d6+s", // pool-27
    )
}

/** Deterministic strategy hash: lowercase SHA-256 hex of the exact strategy line. */
internal fun strategyHashOf(line: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(line.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte) }
