package libcore

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

/**
 * Минимальный STUN-клиент (RFC 5389 binding request) для экрана проверки NAT.
 * Возвращает внешний адрес, который видит STUN-сервер.
 */
object StunClient {

    private const val MAGIC_COOKIE = 0x2112A442
    private const val BINDING_REQUEST = 0x0001
    private const val ATTR_MAPPED_ADDRESS = 0x0001
    private const val ATTR_XOR_MAPPED_ADDRESS = 0x0020

    fun test(server: String): StunResult {
        val result = StunResult()
        val target = parseServer(server)
        if (target == null) {
            result.success = false
            result.text = "bad server: $server"
            return result
        }
        return try {
            val mapped = query(target, 3000)
            if (mapped == null) {
                result.success = false
                result.text = "no response from $server"
            } else {
                result.success = true
                result.text = "External: ${mapped.first}:${mapped.second}"
            }
            result
        } catch (e: Exception) {
            result.success = false
            result.text = e.message ?: e.javaClass.simpleName
            result
        }
    }

    private fun parseServer(server: String): Pair<InetAddress, Int>? {
        val trimmed = server.trim()
        if (trimmed.isEmpty()) return null
        val host: String
        val port: Int
        if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end < 0) return null
            host = trimmed.substring(1, end)
            port = trimmed.substring(end + 1).removePrefix(":").toIntOrNull() ?: 3478
        } else {
            val colon = trimmed.lastIndexOf(':')
            if (colon < 0) {
                host = trimmed
                port = 3478
            } else {
                host = trimmed.substring(0, colon)
                port = trimmed.substring(colon + 1).toIntOrNull() ?: 3478
            }
        }
        return runCatching { InetAddress.getByName(host) to port }.getOrNull()
    }

    private fun query(target: Pair<InetAddress, Int>, timeoutMs: Int): Pair<String, Int>? {
        val transactionId = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val request = ByteArray(20)
        writeShort(request, 0, BINDING_REQUEST)
        writeShort(request, 2, 0)
        writeInt(request, 4, MAGIC_COOKIE)
        System.arraycopy(transactionId, 0, request, 8, 12)

        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            socket.send(DatagramPacket(request, request.size, target.first, target.second))

            val buffer = ByteArray(1500)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)

            val data = response.data
            val length = response.length
            if (length < 20) return null
            if (readShort(data, 0) != 0x0101) return null // binding success response

            var offset = 20
            val end = 20 + readShort(data, 2)
            while (offset + 4 <= end && offset + 4 <= length) {
                val type = readShort(data, offset)
                val attrLen = readShort(data, offset + 2)
                val valueOffset = offset + 4
                if (valueOffset + attrLen > length) break
                if (type == ATTR_XOR_MAPPED_ADDRESS || type == ATTR_MAPPED_ADDRESS) {
                    if (attrLen < 8) return null
                    val family = data[valueOffset + 1].toInt() and 0xFF
                    val port = readShort(data, valueOffset + 2)
                    val address: String
                    val realPort: Int
                    if (type == ATTR_XOR_MAPPED_ADDRESS) {
                        realPort = port xor (MAGIC_COOKIE ushr 16)
                        address = if (family == 0x01) {
                            val ip = ByteArray(4) { i ->
                                (data[valueOffset + 4 + i].toInt() xor ((MAGIC_COOKIE ushr (24 - i * 8)) and 0xFF)).toByte()
                            }
                            InetAddress.getByAddress(ip).hostAddress ?: "?"
                        } else {
                            val ip = ByteArray(16) { i ->
                                (data[valueOffset + 4 + i].toInt() xor ((MAGIC_COOKIE ushr (24 - (i % 4) * 8)) and 0xFF)).toByte()
                            }
                            InetAddress.getByAddress(ip).hostAddress ?: "?"
                        }
                    } else {
                        realPort = port
                        address = if (family == 0x01) {
                            InetAddress.getByAddress(data.copyOfRange(valueOffset + 4, valueOffset + 8)).hostAddress ?: "?"
                        } else {
                            InetAddress.getByAddress(data.copyOfRange(valueOffset + 4, valueOffset + 20)).hostAddress ?: "?"
                        }
                    }
                    return address to realPort
                }
                offset = valueOffset + ((attrLen + 3) and 3.inv())
            }
        }
        return null
    }

    private fun readShort(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun writeShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeInt(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 24) and 0xFF).toByte()
        data[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        data[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 3] = (value and 0xFF).toByte()
    }
}
