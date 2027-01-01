package com.kino.app.data

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.kino.app.R
import com.kino.app.ui.PlayerActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Синхронизация Kino между устройствами в одной Wi‑Fi сети (без серверов и аккаунтов).
 *  • прогресс, история и «Продолжить просмотр» сливаются по времени изменения;
 *  • «Продолжить на другом устройстве» — передать текущее видео с позицией.
 * Поиск: UDP 47820 ("KINOSYNC1?|id" → "KINOSYNC1!|id|имя|порт"). Обмен: TCP 47821, одна строка JSON туда и обратно.
 */
object Sync {
    const val UDP_PORT = 47820
    const val TCP_PORT = 47821
    private const val ASK = "KINOSYNC1?"
    private const val ANS = "KINOSYNC1!"

    data class Device(val id: String, val name: String, val host: String, val port: Int)

    private lateinit var app: Application
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var udp: DatagramSocket? = null
    private var tcp: ServerSocket? = null
    private var mlock: WifiManager.MulticastLock? = null
    private var started = 0
    @Volatile private var lastAuto = 0L
    /** Вызывается после слияния, чтобы обновить экран. */
    @Volatile var onChanged: (() -> Unit)? = null

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("sync_on", true)

    val id: String by lazy {
        prefs().getString("sync_id", null) ?: UUID.randomUUID().toString().take(12).also { prefs().edit().putString("sync_id", it).apply() }
    }

    fun name(): String = prefs().getString("sync_name", null)?.takeIf { it.isNotBlank() } ?: (Build.MODEL ?: "Устройство")

    fun init(a: Application) {
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(x: Activity) { started++ }
            override fun onActivityStopped(x: Activity) {
                started = (started - 1).coerceAtLeast(0)
                // ушли из приложения — сразу отправить изменения (в облако — работает и из другой страны)
                if (started == 0) { lastAuto = 0; autoSync() }
            }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityResumed(x: Activity) { top = java.lang.ref.WeakReference(x) }
            override fun onActivityPaused(x: Activity) { if (top?.get() === x) top = null }
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
        if (enabled(a)) start()
        // пока приложение открыто — сверяться с облаком каждые 5 минут (ТВ подхватит изменения с телефона издалека)
        main.postDelayed(object : Runnable {
            override fun run() {
                if (started > 0) { lastAuto = 0; autoSync() }
                main.postDelayed(this, 5 * 60_000L)
            }
        }, 5 * 60_000L)
    }

    fun setEnabled(on: Boolean) {
        prefs().edit().putBoolean("sync_on", on).apply()
        if (on) start() else stop()
    }

    // ---------------- сервер ----------------

