package com.example.pult

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** Принимает управление: слушает порт, проверяет PIN, выполняет команды и отдаёт картинку экрана. */
class ServerService : Service() {

    companion object {
        @Volatile
        var running = false

        fun start(ctx: Context) {
            val i = Intent(ctx, ServerService::class.java)
            try {
                ctx.startService(i)
            } catch (e: Throwable) {
                Dbg.log("ServerService start: ${e}")
            }
        }

        fun stop(ctx: Context) {
            running = false
            ctx.getSharedPreferences("pult", MODE_PRIVATE).edit().putBoolean("recv_boot", false).apply()
            ctx.stopService(Intent(ctx, ServerService::class.java))
        }

        fun pin(ctx: Context): String {
            val p = ctx.getSharedPreferences("pult", MODE_PRIVATE)
            var s = p.getString("pin", "") ?: ""
            if (s.length != 6) {
                s = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
                p.edit().putString("pin", s).apply()
            }
            return s
        }

        fun deviceId(ctx: Context): String {
            val p = ctx.getSharedPreferences("pult", MODE_PRIVATE)
            var s = p.getString("id", "") ?: ""
            if (s.isEmpty()) {
                s = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
                p.edit().putString("id", s).apply()
            }
            return s
        }

        fun newPin(ctx: Context): String {
            ctx.getSharedPreferences("pult", MODE_PRIVATE).edit().putString("pin", "").putString("tokens", "[]").apply()
            return pin(ctx)
        }
    }

    private var ss: ServerSocket? = null
    private var warnedA11y = false
    private var streamer: Streamer? = null
    private var fails = 0

