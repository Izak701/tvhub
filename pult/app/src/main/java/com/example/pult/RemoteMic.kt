package com.example.pult

// =====================================================================================
//  «Микрофон по Wi‑Fi» — общий файл для всех приложений семейства (Лаунчер, Пульт, Спектр…).
//  Без библиотек. Чтобы подключить в другое приложение: скопировать этот файл, поменять
//  строку package, добавить разрешения INTERNET, ACCESS_WIFI_STATE, CHANGE_WIFI_MULTICAST_STATE
//  (у отправителя ещё RECORD_AUDIO). Описание протокола — PROTOCOL.md.
//
//  Устройство с микрофоном (телефон) — MicSender: пишет звук и рассылает тем, кто подписался.
//  Устройство без микрофона (проектор) — MicReceiver: находит отправителя в сети и получает звук.
//  Работает в одной Wi‑Fi сети, в том числе через точку доступа телефона.
// =====================================================================================

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

object RemoteMic {
    /** порт, на котором приёмники слушают объявления отправителей */
    const val DISCOVERY_PORT = 47800
    /** порт отправителя (подписка и звук); если занят — любой свободный, он указан в объявлении */
    const val SENDER_PORT = 47801
    const val BEACON = "SPMIC1"          // объявление: SPMIC1|имя|порт|частота
    const val SUB = "SPSUB1"             // подписка/продление: SPSUB1|пакет приложения|название
    const val BYE = "SPBYE1"             // отписка
    const val DENY = "SPDENY1"           // ответ телефона: этому приложению звук не разрешён
    val AUDIO_MAGIC = byteArrayOf('S'.code.toByte(), 'P'.code.toByte(), 'A'.code.toByte(), '1'.code.toByte())
    const val HEADER = 12                // магия(4) + частота(4) + номер пакета(4), дальше PCM16 LE моно
    const val SUB_TIMEOUT_MS = 5000L

    // Голосовой поиск «по Wi‑Fi»: ТВ просит телефон распознать речь и получает готовый текст.
    const val VOICE_REQ = "SPVREQ1"      // ТВ → телефон: SPVREQ1|id|пакет|название
    const val VOICE_ACK = "SPVACK1"      // телефон → ТВ: SPVACK1|id|имя телефона (слушаю)
    const val VOICE_PART = "SPVPRT1"     // телефон → ТВ: SPVPRT1|id|текст по ходу
    const val VOICE_TXT = "SPVTXT1"      // телефон → ТВ: SPVTXT1|id|итоговый текст
    const val VOICE_ERR = "SPVERR1"      // телефон → ТВ: SPVERR1|id|причина
    const val FIND = "SPFIND1"           // ТВ → телефон: SPFIND1|пакет — «Найти телефон», зазвонить
    const val VOICE_END = "SPVEND1"      // ТВ → телефон: SPVEND1|id (отмена)

    /** Широковещательные адреса всех сетей устройства (+ общий 255.255.255.255). */
    fun broadcastAddresses(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        runCatching {
            for (ni in java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { out += it }
            }
        }
        out += InetAddress.getByName("255.255.255.255")
        return out.distinct()
    }

    fun deviceName(): String = listOf(Build.MANUFACTURER, Build.MODEL).joinToString(" ").trim().ifBlank { "Android" }

    /** Приложение-слушатель: кто подписался (пакет, название, адрес устройства). */
    data class Client(val pkg: String, val label: String, val host: String)
}

/**
 * Отправитель: микрофон → все подписчики (до нескольких проекторов/ТВ одновременно).
 * onLocal — те же сэмплы внутри приложения (чтобы не открывать микрофон второй раз).
 */
