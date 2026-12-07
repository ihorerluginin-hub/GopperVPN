package libcore

interface HTTPRequest {
    fun allowInsecure()
    @Throws(Exception::class) fun execute(): HTTPResponse
    fun setContent(content: ByteArray)
    fun setContentString(content: String)
    fun setHeader(key: String, value: String)
    fun setMethod(method: String)
    @Throws(Exception::class) fun setURL(url: String?)
    fun setUserAgent(userAgent: String)
}