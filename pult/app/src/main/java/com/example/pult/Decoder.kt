package com.example.pult

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import kotlin.concurrent.thread

/** Показ H.264 на поверхности с минимальной задержкой. */
class VideoDecoder(private val surface: Surface, private val w: Int, private val h: Int) {
    private var codec: MediaCodec? = null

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
            running = true
            thread(isDaemon = true) {
                val info = MediaCodec.BufferInfo()
                while (running) {
                    try {
                        val i = c.dequeueOutputBuffer(info, 10_000)
                        if (i >= 0) {
                            c.releaseOutputBuffer(i, true)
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

    fun feed(data: ByteArray, key: Boolean) {
        val c = codec ?: return
        if (!running) return
        if (!gotKey) {
            if (!key) return
            gotKey = true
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
            if (fed++ == 0) Dbg.log("декодер: получен первый кадр (${data.size} байт)")
        } catch (e: Throwable) {
            if (error.isEmpty()) {
                error = L.f("Ошибка декодера: {}", e)
                Dbg.log(error)
            }
        }
    }

    fun stop() {
        running = false
        try {
            codec?.stop()
        } catch (e: Throwable) {
        }
        try {
            codec?.release()
        } catch (e: Throwable) {
        }
        codec = null
    }
}