class MicSender(
    private val ctx: Context,
    private val name: String = RemoteMic.deviceName(),
    private val onStatus: (listeners: Int, error: String?) -> Unit = { _, _ -> },
    private val onLocal: ((FloatArray, Int, Int) -> Unit)? = null,
    /** Можно ли этому приложению (по пакету) получать звук. По умолчанию — всем. */
    private val allow: (String) -> Boolean = { true },
    /** ТВ просит распознать речь (id, пакет, название, откуда); null — голосовой поиск не поддерживается. */
    private val onVoice: ((String, String, String, InetSocketAddress) -> Unit)? = null,
    /** ТВ отменил распознавание (id). */
    private val onVoiceEnd: ((String) -> Unit)? = null,
    /** ТВ ищет телефон. */
    private val onFind: (() -> Unit)? = null
) {
    /** Сырые сэмплы микрофона (PCM16, количество, частота) — например, для распознавания речи на этом же телефоне. */
    @Volatile var tap: ((ShortArray, Int, Int) -> Unit)? = null

    /** Ответить приложению на ТВ (голосовой поиск). */
    fun reply(to: InetSocketAddress, msg: String) {
        val s = socket ?: return
        Thread { runCatching { val b = msg.toByteArray(); s.send(DatagramPacket(b, b.size, to)) } }.start()
    }

    /** Все, кто просил звук (в том числе запрещённые) — для списка в настройках. */
    val seen = ConcurrentHashMap<String, RemoteMic.Client>()
    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private val subs = ConcurrentHashMap<InetSocketAddress, Long>()
    private var threads = ArrayList<Thread>()
    @Volatile var sampleRate = 48000; private set
    @Volatile var micType = 0 // 0 — без обработки, 1 — обычный, 2 — распознавание речи

    val listeners get() = subs.size

    fun start() {
        if (running) return
        running = true
        socket = runCatching { DatagramSocket(RemoteMic.SENDER_PORT) }.getOrElse { DatagramSocket() }.apply {
            broadcast = true; soTimeout = 1000
        }
        threads = arrayListOf(Thread({ control() }, "mic-control"), Thread({ capture() }, "mic-capture"))
        threads.forEach { it.start() }
    }

    fun stop() {
        running = false
        socket?.close()
        threads.forEach { runCatching { it.join(700) } }
        threads.clear()
        subs.clear()
    }

    /** подписки + объявления раз в секунду */
    private fun control() {
        val s = socket ?: return
        val buf = ByteArray(1024)
        var lastBeacon = 0L
        while (running) {
            val now = System.currentTimeMillis()
            if (now - lastBeacon >= 1000) {
                lastBeacon = now
                val msg = "${RemoteMic.BEACON}|${name.replace('|', ' ')}|${s.localPort}|$sampleRate".toByteArray()
                for (a in RemoteMic.broadcastAddresses()) runCatching { s.send(DatagramPacket(msg, msg.size, a, RemoteMic.DISCOVERY_PORT)) }
                val before = subs.size
                subs.entries.removeAll { now - it.value > RemoteMic.SUB_TIMEOUT_MS }
                if (subs.size != before) onStatus(subs.size, null)
            }
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val text = String(p.data, 0, p.length)
                val from = InetSocketAddress(p.address, p.port)
                when {
                    text.startsWith(RemoteMic.SUB) -> {
                        val parts = text.split('|')
                        val pkg = parts.getOrNull(1)?.trim().orEmpty().ifBlank { "unknown" }
                        val label = parts.getOrNull(2)?.trim().orEmpty().ifBlank { pkg }
                        seen[pkg] = RemoteMic.Client(pkg, label, p.address.hostAddress ?: "")
                        if (allow(pkg)) {
                            val isNew = subs.put(from, now) == null
                            if (isNew) onStatus(subs.size, null)
                        } else {
                            if (subs.remove(from) != null) onStatus(subs.size, null)
                            runCatching { val b = RemoteMic.DENY.toByteArray(); s.send(DatagramPacket(b, b.size, from)) }
                        }
                    }
                    text.startsWith(RemoteMic.BYE) -> { subs.remove(from); onStatus(subs.size, null) }
                    text.startsWith(RemoteMic.VOICE_REQ) -> {
                        val parts = text.split('|')
                        val id = parts.getOrNull(1).orEmpty()
                        val pkg = parts.getOrNull(2)?.trim().orEmpty().ifBlank { "unknown" }
                        val label = parts.getOrNull(3)?.trim().orEmpty().ifBlank { pkg }
                        seen[pkg] = RemoteMic.Client(pkg, label, p.address.hostAddress ?: "")
                        val cb = onVoice
                        when {
                            id.isBlank() -> Unit
                            cb == null -> Unit   // здесь голосовой поиск не раздаётся — пусть ТВ найдёт Пульт
                            !allow(pkg) -> reply(from, "${RemoteMic.VOICE_ERR}|$id|Телефон не разрешил «$label» пользоваться микрофоном")
                            else -> cb(id, pkg, label, from)
                        }
                    }
                    text.startsWith(RemoteMic.FIND) -> if (allow(text.split('|').getOrNull(1).orEmpty())) onFind?.invoke()
                    text.startsWith(RemoteMic.VOICE_END) -> text.split('|').getOrNull(1)?.let { onVoiceEnd?.invoke(it) }
                }
            } catch (_: SocketTimeoutException) {
            } catch (e: Exception) {
                if (running) onStatus(subs.size, "Сеть: ${e.message}")
            }
        }
    }

    private fun openRecord(): AudioRecord? {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = Build.VERSION.SDK_INT >= 24 &&
            am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val src = when (micType) {
            1 -> MediaRecorder.AudioSource.MIC
            2 -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            else -> if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
        for (rate in intArrayOf(48000, 44100, 22050, 16000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = runCatching { AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 8192)) }
                .getOrNull() ?: continue
            if (r.state == AudioRecord.STATE_INITIALIZED) return r
            r.release()
        }
        return null
    }

    private fun capture() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rec = openRecord()
        if (rec == null) { onStatus(0, "Микрофон недоступен"); running = false; return }
        sampleRate = rec.sampleRate
        val chunk = sampleRate / 100 // 10 мс
        val pcm = ShortArray(chunk)
        val f = FloatArray(chunk)
        val bb = ByteBuffer.allocate(RemoteMic.HEADER + chunk * 2)
        var seq = 0
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(pcm, 0, chunk)
                if (n <= 0) { if (n < 0) { onStatus(subs.size, "Ошибка микрофона ($n)"); break }; continue }
                onLocal?.let { cb -> for (i in 0 until n) f[i] = pcm[i] / 32768f; cb(f, n, sampleRate) }
                tap?.let { cb -> runCatching { cb(pcm, n, sampleRate) } }
                if (subs.isEmpty()) continue
                bb.clear()
                bb.order(ByteOrder.BIG_ENDIAN)
                bb.put(RemoteMic.AUDIO_MAGIC).putInt(sampleRate).putInt(seq++)
                bb.order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n) bb.putShort(pcm[i])
                val len = RemoteMic.HEADER + n * 2
                val s = socket ?: break
                for (to in subs.keys) runCatching { s.send(DatagramPacket(bb.array(), len, to)) }
            }
        } catch (e: Exception) {
            onStatus(subs.size, "Микрофон: ${e.message}")
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }
}

