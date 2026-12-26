package okhttp3

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLSession
import okio.ByteString

/**
 * Compile-only stub of the okhttp 4.12 surface used by the tg transport files.
 * JVM tests never import okhttp themselves (verified) — CI compiles against the
 * real library and remains the arbiter of runtime behavior.
 */

class Protocol private constructor(val value: String) {
    companion object {
        @JvmField val HTTP_1_1 = Protocol("http/1.1")
        @JvmField val HTTP_2 = Protocol("h2")
        @JvmField val HTTP_2_PRIOR_KNOWLEDGE = Protocol("h2_prior_knowledge")
        @JvmField val QUIC = Protocol("quic")
    }

    override fun toString(): String = value
}

class MediaType private constructor() {
    companion object {
        @JvmStatic
        fun String.toMediaType(): MediaType = MediaType()
    }
}

class RequestBody private constructor() {
    companion object {
        @JvmStatic
        fun String.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody()

        @JvmStatic
        fun ByteArray.toRequestBody(contentType: MediaType? = null): RequestBody = RequestBody()
    }
}

class Request private constructor() {
    fun header(name: String): String? = null

    class Builder {
        fun url(url: String): Builder = this
        fun header(name: String, value: String): Builder = this
        fun addHeader(name: String, value: String): Builder = this
        fun post(body: RequestBody): Builder = this
        fun get(): Builder = this
        fun head(): Builder = this
        fun build(): Request = Request()
    }
}

class ResponseBody {
    fun contentLength(): Long = -1L
    fun byteStream(): InputStream = InputStream.nullInputStream()
    fun string(): String = ""
}

class Response internal constructor(
    val code: Int = 0,
    val protocol: Protocol = Protocol.HTTP_1_1,
    val body: ResponseBody? = null,
) : java.io.Closeable {
    val isSuccessful: Boolean get() = code in 200..299
    fun header(name: String): String? = null
    override fun close() {}

    // SLICE-I07-19 (R-1): recording builder — Tg tests construct responses to drive real logic.
    class Builder {
        private var code = 0
        private var protocol = Protocol.HTTP_1_1
        private var body: ResponseBody? = null

        fun request(request: Request): Builder = this
        fun protocol(protocol: Protocol): Builder {
            this.protocol = protocol
            return this
        }
        fun code(code: Int): Builder {
            this.code = code
            return this
        }
        fun message(message: String): Builder = this
        fun body(body: ResponseBody): Builder {
            this.body = body
            return this
        }
        fun build(): Response = Response(code, protocol, body)
    }
}

class Handshake private constructor()

interface Call {
    fun execute(): Response
    fun enqueue(callback: Callback)
    fun cancel()
    fun isCanceled(): Boolean
    fun request(): Request
}

interface Callback {
    fun onFailure(call: Call, e: IOException)
    fun onResponse(call: Call, response: Response)
}

interface Dns {
    fun lookup(hostname: String): List<InetAddress>

    companion object {
        @JvmField
        val SYSTEM: Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                InetAddress.getAllByName(hostname).toList()
        }
    }
}

class Dispatcher {
    var maxRequests: Int = 64
    var maxRequestsPerHost: Int = 5
    val executorService: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newCachedThreadPool()
    fun cancelAll() {}
}

class ConnectionPool {
    fun evictAll() {}
}

open class EventListener {
    open fun dnsStart(call: Call, domainName: String) {}
    open fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {}
    open fun secureConnectStart(call: Call) {}
    open fun secureConnectEnd(call: Call, handshake: Handshake?) {}
    open fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {}
    open fun requestHeadersStart(call: Call) {}
    open fun responseHeadersStart(call: Call) {}
    open fun responseHeadersEnd(call: Call, response: Response) {}
    open fun callStart(call: Call) {}
    open fun callEnd(call: Call) {}
    open fun callFailed(call: Call, ioe: IOException) {}

    companion object {
        @JvmField
        val NONE: EventListener = object : EventListener() {}
    }
}

