package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity

class UrlTest {

    val link = DataStore.connectionTestURL

    /**
     * Обычный таймаут. У AmneziaWG первый handshake может не пройти с
     * первого раза (сервер не ответил — устройство повторяет через 5 с),
     * поэтому ему даём больше времени, иначе пинг всегда «Нет пинга».
     */
    private fun timeoutFor(profile: ProxyEntity): Int =
        if (runCatching { profile.requireBean() }.getOrNull()
                is io.nekohasekai.sagernet.fmt.awg.AwgBean
        ) 12000 else 5000

    suspend fun doTest(profile: ProxyEntity): Int {
        return TestInstance(profile, link, timeoutFor(profile)).doTest()
    }

}