package io.nekohasekai.sagernet.fmt.xray

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import io.nekohasekai.sagernet.fmt.awg.AwgBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.utils.listByLineOrComma
import org.json.JSONArray
import org.json.JSONObject

/**
 * Профили приложения → JSON для Xray-ядра (`ru.gopper.vpn.core`).
 *
 * `ConfigBuilder` по-прежнему считает топологию (trafficMap, selector, теги),
 * а этот объект рендерит её в Xray: tun-инбаунд, DNS, роутинг, все протоколы,
 * AmneziaWG и selector.
 */
object XrayConfigBuilder {

    /**
     * Уровень логов ядра. Берётся из настроек приложения, чтобы при разборе
     * проблем с AWG можно было включить подробный лог и увидеть handshake.
     */
    private fun logLevel(): String = when (DataStore.logLevel) {
        0 -> "warning"
        1 -> "info"
        else -> "debug"
    }

    const val TAG_PROXY = "proxy"
    const val TAG_DIRECT = "direct"
    const val TAG_BLOCK = "block"
    const val TAG_DNS = "dns"
    /** Тег selector-аутбаунда. Участники сохраняют свои теги из trafficMap. */
    const val TAG_SELECTOR = "proxy-select"

    private const val TUN_TAG = "tun-in"
    private const val DEFAULT_MTU = 1500

    /** Полный конфиг для VPN. */
    fun build(
        profile: ProxyEntity,
        result: ConfigBuildResult,
        tunName: String = "tun0",
        mtu: Int = DEFAULT_MTU
    ): String {
        val selectorMode = result.selectorGroupId >= 0 && result.trafficMap.size > 1

        // Профиль «конфиг целиком» (импортированный Xray-JSON): берём его
        // аутбаунды, а tun-инбаунд, DNS и роутинг ставим свои — чужие правила
        // могут ссылаться на geo-базы, которых в сборке нет.
        // Но если это участник селектора — идём общим путём, чтобы работало
        // горячее переключение.
        if (!selectorMode && profile.type == ProxyEntity.TYPE_CONFIG) {
            val bean = profile.configBean
            if (bean != null && bean.type == 0 && bean.config.isNotBlank()) {
                val panel = runCatching { JSONObject(bean.config) }.getOrNull()
                val panelOutbounds = panel?.optJSONArray("outbounds")
                if (panelOutbounds != null && panelOutbounds.length() > 0) {
                    return buildFromPanel(panelOutbounds, tunName, mtu)
                }
                return bean.config
            }
        }

        val outbounds = JSONArray()
        val routeTo: String

        if (selectorMode) {
            // Участники сохраняют свои теги из trafficMap — по ним приложение
            // переключает селектор в рантайме. Селектор живёт под отдельным тегом.
            val memberTags = LinkedHashMap<String, String>()
            for ((tag, entities) in result.trafficMap) {
                addChain(outbounds, tag, entities)
                memberTags[tag] = tag
            }
            val defaultTag = result.profileTagMap[profile.id]?.let { memberTags[it] }
                ?: memberTags.values.first()
            outbounds.put(
                JSONObject()
                    .put("tag", TAG_SELECTOR)
                    .put("protocol", "selector")
                    .put(
                        "settings", JSONObject()
                            .put("outbounds", JSONArray(memberTags.values.toList()))
                            .put("default", defaultTag)
                    )
            )
            routeTo = TAG_SELECTOR
        } else {
            // Один профиль (возможно, цепочка): порядок берём из ChainBean.
            routeTo = addChain(outbounds, TAG_PROXY, chainEntities(profile))
        }

        return assemble(tunInbound(tunName, mtu), outbounds, routeTo)
    }

