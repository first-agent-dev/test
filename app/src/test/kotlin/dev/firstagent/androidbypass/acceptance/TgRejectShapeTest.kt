package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgRejectShape
import io.github.firstagentdev.byezapret.TgStaleLinkHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-31 witness: a storm of 11 823 `BAD_INIT` could have meant three different things, and the owner had
 * to wait minutes before anyone could tell them apart. The first bytes of the refused init answer it
 * without decryption, so these tests pin the three shapes that matter and the negative cases that must
 * not be misread as one of them.
 */
class TgRejectShapeTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** A real TLS ClientHello start: FakeTLS (`ee`) clients and any TLS client begin exactly like this. */
    @Test
    fun tlsClientHelloIsNamedAsSuchSoTheLegacyEeLinkIsObvious() {
        val hello = bytes(0x16, 0x03, 0x01, 0x02, 0x00, 0x01, 0x00)
        assertEquals(TgRejectReason.TLS_HELLO, TgRejectShape.classify(hello))
        assertTrue(TgRejectShape.looksLikeTlsClientHello(hello))
        assertFalse(TgRejectShape.looksLikeHttpRequest(hello))
    }

    @Test
    fun tlsRecordVersionsOneToFourAreStillTls() {
        for (minor in 0..4) {
            val hello = bytes(0x16, 0x03, minor, 0x00)
            assertEquals("minor $minor", TgRejectReason.TLS_HELLO, TgRejectShape.classify(hello))
        }
        // Not a TLS record: 0x17 is application data, 0x03/0x05 is not a record version we accept.
        assertEquals(TgRejectReason.BAD_INIT, TgRejectShape.classify(bytes(0x17, 0x03, 0x01, 0x00)))
        assertEquals(TgRejectReason.BAD_INIT, TgRejectShape.classify(bytes(0x16, 0x03, 0x09, 0x00)))
    }

    @Test
    fun aCleartextHttpClientIsNotBlamedOnTheSecret() {
        for (prefix in listOf("GET ", "POST", "HEAD", "PUT ", "CONN", "OPTI", "DELE")) {
            val frame = prefix.map { it.code.toByte() }.toByteArray() + ByteArray(60)
            assertEquals(prefix, TgRejectReason.HTTP_CLIENT, TgRejectShape.classify(frame))
        }
        // The obf2 spec's own blacklist byte: reserved, never a valid client init.
        assertEquals(TgRejectReason.BAD_INIT, TgRejectShape.classify(bytes(0xef, 0x01, 0x02, 0x03)))
    }

    @Test
    fun anObf2ShapedFrameWithAWrongKeyStaysBadInit() {
        // Random-looking 64 bytes: this is what a stale `dd` link looks like before decryption fails.
        val frame = ByteArray(64) { (it * 37 + 11).toByte() }
        assertEquals(TgRejectReason.BAD_INIT, TgRejectShape.classify(frame))
        assertEquals("клиент прислал рукопожатие с чужим ключом", TgRejectShape.explain(TgRejectReason.BAD_INIT))
    }

    @Test
    fun shortBuffersNeverCrashAndNeverClaimAClassTheyCannotProve() {
        for (size in 0..3) {
            val short = ByteArray(size) { 0x16 }
            assertEquals("size $size", TgRejectReason.BAD_INIT, TgRejectShape.classify(short))
        }
        assertEquals(TgRejectReason.TLS_HELLO, TgRejectShape.classify(bytes(0x16, 0x03, 0x01)))
        assertEquals(TgRejectReason.BAD_INIT, TgRejectShape.classify(bytes(0x16, 0x03)))
    }

    @Test
    fun everyReasonHasAReadingForTheOwner() {
        for (reason in TgRejectReason.entries) {
            assertTrue(reason.name, TgRejectShape.explain(reason).isNotBlank())
        }
    }

    /** RC18-N6: a prefix is a shape, not proof of the sender; the shade must not turn it into one. */
    @Test
    fun shadeHintsKeepTheSameHeuristicLimitAsTheClassifier() {
        for (hint in TgStaleLinkHint.entries) {
            // CT-I07-23.13: the alongside-live variant is a plan-verbatim instruction ("Для
            // корректной работы удалите старые записи..."), backed by the same 50-reject /
            // two-thirds evidence thresholds as the heuristic hints below - the stronger wording
            // is the plan's, and the evidence bar is unchanged.
            if (hint == TgStaleLinkHint.STALE_ENTRY_ALONGSIDE_LIVE) {
                assertTrue(
                    hint.name,
                    TgStaleLinkHint.text(hint).startsWith("Для корректной работы"),
                )
            } else {
                assertTrue(hint.name, TgStaleLinkHint.text(hint).startsWith("похоже"))
            }
        }
    }
}
