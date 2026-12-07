package io.nekohasekai.sagernet.fmt.vpn

import io.nekohasekai.sagernet.fmt.awg.AwgBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater

class VpnFmtTest {

    private fun qCompress(text: String): String {
        val data = text.toByteArray(Charsets.UTF_8)
        val deflater = Deflater(8).apply {
            setInput(data)
            finish()
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            out.write(buffer, 0, count)
        }
        deflater.end()
        val zipped = out.toByteArray()
        val payload = ByteArray(4 + zipped.size)
        payload[0] = (data.size ushr 24).toByte()
        payload[1] = (data.size ushr 16).toByte()
        payload[2] = (data.size ushr 8).toByte()
        payload[3] = data.size.toByte()
        System.arraycopy(zipped, 0, payload, 4, zipped.size)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
    }

    private fun profile(conf: String, type: String): String {
        val clientConfig = org.json.JSONObject().put("config", conf).toString()
        val protoConfig = org.json.JSONObject().put("last_config", clientConfig)
        val container = org.json.JSONObject().put("container", type).put(type, protoConfig)
        return org.json.JSONObject()
            .put("description", "Test $type")
            .put("hostName", "example.com")
            .put("defaultContainer", type)
            .put("containers", org.json.JSONArray().put(container))
            .toString()
    }

    @Test fun decodesWireGuardContainer() {
        val conf = """
            [Interface]
            Address = 10.0.0.2/32
            PrivateKey = priv
            MTU = 1420

            [Peer]
            PublicKey = pub
            Endpoint = 1.2.3.4:4500
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val link = "vpn://" + qCompress(profile(conf, "wireguard"))
        val beans = VpnFmt.parseVpn(link)
        assertEquals(1, beans.size)
        assertTrue(beans[0] is WireGuardBean)
        assertEquals("Test wireguard", beans[0].name)
        assertEquals("1.2.3.4", beans[0].serverAddress)
        assertEquals(4500, beans[0].serverPort)
    }

    @Test fun decodesAwgContainerWithObfuscation() {
        val conf = """
            [Interface]
            Address = 10.8.0.2/32
            PrivateKey = priv
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 15
            H1 = 1
            I1 = 1

            [Peer]
            PublicKey = pub
            Endpoint = 5.6.7.8:4500
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val link = "vpn://" + qCompress(profile(conf, "awg")) + "#My%20AWG"
        val beans = VpnFmt.parseVpn(link)
        assertEquals(1, beans.size)
        val bean = beans[0] as AwgBean
        assertEquals("My AWG", bean.name)
        assertEquals(4, bean.junkCount)
        assertEquals(15, bean.initPadding)
        assertEquals("1", bean.initHeader)
        assertEquals("5.6.7.8", bean.serverAddress)
    }

    @Test fun decodesPlainBase64Conf() {
        val conf = """
            [Interface]
            Address = 10.9.0.2/32
            PrivateKey = priv

            MTU = 1420

            [Peer]
            PublicKey = pub
            Endpoint = 9.9.9.9:4500
        """.trimIndent()
        val link = "vpn://" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(conf.toByteArray(Charsets.UTF_8))
        val beans = VpnFmt.parseVpn(link)
        assertEquals(1, beans.size)
        assertEquals("9.9.9.9", beans[0].serverAddress)
    }

    /**
     * Ключ Amnezia Premium: внутри только api_key, готового конфига нет.
     * Разбор должен распознать его как премиум и не падать на «нет конфига».
     */
    @Test fun recognizesAmneziaPremiumKey() {
        val key = premiumKeyJson("amnezia-premium")
        val link = "vpn://" + qCompress(key)
        assertTrue(VpnFmt.isPremiumLink(link))
    }

    @Test fun plainProfileIsNotPremiumKey() {
        val conf = "[Interface]\nAddress = 10.0.0.2/32\nPrivateKey = priv\n"
        val link = "vpn://" + qCompress(profile(conf, "awg"))
        assertFalse(VpnFmt.isPremiumLink(link))
    }

    @Test fun premiumJsonWithoutApiKeyIsNotPremium() {
        val root = org.json.JSONObject()
            .put("description", "Amnezia Premium")
            .put("config_version", 2)
            .put("api_config", org.json.JSONObject().put("service_type", "amnezia-premium"))
            .put("auth_data", org.json.JSONObject())
        assertFalse(VpnFmt.isPremiumLink("vpn://" + qCompress(root.toString())))
    }

    @Test fun ordinaryServiceTypeIsNotPremium() {
        assertFalse(VpnFmt.isPremiumLink("vpn://" + qCompress(premiumKeyJson("amnezia-free"))))
    }

    private fun premiumKeyJson(serviceType: String): String = org.json.JSONObject()
        .put("name", "Amnezia Premium")
        .put("description", "Amnezia Premium")
        .put("config_version", 2)
        .put(
            "api_config", org.json.JSONObject()
                .put("service_type", serviceType)
                .put("service_protocol", "awg")
                .put("user_country_code", "ru")
        )
        .put("auth_data", org.json.JSONObject().put("api_key", "test.api.key"))
        .toString()
}