    /** Конфиг из панели: её аутбаунды + наш tun, DNS и роутинг. */
    private fun buildFromPanel(panelOutbounds: JSONArray, tunName: String, mtu: Int): String {
        val outbounds = JSONArray()
        var proxyTag = TAG_PROXY
        var proxyFound = false

        for (i in 0 until panelOutbounds.length()) {
            val outbound = panelOutbounds.optJSONObject(i) ?: continue
            val protocol = outbound.optString("protocol")
            if (protocol in setOf("freedom", "blackhole", "dns", "loopback", "dokodemo-door")) {
                outbounds.put(outbound)
                continue
            }
            if (!proxyFound) {
                proxyTag = outbound.optString("tag").ifBlank { TAG_PROXY }
                proxyFound = true
            }
            outbounds.put(outbound)
        }
        if (!proxyFound) {
            return JSONObject()
                .put("inbounds", JSONArray().put(tunInbound(tunName, mtu)))
                .put("outbounds", JSONArray().put(JSONObject().put("tag", TAG_PROXY).put("protocol", "freedom")))
                .toString()
        }
        return assemble(tunInbound(tunName, mtu), outbounds, proxyTag)
    }

    /** Собирает документ: tun + аутбаунды (дополненные direct/block/dns) + DNS и роутинг. */
    private fun assemble(tun: JSONObject, outbounds: JSONArray, proxyTag: String): String {        fun hasTag(tag: String): Boolean {
            for (i in 0 until outbounds.length()) {
                if (outbounds.getJSONObject(i).optString("tag") == tag) return true
            }
            return false
        }
        if (!hasTag(TAG_DIRECT)) {
            outbounds.put(JSONObject().put("tag", TAG_DIRECT).put("protocol", "freedom"))
        }
        if (!hasTag(TAG_BLOCK)) {
            outbounds.put(
                JSONObject().put("tag", TAG_BLOCK).put("protocol", "blackhole")
                    .put("settings", JSONObject().put("type", "http"))
            )
        }
        if (!hasTag(TAG_DNS)) {
            outbounds.put(
                JSONObject().put("tag", TAG_DNS).put("protocol", "dns")
                    .put(
                        "settings", JSONObject()
                            .put("address", "1.1.1.1")
                            .put("port", 53)
                            .put("network", "udp")
                    )
                    // DNS обязан идти через туннель: напрямую провайдер его
                    // подменяет (пример: example.com → 8.6.112.0).
                    .put(
                        "streamSettings", JSONObject()
                            .put("sockopt", JSONObject().put("dialerProxy", proxyTag))
                    )
            )
        }
        return JSONObject()
            .put("log", JSONObject().put("loglevel", logLevel()))
            .put("inbounds", JSONArray().put(tun))
            .put("outbounds", outbounds)
            .put(
                "dns", JSONObject()
                    .put("queryStrategy", "UseIPv4")
                    .put(
                        "servers", JSONArray()
                            .put(
                                JSONObject()
                                    .put("address", "1.1.1.1")
                                    .put("skipFallback", false)
                            )
                            .put("8.8.8.8")
                    )
            )
            .put("routing", routing(proxyTag))
            .toString()
    }

    private fun tunInbound(tunName: String, mtu: Int) = JSONObject()
        .put("tag", TUN_TAG)
        .put("protocol", "tun")
        .put(
            "settings", JSONObject()
                .put("name", tunName)
                // 9000 из настроек ломает Xray-туннель: держим в разумных
                // пределах, но не ниже IPv4-минимума.
                .put("mtu", mtu.coerceIn(1280, 1500))
        )

    /**
     * Фрагмент слота для пинга: аутбаунды профиля.
     * Слот маршрутизирует на ПЕРВЫЙ аутбаунд, поэтому входной — первым,
     * остальные участники цепочки идут через `proxySettings`.
     */
    fun buildSlot(profile: ProxyEntity): String {
        val outbounds = JSONArray()
        addChain(outbounds, TAG_PROXY, chainEntities(profile))
        // Без DNS слот виснет на резолве имени цели.
        return JSONObject()
            .put("outbounds", outbounds)
            .put(
                "dns", JSONObject()
                    .put("queryStrategy", "UseIPv4")
                    .put(
                        "servers", JSONArray()
                            .put("1.1.1.1")
                            .put("8.8.8.8")
                    )
            )
            .put(
                "routing", JSONObject()
                    // Правило слота добавляет само ядро (по inboundTag), здесь
                    // только стратегия резолва. Ссылка на "proxy" была бы
                    // битой: ядро переименовывает аутбаунд в gopper-slot-N.
                    .put("domainStrategy", "UseIPv4")
            )
            .toString()
    }

