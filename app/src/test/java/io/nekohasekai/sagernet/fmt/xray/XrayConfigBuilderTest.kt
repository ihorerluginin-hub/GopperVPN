package io.nekohasekai.sagernet.fmt.xray

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import io.nekohasekai.sagernet.fmt.awg.AwgBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * XrayConfigBuilder: профили приложения → Xray JSON.
 * Только синтетические данные, никаких реальных ключей и адресов.
 */
class XrayConfigBuilderTest {

    private fun result(profile: ProxyEntity, tag: String = "proxy"): ConfigBuildResult =
        ConfigBuildResult(
            config = "{}",
            externalIndex = listOf(),
            mainEntId = profile.id,
            trafficMap = mapOf(tag to listOf(profile)),
            profileTagMap = mapOf(profile.id to tag),
            selectorGroupId = -1L
        )

    private fun vless(): ProxyEntity {
        // VLESS = VMessBean с alterId = -1
        val bean = VMessBean().applyDefaultValues()
        bean.alterId = -1
        bean.serverAddress = "example.com"
        bean.serverPort = 443
        bean.uuid = "00000000-0000-0000-0000-000000000000"
        bean.type = "ws"
        bean.host = "cdn.example.com"
        bean.path = "/ws"
        bean.security = "tls"
        bean.sni = "example.com"
        bean.alpn = "h2,http/1.1"
        return ProxyEntity(type = ProxyEntity.TYPE_VMESS, vmessBean = bean)
    }

    private fun vmess(): ProxyEntity {
        val bean = VMessBean().applyDefaultValues()
        bean.serverAddress = "vm.example.com"
        bean.serverPort = 443
        bean.uuid = "11111111-1111-1111-1111-111111111111"
        bean.alterId = 0
        bean.security = "tls"
        return ProxyEntity(type = ProxyEntity.TYPE_VMESS, vmessBean = bean)
    }

    private fun trojan(): ProxyEntity {
        val bean = TrojanBean().applyDefaultValues()
        bean.serverAddress = "tj.example.com"
        bean.serverPort = 443
        bean.password = "secret"
        bean.security = "tls"
        return ProxyEntity(type = ProxyEntity.TYPE_TROJAN, trojanBean = bean)
    }

    private fun ss(): ProxyEntity {
        val bean = ShadowsocksBean().applyDefaultValues()
        bean.serverAddress = "ss.example.com"
        bean.serverPort = 8388
        bean.method = "aes-128-gcm"
        bean.password = "secret"
        return ProxyEntity(type = ProxyEntity.TYPE_SS, ssBean = bean)
    }

    private fun hysteria(): ProxyEntity {
        val bean = HysteriaBean().applyDefaultValues()
        bean.serverAddress = "hy.example.com"
        bean.serverPort = 443
        bean.authPayload = "auth-token"
        bean.sni = "hy.example.com"
        bean.protocolVersion = 2
        return ProxyEntity(type = ProxyEntity.TYPE_HYSTERIA, hysteriaBean = bean)
    }

    private fun awg(): ProxyEntity {
        val bean = AwgBean().applyDefaultValues()
        bean.serverAddress = "awg.example.com"
        bean.serverPort = 51820
        bean.localAddress = "10.0.0.2/32"
        bean.privateKey = "A".repeat(43) + "="
        bean.peerPublicKey = "B".repeat(43) + "="
        bean.mtu = 1280
        bean.junkCount = 4
        bean.junkMin = 40
        bean.junkMax = 70
        bean.initPadding = 12
        bean.responsePadding = 34
        bean.initHeader = "h1value"
        bean.persistentKeepaliveInterval = 25
        return ProxyEntity(type = ProxyEntity.TYPE_AWG, awgBean = bean)
    }

    private fun socks(): ProxyEntity {
        val bean = SOCKSBean().applyDefaultValues()
        bean.serverAddress = "127.0.0.1"
        bean.serverPort = 1080
        bean.username = "user"
        bean.password = "pass"
        return ProxyEntity(type = ProxyEntity.TYPE_SOCKS, socksBean = bean)
    }

