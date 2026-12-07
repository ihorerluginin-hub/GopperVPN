package libcore

class XrayHttpResponse(
    private val bytes: ByteArray,
    private val headers: Map<String, List<String>>
) : HTTPResponse {

    override fun getContent(): ByteArray = bytes

    override val contentString: StringBox
        get() = StringBox().apply { value = String(bytes) }

    override fun getHeader(key: String): StringBox = StringBox().apply {
        value = headers[key]?.firstOrNull() ?: headers[key.lowercase()]?.firstOrNull() ?: ""
    }

    override fun writeTo(path: String) { java.io.File(path).writeBytes(bytes) }
}
