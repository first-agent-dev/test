package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.HelloFate
import io.github.firstagentdev.byezapret.TcpSocketState
import io.github.firstagentdev.byezapret.TcpState
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-1.4 (INV10): kernel data separates a lost ClientHello from a silent server. */
class TcpStateTest {
    /** Rows measured on tools/dpi-bench for a ClientHello of 523 bytes. */
    private val helloCut = TcpSocketState(state = 1, acked = 1, received = 0, unacked = 1, retransmits = 4)
    private val answerCut = TcpSocketState(state = 1, acked = 524, received = 0, unacked = 0, retransmits = 0)
    private val connecting = TcpSocketState(state = 2, acked = 0, received = 0, unacked = 1, retransmits = 3)
    private val answered = TcpSocketState(state = 1, acked = 900, received = 4000, unacked = 0, retransmits = 0)

    @Test
    fun separatesLostClientHelloFromSilentServerAndRefusesAmbiguousSockets() {
        assertEquals(HelloFate.LOST, TcpState.fate(listOf(helloCut), 523))
        assertEquals(HelloFate.DELIVERED, TcpState.fate(listOf(answerCut), 523))
        assertEquals(HelloFate.NO_TCP, TcpState.fate(listOf(connecting), 523))
        assertEquals("only a part of a split ClientHello arrived", HelloFate.LOST, TcpState.fate(listOf(answerCut.copy(acked = 200)), 523))
        assertEquals("a socket that has an answer is another connection", HelloFate.LOST, TcpState.fate(listOf(answered, helloCut), 523))
        assertEquals("sockets disagree", null, TcpState.fate(listOf(helloCut, answerCut), 523))
        assertEquals("the kernel gave nothing", null, TcpState.fate(emptyList(), 523))
    }

    @Test
    fun readsFiveNumbersPerSocket() {
        assertEquals(listOf(helloCut, answerCut), TcpSocketState.parse(longArrayOf(1, 1, 0, 1, 4, 1, 524, 0, 0, 0)))
        assertEquals(emptyList<TcpSocketState>(), TcpSocketState.parse(null))
    }
}
