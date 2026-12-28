package com.kino.app.player

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * Скачанный поток .ts → настоящий .mp4: те же кадры и звук в другой обёртке, без перекодирования и потери качества.
 * Любое сомнение (незнакомый звук, сбитое время, не хватает дорожки) — исключение: у зрителя остаётся исходный .ts.
 */
object TsToMp4 {
    /** Раньше Android 7.1 MediaMuxer путает порядок кадров (B-кадры); файл больше 4 ГБ он может не дописать. */
    fun fits(size: Long) = Build.VERSION.SDK_INT >= 25 && size in 1..3_900_000_000L

    /** @param durMs длительность по плейлисту; [step] — готово, %; может бросить исключение, чтобы остановить. */
    fun convert(src: FileDescriptor, head: ByteArray, mx: MediaMuxer, durMs: Long, step: (Int) -> Unit) {
        val ex = MediaExtractor()
        var started = false
        try {
            ex.setDataSource(src)
            val n = ex.trackCount
            val fmt = (0 until n).map { ex.getTrackFormat(it) }
            val mimes = fmt.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
            val inTs = streams(head)
            require(n == inTs) { "дорожек в потоке $inTs, Android видит $n: $mimes" }
            require(mimes.all { it == AVC || it == HEVC || it == AAC }) { "в MP4 не положить: $mimes" }
            require(mimes.count { it != AAC } == 1 && mimes.contains(AAC)) { "нужны видео и звук: $mimes" }
            require(n == 2 || Build.VERSION.SDK_INT >= 26) { "несколько звуковых дорожек" }
            val to = fmt.map { f ->
                if (f.containsKey(MediaFormat.KEY_IS_ADTS)) f.setInteger(MediaFormat.KEY_IS_ADTS, 0)   // заголовки ADTS снимаем сами
                mx.addTrack(f)
            }
            // один читатель на все дорожки: с отдельными Android копил бы в памяти весь звук, пока читается видео
            (0 until n).forEach { ex.selectTrack(it) }
            mx.start(); started = true
            val buf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val last = LongArray(n) { -1 }; val top = LongArray(n)
            var syncs = 0; var told = 0L
            while (true) {
                val k = ex.sampleTrackIndex; if (k < 0) break
                buf.clear()
                val size = ex.readSampleData(buf, 0); if (size < 0) break
                val t = ex.sampleTime
                if (last[k] >= 0) require(t - last[k] in -1_500_000L..10_000_000L) { "время в потоке скачет: ${last[k]} → $t" }
                last[k] = t; top[k] = maxOf(top[k], t)
                if (mimes[k] == AAC) audio(mx, to[k], buf, size, t, info)
                else {
                    val key = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    if (key) syncs++
                    info.set(0, size, t, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mx.writeSampleData(to[k], buf, info)
                }
                val now = System.currentTimeMillis()
                if (now - told > 500) { told = now; step((t / 10 / durMs).toInt().coerceIn(0, 99)) }
                if (!ex.advance()) break
            }
            // всё ли дошло: каждая дорожка — до конца, и есть куда перематывать
            top.forEachIndexed { i, t -> require(t / 1000 >= durMs * 97 / 100 - 3000) { "${mimes[i]}: ${t / 1000} из $durMs мс" } }
            require(syncs > 0 && durMs / syncs < 60_000) { "опорных кадров $syncs на $durMs мс" }
            mx.stop(); started = false
        } finally {
            if (started) runCatching { mx.stop() }
            ex.release()
        }
    }

    /** Звук из .ts приходит с заголовками ADTS, иногда по несколько кадров сразу; в .mp4 — по одному и без заголовков. */
    private fun audio(mx: MediaMuxer, to: Int, b: ByteBuffer, size: Int, t: Long, info: MediaCodec.BufferInfo) {
        fun u(i: Int) = b.get(i).toInt() and 0xFF
        fun adts(p: Int) = p + 7 <= size && u(p) == 0xFF && u(p + 1) and 0xF6 == 0xF0
        var p = 0; var i = 0
        if (!adts(0)) { info.set(0, size, t, MediaCodec.BUFFER_FLAG_KEY_FRAME); mx.writeSampleData(to, b, info); return }
        while (p < size) {
            require(adts(p)) { "звук: не заголовок ADTS" }
            val len = (u(p + 3) and 3 shl 11) or (u(p + 4) shl 3) or (u(p + 5) shr 5)
            val h = if (u(p + 1) and 1 == 1) 7 else 9
            val rate = RATES.getOrNull(u(p + 2) shr 2 and 15) ?: error("звук: частота")
            require(len > h && p + len <= size && u(p + 6) and 3 == 0) { "звук: кадр $len" }
            info.set(p + h, len - h, t + i * 1_024_000_000L / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            mx.writeSampleData(to, b, info)
            p += len; i++
        }
    }

    /** Сколько дорожек объявлено в самом потоке (таблица PMT): Android молча пропускает незнакомые, и звук бы пропал. */
    fun streams(d: ByteArray): Int {
        fun u(i: Int) = d[i].toInt() and 0xFF
        var pmt = -1; var p = 0
        while (p + 188 <= d.size) {
            if (u(p) != 0x47) { p++; continue }
            val pid = (u(p + 1) and 0x1F shl 8) or u(p + 2)
            val start = u(p + 1) and 0x40 != 0
            if (start && (pid == 0 || pid == pmt)) {
                var s = p + 4
                if (u(p + 3) and 0x20 != 0) s += 1 + u(s)
                if (s < p + 188) s += 1 + u(s)   // указатель на начало таблицы
                if (s + 12 < p + 188) {
                    val end = s + 3 + ((u(s + 1) and 0x0F shl 8) or u(s + 2)) - 4
                    if (pid == 0 && u(s) == 0) {
                        var q = s + 8
                        while (q + 4 <= minOf(end, p + 188)) { if (u(q) or u(q + 1) != 0) { pmt = (u(q + 2) and 0x1F shl 8) or u(q + 3); break }; q += 4 }
                    } else if (pid == pmt && u(s) == 2) {
                        require(end <= p + 188) { "таблица дорожек длиннее пакета" }
                        var q = s + 12 + ((u(s + 10) and 0x0F shl 8) or u(s + 11)); var n = 0
                        while (q + 5 <= end) {
                            if (u(q) != 0x15 && u(q) != 0x86) n++   // метки ID3 и рекламы — не дорожки
                            q += 5 + ((u(q + 3) and 0x0F shl 8) or u(q + 4))
                        }
                        return n
                    }
                }
            }
            p += 188
        }
        return -1
    }

    fun head(fd: FileDescriptor): ByteArray {
        val b = ByteArray(1024 * 1024); var n = 0
        val i = FileInputStream(fd)   // не закрываем: файл ещё нужен
        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) break; n += r }
        return b.copyOf(n)
    }

    private const val AVC = "video/avc"
    private const val HEVC = "video/hevc"
    private const val AAC = "audio/mp4a-latm"
    private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
}