/**
 * Приёмник: сам находит телефон в сети (или подключается к указанному адресу) и отдаёт звук в onAudio
 * (сэмплы −1…1, количество, частота). Переподключается, если отправитель пропал.
 */
class MicReceiver(
    private val ctx: Context,
    /** кто слушает: пакет и название приложения (телефон решает, пускать ли) */
    private val appId: String = ctx.packageName,
    private val appLabel: String = ctx.applicationInfo.loadLabel(ctx.packageManager).toString(),
    /** IP телефона вручную (пусто — искать автоматически) */
    private val manualHost: String = "",
    private val onAudio: (FloatArray, Int, Int) -> Unit,
    private val onStatus: (String) -> Unit = {}
) {
    @Volatile private var running = false
    @Volatile private var sender: InetSocketAddress? = null
    @Volatile var senderName = ""; private set
    @Volatile var sampleRate = 0; private set
    @Volatile private var lastAudio = 0L
    private var audio: DatagramSocket? = null
    private var disc: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private val threads = ArrayList<Thread>()

    fun start() {
        if (running) return
        running = true
        lock = runCatching {
            (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("remote-mic").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        audio = DatagramSocket().apply { soTimeout = 1000 }
        if (manualHost.isNotBlank()) {
            runCatching {
                val host = manualHost.substringBefore(':').trim()
                val port = manualHost.substringAfter(':', "").trim().toIntOrNull() ?: RemoteMic.SENDER_PORT
                sender = InetSocketAddress(InetAddress.getByName(host), port); senderName = host
            }
        }
        disc = runCatching {
            DatagramSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 1000; bind(InetSocketAddress(RemoteMic.DISCOVERY_PORT)) }
        }.getOrNull()
        if (disc == null && manualHost.isBlank()) onStatus("Порт ${RemoteMic.DISCOVERY_PORT} занят другим приложением — укажите IP телефона вручную")
        threads += Thread({ discover() }, "mic-discover")
        threads += Thread({ receive() }, "mic-receive")
        threads.forEach { it.start() }
        onStatus("Ищу телефон с микрофоном в сети…")
    }

    fun stop() {
        running = false
        sender?.let { to -> runCatching { val b = RemoteMic.BYE.toByteArray(); audio?.send(DatagramPacket(b, b.size, to)) } }
        audio?.close(); disc?.close()
        threads.forEach { runCatching { it.join(700) } }
        threads.clear()
        runCatching { lock?.release() }
    }

    private fun discover() {
        val s = disc ?: return
        val buf = ByteArray(512)
        while (running) {
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val parts = String(p.data, 0, p.length).split('|')
                if (parts.size < 3 || parts[0] != RemoteMic.BEACON) continue
                val port = parts[2].toIntOrNull() ?: continue
                val addr = InetSocketAddress(p.address, port)
                // берём первого найденного; заданный вручную адрес не меняем
                if (manualHost.isBlank() && (sender == null || System.currentTimeMillis() - lastAudio > RemoteMic.SUB_TIMEOUT_MS)) {
                    if (sender != addr) { sender = addr; senderName = parts[1]; subscribe() }
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) { if (!running) break }
        }
    }

    private fun subscribe() {
        val to = sender ?: return
        runCatching { val b = "${RemoteMic.SUB}|$appId|${appLabel.replace('|', ' ')}".toByteArray(); audio?.send(DatagramPacket(b, b.size, to)) }
    }

    private fun receive() {
        val s = audio ?: return
        val buf = ByteArray(16384)
        val f = FloatArray(8192)
        var lastSub = 0L
        var lastDeny = 0L
        var connected = false
        while (running) {
            val now = System.currentTimeMillis()
            if (now - lastSub >= 1000) { lastSub = now; subscribe() }
            if (connected && now - lastAudio > 3000) {
                connected = false
                onStatus("Связь с «$senderName» потеряна, ищу снова…")
                if (manualHost.isBlank()) sender = null
            }
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                if (p.length >= RemoteMic.DENY.length && String(buf, 0, RemoteMic.DENY.length) == RemoteMic.DENY) {
                    if (now - lastDeny > 5000) { lastDeny = now; onStatus("Телефон не разрешил «$appLabel» получать звук — включите его в «Спектре» на телефоне") }
                    continue
                }
                if (p.length < RemoteMic.HEADER || buf[0] != RemoteMic.AUDIO_MAGIC[0] || buf[1] != RemoteMic.AUDIO_MAGIC[1] ||
                    buf[2] != RemoteMic.AUDIO_MAGIC[2] || buf[3] != RemoteMic.AUDIO_MAGIC[3]) continue
                val bb = ByteBuffer.wrap(buf, 0, p.length).order(ByteOrder.BIG_ENDIAN)
                bb.position(4)
                val rate = bb.int
                bb.int // номер пакета (потери для анализа не страшны)
                bb.order(ByteOrder.LITTLE_ENDIAN)
                val n = ((p.length - RemoteMic.HEADER) / 2).coerceAtMost(f.size)
                for (i in 0 until n) f[i] = bb.short / 32768f
                lastAudio = now
                if (!connected) { connected = true; onStatus("Микрофон: $senderName") }
                sampleRate = rate
                onAudio(f, n, rate)
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) { if (!running) break }
        }
    }
}

