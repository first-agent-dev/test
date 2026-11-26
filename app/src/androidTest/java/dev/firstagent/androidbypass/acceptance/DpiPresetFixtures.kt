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
}
