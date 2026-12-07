package libcore

interface LocalDNSTransport {
    @Throws(Exception::class) fun exchange(context: ExchangeContext, message: ByteArray)
    @Throws(Exception::class) fun lookup(context: ExchangeContext, domain: String, network: String)
    fun networkHandle(): Long
    fun raw(): Boolean
}