/**
 * Голосовой поиск «по Wi‑Fi» на стороне ТВ: находит телефон, где включён «Микрофон по Wi‑Fi», просит его
 * распознать речь и возвращает текст. Телефон распознаёт сам — проектору не нужно своё распознавание.
 * Колбэки приходят в главном потоке.
 */
class VoiceAsk(
    private val ctx: Context,
    private val appId: String = ctx.packageName,
    private val appLabel: String = ctx.applicationInfo.loadLabel(ctx.packageManager).toString(),
    private val onListening: (phone: String) -> Unit = {},
    private val onPartial: (String) -> Unit = {},
    private val onText: (String) -> Unit,
    private val onFail: (String) -> Unit
) {
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val id = java.lang.Long.toString(System.nanoTime() and 0xFFFFFFF, 36)
    @Volatile private var running = false
    @Volatile private var target: InetSocketAddress? = null
    private var sock: DatagramSocket? = null
    private var disc: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private fun prefs() = ctx.getSharedPreferences("remote_mic", Context.MODE_PRIVATE)

    fun start(): VoiceAsk {
        running = true
        Thread({ run() }, "voice-ask").start()
        return this
    }

    fun cancel() {
        if (!running) return
        running = false
        target?.let { to -> send(to, "${RemoteMic.VOICE_END}|$id") }
        runCatching { sock?.close() }; runCatching { disc?.close() }
    }

    private fun send(to: InetSocketAddress, msg: String) {
        val s = sock ?: return
        Thread { runCatching { val b = msg.toByteArray(); s.send(DatagramPacket(b, b.size, to)) } }.start()
    }

    private fun finish(f: () -> Unit) {
        if (!running) return
        running = false
        runCatching { sock?.close() }; runCatching { disc?.close() }; runCatching { lock?.release() }
        ui.post(f)
    }

    private fun run() {
        lock = runCatching {
            (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("voice-ask").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        sock = runCatching { DatagramSocket().apply { soTimeout = 300 } }.getOrNull() ?: return finish { onFail("Нет сети") }
        disc = runCatching {
            DatagramSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 300; bind(InetSocketAddress(RemoteMic.DISCOVERY_PORT)) }
        }.getOrNull()
        // последний телефон — пробуем сразу, пока ждём объявление
        prefs().getString("voice_host", null)?.let { h ->
            runCatching { target = InetSocketAddress(InetAddress.getByName(h.substringBefore(':')), h.substringAfter(':').toInt()) }
        }
        val started = System.currentTimeMillis()
        var acked = false
        var ackAt = 0L
        var lastReq = 0L
        var phone = ""
        val buf = ByteArray(2048)
        while (running) {
            val now = System.currentTimeMillis()
            if (!acked && now - started > 4000) return finish {
                onFail("Телефон не найден: включите «Микрофон по Wi‑Fi» в приложении Пульт на телефоне (та же Wi‑Fi сеть)") }
            if (acked && now - ackAt > 25_000) return finish { onFail("Телефон не ответил") }
            // объявления телефонов
            disc?.let { d ->
                try {
                    val p = DatagramPacket(buf, buf.size); d.receive(p)
                    val parts = String(p.data, 0, p.length).split('|')
                    if (!acked && parts.size >= 3 && parts[0] == RemoteMic.BEACON) {
                        parts[2].toIntOrNull()?.let { port ->
                            val a = InetSocketAddress(p.address, port)
                            if (a != target) { target = a; phone = parts[1]; lastReq = 0 }
                        }
                    }
                } catch (_: Exception) {}
            }
            val to = target
            if (!acked && to != null && now - lastReq > 700) { lastReq = now; send(to, "${RemoteMic.VOICE_REQ}|$id|$appId|${appLabel.replace('|', ' ')}") }
            // ответы
            try {
                val p = DatagramPacket(buf, buf.size); sock?.receive(p) ?: break
                val parts = String(p.data, 0, p.length, Charsets.UTF_8).split('|', limit = 3)
                if (parts.getOrNull(1) != id) continue
                val body = parts.getOrNull(2).orEmpty()
                when (parts[0]) {
                    RemoteMic.VOICE_ACK -> if (!acked) {
                        acked = true; ackAt = now; target = InetSocketAddress(p.address, p.port)
                        prefs().edit().putString("voice_host", "${p.address.hostAddress}:${p.port}").apply()
                        val name = body.ifBlank { phone.ifBlank { "телефон" } }
                        ui.post { if (running) onListening(name) }
                    }
                    RemoteMic.VOICE_PART -> { ackAt = now; ui.post { if (running) onPartial(body) } }
                    RemoteMic.VOICE_TXT -> return finish { onText(body) }
                    RemoteMic.VOICE_ERR -> return finish { onFail(body.ifBlank { "Телефон не смог распознать" }) }
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) { if (!running) break }
        }
    }
}

