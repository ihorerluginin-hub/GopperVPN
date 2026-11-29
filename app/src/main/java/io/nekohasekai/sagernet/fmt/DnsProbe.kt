package io.nekohasekai.sagernet.fmt

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Проверка DNS-резолверов без crash-зависимостей от Android SDK.
 *
 * Используется автовыбором DNS: для каждого кандидата отправляется
 * минимальный DNS-запрос A-записи и проверяется, что ответ валидный.
 *OkHttp уже есть в проекте, новых зависимостей не добавляем.
 */
object DnsProbe {

    const val DEFAULT_TIMEOUT_MS = 2500L
    private const val PROBE_HOST = "example.com"
    private const val PROBE_ID = 0x5A17

    /** Минимальный DNS-запрос A-записи. */
    fun buildQuery(host: String = PROBE_HOST, id: Int = PROBE_ID): ByteArray {
        val out = ByteArrayOutputStream(64)
        out.write(id shr 8)
        out.write(id)
        // RD=1, остальные флаги нулевые
        out.write(0x01)
        out.write(0x00)
        out.write(0x00); out.write(0x01) // QDCOUNT
        out.write(0x00); out.write(0x00) // ANCOUNT
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        host.trimEnd('.').split('.').forEach { label ->
            require(label.isNotBlank() && label.length <= 63) { "Bad DNS label: $label" }
            out.write(label.length)
            label.forEach { out.write(it.code) }
        }
        out.write(0x00)
        out.write(0x00); out.write(0x01) // TYPE A
        out.write(0x00); out.write(0x01) // CLASS IN
        return out.toByteArray()
    }

    /** BASE64URL без padding — формат параметра `dns` для DoH GET. */
    fun base64UrlNoPadding(input: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val out = StringBuilder((input.size * 4 + 2) / 3)
        var i = 0
        while (i + 2 < input.size) {
            val v = ((input[i].toInt() and 0xff) shl 16) or
                    ((input[i + 1].toInt() and 0xff) shl 8) or
                    (input[i + 2].toInt() and 0xff)
            out.append(alphabet[(v shr 18) and 0x3f])
            out.append(alphabet[(v shr 12) and 0x3f])
            out.append(alphabet[(v shr 6) and 0x3f])
            out.append(alphabet[v and 0x3f])
            i += 3
        }
        when (input.size - i) {
            1 -> {
                val v = (input[i].toInt() and 0xff) shl 16
                out.append(alphabet[(v shr 18) and 0x3f])
                out.append(alphabet[(v shr 12) and 0x3f])
            }
            2 -> {
                val v = ((input[i].toInt() and 0xff) shl 16) or
                        ((input[i + 1].toInt() and 0xff) shl 8)
                out.append(alphabet[(v shr 18) and 0x3f])
                out.append(alphabet[(v shr 12) and 0x3f])
                out.append(alphabet[(v shr 6) and 0x3f])
            }
        }
        return out.toString()
    }

    /** Декодер BASE64URL/BASE64: принимает `-_`, `+/` и padding. */
    fun base64Url(input: String): ByteArray {
        val clean = input.trim().replace("\n", "").replace("\r", "").trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val out = ByteArrayOutputStream((clean.length * 3) / 4 + 3)
        var acc = 0
        var bits = 0
        for (c in clean) {
            val value = when (c) {
                '+' -> 62
                '/' -> 63
                else -> alphabet.indexOf(c)
            }
            if (value < 0) error("Invalid base64 character")
            acc = (acc shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xff)
                acc = acc and ((1 shl bits) - 1)
            }
        }
        return out.toByteArray()
    }

    /** Валидный ли это ответ на наш запрос. */
    fun isGoodResponse(bytes: ByteArray, id: Int = PROBE_ID): Boolean {
        if (bytes.size < 12) return false
        fun u16(at: Int) = ((bytes[at].toInt() and 0xff) shl 8) or (bytes[at + 1].toInt() and 0xff)
        if (u16(0) != (id and 0xffff)) return false
        val flags = u16(2)
        if (flags and 0x8000 == 0) return false // QR
        if (flags and 0x000f != 0) return false // RCODE
        if (u16(4) < 1) return false // QDCOUNT
        return u16(6) >= 1 // ANCOUNT
    }

    /** Разбор `host[:port]` / `[ipv6]:port` для обычного DNS. */
    fun hostPort(address: String, defaultPort: Int = 53): Pair<String, Int>? {
        val raw = address.trim()
        if (raw.isEmpty()) return null
        return when {
            raw.startsWith("[") -> {
                val end = raw.indexOf(']')
                if (end < 0) return null
                val host = raw.substring(1, end)
                val rest = raw.substring(end + 1)
                val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() else defaultPort
                if (host.isEmpty() || port == null || port !in 1..65535) null else host to port
            }
            raw.count { it == ':' } == 1 -> {
                val (host, portRaw) = raw.split(':')
                val port = portRaw.toIntOrNull()
                if (host.isEmpty() || port == null || port !in 1..65535) null else host to port
            }
            else -> raw to defaultPort
        }
    }

    fun probePlain(address: String): Boolean = try {
        val (host, port) = hostPort(address) ?: return false
        val query = buildQuery()
        val socket = DatagramSocket().apply { soTimeout = DEFAULT_TIMEOUT_MS.toInt() }
        try {
            val packet = DatagramPacket(query, query.size, InetAddress.getByName(host), port)
            socket.send(packet)
            val answer = ByteArray(2048)
            val response = DatagramPacket(answer, answer.size)
            socket.receive(response)
            isGoodResponse(answer.copyOfRange(response.offset, response.offset + response.length))
        } finally {
            socket.close()
        }
    } catch (_: Exception) {
        false
    }

    fun probeDoh(url: String): Boolean = try {
        val encoded = base64UrlNoPadding(buildQuery())
        val fullUrl = if ('?' in url) "$url&dns=$encoded" else "$url?dns=$encoded"
        val client = OkHttpClient.Builder()
            .connectTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(DEFAULT_TIMEOUT_MS + 1000, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
        val request = Request.Builder()
            .url(fullUrl)
            .header("Accept", "application/dns-message")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return false
            val bytes = response.body?.bytes() ?: return false
            isGoodResponse(bytes)
        }
    } catch (_: Exception) {
        false
    }

    fun probe(address: String): Boolean {
        val value = address.trim()
        if (value.isEmpty() || value.startsWith("#")) return false
        return if (value.contains("://")) probeDoh(value) else probePlain(value)
    }
}