    /** Соединение, по которому сейчас идёт экран телефона: старое (оборвавшееся) не должно гасить новый показ. */
    @Volatile
    private var pushFrom: Link? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            running = false
            getSharedPreferences("pult", MODE_PRIVATE).edit().putBoolean("recv_boot", false).apply()
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("pult_srv2", L.t("Приём управления"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_SECRET })
        }
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "pult_srv2") else Notification.Builder(this)
        n.setContentTitle(L.t("Пульт: устройство готово к управлению")).setContentText(L.t("PIN-код показан в приложении «Пульт»"))
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_delete, L.t("Остановить"),
                android.app.PendingIntent.getService(this, 20, Intent(this, ServerService::class.java).setAction("stop"),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)).build())
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(10, n.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(10, n.build())
            }
        } catch (e: Throwable) {
            Dbg.log("startForeground не удалось: ${e} (работаем без уведомления)")
        }
        runCatching { Wire.Tv.start(this) }.onFailure { Dbg.log("USB: ${it}") }   // телефон на кабеле
        if (!running) {
            running = true
            thread(isDaemon = true) { serve() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try {
            ss?.close()
        } catch (e: Throwable) {
        }
        Session.inc?.close()
        super.onDestroy()
    }

    private fun serve() {
        try {
            Dbg.log("сервер: слушаю порт ${P.PORT}")
            val s = ServerSocket()
            s.reuseAddress = true
            s.bind(InetSocketAddress(P.PORT))
            ss = s
            while (running) {
                val c = s.accept()
                thread(isDaemon = true) { handshake(c) }
            }
        } catch (e: Throwable) {
            Dbg.log("сервер остановился: ${e}")
            running = false
        }
    }

    private fun tokens(): MutableSet<String> {
        val set = HashSet<String>()
        try {
            val a = JSONArray(getSharedPreferences("pult", MODE_PRIVATE).getString("tokens", "[]") ?: "[]")
            for (i in 0 until a.length()) set.add(a.getString(i))
        } catch (e: Throwable) {
        }
        return set
    }

    private fun saveTokens(s: Set<String>) {
        getSharedPreferences("pult", MODE_PRIVATE).edit().putString("tokens", JSONArray(s.toList()).toString()).apply()
    }

    private fun deviceName(): String = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()

    private fun handshake(sock: Socket) {
        try {
            val link = Link(sock)
            sock.soTimeout = 10_000
            val (t, b) = link.readFrame()
            if (t != P.HELLO) {
                sock.close()
                return
            }
            val o = JSONObject(String(b, Charsets.UTF_8))
            val dm = resources.displayMetrics
            if (o.optBoolean("probe")) {
                link.sendDirect(P.WELCOME, JSONObject().put("ok", true).put("probe", true).put("id", deviceId(this)).put("name", deviceName()).put("os", "android").toString().toByteArray())
                sock.close()
                return
            }
            val tok = o.optString("token", "")
            val pinIn = o.optString("pin", "")
            val set = tokens()
            val okAuth = (tok.isNotEmpty() && tok in set) || (pinIn.isNotEmpty() && pinIn == pin(this))
            if (!okAuth) {
                fails++
                if (fails > 4) Thread.sleep(3000)
                link.sendDirect(P.WELCOME, JSONObject().put("ok", false).put("why", if (pinIn.isEmpty() && tok.isEmpty()) "pin" else "badpin").toString().toByteArray())
                sock.close()
                return
            }
            fails = 0
            var newTok = tok
            if (newTok.isEmpty() || newTok !in set) {
                newTok = java.util.UUID.randomUUID().toString().replace("-", "")
                set.add(newTok)
                saveTokens(set)
            }
            Dbg.log("вход: подключился ${sock.inetAddress?.hostAddress}")
            val caps = Hw.analyze(this)
            link.sendDirect(
                P.WELCOME,
                JSONObject().put("ok", true).put("token", newTok).put("id", deviceId(this)).put("name", deviceName()).put("os", "android")
                    .put("w", dm.widthPixels).put("h", dm.heightPixels).put("caps", caps.toJson()).toString().toByteArray()
            )
            sock.soTimeout = 0
            if (o.optBoolean("side")) {
                // второе соединение по Wi‑Fi Direct — только для картинки и звука игры, основное не трогаем
                Dbg.log("игра: прямое соединение ${sock.inetAddress?.hostAddress}")
                link.onMsg = { type, p -> onMsg(link, type, p) }
                link.onClose = {
                    Dbg.log("игра: прямое соединение закрыто")
                    if (pushFrom === link) {
                        pushFrom = null
                        PultAccessibility.inst?.viewerStop("прямое соединение закрыто")
                        GameAudio.stopPlay()
                    }
                    Direct.leave(this)
                }
                link.start()
                return
            }
            Session.inc?.close()
            Session.inc = link
            Dbg.forward = { s -> Session.inc?.sendLossy(P.LOG, s.toByteArray(Charsets.UTF_8), 40) }
            link.onMsg = { type, p -> onMsg(link, type, p) }
            link.onClose = { cleanup(link) }
            link.start()
        } catch (e: Throwable) {
            try {
                sock.close()
            } catch (x: Throwable) {
            }
        }
    }

    private fun cleanup(link: Link) {
        if (Session.inc === link) Session.inc = null
        Session.capture?.stopEncode()
        streamer = null
        pushFrom = null
        PultAccessibility.inst?.viewerStop("соединение с телефоном закрыто")
        GameAudio.stopPlay()
    }

    /** Сценарий «Кино»: громкость, подсветка за ТВ и сам Kino — одной кнопкой с телефона. */
    private fun scene(link: Link, o: JSONObject) {
        val vol = o.optInt("vol", -1)
        if (vol in 0..100) runCatching {
            val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) * vol / 100, android.media.AudioManager.FLAG_SHOW_UI)
        }
        val i = Intent(Intent.ACTION_MAIN).setClassName("com.kino.app", "com.kino.app.ui.tv.TvMainActivity")
            .putExtra("ambi", o.optBoolean("light")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val ok = runCatching { ((PultAccessibility.inst as? Context) ?: this).startActivity(i) }.isSuccess
        link.send(P.NOTICE, if (ok) L.t("Сценарий «Кино» включён") else L.t("На устройстве нет Kino"))
    }

    private fun onMsg(link: Link, type: Int, p: ByteArray) {
        when (type) {
            P.OPEN -> {
                val text = String(p, Charsets.UTF_8).trim()
                val svc: android.content.Context = PultAccessibility.inst ?: this
                // в буфер обмена ТВ — чтобы вставить где угодно
                runCatching {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("pult", text))
                }
                val url = Regex("""(https?|rtsp|rtmp|smb|magnet):\S+""").find(text)?.value
                val opened = url != null && (
                    runCatching { svc.startActivity(android.content.Intent("com.kino.app.OPEN").setPackage("com.kino.app")
                        .putExtra("url", url).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess ||
                    runCatching { svc.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess)
                if (!opened) PultAccessibility.inst?.input(P.TEXT, p)
                link.send(P.NOTICE, if (opened) L.t("Открываю на устройстве") else L.t("Текст вставлен и лежит в буфере обмена устройства"))
            }
            P.SCENE -> scene(link, JSONObject(String(p, Charsets.UTF_8)))
            P.VOICE -> {
                // команду выполняет лаунчер (открыть приложение, поиск в Kino); нет лаунчера — просто печатаем
                val text = String(p, Charsets.UTF_8)
                val i = android.content.Intent("com.example.tvlauncher.VOICE").setPackage("com.example.tvlauncher")
                    .putExtra("text", text).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { (PultAccessibility.inst ?: this).startActivity(i) }.isSuccess
                if (!ok) PultAccessibility.inst?.input(P.TEXT, p)
            }
            P.MOVE, P.BTN, P.SCROLL, P.ABS, P.TEXT, P.KEY -> {
                val a = PultAccessibility.inst
                if (a == null) {
                    if (!warnedA11y) {
                        warnedA11y = true
                        link.send(P.NOTICE, L.t("На управляемом устройстве не включена служба «Пульт» в Специальных возможностях."))
                    }
                } else {
                    a.input(type, p)
                }
            }
            P.VIDEO_REQ -> {
                val o = JSONObject(String(p, Charsets.UTF_8))
                val cap = Session.capture
                if (!o.optBoolean("on")) {
                    cap?.stopEncode()
                    streamer = null
                } else if (cap == null || !cap.ready) {
                    Dbg.log("запрос экрана, но разрешение на показ экрана не выдано")
                    link.send(P.NOTICE, L.t("Устройство не разрешило показ экрана. На нём: Пульт → Принять управление → «Разрешить показ экрана»."))
                    try {
                        ((PultAccessibility.inst as? android.content.Context) ?: this).startActivity(Intent(this, ReceiveActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("grant", true))
                    } catch (e: Throwable) {
                        Dbg.log("не удалось открыть окно разрешения: ${e}")
                    }
                } else {
                    val w = (o.optInt("w", 1280) / 16 * 16).coerceAtLeast(16)
                    val h = (o.optInt("h", 720) / 16 * 16).coerceAtLeast(16)
                    Dbg.log("запрос экрана ${w}x${h} ${o.optInt("fps")}fps ${o.optInt("kbps")}kbps")
                    val st = Streamer(link, P.VIDEO, cap)
                    streamer = st
                    link.send(P.VIDEO_INFO, JSONObject().put("w", w).put("h", h).toString())
                    val okEnc = cap.startEncode(w, h, o.optInt("fps", 30), o.optInt("kbps", 4000), st::sink)
                    if (okEnc) {
                        cap.onResize = { nw, nh -> try { link.send(P.VIDEO_INFO, JSONObject().put("w", nw).put("h", nh).toString()) } catch (e: Throwable) {} }
                        cap.followRotation(resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
                    }
                    Dbg.log("кодирование экрана: " + okEnc)
                    if (!okEnc) {
                        link.send(P.NOTICE, L.t("Не удалось запустить кодирование экрана: ") + cap.lastError)
                    }
                }
            }
            P.KEYFRAME -> if (p.isNotEmpty() && p[0].toInt() == 0) Session.capture?.requestKey()
            P.PUSH_REQ -> {
                val o = JSONObject(String(p, Charsets.UTF_8))
                val a = PultAccessibility.inst
                if (o.optBoolean("on")) {
                    if (a == null) link.send(P.NOTICE, L.t("Чтобы показать экран телефона, на этом устройстве нужна включённая служба «Пульт»."))
                    else {
                        pushFrom = link
                        Lat.on = o.optBoolean("stats")
                        Lat.link = link
                        a.viewerStart(o.optInt("w", 1280), o.optInt("h", 720))
                    }
                } else if (pushFrom === link || pushFrom == null) {
                    pushFrom = null
                    a?.viewerStop("телефон выключил показ")
                    GameAudio.stopPlay()
                }
            }
            P.AUDIO -> if (pushFrom === link) GameAudio.play(p)
            P.P2P -> {
                val o = JSONObject(String(p, Charsets.UTF_8))
                if (!Direct.allowed(this)) link.send(P.NOTICE, L.t("Wi‑Fi Direct не разрешён на этом устройстве (Пульт → Принять управление). Игра пойдёт через роутер."))
                Direct.join(this, o.optString("ssid"), o.optString("pass")) { ip -> link.send(P.P2P, JSONObject().put("ip", ip ?: "").toString()) }
            }
            P.PUSH -> {
                if (p.size > 1 && pushFrom === link) PultAccessibility.inst?.viewerFeed(p.copyOfRange(1, p.size), p[0].toInt() == 1)
            }
            P.PING -> link.send(P.PONG, p)
            P.PONG -> if (link === Lat.link) Lat.pong(p)
            P.STAT -> if (link === pushFrom) try {
                val o = JSONObject(String(p, Charsets.UTF_8))
                Lat.enc = o.optDouble("enc", 0.0).toFloat()
                Lat.kbps = o.optInt("kbps", 0)
            } catch (e: Throwable) {}
            P.BYE -> link.close()
        }
    }
}
