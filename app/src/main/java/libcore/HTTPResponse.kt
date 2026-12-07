package libcore

interface HTTPResponse {
    @Throws(Exception::class) fun getContent(): ByteArray
    val contentString: StringBox
    fun getHeader(key: String): StringBox
    @Throws(Exception::class) fun writeTo(path: String)
}