package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgFrontingSocketFactory
import io.github.firstagentdev.byezapret.TgTelegramHostnameVerifier
import io.github.firstagentdev.byezapret.TgTransportResources
import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgFrontingTest {

    private class RecordingSslSocket : SSLSocket() {
        private var params = SSLParameters()
        override fun getSSLParameters(): SSLParameters = params
        override fun setSSLParameters(p: SSLParameters) {
            params = p
        }
        override fun getSupportedCipherSuites(): Array<String> = emptyArray()
        override fun getEnabledCipherSuites(): Array<String> = emptyArray()
        override fun setEnabledCipherSuites(suites: Array<out String>?) = Unit
        override fun getSupportedProtocols(): Array<String> = emptyArray()
        override fun getEnabledProtocols(): Array<String> = emptyArray()
        override fun setEnabledProtocols(protocols: Array<out String>?) = Unit
        override fun getSession(): SSLSession? = null
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) = Unit
        override fun startHandshake() = Unit
        override fun setUseClientMode(mode: Boolean) = Unit
        override fun getUseClientMode(): Boolean = true
        override fun setNeedClientAuth(need: Boolean) = Unit
        override fun getNeedClientAuth(): Boolean = false
        override fun setWantClientAuth(want: Boolean) = Unit
        override fun getWantClientAuth(): Boolean = false
        override fun setEnableSessionCreation(flag: Boolean) = Unit
        override fun getEnableSessionCreation(): Boolean = true
    }

    @Test
    fun frontingSocketFactoryOverridesSniToSprinthost() {
        val fakeDelegate = object : SSLSocketFactory() {
            override fun getDefaultCipherSuites(): Array<String> = emptyArray()
            override fun getSupportedCipherSuites(): Array<String> = emptyArray()
            override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = RecordingSslSocket()
            override fun createSocket(host: String?, port: Int): Socket = RecordingSslSocket()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = RecordingSslSocket()
            override fun createSocket(host: InetAddress?, port: Int): Socket = RecordingSslSocket()
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = RecordingSslSocket()
        }

        val factory = TgFrontingSocketFactory(fakeDelegate)
        val socket = factory.createSocket("kws2.web.telegram.org", 443) as SSLSocket
        // Simulate OkHttp/Platform trying to overwrite SNI back to the target host after createSocket()
        socket.sslParameters = SSLParameters().apply {
            serverNames = listOf(SNIHostName("kws2.web.telegram.org"))
        }
        socket.startHandshake()
        val serverNames = socket.sslParameters.serverNames
        assertNotNull(serverNames)
        assertEquals(1, serverNames.size)
        val sni = serverNames[0] as SNIHostName
        assertEquals(TgFrontingSocketFactory.DEFAULT_FRONTING_SNI, sni.asciiName)
    }

    @Test
    fun telegramHostnameVerifierRejectsNonTelegramHostsAndNullSession() {
        assertFalse(TgTelegramHostnameVerifier.verify(null, null))
        assertFalse(TgTelegramHostnameVerifier.verify("", null))
        assertFalse(TgTelegramHostnameVerifier.verify("evil.example.com", null))
        assertFalse(TgTelegramHostnameVerifier.verify("sprinthost.ru", null))
        assertFalse(TgTelegramHostnameVerifier.verify("kws9.web.telegram.org", null))
    }

    @Test
    fun transportResourcesProvidesFrontingWsClientWithStrictHostnameVerifier() {
        val resources = TgTransportResources()
        try {
            val fronting = resources.frontingWsClient
            assertTrue(
                "frontingWsClient must use TgTelegramHostnameVerifier, never a permissive verifier",
                fronting.hostnameVerifier === TgTelegramHostnameVerifier,
            )
            assertEquals(resources.httpClient.dispatcher, fronting.dispatcher)
            assertEquals(resources.httpClient.connectionPool, fronting.connectionPool)
        } finally {
            resources.close()
        }
    }
}