    /** Участники цепочки: вход → выход. */
    private fun chainEntities(profile: ProxyEntity): List<ProxyEntity> {
        val bean = runCatching { profile.requireBean() }.getOrNull()
        if (bean is ChainBean) {
            val ids: List<Long> = bean.proxies ?: emptyList()
            if (ids.isEmpty()) return listOf(profile)
            val byId = runCatching {
                io.nekohasekai.sagernet.database.SagerDatabase.proxyDao
                    .getEntities(ids).associateBy { it.id }
            }.getOrElse { emptyMap<Long, ProxyEntity>() }
            val resolved = ids.mapNotNull { byId[it] }
            if (resolved.isNotEmpty()) return resolved
        }
        return listOf(profile)
    }

    /** Панель отдала Xray-конфиг: у аутбаундов "protocol", а не "type". */
    fun isXrayConfig(json: JSONObject): Boolean {
        val outbounds = json.optJSONArray("outbounds") ?: return false
        for (i in 0 until outbounds.length()) {
            val outbound = outbounds.optJSONObject(i) ?: continue
            if (outbound.has("protocol") && !outbound.has("type")) return true
        }
        return false
    }

    // --- outbounds ---

    /**
     * Цепочка в Xray: вход (entities[0], на него указывает роутинг) несёт
     * `proxySettings` на следующий хоп. Поэтому строим с хвоста к голове.
     */
    private fun addChain(outbounds: JSONArray, tag: String, entities: List<ProxyEntity>): String {
        if (entities.isEmpty()) {
            throw UnsupportedOperationException("пустая цепочка профилей")
        }
        var next: String? = null
        for (index in entities.indices.reversed()) {
            val outboundTag = if (index == 0) tag else "$tag-exit$index"
            val outbound = outboundFor(entities[index].requireBean(), outboundTag)
            if (next != null) {
                outbound.put("proxySettings", JSONObject().put("tag", next))
            }
            outbounds.put(outbound)
            next = outboundTag
        }
        return tag
    }

    /**
     * Профиль → Xray-аутбаунд.
     *
     * ВАЖНО: раньше неизвестный протокол молча становился `freedom`, то есть
     * трафик шёл напрямую без шифрования. Теперь это ошибка: лучше показать
     * «протокол не поддерживается», чем утечь трафик.
     */
    fun outboundFor(bean: AbstractBean, tag: String): JSONObject = when (bean) {
        is AwgBean -> awgOutbound(bean, tag)
        is WireGuardBean -> wireguardOutbound(bean, tag)
        is ShadowsocksBean -> shadowsocksOutbound(bean, tag)
        is HysteriaBean -> {
            if ((bean.protocolVersion ?: 0) != 2) {
                throw UnsupportedOperationException(
                    "Hysteria v1 не поддерживается Xray-ядром, только v2"
                )
            }
            hysteria2Outbound(bean, tag)
        }
        is SOCKSBean -> socksOutbound(bean, tag)
        is HttpBean -> httpOutbound(bean, tag)
        is TrojanBean -> trojanOutbound(bean, tag)
        // VLESS в приложении — это VMessBean с alterId = -1.
        is VMessBean -> if ((bean.alterId ?: 0) == -1) vlessOutbound(bean, tag) else vmessOutbound(bean, tag)
        is ConfigBean -> customOutbound(bean, tag)
        is StandardV2RayBean -> vlessOutbound(bean, tag)
        else -> throw UnsupportedOperationException(
            "${bean.javaClass.simpleName}: протокол не поддерживается Xray-ядром"
        )
    }

