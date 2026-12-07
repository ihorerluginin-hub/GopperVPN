package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Автовыбор DNS для Гоппера.
 *
 * Проблема, которую решает: в настройках может быть записан недоступный
 * резолвер (`https://dns.google/dns-query` в РФ), из-за чего ядро не может
 * разрезолвить даже endpoint домен AWG и падает с `exchange4/6: EOF`.
 *
 * Здесь по очереди проверяется список запасных резолверов, и первый живой
 * сохраняется в DataStore. ConfigBuilder берёт именно его, therefore
 * и «Удалённый DNS», и «Прямой DNS» всегда рабочие.
 */
object DnsAutoSelector {

    /**
     * Порядок имеет значение: сначала резолверы, доступные в РФ,
     * потом зарубежные. Все проверяются параллельно, поэтому длинный
     * список не увеличивает время выбора.
     */
    val CANDIDATES = listOf(
        // РФ / Азия: обычный UDP DNS и DoH
        "223.5.5.5",
        "223.6.6.6",
        "https://dns.alidns.com/dns-query",
        "119.29.29.29",
        "182.254.116.116",
        "https://doh.pub/dns-query",
        "114.114.114.114",
        "114.114.115.115",
        "180.76.76.76",
        "https://223.5.5.5/dns-query",

        // Cloudflare
        "1.1.1.1",
        "1.0.0.1",
        "https://1.1.1.1/dns-query",
        "https://cloudflare-dns.com/dns-query",

        // Quad9
        "9.9.9.9",
        "9.9.9.10",
        "149.112.112.112",
        "https://dns.quad9.net/dns-query",

        // Google
        "8.8.8.8",
        "8.8.4.4",
        "https://dns.google/dns-query",

        // AdGuard
        "94.140.14.14",
        "94.140.15.15",
        "https://dns.adguard-dns.com/dns-query",

        // OpenDNS
        "208.67.222.222",
        "208.67.220.220",
        "https://doh.opendns.com/dns-query",

        // Прочие DoH/резолверы
        "https://dns.sb/dns-query",
        "185.228.168.9",
        "185.228.169.9",
    )

    private const val FALLBACK = "https://223.5.5.5/dns-query"
    private const val TTL_MS = 15L * 60L * 1000L

    /** Текущий рабочий резолвер (или запасной, если проверка ещё не прошла). */
    fun current(): String = DataStore.dnsAutoSelected.takeIf { it.isNotBlank() } ?: FALLBACK

    fun remote(): String = if (DataStore.dnsAuto) current() else DataStore.remoteDns
    fun direct(): String = if (DataStore.dnsAuto) current() else DataStore.directDns

    /**
     * Перепроверяет список кандидатов. Вызывается при запуске приложения,
     * при открытии экрана настроек и перед запуском ядра.
     */
    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!DataStore.dnsAuto) return@withContext
        val now = System.currentTimeMillis()
        if (!force && now - DataStore.dnsAutoCheckedAt < TTL_MS &&
            DataStore.dnsAutoSelected.isNotBlank()
        ) {
            return@withContext
        }
        // Когда VPN уже поднят, проверять DNS через него бессмысленно —
        // оставляем последний известный рабочий вариант.
        if (DataStore.serviceState.started && DataStore.dnsAutoSelected.isNotBlank()) {
            return@withContext
        }

        val winner = coroutineScope {
            CANDIDATES.map { candidate -> async { candidate to DnsProbe.probe(candidate) } }
                .firstOrNull { it.await().second }
                ?.await()
                ?.first
        }

        if (winner != null) {
            DataStore.dnsAutoSelected = winner
            DataStore.dnsAutoCheckedAt = now
            Logs.d("DNS auto: selected $winner")
        } else if (DataStore.dnsAutoSelected.isBlank()) {
            // Нет сети — оставляем запасной резолвер, который почти всегда
            // доступен, вместо заведомо недоступного dns.google.
            DataStore.dnsAutoSelected = FALLBACK
            DataStore.dnsAutoCheckedAt = now
            Logs.w("DNS auto: no resolver answered, using fallback $FALLBACK")
        }
    }
}
