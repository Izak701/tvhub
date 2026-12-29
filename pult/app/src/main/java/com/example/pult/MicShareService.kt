package com.example.pult

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Раздача микрофона этого устройства по Wi‑Fi (телефон рядом с колонкой → проектор/ТВ).
 * Работает в фоне и при выключенном экране; остановить — из шторки или в настройках.
 */
class MicShareService : Service() {

    private var sender: MicSender? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        createChannel()
        val n = notif(0)
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(ID, n)
        if (sender == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pult:mic").apply { setReferenceCounted(false); acquire() }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pult:mic").apply { setReferenceCounted(false); acquire() }
            sender = MicSender(this, onStatus = { count, err ->
                listeners = count; error = err
                Tiles.refresh(this@MicShareService)
                runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notif(count, err)) }
            }, onLocal = { buf, cnt, rate -> local?.invoke(buf, cnt, rate) },
                allow = { pkg -> MicAccess.isAllowed(this, pkg) },
                onVoice = { id, _, _, from -> main.post { voice(id, from) } },
                onVoiceEnd = { id -> main.post { if (id == voiceId) stopVoice() } },
                onFind = { main.post { FindPhone.ring(this) } }).apply {
                micType = 0
                start()
            }
            running = true
            instance = this
            Tiles.refresh(this)
        }
        return START_STICKY
    }

    // ---------------- голосовой поиск для ТВ: распознаём здесь, на телефоне, и отправляем текст ----------------
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var voiceId: String? = null
    private var voiceTo: java.net.InetSocketAddress? = null
    private var recognizer: android.speech.SpeechRecognizer? = null
    private var pipeRead: android.os.ParcelFileDescriptor? = null
    private var pipeQueue: java.util.concurrent.ArrayBlockingQueue<ByteArray>? = null
    private var pipeThread: Thread? = null
    private var voiceHeard = ""
    // время вышло: что успели услышать — отправляем, иначе «не расслышал»
    private val voiceTimeout = Runnable { voiceDone() }
    // фраза не менялась 1,5 с — договорили (распознавание с нашим звуком само не всегда завершается)
    private val voiceSettle = Runnable { voiceDone() }

    private fun voiceDone() {
        if (voiceId == null) return
        if (voiceHeard.isNotBlank()) { voiceSend(RemoteMic.VOICE_TXT, voiceHeard); stopVoice() }
        else voiceErr("Не расслышал — попробуйте ещё раз")
    }

    private fun voiceSend(tag: String, text: String) {
        val id = voiceId ?: return; val to = voiceTo ?: return
        sender?.reply(to, "$tag|$id|${text.replace('\n', ' ')}")
    }

    private fun voiceErr(msg: String) { voiceSend(RemoteMic.VOICE_ERR, msg); stopVoice() }

    private fun voice(id: String, from: java.net.InetSocketAddress) {
        if (id == voiceId) { sender?.reply(from, "${RemoteMic.VOICE_ACK}|$id|${RemoteMic.deviceName()}"); return }  // повтор запроса
        stopVoice()
        voiceId = id; voiceTo = from; voiceHeard = ""
        val s = sender ?: return
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) { voiceErr("На телефоне нет распознавания речи (Google)"); return }
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        // Android 13+: отдаём распознаванию звук из уже открытого микрофона (второй раз микрофон в фоне не откроется)
        if (Build.VERSION.SDK_INT >= 33) {
            val rate = s.sampleRate
            val step = if (rate % 16000 == 0) rate / 16000 else 1
            val outRate = rate / step
            val pipe = android.os.ParcelFileDescriptor.createPipe()
            pipeRead = pipe[0]
            val q = java.util.concurrent.ArrayBlockingQueue<ByteArray>(200)
            pipeQueue = q
            pipeThread = Thread({
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    try { while (true) { val b = q.take(); if (b.isEmpty()) break; out.write(b) } } catch (_: Throwable) {}
                }
            }, "voice-pipe").apply { start() }
            s.tap = { pcm, n, _ ->
                val m = n / step
                val b = ByteArray(m * 2)
                for (k in 0 until m) {   // среднее по step сэмплам — простой фильтр перед понижением частоты
                    var acc = 0; for (j in 0 until step) acc += pcm[k * step + j]
                    val v = acc / step; b[2 * k] = v.toByte(); b[2 * k + 1] = (v shr 8).toByte()
                }
                q.offer(b)
            }
            i.putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, outRate)
        }
        val sr = runCatching { android.speech.SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull()
            ?: run { voiceErr("Распознавание речи на телефоне недоступно"); return }
        recognizer = sr
        sr.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(p: android.os.Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, b: android.os.Bundle?) {}
            override fun onPartialResults(b: android.os.Bundle?) {
                b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }
                    ?.let { voiceHeard = it; voiceSend(RemoteMic.VOICE_PART, it)
                        main.removeCallbacks(voiceSettle); main.postDelayed(voiceSettle, 1500) }
            }
            override fun onResults(b: android.os.Bundle?) {
                val t = b?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                    ?.ifBlank { null } ?: voiceHeard.ifBlank { null }
                if (t.isNullOrBlank()) voiceErr("Не расслышал — попробуйте ещё раз")
                else { voiceSend(RemoteMic.VOICE_TXT, t); stopVoice() }
            }
            override fun onError(code: Int) {
                if (voiceHeard.isNotBlank()) { voiceDone(); return }
                voiceErr(when (code) {
                    android.speech.SpeechRecognizer.ERROR_NO_MATCH, android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не расслышал — попробуйте ещё раз"
                    android.speech.SpeechRecognizer.ERROR_NETWORK, android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Нет интернета на телефоне"
                    android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Разрешите Пульту микрофон"
                    else -> "Телефон не смог распознать (код $code)"
                })
            }
        })
        runCatching { sr.startListening(i) }.onFailure { voiceErr("Распознавание не запустилось: ${it.message}"); return }
        sender?.reply(from, "${RemoteMic.VOICE_ACK}|$id|${RemoteMic.deviceName()}")
        main.postDelayed(voiceTimeout, 15_000)
        // короткий отклик на телефоне: «слушаю»
        runCatching {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(android.os.VibrationEffect.createOneShot(40, 120)) else @Suppress("DEPRECATION") v.vibrate(40)
        }
    }

    private fun stopVoice() {
        main.removeCallbacks(voiceTimeout); main.removeCallbacks(voiceSettle); voiceHeard = ""
        sender?.tap = null
        pipeQueue?.offer(ByteArray(0)); pipeQueue = null; pipeThread = null
        recognizer?.let { r -> runCatching { r.cancel() }; runCatching { r.destroy() } }; recognizer = null
        runCatching { pipeRead?.close() }; pipeRead = null
        voiceId = null; voiceTo = null
    }

    override fun onDestroy() {
        stopVoice()
        running = false; listeners = 0; instance = null
        sender?.stop(); sender = null
        Tiles.refresh(this)
        runCatching { wake?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, L.t("Микрофон по Wi‑Fi"), NotificationManager.IMPORTANCE_LOW))
    }

    @Suppress("DEPRECATION")
    private fun notif(count: Int, err: String? = null): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, MicShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 2, Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(L.t("Микрофон раздаётся по Wi‑Fi"))
            .setContentText(err ?: if (count == 0) L.t("Ждём проектор или ТВ…") else L.f("Слушают устройств: {}", count))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(0, L.t("Остановить"), stop).build())
            .build()
    }

    companion object {
        const val CHANNEL = "mic_share"
        const val ID = 31
        const val ACTION_STOP = "com.example.pult.MIC_STOP"
        @Volatile var running = false; private set
        @Volatile var listeners = 0; private set
        @Volatile var error: String? = null; private set
        /** приёмник звука внутри приложения (эффект на самом телефоне без второго открытия микрофона) */
        @Volatile var local: ((FloatArray, Int, Int) -> Unit)? = null
        @Volatile private var instance: MicShareService? = null

        /** Кто сейчас просит звук (для списка в настройках). */
        fun clients(): List<RemoteMic.Client> = instance?.sender?.seen?.values?.toList().orEmpty()

        fun start(ctx: Context) {
            val i = Intent(ctx, MicShareService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, MicShareService::class.java))
    }
}