    /**
     * Импортированный Xray-аутбаунд. Панель часто не ставит `tag`, а слоты и
     * селектор на теги опираются — подставляем свой.
     */
    private fun customOutbound(bean: ConfigBean, tag: String): JSONObject {
        val json = runCatching { JSONObject(bean.config) }.getOrNull()
            ?: return JSONObject().put("tag", tag).put("protocol", "freedom")

        // Панельный профиль хранит весь документ: нужен его рабочий аутбаунд,
        // а не весь JSON целиком.
        val nested = json.optJSONArray("outbounds")
        if (nested != null) {
            for (i in 0 until nested.length()) {
                val candidate = nested.optJSONObject(i) ?: continue
                val protocol = candidate.optString("protocol")
                if (protocol.isBlank() ||
                    protocol in setOf("freedom", "blackhole", "dns", "loopback", "dokodemo-door")
                ) {
                    continue
                }
                val copy = JSONObject(candidate.toString())
                copy.put("tag", tag)
                // В слоте только этот аутбаунд: ссылки на другие теги убираем.
                copy.remove("proxySettings")
                copy.optJSONObject("streamSettings")?.optJSONObject("sockopt")
                    ?.remove("dialerProxy")
                return copy
            }
            return JSONObject().put("tag", tag).put("protocol", "freedom")
        }

        if (json.optString("tag").isBlank()) json.put("tag", tag)
        if (!json.has("protocol")) json.put("protocol", "freedom")
        return json
    }

    // --- stream settings ---

    private fun streamSettings(b: StandardV2RayBean): JSONObject {
        val stream = JSONObject()
        val network = when (b.type.orEmpty().lowercase()) {
            "ws", "http", "h2", "httpupgrade", "splithttp", "xhttp", "grpc", "quic", "kcp", "mkcp" ->
                b.type.orEmpty().lowercase()
            else -> "tcp"
        }
        stream.put("network", network)
        when (network) {
            "ws" -> stream.put(
                "wsSettings", JSONObject()
                    .put("path", b.path.orEmpty())
                    .put("headers", JSONObject().apply {
                        if (!b.host.isNullOrBlank()) put("Host", b.host)
                    })
            )
            "http", "h2" -> stream.put(
                "httpSettings", JSONObject()
                    .put("path", b.path.orEmpty())
                    .put("host", JSONArray(b.host?.listByLineOrComma() ?: emptyList<String>()))
            )
            "httpupgrade" -> stream.put(
                "httpupgradeSettings", JSONObject()
                    .put("path", b.path.orEmpty())
                    .put("host", b.host.orEmpty())
            )
            "splithttp", "xhttp" -> stream.put(
                "xhttpSettings", JSONObject()
                    .put("path", b.path.orEmpty())
                    .put("host", b.host.orEmpty())
            )
            "grpc" -> stream.put(
                "grpcSettings", JSONObject()
                    .put("serviceName", b.path.orEmpty().trimStart('/'))
            )
        }
        when (b.security.orEmpty().lowercase()) {
            "tls" -> {
                stream.put("security", "tls")
                stream.put(
                    "tlsSettings", JSONObject()
                        .put(
                            "serverName",
                            b.sni.orEmpty().ifBlank {
                                b.host.orEmpty().ifBlank { b.serverAddress.orEmpty() }
                            }
                        )
                        .put("allowInsecure", b.allowInsecure ?: false)
                        .put("fingerprint", b.utlsFingerprint.orEmpty().ifBlank { "chrome" })
                        .apply {
                            if (!b.alpn.isNullOrBlank()) {
                                put("alpn", JSONArray(b.alpn.listByLineOrComma()))
                            }
                        }
                )
            }
            "reality" -> {
                stream.put("security", "reality")
                stream.put(
                    "realitySettings", JSONObject()
                        .put("serverName", b.sni.orEmpty())
                        .put("publicKey", b.realityPubKey.orEmpty())
                        .put("shortId", b.realityShortId.orEmpty())
                        .put("fingerprint", b.utlsFingerprint.orEmpty().ifBlank { "chrome" })
                )
            }
            else -> stream.put("security", "none")
        }
        return stream
    }

    // --- protocols ---