    private fun outboundOf(config: String, protocol: String): JSONObject {
        val outbounds = JSONObject(config).getJSONArray("outbounds")
        for (i in 0 until outbounds.length()) {
            val o = outbounds.getJSONObject(i)
            if (o.optString("protocol") == protocol) return o
        }
        error("no $protocol outbound in $config")
    }

    @Test
    fun vlessKeepsTransportAndTls() {
        val json = XrayConfigBuilder.build(vless(), result(vless()))
        val ob = outboundOf(json, "vless")
        assertEquals("proxy", ob.getString("tag"))
        val user = ob.getJSONObject("settings").getJSONArray("vnext")
            .getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertEquals("00000000-0000-0000-0000-000000000000", user.getString("id"))
        val stream = ob.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        assertEquals("/ws", stream.getJSONObject("wsSettings").getString("path"))
        assertEquals("cdn.example.com", stream.getJSONObject("wsSettings").getJSONObject("headers").getString("Host"))
        assertEquals("tls", stream.getString("security"))
        assertEquals("example.com", stream.getJSONObject("tlsSettings").getString("serverName"))
    }

    @Test
    fun vmessCarriesAlterId() {
        val p = vmess()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "vmess")
        val user = ob.getJSONObject("settings").getJSONArray("vnext")
            .getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertEquals(0, user.getInt("alterId"))
    }

    @Test
    fun trojanCarriesPassword() {
        val p = trojan()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "trojan")
        val server = ob.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("secret", server.getString("password"))
    }

    @Test
    fun shadowsocksCarriesMethod() {
        val p = ss()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "shadowsocks")
        val server = ob.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("aes-128-gcm", server.getString("method"))
        assertEquals("secret", server.getString("password"))
    }

    @Test
    fun hysteria2IsVersion2WithAuth() {
        val p = hysteria()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "hysteria")
        assertEquals(2, ob.getJSONObject("settings").getInt("version"))
        assertEquals("auth-token", ob.getJSONObject("streamSettings").getJSONObject("hysteriaSettings").getString("auth"))
        assertEquals("hysteria", ob.getJSONObject("streamSettings").getString("network"))
    }

    @Test
    fun awgMapsObfuscation() {
        val p = awg()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "awg")
        val settings = ob.getJSONObject("settings")
        assertEquals(1280, settings.getInt("mtu"))
        assertEquals("10.0.0.2/32", settings.getJSONArray("address").getString(0))
        val peer = settings.getJSONArray("peers").getJSONObject(0)
        assertEquals("awg.example.com:51820", peer.getString("endpoint"))
        assertEquals(25, peer.getInt("keepAlive"))
        val obf = settings.getJSONObject("obfuscation")
        assertEquals(4, obf.getInt("junkCount"))
        assertEquals(40, obf.getInt("junkMin"))
        assertEquals(70, obf.getInt("junkMax"))
        assertEquals(12, obf.getInt("initPadding"))
        assertEquals(34, obf.getInt("responsePadding"))
        assertEquals("h1value", obf.getString("initHeader"))
    }

    @Test
    fun socksCarriesAuth() {
        val p = socks()
        val ob = outboundOf(XrayConfigBuilder.build(p, result(p)), "socks")
        val server = ob.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("user", server.getJSONArray("users").getJSONObject(0).getString("user"))
    }

    @Test
    fun mainConfigHasTunDnsAndRouting() {
        val p = vless()
        val json = JSONObject(XrayConfigBuilder.build(p, result(p), mtu = 1400))
        val inbounds = json.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        assertEquals("tun", inbounds.getJSONObject(0).getString("protocol"))
        assertEquals(1400, inbounds.getJSONObject(0).getJSONObject("settings").getInt("mtu"))
        assertTrue(json.has("dns"))
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        // DNS, LAN direct, всё остальное в прокси.
        assertEquals(3, rules.length())
        assertEquals("dns", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("direct", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("proxy", rules.getJSONObject(2).getString("outboundTag"))
    }

    @Test
    fun slotHasNoInboundsAndProxyFirst() {
        val p = vless()
        val slot = JSONObject(XrayConfigBuilder.buildSlot(p))
        assertFalse(slot.has("inbounds"))
        val first = slot.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", first.getString("protocol"))
        assertEquals("proxy", first.getString("tag"))
    }

    @Test
    fun unsupportedProtocolFailsInsteadOfLeaking() {
        // TUIC ядро не умеет: должно быть исключение, а не тихий freedom.
        val bean = io.nekohasekai.sagernet.fmt.tuic.TuicBean().applyDefaultValues()
        bean.serverAddress = "tuic.example.com"
        bean.serverPort = 443
        val profile = ProxyEntity(type = ProxyEntity.TYPE_TUIC, tuicBean = bean)
        val thrown = runCatching {
            XrayConfigBuilder.build(profile, result(profile))
        }.exceptionOrNull()
        assertTrue(
            "ожидалось UnsupportedOperationException, было $thrown",
            thrown is UnsupportedOperationException
        )
    }

    @Test
    fun hysteria1IsRejected() {
        val bean = HysteriaBean().applyDefaultValues()
        bean.serverAddress = "h1.example.com"
        bean.serverPort = 443
        bean.protocolVersion = 1
        val profile = ProxyEntity(type = ProxyEntity.TYPE_HYSTERIA, hysteriaBean = bean)
        val thrown = runCatching {
            XrayConfigBuilder.build(profile, result(profile))
        }.exceptionOrNull()
        assertTrue(
            "ожидалось UnsupportedOperationException, было $thrown",
            thrown is UnsupportedOperationException
        )
    }

    @Test
    fun shadowsocksPluginIsRejected() {
        val bean = ShadowsocksBean().applyDefaultValues()
        bean.serverAddress = "ss.example.com"
        bean.serverPort = 8388
        bean.method = "aes-128-gcm"
        bean.password = "secret"
        bean.plugin = "obfs-local;obfs=http"
        val profile = ProxyEntity(type = ProxyEntity.TYPE_SS, ssBean = bean)
        val thrown = runCatching {
            XrayConfigBuilder.build(profile, result(profile))
        }.exceptionOrNull()
        assertTrue(
            "ожидалось UnsupportedOperationException, было $thrown",
            thrown is UnsupportedOperationException
        )
    }

    @Test
    fun vlessFlowGoesToFlowField() {
        val bean = VMessBean().applyDefaultValues()
        bean.alterId = -1
        bean.serverAddress = "example.com"
        bean.serverPort = 443
        bean.uuid = "00000000-0000-0000-0000-000000000000"
        bean.encryption = "xtls-rprx-vision"
        bean.security = "reality"
        bean.realityPubKey = "pk"
        bean.realityShortId = "sid"
        bean.sni = "example.com"
        val profile = ProxyEntity(type = ProxyEntity.TYPE_VMESS, vmessBean = bean)

        val ob = outboundOf(XrayConfigBuilder.build(profile, result(profile)), "vless")
        val user = ob.getJSONObject("settings").getJSONArray("vnext")
            .getJSONObject(0).getJSONArray("users").getJSONObject(0)
        assertEquals("none", user.getString("encryption"))
        assertEquals("xtls-rprx-vision", user.getString("flow"))
        assertEquals("reality", ob.getJSONObject("streamSettings").getString("security"))
    }

    @Test
    fun wireguardBecomesXrayWireguard() {
        val bean = io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean().applyDefaultValues()
        bean.serverAddress = "wg.example.com"
        bean.serverPort = 51820
        bean.localAddress = "10.0.0.2/32"
        bean.privateKey = "A".repeat(43) + "="
        bean.peerPublicKey = "B".repeat(43) + "="
        bean.mtu = 1420
        val profile = ProxyEntity(type = ProxyEntity.TYPE_WG, wgBean = bean)

        val ob = outboundOf(XrayConfigBuilder.build(profile, result(profile)), "wireguard")
        val peer = ob.getJSONObject("settings").getJSONArray("peers").getJSONObject(0)
        assertEquals("wg.example.com:51820", peer.getString("endpoint"))
    }

    @Test
    fun mtuIsClampedToSaneRange() {
        val p = vless()
        // Настройки приложения позволяют 9000 — туннель это ломает.
        val json = JSONObject(XrayConfigBuilder.build(p, result(p), mtu = 9000))
        assertEquals(
            1500,
            json.getJSONArray("inbounds").getJSONObject(0)
                .getJSONObject("settings").getInt("mtu")
        )
        val small = JSONObject(XrayConfigBuilder.build(p, result(p), mtu = 100))
        assertEquals(
            1280,
            small.getJSONArray("inbounds").getJSONObject(0)
                .getJSONObject("settings").getInt("mtu")
        )
    }

    @Test
    fun selectorIncludesPanelProfiles() {
        // Панельные профили (TYPE_CONFIG) тоже должны попадать в селектор,
        // иначе переключение идёт полным рестартом.
        fun panel(tag: String, host: String): ProxyEntity {
            val bean = moe.matsuri.nb4a.proxy.config.ConfigBean().applyDefaultValues()
            bean.type = 0
            bean.config = """
                {"outbounds":[
                  {"tag":"$tag","protocol":"vless","settings":{"vnext":[{"address":"$host","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]}},
                  {"tag":"direct","protocol":"freedom"}
                ]}
            """.trimIndent()
            return ProxyEntity(type = ProxyEntity.TYPE_CONFIG, configBean = bean).apply { id = tag.hashCode().toLong() }
        }

        val first = panel("p1", "one.example.com")
        val second = panel("p2", "two.example.com")
        val res = ConfigBuildResult(
            config = "{}",
            externalIndex = listOf(),
            mainEntId = first.id,
            trafficMap = linkedMapOf("proxy" to listOf(first), "proxy-2" to listOf(second)),
            profileTagMap = mapOf(first.id to "proxy", second.id to "proxy-2"),
            selectorGroupId = 0L
        )

        val json = JSONObject(XrayConfigBuilder.build(first, res))
        val selector = outboundOf(json.toString(), "selector")
        assertEquals("proxy-select", selector.getString("tag"))
        val members = selector.getJSONObject("settings").getJSONArray("outbounds")
        assertEquals(2, members.length())
        assertEquals("proxy", members.getString(0))
        assertEquals("proxy-2", members.getString(1))
        // Участники — реальные аутбаунды из панельных конфигов, а не весь JSON.
        assertEquals("vless", outboundOf(json.toString(), "vless").getString("protocol"))
        assertTrue(json.toString().contains("one.example.com"))
        assertTrue(json.toString().contains("two.example.com"))
        // Роутинг идёт в селектор.
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals("proxy-select", rules.getJSONObject(2).getString("outboundTag"))
    }

    @Test
    fun panelSlotUsesRealOutbound() {
        val bean = moe.matsuri.nb4a.proxy.config.ConfigBean().applyDefaultValues()
        bean.type = 0
        bean.config = """
            {"outbounds":[
              {"tag":"x","protocol":"trojan","settings":{"servers":[{"address":"t.example.com","port":443,"password":"p"}]}},
              {"tag":"direct","protocol":"freedom"}
            ]}
        """.trimIndent()
        val profile = ProxyEntity(type = ProxyEntity.TYPE_CONFIG, configBean = bean)

        val slot = JSONObject(XrayConfigBuilder.buildSlot(profile))
        val first = slot.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("trojan", first.getString("protocol"))
        assertEquals("proxy", first.getString("tag"))
        // Ссылки на чужие теги в слоте недопустимы.
        assertFalse(first.has("proxySettings"))
    }

    @Test
    fun awgSlotPinsIpv4ForEndpointResolve() {
        // Домен в endpoint должен резолвиться только в IPv4: иначе
        // AmneziaWG может выбрать недоступный IPv6 и не подняться.
        val p = awg()
        val slot = JSONObject(XrayConfigBuilder.buildSlot(p))
        val awg = slot.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("awg", awg.getString("protocol"))
        assertEquals(
            "UseIPv4",
            awg.getJSONObject("streamSettings").getJSONObject("sockopt")
                .getString("domainStrategy")
        )
        assertEquals("UseIPv4", slot.getJSONObject("routing").getString("domainStrategy"))
        assertEquals("UseIPv4", slot.getJSONObject("dns").getString("queryStrategy"))
        // Правила в слоте не задаём: ядро переименовывает аутбаунд в
        // gopper-slot-N и само добавляет правило по inboundTag.
        assertFalse(slot.getJSONObject("routing").has("rules"))
    }

    @Test
    fun awgObfuscationSurvivesSlot() {
        val p = awg()
        val slot = JSONObject(XrayConfigBuilder.buildSlot(p))
        val obf = slot.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("settings").getJSONObject("obfuscation")
        assertEquals(4, obf.getInt("junkCount"))
        assertEquals(40, obf.getInt("junkMin"))
        assertEquals(70, obf.getInt("junkMax"))
        assertEquals(12, obf.getInt("initPadding"))
        assertEquals(34, obf.getInt("responsePadding"))
        assertEquals("h1value", obf.getString("initHeader"))
    }

    @Test
    fun detectsXrayPanelConfig() {
        val xray = JSONObject("""{"outbounds":[{"tag":"proxy","protocol":"vless"}]}""")
        val singBox = JSONObject("""{"outbounds":[{"tag":"proxy","type":"vless"}]}""")
        assertTrue(XrayConfigBuilder.isXrayConfig(xray))
        assertFalse(XrayConfigBuilder.isXrayConfig(singBox))
    }

    @Test
    fun panelConfigIsNormalisedForVpn() {
        val panel = """
            {
              "outbounds": [
                {"tag":"panel-proxy","protocol":"vless","settings":{"vnext":[{"address":"panel.example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]}},
                {"tag":"direct","protocol":"freedom"},
                {"tag":"block","protocol":"blackhole"}
              ],
              "routing":{"rules":[{"type":"field","domain":["geosite:vk"],"outboundTag":"direct"}]}
            }
        """.trimIndent()
        val bean = moe.matsuri.nb4a.proxy.config.ConfigBean().applyDefaultValues()
        bean.type = 0
        bean.config = panel
        val profile = ProxyEntity(type = ProxyEntity.TYPE_CONFIG, configBean = bean)

        val json = JSONObject(XrayConfigBuilder.build(profile, result(profile)))
        val inbounds = json.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        assertEquals("tun", inbounds.getJSONObject(0).getString("protocol"))
        // Панельные geo-правила выброшены, роутинг наш.
        assertFalse(json.toString().contains("geosite:"))
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals("panel-proxy", rules.getJSONObject(2).getString("outboundTag"))
    }

    @Test
    fun selectorGroupBecomesSelectorOutbound() {
        val a = vless().apply { id = 1L }
        val b = vless().apply { id = 2L }
        val res = ConfigBuildResult(
            config = "{}",
            externalIndex = listOf(),
            mainEntId = a.id,
            trafficMap = mapOf("proxy" to listOf(a), "proxy-1" to listOf(b)),
            profileTagMap = mapOf(a.id to "proxy", b.id to "proxy-1"),
            selectorGroupId = 1L
        )
        val json = JSONObject(XrayConfigBuilder.build(a, res))
        val selector = outboundOf(json.toString(), "selector")
        assertEquals("proxy-select", selector.getString("tag"))
        assertEquals(2, selector.getJSONObject("settings").getJSONArray("outbounds").length())
        // Участники сохраняют теги trafficMap — по ним идёт переключение.
        assertEquals("proxy", selector.getJSONObject("settings").getString("default"))
    }
}
