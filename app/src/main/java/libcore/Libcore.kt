package libcore

import android.util.Log
import ru.gopper.vpn.core.gopper.Core
import ru.gopper.vpn.core.gopper.Gopper
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Котлин-обёртка над новым Go-ядром (`ru.gopper.vpn.core`): один Xray-инстанс
 * (AmneziaWG + selector) на процесс. Пакет назван `libcore`, чтобы остальной
 * Котлин-код приложения не переписывать.
 */
object Libcore {

    const val MEMORY_LIMIT_BYTES = 320L * 1024 * 1024
    /** Main-процесс держит ядро только ради пинга — ему хватает меньшего потолка. */
    const val MEMORY_LIMIT_UI_BYTES = 192L * 1024 * 1024
    const val GC_PERCENT = 50
    private const val HOUSEKEEPING_SECONDS = 300L

    @Volatile
    var core: Core? = null
        private set

    @Volatile
    var platform: BoxPlatformInterface? = null
        private set

    @Volatile
    var filesDir: String = ""
        private set

    @Volatile
    var assetsDir: String = ""
        private set

    private val started = AtomicBoolean(false)
    private var housekeeping: java.util.concurrent.ScheduledExecutorService? = null

    // Параметры для ленивого создания ядра в main-процессе.
    private var configProcess: String = ""
    private var configAssetsDir: String = ""
    private var configPlatform: BoxPlatformInterface? = null
    private var configLimit: Long = MEMORY_LIMIT_BYTES
    private val coreLock = Any()

    // Конфиг/TUN основного инстанса — нужны для сброса соединений.
    @Volatile
    private var mainConfig: String? = null
    @Volatile
    private var mainTunFd: Int = -1

    /** Общий пул для пингов: не создаём поток на каждый вызов. */
    private val pingExecutor: java.util.concurrent.ExecutorService by lazy {
        Executors.newFixedThreadPool(4) { runnable ->
            Thread(runnable, "insy-ping").apply { isDaemon = true }
        }
    }

    /** Свободные слоты URL-тестов (0..SlotCount-1). */
    private val slotLock = Any()
    private val slotBusy = BooleanArray(Gopper.SlotCount.toInt())

    /**
     * Инициализация ядра.
     *
     * В `:bg` (где живёт VPN) ядро создаётся сразу. В main-процессе — только
     * запоминаем параметры: второй полноценный Xray там нужен лишь для пинга,
     * и держать его с самого старта незачем (это второй Go-runtime и второй
     * memory-limit).
     */
    @JvmStatic
    fun initCore(
        process: String,
        cacheDir: String,
        filesDir: String,
        assetsDir: String,
        logBufSize: Int,
        verbose: Boolean,
        nb4a: NB4AInterface,
        platform: BoxPlatformInterface,
        dns: LocalDNSTransport
    ) {
        this.filesDir = filesDir
        this.assetsDir = assetsDir
        this.platform = platform
        configProcess = process
        configAssetsDir = assetsDir
        configPlatform = platform

        val isBg = process.endsWith(":bg")
        configLimit = if (isBg) MEMORY_LIMIT_BYTES else MEMORY_LIMIT_UI_BYTES

        if (isBg) {
            createCore()
        } else {
            Log.d("INSY/Core", "core deferred in $process")
        }
    }

    /** Создаёт ядро, если его ещё нет. Безопасно звать из любого потока. */
    private fun ensureCore(): Core? {
        core?.let { return it }
        synchronized(coreLock) {
            core?.let { return it }
            createCore()
            return core
        }
    }

