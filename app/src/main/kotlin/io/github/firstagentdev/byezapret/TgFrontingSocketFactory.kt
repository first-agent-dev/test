package io.github.firstagentdev.byezapret

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.security.KeyStore
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.internal.tls.OkHostnameVerifier

/**
 * Pure-JVM `SSLSocketFactory` wrapper for `DIRECT_WS` TLS SNI fronting (SLICE-I04-7 / CT-I04-7.2).
 *
 * Overrides ONLY the outbound TLS ClientHello SNI extension to [frontingSni] (default
 * `sprinthost.ru`, matching `Flowseal/tg-ws-proxy` `proxy/pool.py:180`), while preserving
 * the HTTP `Host: kws{dc}.web.telegram.org` header and full system CA trust-chain validation.
 *
 * Wraps the created [SSLSocket] in [FrontingSslSocket] so OkHttp's post-create
 * `Platform.configureTlsExtensions()` cannot overwrite the fronting SNI back to the target host.
 */
class TgFrontingSocketFactory(
    private val delegate: SSLSocketFactory,
    private val frontingSni: String = DEFAULT_FRONTING_SNI,
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
        wrap(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String?, port: Int): Socket =
        wrap(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        wrap(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        wrap(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        wrap(delegate.createSocket(address, port, localAddress, localPort))

    private fun wrap(socket: Socket): Socket {
        if (socket !is SSLSocket) return socket
        return FrontingSslSocket(socket, frontingSni).apply { pinSni() }
    }

    internal class FrontingSslSocket(
        private val delegate: SSLSocket,
        private val frontingSni: String,
    ) : SSLSocket() {
        fun pinSni() {
            val params = delegate.sslParameters
            params.serverNames = listOf(SNIHostName(frontingSni))
            delegate.sslParameters = params
        }

        override fun setSSLParameters(params: SSLParameters) {
            params.serverNames = listOf(SNIHostName(frontingSni))
            delegate.sslParameters = params
        }

        override fun getSSLParameters(): SSLParameters = delegate.sslParameters

        override fun startHandshake() {
            pinSni()
            delegate.startHandshake()
        }

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun getEnabledCipherSuites(): Array<String> = delegate.enabledCipherSuites
        override fun setEnabledCipherSuites(suites: Array<out String>?) { delegate.enabledCipherSuites = suites }
        override fun getSupportedProtocols(): Array<String> = delegate.supportedProtocols
        override fun getEnabledProtocols(): Array<String> = delegate.enabledProtocols
        override fun setEnabledProtocols(protocols: Array<out String>?) { delegate.enabledProtocols = protocols }
        override fun getSession(): SSLSession = delegate.session
        override fun getHandshakeSession(): SSLSession? = delegate.handshakeSession
        override fun addHandshakeCompletedListener(listener: HandshakeCompletedListener?) = delegate.addHandshakeCompletedListener(listener)
        override fun removeHandshakeCompletedListener(listener: HandshakeCompletedListener?) = delegate.removeHandshakeCompletedListener(listener)
        override fun setUseClientMode(mode: Boolean) { delegate.useClientMode = mode }
        override fun getUseClientMode(): Boolean = delegate.useClientMode
        override fun setNeedClientAuth(need: Boolean) { delegate.needClientAuth = need }
        override fun getNeedClientAuth(): Boolean = delegate.needClientAuth
        override fun setWantClientAuth(want: Boolean) { delegate.wantClientAuth = want }
        override fun getWantClientAuth(): Boolean = delegate.wantClientAuth
        override fun setEnableSessionCreation(flag: Boolean) { delegate.enableSessionCreation = flag }
        override fun getEnableSessionCreation(): Boolean = delegate.enableSessionCreation
        override fun connect(endpoint: SocketAddress?) = delegate.connect(endpoint)
        override fun connect(endpoint: SocketAddress?, timeout: Int) = delegate.connect(endpoint, timeout)
        override fun bind(bindpoint: SocketAddress?) = delegate.bind(bindpoint)
        override fun getInetAddress(): InetAddress? = delegate.inetAddress
        override fun getLocalAddress(): InetAddress = delegate.localAddress
        override fun getPort(): Int = delegate.port
        override fun getLocalPort(): Int = delegate.localPort
        override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress
        override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress
        override fun getInputStream(): InputStream = delegate.inputStream
        override fun getOutputStream(): OutputStream = delegate.outputStream
        override fun setTcpNoDelay(on: Boolean) { delegate.tcpNoDelay = on }
        override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
        override fun setSoLinger(on: Boolean, linger: Int) = delegate.setSoLinger(on, linger)
        override fun getSoLinger(): Int = delegate.soLinger
        override fun sendUrgentData(data: Int) = delegate.sendUrgentData(data)
        override fun setOOBInline(on: Boolean) { delegate.oobInline = on }
        override fun getOOBInline(): Boolean = delegate.oobInline
        override fun setSoTimeout(timeout: Int) { delegate.soTimeout = timeout }
        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun setSendBufferSize(size: Int) { delegate.sendBufferSize = size }
        override fun getSendBufferSize(): Int = delegate.sendBufferSize
        override fun setReceiveBufferSize(size: Int) { delegate.receiveBufferSize = size }
        override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize
        override fun setKeepAlive(on: Boolean) { delegate.keepAlive = on }
        override fun getKeepAlive(): Boolean = delegate.keepAlive
        override fun setTrafficClass(tc: Int) { delegate.trafficClass = tc }
        override fun getTrafficClass(): Int = delegate.trafficClass
        override fun setReuseAddress(on: Boolean) { delegate.reuseAddress = on }
        override fun getReuseAddress(): Boolean = delegate.reuseAddress
        override fun close() = delegate.close()
        override fun shutdownInput() = delegate.shutdownInput()
        override fun shutdownOutput() = delegate.shutdownOutput()
        override fun isConnected(): Boolean = delegate.isConnected
        override fun isBound(): Boolean = delegate.isBound
        override fun isClosed(): Boolean = delegate.isClosed
        override fun isInputShutdown(): Boolean = delegate.isInputShutdown
        override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown
    }

    companion object {
        const val DEFAULT_FRONTING_SNI: String = "sprinthost.ru"

        fun createDefault(frontingSni: String = DEFAULT_FRONTING_SNI): Pair<SSLSocketFactory, X509TrustManager> {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), null)
            return TgFrontingSocketFactory(sslContext.socketFactory, frontingSni) to trustManager
        }
    }
}

/**
 * Strict `HostnameVerifier` for `DIRECT_WS` TLS SNI fronting (CT-I04-7.2).
 *
 * Unlike upstream's `check_hostname=False`, this verifier requires the peer certificate
 * (already validated against the system CA trust store) to match a Telegram WebSocket host
 * (`kws{1..5}[-1].web.telegram.org`) using OkHttp's RFC 2818 SAN verifier.
 */
object TgTelegramHostnameVerifier : HostnameVerifier {
    private val KWS_HOST_REGEX = Regex("^kws[1-5](?:-1)?\\.web\\.telegram\\.org$")

    override fun verify(hostname: String?, session: SSLSession?): Boolean {
        if (hostname.isNullOrBlank() || session == null) return false
        val lower = hostname.lowercase()
        if (!KWS_HOST_REGEX.matches(lower)) return false
        return OkHostnameVerifier.INSTANCE.verify(lower, session)
    }
}
