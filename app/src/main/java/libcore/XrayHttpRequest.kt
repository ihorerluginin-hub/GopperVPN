package libcore

import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class XrayHttpRequest(private val client: XrayHttpClient) : HTTPRequest {

    private var url: String = ""
    private var method: String = "GET"
    private var userAgent: String = ""
    private var content: ByteArray = ByteArray(0)
    private val headers = mutableMapOf<String, String>()

    override fun allowInsecure() { client.allowInsecureInternal() }
    override fun setContent(content: ByteArray) { this.content = content }
    override fun setContentString(content: String) { this.content = content.toByteArray() }
    override fun setHeader(key: String, value: String) { headers[key] = value }
    override fun setMethod(method: String) { this.method = method }
    override fun setURL(url: String?) { this.url = url ?: "" }
    override fun setUserAgent(userAgent: String) { this.userAgent = userAgent }

    @Throws(Exception::class)
    override fun execute(): HTTPResponse {
        val request = Request.Builder().url(url).apply {
            if (userAgent.isNotBlank()) header("User-Agent", userAgent)
            headers.forEach { (k, v) -> header(k, v) }
            val body = content.toRequestBody(null as okhttp3.MediaType?)
            when (method.uppercase()) {
                "POST" -> post(body)
                "PUT" -> put(body)
                "DELETE" -> delete(body)
                "PATCH" -> patch(body)
                else -> get()
            }
        }.build()
        client.buildClient().newCall(request).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            return XrayHttpResponse(bytes, resp.headers.toMultimap())
        }
    }
}
