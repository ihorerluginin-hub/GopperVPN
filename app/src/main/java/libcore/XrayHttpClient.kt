package libcore

import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * HTTP для подписок и обновлений. `trySocks5` — «попробовать»: если локальный
 * прокси не слушает (VPN выключен), запрос идёт напрямую, а не падает в
 * ECONNREFUSED на 127.0.0.1.
 */
class XrayHttpClient : HTTPClient {

    private var socks5Port = -1
    private var insecure = false

    override fun close() {}
    override fun keepAlive() {}
    override fun modernTLS() {}
    override fun pinnedSHA256(sha256: String) {}
    override fun pinnedTLS12() {}
    override fun restrictedTLS() {}
    override fun tryH3Direct() {}
    override fun trySocks5(port: Int) { socks5Port = port }

    override fun newRequest(): HTTPRequest = XrayHttpRequest(this)

    fun allowInsecureInternal() { insecure = true }

    private fun isPortOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 150) }
        true
    } catch (e: Exception) {
        false
    }

    fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
        if (socks5Port > 0 && isPortOpen(socks5Port)) {
            builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socks5Port)))
        }
        if (insecure) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf<TrustManager>(tm), SecureRandom())
            builder.sslSocketFactory(ctx.socketFactory, tm)
            builder.hostnameVerifier { _, _ -> true }
        }
        return builder.build()
    }
}