    @Synchronized fun start() {
        if (running) return
        running = true
        runCatching {
            mlock = (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("kino-sync").apply { setReferenceCounted(false); acquire() }
        }
        Thread({ udpLoop() }, "kino-sync-udp").apply { isDaemon = true }.start()
        Thread({ tcpLoop() }, "kino-sync-tcp").apply { isDaemon = true }.start()
    }

    @Synchronized fun stop() {
        running = false
        runCatching { udp?.close() }
        runCatching { tcp?.close() }
        runCatching { mlock?.release() }
        udp = null; tcp = null
    }

    private fun udpLoop() {
        try {
            val s = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(UDP_PORT)) }
            udp = s
            val buf = ByteArray(512)
            while (running) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val msg = String(p.data, 0, p.length, Charsets.UTF_8).split('|')
                if (msg.size >= 2 && msg[0] == ASK && msg[1] != id) {
                    val ans = "$ANS|$id|${name().replace('|', ' ')}|$TCP_PORT".toByteArray(Charsets.UTF_8)
                    runCatching { s.send(DatagramPacket(ans, ans.size, p.address, p.port)) }
                }
            }
        } catch (e: Throwable) {
        } finally {
            runCatching { udp?.close() }
        }
    }

    private fun tcpLoop() {
        try {
            val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(TCP_PORT)) }
            tcp = ss
            while (running) {
                val c = ss.accept()
                // обрыв связи с телефоном (Wi‑Fi, сон) не должен ронять Kino
                Thread { runCatching { serve(c) } }.apply { isDaemon = true }.start()
            }
        } catch (e: Throwable) {
        } finally {
            runCatching { tcp?.close() }
        }
    }

    private fun serve(c: Socket) {
        c.use { s ->
            s.soTimeout = 15000
            val raw = JSONObject(BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8)).readLine() ?: return)
            val w = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            fun reply(o: JSONObject, sealed: Boolean) {
                w.write((if (sealed) JSONObject().put("enc", Vault.seal(app, o.toString())) else o).toString() + "\n"); w.flush()
            }
            // без шифрования принимаем только сопряжение по PIN
            if (!raw.has("enc")) {
                if (raw.optString("op") == "pair") reply(onMain { acceptPair(raw) }, false)
                else if (raw.optString("op") == "pairreq") reply(onMain {
                    // телефон выбрал это устройство — сами показываем PIN на экране
                    val a = top?.get()
                    if (a == null || a.isFinishing) JSONObject().put("err", "closed")
                    else { com.kino.app.ui.PairUi.showPin(a); JSONObject().put("ok", true) }
                }, false)
                else reply(JSONObject().put("err", if (Vault.has(app)) "key" else "pair"), false)
                return
            }
            val txt = Vault.open(app, raw.optString("enc"))
            if (txt == null) { reply(JSONObject().put("err", "key"), false); return } // чужой ключ — молча отказываем
            val req = JSONObject(txt)
            req.optJSONObject("state")?.let { onMain { merge(it) } }
            when (req.optString("op")) {
                "sync" -> reply(JSONObject().put("state", onMain { state() }), true)
                "play" -> {
                    reply(JSONObject().put("ok", true), true)
                    val play = req.optJSONObject("play")
                    if (play != null) main.post { receivePlay(play, req.optString("from")) }
                }
                "report" -> {
                    val ok = onMain {
                        val a = top?.get()?.takeIf { !it.isFinishing }
                        if (a != null) com.kino.app.Trail.received(a, req.optString("from"), req.optString("text"))
                        a != null
                    }
                    reply(JSONObject().put("ok", ok), true)
                }
                "together" -> {
                    reply(JSONObject().put("ok", true), true)
                    val play = req.optJSONObject("play")
                    if (play != null) main.post { receiveInvite(play, req.optString("from")) }
                }
                "full" -> {
                    val b = req.optJSONObject("bundle")
                    if (b != null) onMain { applyFull(b) }
                    reply(JSONObject().put("ok", b != null), true)
                    main.post { onChanged?.invoke() }
                }
                else -> reply(JSONObject(), true)
            }
        }
    }

    // ---------------- поиск ----------------

    /** Найти другие Kino в сети. Блокирует ~timeout мс, вызывать не из главного потока. */
    fun discover(timeout: Int = 1300): List<Device> {
        val found = LinkedHashMap<String, Device>()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 250
                val ask = "$ASK|$id".toByteArray(Charsets.UTF_8)
                val end = System.currentTimeMillis() + timeout
                var nextSend = 0L
                while (System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() >= nextSend) {
                        for (a in broadcasts()) runCatching { s.send(DatagramPacket(ask, ask.size, a, UDP_PORT)) }
                        nextSend = System.currentTimeMillis() + 450
                    }
                    try {
                        val buf = ByteArray(512)
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val m = String(p.data, 0, p.length, Charsets.UTF_8).split('|')
                        if (m.size >= 4 && m[0] == ANS && m[1] != id)
                            found[m[1]] = Device(m[1], m[2], p.address.hostAddress ?: continue, m[3].toIntOrNull() ?: TCP_PORT)
                    } catch (e: java.net.SocketTimeoutException) {
                    }
                }
            }
        }
        return found.values.toList()
    }

    private fun broadcasts(): List<InetAddress> {
        val res = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        runCatching {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { if (it !in res) res += it }
            }
        }
        return res
    }

    // ---------------- обмен ----------------

    private fun call(d: Device, req: JSONObject, onSend: ((Float) -> Unit)? = null): JSONObject {
        Socket().use { s ->
            s.connect(InetSocketAddress(d.host, d.port), 2500)
            s.soTimeout = 15000
            val w = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            val plain = req.optString("op") == "pair" || req.optString("op") == "pairreq"
            val payload = (if (plain) req else JSONObject().put("enc", Vault.seal(app, req.toString()))).toString() + "\n"
            if (onSend == null) w.write(payload) else {
                // частями — чтобы показывать, сколько уже ушло
                var i = 0
                while (i < payload.length) { val e = minOf(payload.length, i + 16384); w.write(payload, i, e - i); w.flush(); i = e; onSend(i.toFloat() / payload.length) }
            }
            w.flush()
            val line = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8)).readLine() ?: "{}"
            val r = JSONObject(line)
            if (r.has("enc")) return JSONObject(Vault.open(app, r.getString("enc")) ?: error("Другой ключ шифрования"))
            when (r.optString("err")) {
                "key" -> error("«${d.name}» сопряжено с другим главным устройством")
                "pair" -> error("«${d.name}» ещё не сопряжено — «Добавить устройство»")
            }
            return r
        }
    }

    /** Синхронизировать со всеми найденными. Вызывать не из главного потока. @return имена устройств */
    /**
     * «Синхронизировать сейчас» со шкалой: облако, поиск устройств, обмен с каждым (история; с главного — ещё каталог и настройки).
     * [report] — проценты 0…100 и что сейчас идёт (из фонового потока). @return устройства, с которыми получилось, и первая ошибка.
     */
    fun syncNow(report: (Int, String) -> Unit): Pair<List<String>, String?> {
        var err: String? = null
        if (Cloud.signedIn()) {
            report(3, "Облако GitHub…")
            runCatching { Cloud.sync() }.onFailure { err = Cloud.lastError().ifBlank { it.message.orEmpty() } }
        }
        val done = mutableListOf<String>()
        if (!Vault.has(app) || !enabled(app)) { report(100, "Готово"); return done to err }
        report(15, "Поиск устройств по Wi‑Fi…")
        val list = runCatching { discover() }.getOrDefault(emptyList())
        if (list.isEmpty()) { report(100, "По Wi‑Fi устройств не найдено"); return done to err }
        val amMain = isMain()
        val per = 80f / list.size
        list.forEachIndexed { i, d ->
            val base = 20f + per * i
            val histShare = if (amMain) 0.45f else 0.95f
            runCatching {
                report(base.toInt(), "${d.name}: история и прогресс…")
                val st = onMain { state() }
                val r = call(d, JSONObject().put("op", "sync").put("from", name()).put("state", st)) { f ->
                    report((base + per * histShare * f).toInt(), "${d.name}: история и прогресс…") }
                r.optJSONObject("state")?.let { o -> onMain { merge(o) } }
                if (amMain) {
                    report((base + per * 0.5f).toInt(), "${d.name}: каталог и настройки…")
                    val bundle = onMain { fullBundle() }
                    val r2 = call(d, JSONObject().put("op", "full").put("from", name()).put("bundle", bundle)) { f ->
                        report((base + per * (0.5f + 0.45f * f)).toInt(), "${d.name}: каталог и настройки…") }
                    if (!r2.optBoolean("ok")) error("не принял каталог")
                }
                done += d.name
            }.onFailure { e -> if (err == null) err = "${d.name}: ${e.message}" }
            report((base + per).toInt(), d.name + if (d.name in done) ": готово" else ": ошибка")
        }
        if (done.isNotEmpty()) main.post { onChanged?.invoke() }
        report(100, "Готово")
        return done to err
    }

    fun syncAll(): List<String> {
        val done = mutableListOf<String>()
        if (!Vault.has(app)) return done // без сопряжения по сети ничего не передаём
        for (d in discover()) runCatching {
            val st = onMain { state() }
            val r = call(d, JSONObject().put("op", "sync").put("from", name()).put("state", st))
            r.optJSONObject("state")?.let { o -> onMain { merge(o) } }
            done += d.name
        }
        if (done.isNotEmpty()) main.post { onChanged?.invoke() }
        return done
    }

    // ---------------- главное устройство: перенос всего ----------------

    fun isMain(): Boolean = prefs().getBoolean("sync_main", false)
    fun setMain(on: Boolean) = prefs().edit().putBoolean("sync_main", on).apply()

    /** Группы настроек, которые переносятся целиком (аккаунты, облако, поиск по сайтам). */
    private val FULL_GROUPS = listOf("tmdb_account", "trakt", "trakt_done", "site_search", "covers")
    /** Ключи общих настроек, которые переносятся (не трогаем имя устройства, его id и роль). */
    private val SETTINGS_KEYS = listOf("tmdb_key", "tmdb_api", "tmdb_img", "tmdb_lang", "tmdb_auto", "home_rows", "home_order", "yt_player", "yt_subs", "yt_later", "sponsorblock", "yt_history", "yt_autoplay", "focus_color",
        "block", "webDesktop", "webMode", "autoPlayer", "webAutoHide", "sync_on", "quality", "qualityMode", "ab_level", "ab_lists_on",
        "adListsCustom")

    private fun exportPrefs(name: String, only: List<String>? = null): JSONObject {
        val o = JSONObject()
        app.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
            if (only != null && k !in only) return@forEach
            val e = when (v) {
                is String -> JSONObject().put("t", "s").put("v", v)
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                else -> null
            }
            if (e != null) o.put(k, e)
        }
        return o
    }

    private fun importPrefs(name: String, o: JSONObject, replace: Boolean) {
        val ed = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        if (replace) ed.clear()
        o.keys().forEach { k ->
            val e = o.optJSONObject(k) ?: return@forEach
            when (e.optString("t")) {
                "s" -> ed.putString(k, e.optString("v"))
                "b" -> ed.putBoolean(k, e.optBoolean("v"))
                "i" -> ed.putInt(k, e.optInt("v"))
                "l" -> ed.putLong(k, e.optLong("v"))
                "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                "ss" -> ed.putStringSet(k, e.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet())
            }
        }
        ed.apply()
    }

    internal fun fullBundle(): JSONObject {
        val prefsOut = JSONObject()
        FULL_GROUPS.forEach { prefsOut.put(it, exportPrefs(it)) }
        prefsOut.put("settings", exportPrefs("settings", SETTINGS_KEYS))
        val catalog = JSONArray().apply { Repo.titles.forEach { put(it.toJson()) } }
        return JSONObject().put("state", state()).put("catalog", catalog).put("prefs", prefsOut)
            .put("from", name()).put("at", System.currentTimeMillis())
    }

    internal fun applyFull(b: JSONObject) {
        b.optJSONObject("prefs")?.let { p ->
            FULL_GROUPS.forEach { g -> p.optJSONObject(g)?.let { importPrefs(g, it, replace = true) } }
            p.optJSONObject("settings")?.let { importPrefs("settings", it, replace = false) }
        }
        // каталог: всё с главного устройства (обновляем существующие, добавляем новые)
        b.optJSONArray("catalog").objects().forEach { o ->
            val t = runCatching { Title.from(o) }.getOrNull() ?: return@forEach
            val i = Repo.titles.indexOfFirst { it.id == t.id }
            if (i >= 0) Repo.titles[i] = t else Repo.titles += t
        }
        Repo.save()
        b.optJSONObject("state")?.let { merge(it) }
        Accounts.invalidate(app)
        prefs().edit().putLong("full_at", System.currentTimeMillis()).putString("full_from", b.optString("from")).apply()
    }

    /** Отправить всё на остальные устройства (вызывать не из главного потока). @return имена */
    fun pushFull(): List<String> {
        val done = mutableListOf<String>()
        if (!Vault.has(app)) return done
        val bundle = onMain { fullBundle() }
        for (d in discover()) runCatching {
            val r = call(d, JSONObject().put("op", "full").put("from", name()).put("bundle", bundle))
            if (r.optBoolean("ok")) done += d.name
        }
        return done
    }

    // ---------------- сопряжение по PIN ----------------

    @Volatile private var top: java.lang.ref.WeakReference<Activity>? = null
    fun topActivity(): Activity? = top?.get()
    @Volatile private var pairPin: String? = null
    @Volatile private var pairUntil = 0L
    /** Вызывается на ТВ, когда сопряжение прошло (закрыть окно с PIN). */
    @Volatile var onPaired: (() -> Unit)? = null

    /** ТВ: показать PIN и ждать телефон 5 минут. */
    fun startPairing(): String {
        val pin = Vault.newPin(); pairPin = pin; pairUntil = System.currentTimeMillis() + 5 * 60_000; return pin
    }
    fun stopPairing() { pairPin = null }

    /** ТВ: телефон прислал ключ и вход в облако, зашифрованные PIN-кодом. */
    private fun acceptPair(req: JSONObject): JSONObject {
        val pin = pairPin
        if (pin == null || System.currentTimeMillis() > pairUntil) return JSONObject().put("err", "nopin")
        val txt = Vault.openPin(pin, id, req.optString("box")) ?: return JSONObject().put("err", "pin")
        val o = JSONObject(txt)
        Vault.importKey(app, o.getString("key"))
        setMain(false) // это дополнительное устройство
        prefs().edit().putString("main_name", o.optString("from")).apply()
        o.optString("token").takeIf { it.isNotBlank() }?.let { Cloud.adopt(it, o.optString("gist")) }
        pairPin = null
        main.post { onPaired?.invoke(); onChanged?.invoke() }
        // сразу забираем всё с главного устройства (по сети уже зашифровано)
        Thread { runCatching { Thread.sleep(1500); if (Cloud.signedIn()) Cloud.sync() } }.start()
        return JSONObject().put("ok", true)
    }

    /** Телефон: попросить устройство показать PIN. */
    fun requestPin(d: Device) {
        val r = call(d, JSONObject().put("op", "pairreq"))
        if (r.optString("err") == "closed") error("Откройте Kino на «${d.name}» — PIN появится на его экране")
        if (!r.optBoolean("ok")) error(r.optString("err").ifBlank { "нет ответа" })
    }

    fun mainName(): String = prefs().getString("main_name", "").orEmpty()

    /** Отключиться от главного устройства (дополнительное устройство). */
    fun unpair() {
        Vault.forget(app); Cloud.signOut(); Devices.clear(); prefs().edit().remove("main_name").remove("full_at").apply()
    }

    /** Телефон: отправить на устройство ключ (и вход в облако), зашифровав PIN-кодом с его экрана. */
    fun pair(d: Device, pin: String) {
        Vault.ensure(app)
        val box = JSONObject().put("key", Vault.exportKey(app)).put("token", Cloud.token()).put("gist", Cloud.gist()).put("from", name())
        val r = call(d, JSONObject().put("op", "pair").put("box", Vault.sealPin(pin.trim(), d.id, box.toString())))
        when (r.optString("err")) {
            "" -> if (!r.optBoolean("ok")) error("нет ответа")
            "pin" -> error("Неверный PIN")
            "nopin" -> error("На «${d.name}» не открыт экран сопряжения")
            else -> error(r.optString("err"))
        }
        // сразу перенести всё
        if (isMain()) runCatching { call(d, JSONObject().put("op", "full").put("from", name()).put("bundle", onMain { fullBundle() })) }
    }

    /** Тихая синхронизация при запуске/возврате в приложение (не чаще раза в минуту). */
    fun autoSync() {
        if (!::app.isInitialized) return
        val now = System.currentTimeMillis()
        if (now - lastAuto < 60_000) return
        lastAuto = now
        val lan = enabled(app)
        Thread {
            if (lan) runCatching { syncAll() }
            if (lan && isMain()) runCatching { pushFull() } // главное устройство раздаёт аккаунты и настройки
            if (Cloud.signedIn()) runCatching { Cloud.sync() }.onSuccess { if (it) main.post { onChanged?.invoke() } }
        }.apply { isDaemon = true }.start()
    }

    /** Отчёт разработчика — на другое своё устройство (сопряжённое). Не из главного потока. */
    fun sendReport(d: Device, text: String) {
        val r = call(d, JSONObject().put("op", "report").put("from", name()).put("text", text))
        if (!r.optBoolean("ok")) error("«${d.name}»: откройте Kino на экране и обновите его до этой же версии")
    }

    /** Передать воспроизведение. Вызывать не из главного потока. */
    fun handoff(d: Device, uris: List<String>, names: List<String>, index: Int, referer: String,
                titleId: String?, sourceId: String?, posMs: Long, stream: String? = null) {
        // Свой адрес в сети второго устройства — для раздачи локальных файлов.
        val myIp = runCatching {
            DatagramSocket().use { it.connect(InetAddress.getByName(d.host), d.port); it.localAddress.hostAddress }
        }.getOrNull()
        val sendUris = uris.mapIndexed { i, u ->
            when {
                // облако: ссылка живёт только здесь, поэтому запасной путь — через это устройство
                (FileServer.isLocal(u) || HomeCloud.mine(u)) && myIp != null -> FileServer.share(app, u, names.getOrNull(i) ?: "video", myIp)
                // для текущего видео — уже полученная прямая ссылка (сайт мог отдать её только после разбора)
                i == index && stream != null && stream.startsWith("http") && !u.startsWith("http") -> stream
                else -> u
            }
        }
        val page = onMain { Repo.recent.firstOrNull { it.uri == uris.getOrNull(index) }?.page.orEmpty() }
        val play = JSONObject()
            .put("uris", JSONArray(sendUris)).put("names", JSONArray(names))
            .put("page", page).put("ua", com.kino.app.ui.Play.currentUa)
            .put("index", index).put("referer", referer).put("pos", posMs)
        // второе устройство со своим облаком откроет фильм само, напрямую
        if (uris.any(HomeCloud::mine)) play.put("cloud", JSONArray(uris))
        titleId?.let { play.put("titleId", it) }
        sourceId?.let { play.put("sourceId", it) }
        com.kino.app.Trail.add("передача", "на «${d.name}»: " + com.kino.app.Trail.link(sendUris.getOrNull(index)) + " · страница " + com.kino.app.Trail.link(page) + " · откуда " + com.kino.app.Trail.link(referer))
        val st = onMain { state() }
        call(d, JSONObject().put("op", "play").put("from", name()).put("state", st).put("play", play))
    }

    /**
     * «Смотреть вместе»: пригласить устройство. Там появится вопрос «Присоединиться?», после «Да» видео
     * откроется и пойдёт синхронно с ведущим. Вызывать не из главного потока.
     */
    fun inviteTogether(d: Device, uri: String, name: String, page: String, posMs: Long) {
        val myIp = DatagramSocket().use { it.connect(InetAddress.getByName(d.host), d.port); it.localAddress.hostAddress }
        val play = JSONObject().put("uri", uri).put("name", name).put("page", page).put("pos", posMs)
            .put("ip", myIp).put("ua", com.kino.app.ui.Play.currentUa)
        call(d, JSONObject().put("op", "together").put("from", name()).put("play", play))
    }

    private fun receiveInvite(p: JSONObject, from: String) {
        val uri = p.optString("uri"); val ip = p.optString("ip")
        if (uri.isBlank() || ip.isBlank()) return
        p.optString("ua").takeIf { it.isNotBlank() }?.let { com.kino.app.ui.Play.currentUa = it }
        val play = Intent(app, PlayerActivity::class.java)
            .putStringArrayListExtra("uris", arrayListOf(uri))
            .putStringArrayListExtra("names", arrayListOf(p.optString("name").ifBlank { "Видео" }))
            .putExtra("index", 0).putExtra("referer", p.optString("page"))
            .putExtra("startAt", p.optLong("pos")).putExtra("wt_host", ip)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ask = Intent(app, com.kino.app.ui.TogetherInviteActivity::class.java)
            .putExtra("from", from).putExtra("title", p.optString("name")).putExtra("play", play)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // вопрос — окном (если Kino открыт или можно открыть поверх), и всегда уведомлением
        val shown = if (started > 0) runCatching { app.startActivity(ask) }.isSuccess else Background.launch(app, ask)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel("together", "Смотреть вместе", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(app, 78, play, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, "together")
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle("👥 «$from» зовёт смотреть вместе")
            .setContentText(p.optString("name") + " — нажмите, чтобы присоединиться")
            .setContentIntent(pi).setAutoCancel(true).setTimeoutAfter(10 * 60_000)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, "Присоединиться", pi)
            .build()
        if (!shown || started == 0) runCatching { nm.notify(78, n) }
    }

    // ---------------- состояние и слияние (только главный поток) ----------------

    internal fun state(): JSONObject {
        val prog = JSONObject()
        Repo.progress.forEach { (k, v) -> prog.put(k, v.toJson()) }
        val rec = JSONArray()
        Repo.recent.forEach { rec.put(JSONObject().put("u", it.uri).put("n", it.name).put("t", it.time).put("p", it.page).put("e", it.ep).put("v", it.voice)) }
        val titles = JSONArray()
        Repo.titles.filter { it.lastWatchedAt > 0 || it.favorite || it.status != ListStatus.NONE }
            .forEach { titles.put(it.toJson()) }
        val sites = JSONArray()
        Sites.all(app).forEach { sites.put(JSONObject().put("n", it.name).put("u", it.url).put("w", it.web).put("t", it.t)) }
        val sitesDel = JSONObject().apply { Sites.deleted(app).forEach { (k, v) -> put(k, v) } }
        val del = JSONObject().apply { Repo.deleted.forEach { (k, v) -> put(k, v) } }
        return JSONObject().put("progress", prog).put("recent", rec).put("titles", titles).put("sites", sites).put("sites_del", sitesDel).put("deleted", del)
            .put("favs", Repo.favsJson()).put("marks", com.kino.app.player.Marks.json(app))
    }

    /** @return true, если что-то изменилось */
    internal fun merge(o: JSONObject): Boolean {
        var prog = false
        o.optJSONObject("progress")?.let { p ->
            p.keys().forEach { k ->
                val n = p.optJSONObject(k)?.let { Progress.from(it) } ?: return@forEach
                val cur = Repo.progress[k]
                if (cur == null || n.time > cur.time) { Repo.progress[k] = n; prog = true }
            }
        }
        if (prog) Repo.saveProgress()

        // сначала пометки об удалении — чтобы удалённое не вернулось с другого устройства
        var rec = Repo.mergeDeleted(o.optJSONObject("deleted"))
        // указатель «ключ → запись» один раз, а не перебор всей истории на каждую запись с другого устройства (было 400×400)
        val byUri = HashMap<String, Repo.Recent>(); val byKey = HashMap<String, Repo.Recent>()
        Repo.recent.forEach { r -> byUri.putIfAbsent(r.uri, r); byKey.putIfAbsent(Repo.recentKey(r.uri, r.page), r) }
        o.optJSONArray("recent").objects().forEach {
            val u = it.optString("u"); val t = it.optLong("t")
            if (u.isBlank()) return@forEach
            val p = it.optString("p")
            if (Repo.isDeleted(u, p, t)) return@forEach
            val k = Repo.recentKey(u, p)
            val cur = byUri[u] ?: byKey[k]
            if (cur == null) { val n = Repo.Recent(u, it.optString("n"), t, it.optString("p"), it.optString("e"), it.optString("v"))
                Repo.recent += n; byUri[u] = n; byKey[k] = n; rec = true }
            else if (t > cur.time && p.startsWith("http") && cur.page != p) {   // другая серия того же сериала — она теперь последняя
                val n = Repo.Recent(u, it.optString("n"), t, p, it.optString("e"), it.optString("v"))
                Repo.recent -= cur; Repo.recent += n; byUri.remove(cur.uri); byUri[u] = n; byKey[k] = n; rec = true }
            else if (t > cur.time) { cur.time = t; cur.name = it.optString("n", cur.name)
                it.optString("e").takeIf { e -> e.isNotBlank() }?.let { e -> cur.ep = e }; it.optString("v").takeIf { v -> v.isNotBlank() }?.let { v -> cur.voice = v }; rec = true }
        }
        if (rec) {
            with(Repo) { recent.sortSafe(compareByDescending { it.time }); recent.trimTo(400) }
            Repo.saveRecent()
        }

        var tit = false
        o.optJSONArray("titles").objects().forEach {
            val n = runCatching { Title.from(it) }.getOrNull() ?: return@forEach
            val cur = Repo.get(n.id)
            if (cur == null) { Repo.titles.add(0, n); tit = true }
            else if (n.lastWatchedAt > cur.lastWatchedAt) {
                cur.lastWatchedAt = n.lastWatchedAt; cur.lastEpisodeUrl = n.lastEpisodeUrl; cur.lastSourceId = n.lastSourceId
                cur.status = n.status; cur.favorite = n.favorite
                if (cur.sources.isEmpty()) cur.sources = n.sources
                tit = true
            }
        }
        if (tit) Repo.save()

        // сайты: объединяем по адресу; удалённое (с пометкой времени) не возвращается
        val remoteSites = o.optJSONArray("sites").objects().map { Sites.Site(it.optString("n", it.optString("u")), it.optString("u"), it.optBoolean("w", true), it.optLong("t")) }
        val remoteDel = o.optJSONObject("sites_del")?.let { d -> d.keys().asSequence().associateWith { d.optLong(it) } } ?: emptyMap()
        val site = Sites.merge(app, remoteSites, remoteDel)
        val fav = Repo.mergeFavs(o.optJSONObject("favs"))
        val marks = com.kino.app.player.Marks.merge(app, o.optJSONArray("marks"))
        return prog || rec || tit || site || fav || marks
    }

    internal fun <T> onMain(f: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return f()
        var r: Result<T>? = null
        val l = CountDownLatch(1)
        main.post { r = runCatching(f); l.countDown() }
        l.await(10, TimeUnit.SECONDS)
        return (r ?: Result.failure(IllegalStateException("timeout"))).getOrThrow()
    }

    // ---------------- приём «продолжить здесь» ----------------

    private var pending: Pair<Intent, Long>? = null

    private fun receivePlay(p: JSONObject, from: String) {
        val sent = (0 until (p.optJSONArray("uris")?.length() ?: 0)).map { p.getJSONArray("uris").getString(it) }
        if (sent.isEmpty()) return
        val uris = p.optJSONArray("cloud")?.let { a -> HomeCloud.local(app, (0 until a.length()).map { a.getString(it) }) }?.takeIf { it.size == sent.size } ?: sent
        val names = (0 until (p.optJSONArray("names")?.length() ?: 0)).map { p.getJSONArray("names").getString(it) }
        val index = p.optInt("index").coerceIn(0, uris.lastIndex)
        val pos = p.optLong("pos")
        p.optString("ua").takeIf { it.isNotBlank() }?.let { com.kino.app.ui.Play.currentUa = it }
        val page = p.optString("page")
        com.kino.app.Trail.add("передача", "принято от «$from»: " + com.kino.app.Trail.link(uris[index]) + " · откуда " + com.kino.app.Trail.link(p.optString("referer")))
        if (page.isNotBlank()) Repo.touchRecent(uris[index], names.getOrNull(index) ?: uris[index], page)
        // Позицию кладём в прогресс — плеер сам продолжит с неё.
        Repo.progress.getOrPut(uris[index]) { Progress() }.apply {
            position = pos; watched = false; time = System.currentTimeMillis()
        }
        Repo.saveProgress()
        val i = Intent(app, PlayerActivity::class.java)
            .putStringArrayListExtra("uris", ArrayList(uris))
            .putStringArrayListExtra("names", ArrayList(names))
            .putExtra("index", index).putExtra("referer", p.optString("referer"))
            .putExtra("titleId", p.optString("titleId").ifBlank { null })
            .putExtra("sourceId", p.optString("sourceId").ifBlank { null })
            .putExtra("page", page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val what = names.getOrNull(index) ?: "видео"
        if (started > 0) {
            runCatching { app.startActivity(i) }.onFailure { remember(i, what, from) }
        } else if (Background.enabled(app) && Background.launch(app, i)) {
            pending = i to System.currentTimeMillis() // если окно всё же не открылось — включится при запуске Kino
        } else remember(i, what, from)
    }

    private fun remember(i: Intent, what: String, from: String) {
        pending = i to System.currentTimeMillis()
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel("handoff", "Продолжить с другого устройства", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(app, 77, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, "handoff")
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle("Продолжить просмотр")
            .setContentText("$what — с устройства «$from»")
            .setContentIntent(pi).setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(77, n) }
    }

    /** Открыли приложение — если недавно прислали видео, сразу продолжаем. */
    fun consumePending(a: Activity) {
        val (i, t) = pending ?: return
        pending = null
        if (System.currentTimeMillis() - t > 15 * 60_000) return
        runCatching { (a.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(77) }
        a.startActivity(i)
    }
}

/**
 * Мини-HTTP-сервер (порт 47822): отдаёт локальные файлы второму устройству при «Продолжить на…».
 * Поддерживает Range, так что перемотка работает.
 */
object FileServer {
    const val PORT = 47822
    private val shared = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var server: ServerSocket? = null
    private lateinit var ctx: Context

    fun isLocal(u: String) = u.startsWith("/") || u.startsWith("file:") || u.startsWith("content:")

    fun share(c: Context, uri: String, name: String, ip: String): String {
        ctx = c.applicationContext
        start()
        val id = Vault.randomId() // непредсказуемая ссылка: чужие в сети файл не угадают
        shared[id] = uri
        val safe = java.net.URLEncoder.encode(name.ifBlank { "video" }, "UTF-8").replace("+", "%20")
        return "http://$ip:$PORT/$id/$safe"
    }

    @Synchronized private fun start() {
        if (server != null) return
        val ss = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) } }.getOrNull() ?: return
        server = ss
        Thread({
            while (true) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                Thread { runCatching { serve(c) }; runCatching { c.close() } }.apply { isDaemon = true }.start()
            }
            server = null
        }, "kino-files").apply { isDaemon = true }.start()
    }

    private fun serve(c: Socket) {
        c.soTimeout = 30000
        val inp = java.io.BufferedInputStream(c.getInputStream())
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = inp.read(); if (b < 0) return
            head.append(b.toChar()); if (head.length > 16384) return
        }
        val lines = head.lines()
        val parts = lines.first().split(' ')
        if (parts.size < 2) return
        val method = parts[0]
        val id = parts[1].trimStart('/').substringBefore('/')
        val uri = shared[id]
        val out = java.io.BufferedOutputStream(c.getOutputStream(), 256 * 1024)
        if (uri == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); return }
        if (uri.startsWith("http:")) { relay(uri, method, lines.firstOrNull { l -> l.startsWith("Range:", true) }?.substringAfter(':')?.trim(), out); return }
        val pfd = if (uri.startsWith("content:")) ctx.contentResolver.openFileDescriptor(android.net.Uri.parse(uri), "r")
            else android.os.ParcelFileDescriptor.open(java.io.File(uri.removePrefix("file://")), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        pfd ?: return
        pfd.use {
            val size = it.statSize
            val range = lines.firstOrNull { l -> l.startsWith("Range:", true) }?.substringAfter('=')?.trim()
            var from = 0L; var to = size - 1
            if (range != null) {
                from = range.substringBefore('-').toLongOrNull() ?: 0L
                to = range.substringAfter('-').toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
            }
            val len = (to - from + 1).coerceAtLeast(0)
            val mime = java.net.URLConnection.guessContentTypeFromName(uri) ?: "video/mp4"
            val hdr = StringBuilder()
            hdr.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            hdr.append("Content-Type: $mime\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
            if (range != null) hdr.append("Content-Range: bytes $from-$to/$size\r\n")
            hdr.append("Connection: close\r\n\r\n")
            out.write(hdr.toString().toByteArray())
            if (method != "HEAD") {
                java.io.FileInputStream(it.fileDescriptor).use { fis ->
                    fis.channel.position(from)
                    val buf = ByteArray(256 * 1024)
                    var left = len
                    while (left > 0) {
                        val n = fis.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n); left -= n
                    }
                }
            }
            out.flush()
        }
    }

    /** Фильм из облака этого устройства — дальше, на второе. */
    private fun relay(uri: String, method: String, range: String?, out: java.io.OutputStream) {
        val c = (java.net.URL(uri).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = if (method == "HEAD") "HEAD" else "GET"
            connectTimeout = 5000
            setRequestProperty("Accept-Encoding", "identity")
            range?.let { setRequestProperty("Range", it) }
        }
        try {
            val code = c.responseCode
            val h = StringBuilder("HTTP/1.1 $code OK\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
            for (n in listOf("Content-Type", "Content-Length", "Content-Range")) c.getHeaderField(n)?.let { h.append("$n: $it\r\n") }
            out.write(h.append("\r\n").toString().toByteArray())
            if (method != "HEAD" && code < 400) c.inputStream.use { it.copyTo(out, 256 * 1024) }
            out.flush()
        } finally { c.disconnect() }
    }
}
