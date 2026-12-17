package okhttp3.internal.tls

import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession

/** Compile-only stub: real verification lives in okhttp (CI compiles against it). */
object OkHostnameVerifier : HostnameVerifier {
    override fun verify(hostname: String?, session: SSLSession?): Boolean = true
}