    private fun createCore() {
        if (!started.compareAndSet(false, true)) return
        val core = try {
            Gopper.newCore()
        } catch (e: Throwable) {
            // Библиотека не загрузилась — не валим процесс, работаем без ядра.
            started.set(false)
            Log.e("INSY/Core", "newCore failed: ${e.javaClass.simpleName}: ${e.message}")
            return
        }
        this.core = core

        core.setAssetsDir(configAssetsDir)
        core.setLogger { line -> Log.d("INSY/Core", line) }
        configPlatform?.let { platform ->
            runCatching {
                core.setProtector { fd ->
                    runCatching { platform.autoDetectInterfaceControl(fd) }.isSuccess
                }
            }.onFailure { Log.w("INSY/Core", "protector: ${it.message}") }
        }

        // Потолок памяти: без него Go за сутки раздувается.
        core.memoryLimit(configLimit, GC_PERCENT)

        housekeeping = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "insy-core-housekeeping").apply { isDaemon = true }
        }.also { executor ->
            executor.scheduleWithFixedDelay({
                runCatching {
                    core.freeMemory()
                    Log.d("INSY/Core", "heap=${core.memoryStats() / 1048576}MB")
                }.onFailure { Log.w("INSY/Core", "housekeeping: ${it.message}") }
            }, HOUSEKEEPING_SECONDS, HOUSEKEEPING_SECONDS, TimeUnit.SECONDS)
        }

        Log.i(
            "INSY/Core",
            "core ${core.version()} started in ${configProcess.ifBlank { "?" }}, " +
                "limit=${configLimit / 1048576}MB gc=$GC_PERCENT"
        )
    }

    @JvmStatic
    fun newSingBoxInstance(config: String, isMain: Boolean = false): BoxInstance =
        BoxInstance(config, isMain)

    @JvmStatic
    fun newHttpClient(): HTTPClient = XrayHttpClient()

    @JvmStatic
    fun resetAllConnections(async: Boolean) {
        val core = core ?: return
        val config = mainConfig
        if (config.isNullOrBlank()) return
        val fd = mainTunFd
        // У Xray нет ручки «сбросить соединения»: перезапуск основного
        // инстанса с тем же конфигом и тем же TUN — это и есть сброс.
        val job = Runnable {
            runCatching {
                core.stopMain()
                val err = core.startMain(config, fd)
                if (err.isNotEmpty()) {
                    Log.w("INSY/Core", "resetAllConnections: $err")
                } else {
                    Log.i("INSY/Core", "connections reset")
                }
            }.onFailure { Log.w("INSY/Core", "resetAllConnections failed", it) }
        }
        if (async) Thread(job, "insy-reset").start() else job.run()
    }

    /** Запоминает конфиг основного инстанса для сброса соединений. */
    fun rememberMain(config: String, tunFd: Int) {
        mainConfig = config
        mainTunFd = tunFd
    }

    @JvmStatic
    fun forceGc() {
        runCatching { core?.freeMemory() }
    }

    @JvmStatic
    fun nekoLogClear() {}

    @JvmStatic
    fun nekoLogPrintln(line: String) {
        Log.d("INSY/Core", line)
    }

    @JvmStatic
    fun versionBox(): String = runCatching { ensureCore()?.version() }.getOrNull() ?: "Xray"

    /**
     * Amnezia Premium: ключ `vpn://` содержит только api_key подписки,
     * готовый AWG-конфиг выдаёт шлюз Amnezia. Запрос и его криптография
     * живут в ядре, здесь только тонкая обёртка.
     *
     * installationUUID постоянный: по нему шлюз обновляет тот же слот
     * устройства, а не занимает новый.
     */
    @JvmStatic
    fun isPremiumKey(link: String): Boolean = runCatching { Gopper.isPremiumKey(link) }.getOrDefault(false)

    @JvmStatic
    fun premiumConfig(link: String, installationUUID: String): String =
        Gopper.fetchPremiumConfig(link, installationUUID)

    /** Конфиг для выбранной страны: код из [premiumCountries]. */
    @JvmStatic
    fun premiumConfigFor(link: String, installationUUID: String, country: String): String =
        Gopper.fetchPremiumConfigFor(link, installationUUID, country)

    /** Страны подписки: JSON [{"code","name","protocols"}]. */
    @JvmStatic
    fun premiumCountries(link: String): String = Gopper.premiumCountries(link)

    @JvmStatic
    fun unxz(src: String, dst: String) {
        val err = ensureCore()?.unxz(src, dst).orEmpty()
        if (err.isNotEmpty()) throw RuntimeException(err)
    }

    @JvmStatic
    fun stunTest(server: String): StunResult = StunClient.test(server)

    /**
     * Пинг профиля: аутбаунды профиля ставятся в свободный слот живого ядра,
     * запрос идёт через его loopback-SOCKS. Возвращает миллисекунды или -1.
     */
    @JvmStatic
    fun urlTest(box: BoxInstance, url: String, timeout: Int): Int {
        val core = ensureCore() ?: return -1
        val slot = acquireSlot()
        if (slot < 0) {
            Log.w("INSY/Ping", "no free slot")
            return -1
        }
        return try {
            val slotConfig = box.slotConfig()
            // Диагностика AWG: печатаем только endpoint и размеры ключей.
            if (slotConfig.contains("\"awg\"")) {
                runCatching {
                    val json = org.json.JSONObject(slotConfig)
                    val ob = json.getJSONArray("outbounds").getJSONObject(0)
                    val st = ob.getJSONObject("settings")
                    val peer = st.getJSONArray("peers").getJSONObject(0)
                    Log.w(
                        "INSY/AWG",
                        "endpoint=${peer.optString("endpoint")} " +
                            "addr=${st.optJSONArray("address")} mtu=${st.optInt("mtu")} " +
                            "keyLen=${st.optString("secretKey").length} " +
                            "pubLen=${peer.optString("publicKey").length} " +
                            "pskLen=${peer.optString("preSharedKey").length}"
                    )
                }
            }
            val err = core.slotStart(slot, slotConfig)
            if (err.isNotEmpty()) {
                Log.d("INSY/Ping", "slotStart: $err")
                return -1
            }
            val port = core.slotPort(slot)
            if (port <= 0) {
                Log.d("INSY/Ping", "slot has no port")
                return -1
            }
            // Жёсткий потолок: зависший дозвон не должен держать UI.
            try {
                pingExecutor.submit(java.util.concurrent.Callable { measureHttp(url, port, timeout) })
                    .get(timeout.toLong() + 700L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                Log.d("INSY/Ping", "timeout after ${timeout}ms")
                -1
            } catch (e: Exception) {
                var cause: Throwable? = e
                val chain = StringBuilder()
                while (cause != null && chain.length < 400) {
                    chain.append(cause.javaClass.simpleName).append(": ")
                        .append(cause.message ?: "").append(" | ")
                    cause = cause.cause
                }
                Log.w("INSY/Ping", "failed: $chain")
                -1
            }
        } catch (e: Exception) {
            Log.d("INSY/Ping", "failed: ${e.javaClass.simpleName}: ${e.message}")
            -1
        } finally {
            runCatching { core.slotStop(slot) }
            releaseSlot(slot)
        }
    }

    private fun measureHttp(url: String, socksPort: Int, timeout: Int): Int {
        val target = java.net.URI(url)
        val https = target.scheme.equals("https", ignoreCase = true)
        val host = target.host ?: return -1
        val port = if (target.port > 0) target.port else if (https) 443 else 80

        val start = System.nanoTime()
        // Сырой SOCKS5 CONNECT: не тащим okhttp/redirect, просто проверяем,
        // что туннель поднимается до целевого хоста.
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress("127.0.0.1", socksPort), timeout)
            socket.soTimeout = timeout
            val input = socket.getInputStream()
            val output = socket.getOutputStream()

            Log.d("INSY/Ping", "socks5 hello -> :$socksPort")
            output.write(byteArrayOf(0x05, 0x01, 0x00))
            output.flush()
            val hello = ByteArray(2)
            readFully(input, hello)
            Log.d("INSY/Ping", "socks5 greeting ${hello[0]},${hello[1]}")
            if (hello[0].toInt() != 0x05 || hello[1].toInt() != 0x00) {
                Log.d("INSY/Ping", "socks5 handshake rejected by :$socksPort")
                return -1
            }

            val hostBytes = host.toByteArray()
            val request = ByteArray(7 + hostBytes.size)
            request[0] = 0x05
            request[1] = 0x01 // CONNECT
            request[2] = 0x00
            request[3] = 0x03 // доменное имя
            request[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, request, 5, hostBytes.size)
            request[5 + hostBytes.size] = ((port ushr 8) and 0xFF).toByte()
            request[6 + hostBytes.size] = (port and 0xFF).toByte()
            output.write(request)
            output.flush()

            Log.d("INSY/Ping", "socks5 CONNECT $host:$port sent")
            val reply = ByteArray(4)
            readFully(input, reply)
            Log.d("INSY/Ping", "socks5 reply ${reply[0]},${reply[1]}")
            if (reply[1].toInt() != 0x00) {
                Log.w("INSY/Ping", "socks5 CONNECT $host:$port refused code=${reply[1]}")
                return -1
            }
            // Съедаем BND.ADDR/BND.PORT по типу адреса.
            when (reply[3].toInt()) {
                0x01 -> readFully(input, ByteArray(4 + 2))
                0x04 -> readFully(input, ByteArray(16 + 2))
                0x03 -> {
                    val len = input.read()
                    if (len > 0) readFully(input, ByteArray(len + 2))
                }
            }

            // Xray отвечает на CONNECT до реального дозвона, поэтому ждём
            // настоящий ответ сервера: только он показывает рабочий туннель.
            if (https) {
                // Реальный TLS-хендшейк: без него сломанный HTTPS выглядел бы
                // как «пинг ок» (так и было до этого фикса).
                val factory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
                val tls = factory.createSocket(socket, host, port, true) as javax.net.ssl.SSLSocket
                tls.useClientMode = true
                tls.soTimeout = timeout
                try {
                    tls.startHandshake()
                } finally {
                    runCatching { tls.close() }
                }
            } else {
                val path = target.rawPath?.ifBlank { "/" } ?: "/"
                val request = "GET $path HTTP/1.0\r\nHost: $host\r\n" +
                    "User-Agent: INSY\r\nConnection: close\r\n\r\n"
                output.write(request.toByteArray())
                output.flush()
                val first = input.read()
                if (first < 0) {
                    Log.d("INSY/Ping", "$host:$port closed without response")
                    return -1
                }
            }
        }
        val ms = ((System.nanoTime() - start) / 1_000_000).toInt()
        Log.i("INSY/Ping", "$host:$port via :$socksPort -> ${ms}ms")
        return ms
    }

    private fun readFully(input: java.io.InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) throw java.io.EOFException("socks5 closed early")
            offset += read
        }
    }

    // --- слоты URL-тестов ---

    fun acquireSlot(): Int = synchronized(slotLock) {
        for (i in slotBusy.indices) {
            if (!slotBusy[i]) {
                slotBusy[i] = true
                return i
            }
        }
        -1
    }

    fun releaseSlot(slot: Int) = synchronized(slotLock) {
        if (slot in slotBusy.indices) slotBusy[slot] = false
    }
}
