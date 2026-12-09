package io.nekohasekai.sagernet.fmt.vpn

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.DnsProbe
import io.nekohasekai.sagernet.fmt.awg.AwgBean
import io.nekohasekai.sagernet.fmt.awg.isAwgIni
import io.nekohasekai.sagernet.fmt.awg.parseAwgConf
import io.nekohasekai.sagernet.group.RawUpdater
import libcore.Libcore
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

    /**
     * Amnezia Premium: в ключе нет готового конфига, только api_key.
     * Проверка чисто локальная — без сети, поэтому годится и для тестов.
     */
    fun isPremiumLink(link: String): Boolean {
        if (!link.startsWith("vpn://")) return false
        val encoded = link.removePrefix("vpn://").substringBefore('#').filter { !it.isWhitespace() }
        if (encoded.isBlank()) return false
        val text = runCatching { decodeToText(decodeBase64Url(encoded)) }.getOrNull() ?: return false
        if (!text.trimStart().startsWith("{")) return false
        return runCatching { isPremiumRoot(JSONObject(text)) }.getOrDefault(false)
    }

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
        if (candidates.isEmpty()) {
            // Amnezia Premium: в ключе только api_key, конфиг выдаёт шлюз.
            if (text.trimStart().startsWith("{") && isPremiumRoot(JSONObject(text))) {
                return parsePremium(link, rootName)
            }
            error("No WireGuard/AWG config in vpn:// link")
        }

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

    /**
     * Amnezia Premium: ключ подписки, внутри только api_key. Готовый
     * AWG-конфиг выдаёт шлюз Amnezia, поэтому здесь один сетевой запрос.
     *
     * Вызывается только с фонового потока (импорт/обновление подписки).
     */
    /**
     * Ответ шлюза: готовый .conf и страна, которую он реально выдал.
     * Страну берём из ответа, а не из запроса: шлюз может подменить сервер.
     */
    private data class PremiumAnswer(
        val config: String,
        val country: String,
        val countryName: String,
    )

    private fun premiumAnswer(raw: String): PremiumAnswer {
        val json = JSONObject(raw)
        return PremiumAnswer(
            config = json.optString("config"),
            country = json.optString("country"),
            countryName = json.optString("countryName"),
        )
    }

    private fun parsePremium(link: String, rootName: String?): List<AbstractBean> {
        // При импорте страну не навязываем: шлюз берёт её из ключа.
        val uuid = premiumInstallationUuid(link)
        val answer = premiumBeans(link, "", uuid)
        rememberSubscriptionUuid(link, uuid)
        val name = premiumProfileName(rootName, answer.country, answer.countryName)
        return answer.beans.map {
            it.clone().apply {
                this.name = name
                if (this is AwgBean) {
                    premiumKey = link
                    premiumCountry = answer.country
                    premiumInstallationUuid = uuid
                }
            }
        }
    }

    /**
     * Перевыпуск конфига Premium под другую страну. Вызывается из настроек
     * профиля: ключ хранится в самом профиле, поэтому выбор страны можно
     * менять после импорта сколько угодно.
     *
     * installationUuid берём из профиля: шлюз обновляет слот по нему, и
     * смена страны не занимает новый (лимит устройств не тратится).
     */
    fun premiumConfigForCountry(
        link: String,
        country: String,
        installationUuid: String = "",
    ): AwgBean {
        val uuid = installationUuid.ifBlank { premiumInstallationUuid(link) }
        val answer = try {
            premiumAnswer(Libcore.premiumConfigFor(link, uuid, country))
        } catch (e: Exception) {
            throw premiumError(e)
        }
        val bean = parseAwgConf(answer.config).firstOrNull()
            ?: error("Amnezia: в ответе нет конфига")
        bean.premiumKey = link
        bean.premiumCountry = answer.country.ifBlank { country }
        bean.premiumInstallationUuid = uuid
        // Слот принадлежит подписке: запоминаем, чтобы следующий импорт
        // того же ключа обновил его, а не просил новый.
        rememberSubscriptionUuid(link, uuid)
        return bean
    }

    private data class PremiumBeans(
        val beans: List<AbstractBean>,
        val country: String,
        val countryName: String,
    )

    @Synchronized
    private fun rememberSubscriptionUuid(link: String, uuid: String) {
        if (link.isBlank() || uuid.isBlank()) return
        val map = parseUuidMap(DataStore.amneziaInstallationUuids)
        map[subscriptionScope(link)] = uuid
        DataStore.amneziaInstallationUuids = formatUuidMap(map)
    }

    /** Имя профиля: страна видна, иначе несколько импортов не отличить. */
    private fun premiumProfileName(
        rootName: String?,
        country: String,
        countryNameFromGateway: String = "",
    ): String {
        val base = rootName?.takeIf { it.isNotBlank() } ?: "Amnezia Premium"
        if (country.isBlank()) return base
        val name = countryNameFromGateway.ifBlank { countryName(country) }
        return if (name.isBlank()) base else "$base · $name"
    }

    /** Человеческое имя страны по коду из списка шлюза. */
    fun countryName(code: String): String {
        if (code.isBlank()) return ""
        countryNames[code]?.let { return it }
        // Список стран мог ещё не загрузиться (например, при импорте):
        // берём локализованное имя по ISO-коду.
        val display = runCatching {
            java.util.Locale("", code).displayCountry
        }.getOrNull()
        return display?.takeIf { it.isNotBlank() } ?: code.uppercase()
    }

    /** Коды стран для диалога; кэш на процесс, список меняется редко. */
    @Volatile
    private var cachedCountries: List<Pair<String, String>>? = null

    @Volatile
    private var countryNames: Map<String, String> = emptyMap()

    fun premiumCountryList(link: String): List<Pair<String, String>> {
        cachedCountries?.let { return it }
        val raw = Libcore.premiumCountries(link)
        val list = mutableListOf<Pair<String, String>>()
        val names = mutableMapOf<String, String>()
        val array = JSONArray(raw)
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val code = item.optString("code")
            if (code.isBlank()) continue
            val name = item.optString("name").ifBlank { code.uppercase() }
            list.add(code to name)
            names[code] = name
        }
        countryNames = names
        cachedCountries = list
        return list
    }

    // Разбор одной и той же ссылки идёт по нескольким путям (base64 и
    // сырой текст), а шлюз на повторный запрос может ответить ошибкой.
    // Короткий кэш убирает лишние запросы и не даёт затереть результат.
    private val premiumCache = LinkedHashMap<String, Pair<Long, PremiumBeans>>()
    private const val PREMIUM_CACHE_TTL_MS = 60_000L

    @Synchronized
    private fun premiumBeans(link: String, country: String, uuid: String): PremiumBeans {
        val now = System.currentTimeMillis()
        val key = "$link|$country|$uuid"
        premiumCache[key]?.let { (at, beans) ->
            if (now - at < PREMIUM_CACHE_TTL_MS) return beans
            premiumCache.remove(key)
        }
        val answer = try {
            premiumAnswer(Libcore.premiumConfigFor(link, uuid, country))
        } catch (e: Exception) {
            throw premiumError(e)
        }
        val beans = PremiumBeans(
            parseAwgConf(answer.config),
            answer.country,
            answer.countryName,
        )
        premiumCache.clear()
        premiumCache[key] = now to beans
        return beans
    }

    /**
     * Шлюз отвечает английскими формулировками. Переводим самые частые
     * случаи в понятный текст, остальное отдаём как есть.
     */
    private fun premiumError(e: Exception): Exception {
        val message = e.message.orEmpty()
        val text = when {
            message.contains("limit of allowable configurations", ignoreCase = true) ->
                "Amnezia: лимит устройств исчерпан. Отключи лишнее устройство " +
                        "в приложении Amnezia (вход по тому же аккаунту) и повтори импорт."

            message.contains("subscription", ignoreCase = true) &&
                    message.contains("expired", ignoreCase = true) ->
                "Amnezia: подписка неактивна или истекла."

            message.contains("timeout", ignoreCase = true) ||
                    message.contains("deadline", ignoreCase = true) ->
                "Amnezia: сервер не ответил вовремя. Проверь интернет и повтори."

            message.contains("no such host", ignoreCase = true) ||
                    message.contains("connection", ignoreCase = true) ->
                "Amnezia: не удалось связаться с сервером. Проверь интернет и повтори."

            else -> "Amnezia: $message"
        }
        return IllegalStateException(text, e)
    }

    private fun isPremiumRoot(root: JSONObject): Boolean {
        val api = root.optJSONObject("api_config") ?: return false
        val type = api.optString("service_type")
        if (type != "amnezia-premium" && type != "external-premium") return false
        return root.optJSONObject("auth_data")?.optString("api_key").orEmpty().isNotBlank()
    }

    /**
     * Постоянный id установки на каждую подписку.
     *
     * Шлюз держит слот по uuid: один uuid = одно устройство. Поэтому uuid
     * привязан к ключу подписки (api_key), а не к стране — иначе два разных
     * ключа Premium делили бы один слот и затирали друг друга. Внутри одной
     * подписки uuid один, и смена страны обновляет тот же слот.
     */
    fun installationUuidFor(country: String): String = premiumInstallationUuid("")

    private fun premiumInstallationUuid(link: String): String {
        val slot = subscriptionScope(link)
        val map = parseUuidMap(DataStore.amneziaInstallationUuids)
        map[slot]?.takeIf { it.isNotBlank() }?.let { return it }

        // Старый единственный uuid переносим в "auto", чтобы уже
        // импортированный профиль остался рабочим.
        val legacy = DataStore.amneziaInstallationUuid
        if (legacy.isNotBlank() && map.isEmpty()) {
            map["auto"] = legacy
            if (slot == "auto") return legacy
        }

        val uuid = java.util.UUID.randomUUID().toString()
        map[slot] = uuid
        DataStore.amneziaInstallationUuids = formatUuidMap(map)
        return uuid
    }

    /**
     * Ключ слота: короткий хэш api_key подписки. Разные подписки получают
     * разные слоты, один и тот же ключ всегда попадает в свой.
     */
    private fun subscriptionScope(link: String): String {
        if (link.isBlank()) return "auto"
        val apiKey = runCatching {
            val body = link.removePrefix("vpn://").substringBefore('#')
            val text = decodeToText(decodeBase64Url(body.filter { !it.isWhitespace() }))
            JSONObject(text).optJSONObject("auth_data")?.optString("api_key").orEmpty()
        }.getOrDefault("")
        val source = apiKey.ifBlank { link }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray())
        return "k" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun parseUuidMap(raw: String): MutableMap<String, String> {
        val map = mutableMapOf<String, String>()
        if (raw.isBlank()) return map
        for (entry in raw.split(';')) {
            val idx = entry.indexOf(':')
            if (idx <= 0) continue
            map[entry.substring(0, idx)] = entry.substring(idx + 1)
        }
        return map
    }

    private fun formatUuidMap(map: Map<String, String>): String =
        map.entries.joinToString(";") { "${it.key}:${it.value}" }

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
