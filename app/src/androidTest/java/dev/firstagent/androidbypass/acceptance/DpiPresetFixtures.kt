package dev.firstagent.androidbypass.acceptance

/** Selected-SHA CLI-line fixtures; imported strings are test inputs, never executable commands. */
internal object DpiPresetFixtures {
    const val REVISION = "e2684772fbda45f2ff4fc220922a010370534216"
    const val ENGINE_VERSION = "17.3"

    // Exercises signed positions, bounded repeat/step, a parser-ignored modifier suffix, an
    // upstream -A fallback group and ordered operations from the pinned community syntax.
    const val BOUNDED_GROUPED_CLI = "-s-20000:17:20000+nmh -A t,r,s,c -d-1 -Qr -M h,d,r -a1 -t8"

    const val ORDERED_CLI = "-s3 -s8"
    const val FORBIDDEN_IPSET_CLI = "-s1 -j :127.0.0.1/32"

    // E375/E485: the stream-safe pool-12 fragment ("Dense split"): splits and disorder only,
    // no fake and no OOB byte. Tests whose oracle is byte-exact plain-HTTP traversal pin this
    // row through the product's tap flow before starting engines, because the first-run seed
    // (pool-11) adds an OOB byte and earlier fakes corrupted requests to strict fixtures.
    const val POOL_STREAM_SAFE_LINE = "-d1 -s1+s -s3+s -s6+s"
}
