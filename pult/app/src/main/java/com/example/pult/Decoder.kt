package com.example.pult

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import kotlin.concurrent.thread

/** Показ H.264 на поверхности с минимальной задержкой. */
class VideoDecoder(private val surface: Surface, private val w: Int, private val h: Int) {
    companion object {
        /** Особые ключи чипа уже однажды подвесили декодер — больше их не ставим (до перезапуска Пульта). */
        @Volatile
        var vendorOff = false
    }

    private var codec: MediaCodec? = null

    /** Когда декодер последний раз выдал кадр (или запустился) — чтобы заметить, что он завис. */
    @Volatile
    private var lastOut = 0L

    @Volatile
    private var running = false
    private var gotKey = false

    @Volatile
    var fed = 0

    @Volatile
    var shown = 0

    /** Когда пришёл последний кадр — чтобы заметить, что картинка прервалась. */
    @Volatile
    var lastFeed = 0L

    @Volatile
    var error = ""

    /** Сколько мс кадр проводит в декодере (от получения до показа), сглаженно. */
    @Volatile
    var decMs = 0f

    /** Кадр пришлось выбросить — дальше картинка будет с квадратами, пока не придёт ключевой кадр. */
    @Volatile
    var onNeedKey: (() -> Unit)? = null

    private fun lost() {
        gotKey = false
        onNeedKey?.invoke()
    }

    fun start() {
        try {
            var found: MediaCodec? = null
            var last: Throwable? = null
            // слабые ТВ-декодеры иногда не принимают «низкую задержку» или приоритет — тогда без них
            for (fast in listOf(true, false)) {
                val f = MediaFormat.createVideoFormat("video/avc", w.coerceAtLeast(16), h.coerceAtLeast(16))
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, (w * h * 3 / 2).coerceAtLeast(512 * 1024))
                if (fast) {
                    if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                }
                val cc = MediaCodec.createDecoderByType("video/avc")
                if (fast && !vendorOff) lowLatencyKeys(f, cc.name.lowercase())
                try {
                    cc.configure(f, surface, null, 0)
                    cc.start()
                    found = cc
                    Dbg.log("декодер: ${cc.name} запущен ${w}x${h}" + if (fast) "" else " (без режима низкой задержки)")
                    break
                } catch (e: Throwable) {
                    last = e
                    Dbg.log("декодер: настройка не принята (fast=$fast): $e")
                    try { cc.release() } catch (x: Throwable) {}
                }
            }
            val c: MediaCodec = found ?: throw (last ?: IllegalStateException("decoder"))
            codec = c
            lastOut = System.currentTimeMillis()
            running = true
            thread(isDaemon = true) {
                val info = MediaCodec.BufferInfo()
                while (running) {
                    try {
                        val i = c.dequeueOutputBuffer(info, 10_000)
                        if (i >= 0) {
                            c.releaseOutputBuffer(i, true)
                            lastOut = System.currentTimeMillis()
                            val ms = (System.nanoTime() / 1000 - info.presentationTimeUs) / 1000f
                            if (ms in 0f..1000f) decMs = if (decMs == 0f) ms else decMs * 0.9f + ms * 0.1f
                            if (shown++ == 0) Dbg.log("декодер: показан первый кадр")
                        }
                    } catch (e: Throwable) {
                        break
                    }
                }
            }
        } catch (e: Throwable) {
            running = false
            error = L.f("Не удалось запустить декодер: {}", e)
            Dbg.log(error)
        }
    }

    /**
     * Свои ключи «низкой задержки» у разных чипов (как в Moonlight): стандартный KEY_LOW_LATENCY
     * включает не каждый декодер, без них слабые ТВ-чипы держат у себя по несколько кадров.
     * Незнакомые ключи декодер просто пропускает; если не примет — ниже есть запасная настройка.
     */
    private fun lowLatencyKeys(f: MediaFormat, name: String) {
        fun p(vararg s: String) = s.any { name.startsWith(it) }
        if (p("omx.mtk", "c2.mtk", "omx.amlogic", "c2.amlogic")) f.setInteger("vdec-lowlatency", 1)
        if (p("omx.amlogic", "c2.amlogic")) f.setInteger("vendor.low-latency.enable", 1)
        if (p("omx.qcom", "c2.qti")) {
            f.setInteger("vendor.qti-ext-dec-picture-order.enable", 1)
            f.setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
        }
        if (p("omx.exynos", "c2.exynos")) f.setInteger("vendor.rtc-ext-dec-low-latency.enable", 1)
        if (p("omx.hisi", "c2.hisi")) {
            f.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1)
            f.setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-rdy", -1)
        }
    }

    fun feed(data: ByteArray, key: Boolean) {
        val c = codec ?: return
        if (!running) return
        if (!gotKey) {
            if (!key) return
            gotKey = true
            lastOut = System.currentTimeMillis() // отсчёт зависания — с первого принятого ключевого кадра
        }
        try {
            val i = c.dequeueInputBuffer(4_000)
            if (i < 0) { lost(); return }
            val b = c.getInputBuffer(i) ?: return
            b.clear()
            if (data.size > b.capacity()) {
                c.queueInputBuffer(i, 0, 0, 0, 0)
                lost()
                return
            }
            b.put(data)
            c.queueInputBuffer(i, 0, data.size, System.nanoTime() / 1000, 0)
            lastFeed = System.currentTimeMillis()
            // кадры идут, а декодер 1,5 с ничего не показывает — завис: перезапускаем без особых ключей чипа
            if (lastFeed - lastOut > 1500) {
                Dbg.log("декодер завис (кадры идут, показа нет 1,5 с) — перезапускаю без особых ключей чипа")
                vendorOff = true
                restart()
                return
            }
            if (fed++ == 0) Dbg.log("декодер: получен первый кадр (${data.size} байт)")
        } catch (e: Throwable) {
            if (error.isEmpty()) {
                error = L.f("Ошибка декодера: {}", e)
                Dbg.log(error)
            }
        }
    }

    private fun restart() {
        stop(wait = true) // та же поверхность: новый декодер подключится, только когда старый отпустит её
        error = ""
        gotKey = false
        start()
        onNeedKey?.invoke()
    }

    /**
     * На слабых ТВ-чипах MediaCodec.stop() может висеть секундами — в главном потоке это «экран не отвечает».
     * Поэтому по умолчанию гасим декодер в фоне; wait = true — дождаться (перезапуск на той же поверхности).
     */
    fun stop(wait: Boolean = false) {
        running = false
        val c = codec ?: return
        codec = null
        val kill = Runnable {
            try { c.stop() } catch (e: Throwable) {}
            try { c.release() } catch (e: Throwable) {}
        }
        if (wait) kill.run() else Thread(kill, "decoder-stop").apply { isDaemon = true }.start()
    }
}
