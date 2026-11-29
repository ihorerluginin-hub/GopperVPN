package io.nekohasekai.sagernet.fmt.vpn

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.DnsProbe
import io.nekohasekai.sagernet.fmt.awg.isAwgIni
import io.nekohasekai.sagernet.fmt.awg.parseAwgConf
import io.nekohasekai.sagernet.group.RawUpdater
import moe.matsuri.nb4a.utils.Util
import org.ini4j.Ini
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader
import java.net.URLDecoder

/**
 * Читает ссылки Amnezia `vpn://`.
 *
 * Формат: `vpn://<base64url(qCompress(json))>[#имя]`. qCompress — это
 * 4 байта размера распакованных данных (big endian) и zlib-поток. Внутри
 * лежит профиль Amnezia с массивом `containers`; нужный `[Interface]`/`[Peer]`
 * конфиг находится в `last_config.config` и может быть вложен в JSON-строку.
 */
object VpnFmt {

    private const val MAX_UNCOMPRESSED = 1 shl 20 // 1 MiB

    private data class ConfigCandidate(
        val text: String,
        val awgHint: Boolean,
        val name: String?,
    )

    fun parseVpn(link: String): List<AbstractBean> {
        val body = link.removePrefix("vpn://")
        val nameFromFragment = if ('#' in body) {
            runCatching { URLDecoder.decode(body.substringAfter('#'), "UTF-8") }.getOrNull()
        } else null
        val encoded = body.substringBefore('#').filter { !it.isWhitespace() }
        if (encoded.isBlank()) error("Empty vpn:// link")

        val raw = decodeBase64Url(encoded)
        val text = decodeToText(raw)
        val rootName = if (text.trimStart().startsWith("{")) {
            val root = JSONObject(text)
            root.optString("description").ifBlank { root.optString("hostName") }
        } else null

        val candidates = if (text.trimStart().startsWith("{")) {
            extractCandidates(JSONObject(text))
        } else {
            listOf(ConfigCandidate(text, false, null))
        }
        if (candidates.isEmpty()) error("No WireGuard/AWG config in vpn:// link")

        val result = mutableListOf<AbstractBean>()
        for (candidate in candidates) {
            val ini = runCatching { Ini(StringReader(candidate.text)) }.getOrNull() ?: continue
            val isAwg = candidate.awgHint || isAwgIni(ini)
            val parsed = if (isAwg) parseAwgConf(candidate.text) else RawUpdater.parseWireGuard(candidate.text)
            val name = nameFromFragment?.takeIf { it.isNotBlank() }
                ?: candidate.name?.takeIf { it.isNotBlank() }
                ?: rootName?.takeIf { it.isNotBlank() }
            parsed.forEach { bean ->
                if (!name.isNullOrBlank()) bean.name = name
                result.add(bean)
            }
        }
        return result
    }

    /** BASE64URL/BASE64, с или без padding — без android.util.Base64. */
    private fun decodeBase64Url(input: String): ByteArray {
        val clean = input.trim().replace("\n", "").replace("\r", "").trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        val decoded = DnsProbe.base64Url(clean)
        return decoded
    }

    private fun decodeToText(raw: ByteArray): String {
        // qCompress: [4 bytes uncompressed len][zlib stream].
        if (raw.size >= 6) {
            val expected = ((raw[0].toInt() and 0xff) shl 24) or
                    ((raw[1].toInt() and 0xff) shl 16) or
                    ((raw[2].toInt() and 0xff) shl 8) or
                    (raw[3].toInt() and 0xff)
            if (expected in 1..MAX_UNCOMPRESSED && raw[4] == 0x78.toByte()) {
                runCatching {
                    String(Util.zlibDecompress(raw.copyOfRange(4, raw.size)), Charsets.UTF_8)
                }.getOrNull()?.let { return it }
            }
        }
        // Обычный zlib без qt-заголовка.
        runCatching { String(Util.zlibDecompress(raw), Charsets.UTF_8) }.getOrNull()?.let { return it }
        // Уже открытый JSON или INI.
        return String(raw, Charsets.UTF_8)
    }

    private fun extractCandidates(root: JSONObject): List<ConfigCandidate> {
        val name = root.optString("description").ifBlank { root.optString("hostName") }
        val default = root.optString("defaultContainer")
        val containers = root.optJSONArray("containers")
        if (containers != null && containers.length() > 0) {
            val found = mutableListOf<ConfigCandidate>()
            for (i in 0 until containers.length()) {
                val container = containers.optJSONObject(i) ?: continue
                val type = container.optString("container")
                if (default.isNotBlank() && containers.length() > 1 &&
                    type.isNotBlank() && !type.equals(default, ignoreCase = true)
                ) continue

                val protocol = when {
                    container.has("awg") -> "awg"
                    container.has("wireguard") -> "wireguard"
                    type.contains("awg", ignoreCase = true) -> "awg"
                    type.contains("wireguard", ignoreCase = true) -> "wireguard"
                    else -> type
                }
                val protoObject = container.optJSONObject(protocol) ?: container
                val texts = mutableListOf<String>()
                collectIniStrings(protoObject, texts)
                val awgHint = protocol.contains("awg", ignoreCase = true)
                texts.forEach { found.add(ConfigCandidate(it, awgHint, name)) }
            }
            if (found.isNotEmpty()) return found
        }
        val texts = mutableListOf<String>()
        collectIniStrings(root, texts)
        return texts.map { ConfigCandidate(it, false, name) }
    }

    private fun collectIniStrings(node: Any?, out: MutableList<String>) {
        when (node) {
            is JSONObject -> node.keys().forEach { key -> collectIniStrings(node.opt(key), out) }
            is JSONArray -> for (i in 0 until node.length()) collectIniStrings(node.opt(i), out)
            is String -> {
                val trimmed = node.trim()
                var parsedJson = false
                if (trimmed.startsWith("{")) {
                    runCatching {
                        collectIniStrings(JSONObject(trimmed), out)
                        parsedJson = true
                    }
                }
                if (!parsedJson && "[Interface]" in node) out.add(node)
            }
        }
    }
}