    private fun vlessOutbound(b: StandardV2RayBean, tag: String) = JSONObject().apply {
        put("protocol", "vless")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "vnext", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 443)
                        .put(
                            "users", JSONArray().put(
                                JSONObject()
                                    .put("id", b.uuid.orEmpty())
                                    // encryption у VLESS всегда "none"; в приложении
                                    // в этом поле лежит flow (например xtls-rprx-vision).
                                    .put("encryption", "none")
                                    .put("flow", b.encryption.orEmpty())
                            )
                        )
                )
            )
        )
        put("streamSettings", streamSettings(b))
    }

    private fun vmessOutbound(b: VMessBean, tag: String) = JSONObject().apply {
        put("protocol", "vmess")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "vnext", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 443)
                        .put(
                            "users", JSONArray().put(
                                JSONObject()
                                    .put("id", b.uuid.orEmpty())
                                    .put("alterId", b.alterId ?: 0)
                                    .put("security", b.encryption.orEmpty().ifBlank { "auto" })
                            )
                        )
                )
            )
        )
        put("streamSettings", streamSettings(b))
    }

    private fun trojanOutbound(b: TrojanBean, tag: String) = JSONObject().apply {
        put("protocol", "trojan")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "servers", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 443)
                        .put("password", b.password.orEmpty())
                )
            )
        )
        put("streamSettings", streamSettings(b))
    }

    private fun shadowsocksOutbound(b: ShadowsocksBean, tag: String) = JSONObject().apply {
        // Xray не умеет запускать obfs/v2ray-plugin внутри себя: такие профили
        // требуют внешнего плагина, иначе они молча не заработают.
        if (!b.plugin.isNullOrBlank()) {
            throw UnsupportedOperationException(
                "Shadowsocks с плагином (${b.plugin}) не поддерживается Xray-ядром"
            )
        }
        put("protocol", "shadowsocks")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "servers", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 8388)
                        .put("method", b.method.orEmpty())
                        .put("password", b.password.orEmpty())
                )
            )
        )
    }

    /** Чистый WireGuard (не AmneziaWG) — у Xray есть свой аутбаунд. */
    private fun wireguardOutbound(b: WireGuardBean, tag: String) = JSONObject().apply {
        put("protocol", "wireguard")
        put("tag", tag)
        put(
            "settings", JSONObject()
                .put("secretKey", b.privateKey.orEmpty())
                .put("address", JSONArray(b.localAddress?.listByLineOrComma() ?: emptyList<String>()))
                .put("mtu", b.mtu ?: 1420)
                .put(
                    "peers", JSONArray().put(
                        JSONObject()
                            .put("publicKey", b.peerPublicKey.orEmpty())
                            .put("preSharedKey", b.peerPreSharedKey.orEmpty())
                            .put(
                                "endpoint",
                                b.serverAddress.orEmpty() + ":" + (b.serverPort ?: 51820)
                            )
                            .put("allowedIPs", JSONArray(listOf("0.0.0.0/0", "::/0")))
                    )
                )
        )
    }

    private fun hysteria2Outbound(b: HysteriaBean, tag: String) = JSONObject().apply {
        put("protocol", "hysteria")
        put("tag", tag)
        put(
            "settings", JSONObject()
                .put("version", 2)
                .put("address", b.serverAddress.orEmpty())
                .put("port", b.serverPort ?: 443)
        )
        put(
            "streamSettings", JSONObject()
                .put("network", "hysteria")
                .put("security", "tls")
                .put(
                    "tlsSettings", JSONObject()
                        .put("serverName", b.sni.orEmpty().ifBlank { b.serverAddress.orEmpty() })
                        .put("allowInsecure", b.allowInsecure ?: false)
                        .apply {
                            if (!b.alpn.isNullOrBlank()) {
                                put("alpn", JSONArray(b.alpn.listByLineOrComma()))
                            } else {
                                put("alpn", JSONArray().put("h3"))
                            }
                        }
                )
                .put("hysteriaSettings", JSONObject().put("auth", b.authPayload.orEmpty()))
        )
    }

    private fun socksOutbound(b: SOCKSBean, tag: String) = JSONObject().apply {
        put("protocol", "socks")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "servers", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 1080)
                        .apply {
                            if (!b.username.isNullOrBlank()) {
                                put(
                                    "users", JSONArray().put(
                                        JSONObject()
                                            .put("user", b.username)
                                            .put("pass", b.password.orEmpty())
                                    )
                                )
                            }
                        }
                )
            )
        )
    }

    private fun httpOutbound(b: HttpBean, tag: String) = JSONObject().apply {
        put("protocol", "http")
        put("tag", tag)
        put(
            "settings", JSONObject().put(
                "servers", JSONArray().put(
                    JSONObject()
                        .put("address", b.serverAddress.orEmpty())
                        .put("port", b.serverPort ?: 8080)
                        .apply {
                            if (!b.username.isNullOrBlank()) {
                                put(
                                    "users", JSONArray().put(
                                        JSONObject()
                                            .put("user", b.username)
                                            .put("pass", b.password.orEmpty())
                                    )
                                )
                            }
                        }
                )
            )
        )
    }

    // --- AmneziaWG ---

    private fun awgOutbound(b: AwgBean, tag: String) = JSONObject().apply {
        put("protocol", "awg")
        put("tag", tag)
        put(
            "settings", JSONObject()
                .put("secretKey", b.privateKey.orEmpty())
                .put("address", JSONArray(b.localAddress?.listByLineOrComma() ?: emptyList<String>()))
                .put("mtu", b.mtu ?: 1408)
                .put(
                    "peers", JSONArray().put(
                        JSONObject()
                            .put("publicKey", b.peerPublicKey.orEmpty())
                            .put("preSharedKey", b.peerPreSharedKey.orEmpty())
                            .put(
                                "endpoint",
                                b.serverAddress.orEmpty() + ":" + (b.serverPort ?: 51820)
                            )
                            .put("keepAlive", b.persistentKeepaliveInterval ?: 25)
                            .put("allowedIPs", JSONArray(listOf("0.0.0.0/0", "::/0")))
                    )
                )
                .put(
                    "obfuscation", JSONObject()
                        .put("junkCount", b.junkCount ?: 0)
                        .put("junkMin", b.junkMin ?: 0)
                        .put("junkMax", b.junkMax ?: 0)
                        .put("initPadding", b.initPadding ?: 0)
                        .put("responsePadding", b.responsePadding ?: 0)
                        .put("cookiePadding", b.cookiePadding ?: 0)
                        .put("transportPadding", b.transportPadding ?: 0)
                        .put("initHeader", b.initHeader.orEmpty())
                        .put("responseHeader", b.responseHeader.orEmpty())
                        .put("cookieHeader", b.cookieHeader.orEmpty())
                        .put("transportHeader", b.transportHeader.orEmpty())
                        .put(
                            "signatures",
                            JSONArray(
                                listOfNotNull(
                                    b.signature1, b.signature2, b.signature3,
                                    b.signature4, b.signature5
                                ).filter { it.isNotBlank() }
                            )
                        )
                        .put("headerProtectionKey", b.headerProtectionKey.orEmpty())
                        .put("contentPaddingAddition", b.contentPaddingAddition.orEmpty())
                        .put("randomTrailers", b.randomTrailers ?: false)
                        .put("disableCookies", b.disableCookies ?: false)
                )
        )
        // Как в рабочем тесте ядра: резолв endpoint-домена только в IPv4.
        // Без этого ForceIP может выбрать IPv6, которого в сети нет, и
        // AmneziaWG не поднимется (пинг -1).
        put(
            "streamSettings", JSONObject().put(
                "sockopt", JSONObject().put("domainStrategy", "UseIPv4")
            )
        )
    }

    // --- routing ---

    private fun routing(proxyTag: String): JSONObject {
        val rules = JSONArray()
        // DNS-запросы — своему DNS-аутбаунду.
        rules.put(
            JSONObject().put("type", "field").put("port", 53)
                .put("outboundTag", TAG_DNS)
        )
        // Локальная сеть и loopback — напрямую.
        rules.put(
            JSONObject().put("type", "field")
                .put(
                    "ip", JSONArray(
                        listOf(
                            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
                            "127.0.0.0/8", "169.254.0.0/16", "::1/128", "fc00::/7", "fe80::/10"
                        )
                    )
                )
                .put("outboundTag", TAG_DIRECT)
        )
        // Всё остальное — в прокси.
        rules.put(
            JSONObject().put("type", "field").put("network", "tcp,udp")
                .put("outboundTag", proxyTag)
        )
        return JSONObject().put("domainStrategy", "AsIs").put("rules", rules)
    }
}
