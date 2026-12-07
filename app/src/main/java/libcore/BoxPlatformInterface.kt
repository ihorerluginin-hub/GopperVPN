package libcore

interface BoxPlatformInterface {
    @Throws(Exception::class) fun autoDetectInterfaceControl(fd: Int)
    @Throws(Exception::class) fun findConnectionOwner(protocol: Int, sourceAddress: String, sourcePort: Int, destinationAddress: String, destinationPort: Int): Int
    @Throws(Exception::class) fun openTun(optionsJson: String, platformOptionsJson: String): Long
    @Throws(Exception::class) fun packageNameByUid(uid: Int): String
    @Throws(Exception::class) fun uidByPackageName(packageName: String): Int
    fun useProcFS(): Boolean
    fun wifiState(): String
}