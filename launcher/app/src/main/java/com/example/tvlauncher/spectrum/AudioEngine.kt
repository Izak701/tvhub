package com.example.tvlauncher.spectrum

import com.example.tvlauncher.MicReceiver
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Process

/**
 * Источник звука:
 *  - микрофон (AudioRecord, по умолчанию «без обработки» — без автоусиления и шумодава телефона);
 *  - звук устройства (системный Visualizer сессии 0 — то, что играет на телефоне/приставке).
 */
class AudioEngine(private val ctx: Context, private val cfg: Cfg, private val onError: (String) -> Unit) {

    @Volatile var analyzer: Analyzer? = null; private set
    @Volatile private var running = false
    private var thread: Thread? = null
    private var visualizer: Visualizer? = null
    private var receiver: MicReceiver? = null
    var description = ""; private set

    fun start() {
        stop()
        running = true
        when (cfg.source) {
            1 -> startDevice()
            2 -> startRemote()
            else -> if (MicShareService.running) startShared() else startMic()
        }
    }

    fun stop() {
        running = false
        thread?.let { runCatching { it.join(500) } }
        thread = null
        visualizer?.let { runCatching { it.enabled = false; it.release() } }
        visualizer = null
        receiver?.stop(); receiver = null
        MicShareService.local = null
        analyzer = null
        description = ""
    }

    // ---------------- микрофон ----------------

    private fun micSource(): Int {
        val unprocessedOk = Build.VERSION.SDK_INT >= 24 &&
            (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        return when (cfg.micType) {
            1 -> MediaRecorder.AudioSource.MIC
            2 -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            else -> if (unprocessedOk) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        }
    }

    private fun openRecord(): AudioRecord? {
        val src = micSource()
        for (rate in intArrayOf(48000, 44100, 22050, 16000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = runCatching {
                AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, 8192))
            }.getOrNull() ?: continue
            if (r.state == AudioRecord.STATE_INITIALIZED) return r
            r.release()
        }
        return null
    }

    private fun startMic() {
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val rec = openRecord()
            if (rec == null) { onError("Микрофон недоступен. Проверьте разрешение или выберите «Звук устройства»."); return@Thread }
            val rate = rec.sampleRate
            val an = Analyzer(rate, Analyzer.fftFor(cfg.detail), cfg)
            if (!running) { rec.release(); return@Thread }
            analyzer = an
            description = "Микрофон · ${rate / 1000.0} кГц · " + when (micSource()) {
                MediaRecorder.AudioSource.UNPROCESSED -> "без обработки"
                MediaRecorder.AudioSource.VOICE_RECOGNITION -> "распознавание речи"
                else -> "обычный"
            }
            val chunk = 256
            val s = ShortArray(chunk)
            val f = FloatArray(chunk)
            try {
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    onError("Микрофон занят другим приложением"); return@Thread
                }
                while (running) {
                    val n = rec.read(s, 0, chunk)
                    if (n < 0) { onError("Ошибка микрофона ($n)"); break }
                    for (i in 0 until n) f[i] = s[i] / 32768f
                    an.push(f, n)
                }
            } catch (e: Exception) {
                onError("Микрофон: ${e.message}")
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
        }, "spectrum-audio").also { it.start() }
    }

    // ---------------- микрофон телефона по Wi‑Fi ----------------

    private fun startRemote() {
        var an: Analyzer? = null
        description = "Wi‑Fi: ищу телефон…"
        val r = MicReceiver(ctx, manualHost = cfg.remoteHost, onAudio = { buf, n, rate ->
            if (running) {
                var a = an
                if (a == null || a.sampleRate != rate) {
                    a = Analyzer(rate, Analyzer.fftFor(cfg.detail), cfg); an = a; analyzer = a
                }
                a.push(buf, n)
            }
        }, onStatus = { st ->
            description = "Wi‑Fi · $st"
            status?.invoke(st)
        })
        receiver = r
        r.start()
    }

    /** Этот же телефон раздаёт микрофон — берём звук из службы, второй раз микрофон не открываем. */
    private fun startShared() {
        var an: Analyzer? = null
        description = "Микрофон (раздаётся по Wi‑Fi)"
        MicShareService.local = { buf, n, rate ->
            if (running) {
                var a = an
                if (a == null || a.sampleRate != rate) { a = Analyzer(rate, Analyzer.fftFor(cfg.detail), cfg); an = a; analyzer = a }
                a.push(buf, n)
            }
        }
    }

    /** Сообщения о подключении (показываются на экране). */
    var status: ((String) -> Unit)? = null

    // ---------------- звук устройства ----------------

    private fun startDevice() {
        try {
            val v = Visualizer(0)
            val range = Visualizer.getCaptureSizeRange()
            val size = range[1].coerceAtMost(1024)
            v.captureSize = size
            val rate = (v.samplingRate / 1000).coerceAtLeast(8000)
            val an = Analyzer(rate, Integer.highestOneBit(size), cfg)
            an.hop = Integer.highestOneBit(size) // каждый новый кусок — сразу в анализ
            analyzer = an
            val f = FloatArray(size)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vis: Visualizer?, wave: ByteArray?, samplingRate: Int) {
                    if (wave == null || !running) return
                    val n = minOf(wave.size, f.size)
                    for (i in 0 until n) f[i] = ((wave[i].toInt() and 0xFF) - 128) / 128f
                    an.push(f, n)
                }
                override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {}
            }, Visualizer.getMaxCaptureRate(), true, false)
            v.enabled = true
            visualizer = v
            description = "Звук устройства · ${rate / 1000.0} кГц"
        } catch (e: Throwable) {
            onError("Звук устройства недоступен на этом устройстве (${e.message}). Выберите «Микрофон».")
        }
    }
}