interface WebSocket {
    fun send(text: String): Boolean
    fun send(bytes: ByteString): Boolean
    fun close(code: Int, reason: String?): Boolean
    fun cancel()
    fun isCanceled(): Boolean
}

open class WebSocketListener {
    open fun onOpen(webSocket: WebSocket, response: Response) {}
    open fun onMessage(webSocket: WebSocket, text: String) {}
    open fun onMessage(webSocket: WebSocket, bytes: ByteString) {}
    open fun onClosing(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onClosed(webSocket: WebSocket, code: Int, reason: String) {}
    open fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {}
}

class OkHttpClient(

    val socketFactory: javax.net.SocketFactory? = null,
    val hostnameVerifier: HostnameVerifier? = null,
    val connectTimeoutMillis: Int = 0,
    val readTimeoutMillis: Int = 0,
    val writeTimeoutMillis: Int = 0,
    val callTimeoutMillis: Long = 0,
    val dispatcher: Dispatcher = Dispatcher(),
    val connectionPool: ConnectionPool = ConnectionPool(),
) {

    fun newCall(request: Request): Call = throw UnsupportedOperationException("okhttp stub")

    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
        throw UnsupportedOperationException("okhttp stub")

    // Real OkHttpClient.newBuilder() copies every setting (OkHttpClient.kt) — the stub mirrors it.
    fun newBuilder(): Builder = Builder()
        .dispatcher(dispatcher)
        .connectionPool(connectionPool)
        .connectTimeout(connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(writeTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
        .also { b ->
            socketFactory?.let { b.socketFactory(it) }
            hostnameVerifier?.let { b.hostnameVerifier(it) }
        }

    // SLICE-I07-19 (R-1): the builder records settings the Tg validation tests assert on.
    class Builder {
        private var socketFactory: javax.net.SocketFactory? = null
        private var hostnameVerifier: HostnameVerifier? = null
        private var connectMs = 0
        private var readMs = 0
        private var writeMs = 0
        private var callMs = 0L
        private var dispatcher = Dispatcher()
        private var connectionPool = ConnectionPool()

        fun protocols(protocols: List<Protocol>): Builder = this
        fun dns(dns: Dns): Builder = this
        fun dispatcher(dispatcher: Dispatcher): Builder {
            this.dispatcher = dispatcher
            return this
        }
        fun connectionPool(connectionPool: ConnectionPool): Builder {
            this.connectionPool = connectionPool
            return this
        }
        fun eventListener(listener: EventListener): Builder = this
        fun socketFactory(socketFactory: javax.net.SocketFactory): Builder {
            this.socketFactory = socketFactory
            return this
        }
        fun connectTimeout(timeout: Long, unit: TimeUnit): Builder {
            connectMs = unit.toMillis(timeout).toInt()
            return this
        }
        fun readTimeout(timeout: Long, unit: TimeUnit): Builder {
            readMs = unit.toMillis(timeout).toInt()
            return this
        }
        fun writeTimeout(timeout: Long, unit: TimeUnit): Builder {
            writeMs = unit.toMillis(timeout).toInt()
            return this
        }
        fun callTimeout(timeout: Long, unit: TimeUnit): Builder {
            callMs = unit.toMillis(timeout)
            return this
        }
        fun pingInterval(timeout: Long, unit: TimeUnit): Builder = this
        fun sslSocketFactory(
            sslSocketFactory: javax.net.ssl.SSLSocketFactory,
            trustManager: javax.net.ssl.TrustManager,
        ): Builder = this

        fun sslSocketFactory(sslSocketFactory: javax.net.ssl.SSLSocketFactory): Builder = this
        fun hostnameVerifier(verifier: HostnameVerifier): Builder {
            hostnameVerifier = verifier
            return this
        }
        fun retryOnConnectionFailure(retry: Boolean): Builder = this
        fun followRedirects(follow: Boolean): Builder = this
        fun followSslRedirects(follow: Boolean): Builder = this
        fun build(): OkHttpClient = OkHttpClient(socketFactory, hostnameVerifier, connectMs, readMs, writeMs, callMs, dispatcher, connectionPool)
    }
}
