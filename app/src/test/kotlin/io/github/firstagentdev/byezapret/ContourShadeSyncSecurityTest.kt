package io.github.firstagentdev.byezapret

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * R4-01 regression pins (audit round 2): the SHADE_SYNC channel is gated by the
 * signature-level permission [ContourShadeSync.permissionFor] on BOTH ends — every
 * send and every register site, on both API branches — and the manifest declares and
 * requests that permission. Pre-33 context receivers are exported by default, so these
 * sites are the only sender authentication; a spoofed broadcast from another uid must
 * be rejected by the platform permission check.
 *
 * The source-contract assertions follow the TestLayerHygieneTest walk-up convention
 * and fail loudly when the tree moves. Mutational witness (E482 MA-10): removing the
 * permission argument from one register site must kill `...ReceiversRequire...`.
 */
class ContourShadeSyncSecurityTest {

    private val services = listOf(
        "ByedpiEngineService.kt",
        "TgRelayService.kt",
        "VpnModeService.kt",
    )

    private fun mainRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main/AndroidManifest.xml")
            if (candidate.isFile) {
                // parentFile is platform-nullable (JDK annotations) — elvis keeps -Werror quiet.
                return candidate.parentFile ?: error("manifest parent must exist")
            }
            dir = dir.parentFile
        }
        fail(
            "app/src/main/AndroidManifest.xml not found walking up from " +
                "${File(System.getProperty("user.dir") ?: ".").absolutePath}; " +
                "the R4-01 channel contract must fail loudly, never silently pass",
        )
        throw AssertionError("unreachable")
    }

    private fun serviceSource(name: String): String {
        val file = File(mainRoot(), "kotlin/io/github/firstagentdev/byezapret/$name")
        assertTrue("missing production source: $file", file.isFile)
        return file.readText()
    }

    @Test
    fun signaturePermissionIsDerivedFromThePackageNameAndDiffersPerPackage() {
        assertEquals(
            "io.github.firstagentdev.byezapret.permission.SHADE_SYNC",
            ContourShadeSync.permissionFor("io.github.firstagentdev.byezapret"),
        )
        assertEquals(
            "com.example.other.permission.SHADE_SYNC",
            ContourShadeSync.permissionFor("com.example.other"),
        )
        assertNotEquals(
            ContourShadeSync.permissionFor("a.b"),
            ContourShadeSync.permissionFor("a.c"),
        )
    }

    @Test
    fun shadeSyncManifestDeclaresSignaturePermissionAndRequestsIt() {
        val manifest = File(mainRoot(), "AndroidManifest.xml").readText()
        // Normalise the ${applicationId} manifest placeholder (written with \u0024 so the
        // Kotlin string template cannot claim it) to a token the raw-string regexes below
        // can match without any dollar signs.
        val placeholder = "\u0024{applicationId}"
        val normalized = manifest.replace(placeholder, "@APPID@")
        val declaration = Regex(
            """<permission\s+android:name="@APPID@\.permission\.SHADE_SYNC"\s+""" +
                """android:protectionLevel="signature"\s*/>""",
        )
        assertTrue(
            "manifest must declare @APPID@.permission.SHADE_SYNC with " +
                "protectionLevel=signature (R4-01)",
            declaration.containsMatchIn(normalized),
        )
        assertTrue(
            "the app must request its own signature permission so its senders/receivers " +
                "pass the platform check (R4-01)",
            normalized.contains("""<uses-permission android:name="@APPID@.permission.SHADE_SYNC" />"""),
        )
    }

    @Test
    fun allShadeSyncSendersBroadcastUnderTheSignaturePermission() {
        for (name in services) {
            val source = serviceSource(name)
            val guarded = Regex("""sendBroadcast\(intent, ContourShadeSync\.permissionFor\(packageName\)\)""")
            assertEquals(
                "$name must broadcast SHADE_SYNC exactly once and only under the signature " +
                    "permission (R4-01)",
                1,
                guarded.findAll(source).count(),
            )
            assertFalse(
                "$name must not contain a bare unguarded sendBroadcast(intent) (R4-01)",
                Regex("""sendBroadcast\(intent\)""").containsMatchIn(source),
            )
        }
    }

    @Test
    fun allShadeSyncReceiversRequireTheSignaturePermissionOnBothApiBranches() {
        for (name in services) {
            val source = serviceSource(name)
            val guardedRegisters = Regex(
                """registerReceiver\(receiver, filter, permission, null""" +
                    """(?:, Context\.RECEIVER_NOT_EXPORTED)?\)""",
            )
            assertEquals(
                "$name must register the SHADE_SYNC receiver with the signature permission " +
                    "on BOTH API branches: 33+ with RECEIVER_NOT_EXPORTED and pre-33 without " +
                    "(R4-01)",
                2,
                guardedRegisters.findAll(source).count(),
            )
            assertFalse(
                "$name must not register the receiver under a bare flag-less call (R4-01)",
                Regex("""registerReceiver\(receiver, filter\)""").containsMatchIn(source),
            )
            assertFalse(
                "$name must not register the receiver without the permission argument (R4-01)",
                Regex("""registerReceiver\(receiver, filter, Context\.""").containsMatchIn(source),
            )
        }
    }

    @Test
    fun engineNotificationMirrorSwallowsMalformedParcelsInsteadOfCrashing() {
        val source = serviceSource("ByedpiEngineService.kt")
        assertTrue(
            "the EXTRA_NOTIFICATION mirror must wrap unparcelling in runCatching so a " +
                "malformed parcel can never crash :engine (R4-01 defense-in-depth)",
            Regex(
                """private fun Intent\.sharedNotification\(\): Notification\? = runCatching \{""",
            ).containsMatchIn(source),
        )
    }
}
