package libcore

import android.util.Log
import io.nekohasekai.sagernet.fmt.TAG_BYPASS
import org.json.JSONObject

/**
 * Один профиль в ядре.
 *
 * - Основной инстанс (`isMain`) поднимает TUN через `startMain`.
 * - Слот (`isMain = false`) — фрагмент `{"outbounds":[...]}` для пинга.
 */
class BoxInstance(
    val config: String,
    private val isMain: Boolean
) {

    @Volatile
    private var started = false

    @Throws(Exception::class)
    fun start() {
        if (!isMain) {
            // Слот поднимается по требованию в Libcore.urlTest.
            started = true
            return
        }
        val core = Libcore.core ?: throw IllegalStateException("core not initialized")
        val platform = Libcore.platform ?: throw IllegalStateException("no platform")

        val tunFd = try {
            platform.openTun("{}", "{}").toInt()
        } catch (e: Exception) {
            Log.e("INSY/Core", "openTun failed", e)
            -1
        }

        val err = core.startMain(config, tunFd)
        if (err.isNotEmpty()) {
            throw RuntimeException(err)
        }
        Libcore.rememberMain(config, tunFd)
        started = true
        Log.i("INSY/Core", "startMain ok, tunFd=$tunFd")
        // Диагностика: видно, какой профиль и с какими параметрами подняли.
        runCatching {
            val json = org.json.JSONObject(config)
            val level = json.optJSONObject("log")?.optString("loglevel")
            val outs = json.optJSONArray("outbounds")
            val tags = (0 until (outs?.length() ?: 0)).mapNotNull { i ->
                val o = outs?.optJSONObject(i) ?: return@mapNotNull null
                val proto = o.optString("protocol")
                val endpoint = o.optJSONObject("settings")
                    ?.optJSONArray("peers")?.optJSONObject(0)?.optString("endpoint")
                if (endpoint.isNullOrBlank()) "$proto:${o.optString("tag")}"
                else "$proto:${o.optString("tag")}->$endpoint"
            }
            Log.i("INSY/Core", "config loglevel=$level outbounds=$tags")
        }
    }

    @Throws(Exception::class)
    fun close() {
        if (isMain) {
            runCatching { Libcore.core?.stopMain() }
                .onFailure { Log.w("INSY/Core", "stopMain: ${it.message}") }
        }
        started = false
    }

    fun setAsMain() {}

    fun sleep() {}
    fun wake() {}

    fun setV2rayStats(tags: String) {}

    fun queryStats(tag: String, direction: String): Long = runCatching {
        // «Байпас» в Xray — это direct-аутбаунд: отдельного счётчика нет.
        val mapped = if (tag == TAG_BYPASS) "direct" else tag
        Libcore.core?.queryStats(mapped, direction) ?: 0L
    }.getOrDefault(0L)

    fun selectOutbound(tag: String): Boolean = runCatching {
        val core = Libcore.core ?: return false
        val selector = io.nekohasekai.sagernet.fmt.xray.XrayConfigBuilder.TAG_SELECTOR
        if (core.selectOutbound(selector, tag)) return true
        // Одиночный профиль без селектора: переключение не требуется.
        core.selectedOutbound(selector) == tag
    }.getOrDefault(false)

    fun selectedOutbound(): String = runCatching {
        Libcore.core?.selectedOutbound(io.nekohasekai.sagernet.fmt.xray.XrayConfigBuilder.TAG_SELECTOR).orEmpty()
    }.getOrDefault("")

    fun isInitialized(): Boolean = started

    /** Фрагмент для слота: только аутбаунды. */
    fun slotConfig(): String {
        val json = runCatching { JSONObject(config) }.getOrNull() ?: return config
        if (!json.has("inbounds")) return config
        return JSONObject()
            .put("outbounds", json.optJSONArray("outbounds") ?: org.json.JSONArray())
            .toString()
    }
}
