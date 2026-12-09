package io.github.firstagentdev.byezapret

import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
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
 */
class TgFrontingSocketFactory(
    private val delegate: SSLSocketFactory,
    private val frontingSni: String = DEFAULT_FRONTING_SNI,
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
        applyFrontingSni(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String?, port: Int): Socket =
        applyFrontingSni(delegate.createSocket(host, port))

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        applyFrontingSni(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        applyFrontingSni(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        applyFrontingSni(delegate.createSocket(address, port, localAddress, localPort))

    private fun applyFrontingSni(socket: Socket): Socket {
        if (socket is SSLSocket) {
            val params = socket.sslParameters
            params.serverNames = listOf(SNIHostName(frontingSni))
            socket.sslParameters = params
        }
        return socket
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
