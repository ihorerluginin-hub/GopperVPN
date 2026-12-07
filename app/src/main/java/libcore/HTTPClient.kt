package libcore

interface HTTPClient {
    fun close()
    fun keepAlive()
    fun modernTLS()
    fun newRequest(): HTTPRequest
    fun pinnedSHA256(sha256: String)
    fun pinnedTLS12()
    fun restrictedTLS()
    fun tryH3Direct()
    fun trySocks5(port: Int)
}