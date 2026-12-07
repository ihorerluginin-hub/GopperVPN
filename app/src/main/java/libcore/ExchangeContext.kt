package libcore

class ExchangeContext {
    @Volatile var value: String = ""
    fun errnoCode(code: Int) {}
    fun errorCode(code: Int) {}
    fun onCancel(func: Func?) {}
    fun rawSuccess(data: ByteArray) {}
    fun success(value: String) { this.value = value }
}