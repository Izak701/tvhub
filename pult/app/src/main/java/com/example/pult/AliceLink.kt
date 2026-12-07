package com.example.pult

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.PowerManager
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * Алиса как пульт: Пульт на телевизоре изображает «Телевизор» в умном доме Яндекса.
 *
 * Связь через MQTT-мост (wqtt.ru или любой другой, который умеет передавать команды Алисы в MQTT).
 * В мосте создаётся устройство типа «Телевизор», его умения пишут в темы:
 *   <тема>/power   1 / 0            — «включи / выключи телевизор»
 *   <тема>/volume  0…100 (или +/−)  — «сделай громче», «громкость 20»
 *   <тема>/mute    1 / 0            — «выключи звук»
 *   <тема>/pause   1 / 0            — «пауза», «продолжи»
 *   <тема>/channel N (или +/−)      — «следующий канал», «включи пятый канал» → серия N в Kino
 *   <тема>/input   one…ten          — «переключи вход на …» → стрелки и кнопки (для сценариев «Алиса, вниз»)
 *   <тема>/key     имя кнопки       — up, down, left, right, ok, back, home, play_pause, next, prev…
 *   <тема>/text    текст            — напечатать в поле ввода
 *   <тема>/open    ссылка           — открыть в Kino
 * Своих библиотек не нужно: простой MQTT 3.1.1 клиент ниже.
 */
object AliceLink {
    private fun p(c: Context) = c.getSharedPreferences("alice", Context.MODE_PRIVATE)

    /** Что делает «вход» one…ten (Алиса понимает только такие названия входов). */
    val INPUTS = listOf(
        "one" to "nav_up", "two" to "nav_down", "three" to "nav_left", "four" to "nav_right", "five" to "ok",
        "six" to "back", "seven" to "home", "eight" to "next", "nine" to "prev", "ten" to "play_pause"
    )
    private val INPUT_NAMES = mapOf(
        "nav_up" to "вверх", "nav_down" to "вниз", "nav_left" to "влево", "nav_right" to "вправо", "ok" to "ОК",
        "back" to "назад", "home" to "домой", "next" to "следующая серия", "prev" to "предыдущая серия", "play_pause" to "пауза / продолжить"
    )

    @Volatile private var worker: Thread? = null
    @Volatile private var sock: Socket? = null
    @Volatile private var outS: OutputStream? = null
    @Volatile var status = "выключено"; private set
    private var lastVolume = -1

    fun on(c: Context) = p(c).getBoolean("on", false) && p(c).getString("host", "").orEmpty().isNotBlank()
    fun topic(c: Context) = p(c).getString("topic", "tv").orEmpty().trim('/').ifBlank { "tv" }

    // ---------------- запуск ----------------

    /** Вызывается службой спец. возможностей: она умеет нажимать кнопки. */
    @Synchronized
    fun start(c: Context) {
        stop()
        if (!on(c)) { status = "выключено"; return }
        val app = c.applicationContext
        worker = thread(isDaemon = true, name = "alice") { loop(app) }
    }

    @Synchronized
    fun stop() {
        val w = worker
        worker = null
        runCatching { sock?.close() }
        w?.interrupt()
    }

    private fun loop(c: Context) {
        var wait = 2000L
        while (worker === Thread.currentThread()) {
            try {
                session(c)
                wait = 2000L
            } catch (e: Throwable) {
                status = L.t("нет связи: ") + (e.message ?: e.javaClass.simpleName)
                Dbg.log("alice: $e")
            }
            if (worker !== Thread.currentThread()) break
            try { Thread.sleep(wait) } catch (e: InterruptedException) { break }
            wait = (wait * 2).coerceAtMost(60_000L)
        }
    }

    // ---------------- MQTT ----------------

    private fun session(c: Context) {
        val sp = p(c)
        val host = sp.getString("host", "").orEmpty().trim()
        val port = sp.getInt("port", 1883)
        val s: Socket = if (sp.getBoolean("tls", false)) SSLSocketFactory.getDefault().createSocket() else Socket()
        sock = s
        s.connect(InetSocketAddress(host, port), 10_000)
        s.soTimeout = 90_000
        s.tcpNoDelay = true
        val out = s.getOutputStream()
        outS = out
        val inp = DataInputStream(s.getInputStream().buffered())

        // CONNECT
        val user = sp.getString("user", "").orEmpty()
        val pass = sp.getString("pass", "").orEmpty()
        var flags = 0x02
        if (user.isNotEmpty()) flags = flags or 0x80
        if (pass.isNotEmpty()) flags = flags or 0x40
        val body = java.io.ByteArrayOutputStream()
        body.write(str("MQTT")); body.write(4); body.write(flags); body.write(0); body.write(60)
        body.write(str("pult-" + ServerService.deviceId(c).take(10)))
        if (user.isNotEmpty()) body.write(str(user))
        if (pass.isNotEmpty()) body.write(str(pass))
        send(out, 0x10, body.toByteArray())

        val (t0, b0) = read(inp)
        if (t0 shr 4 != 2 || b0.size < 2) error("брокер не ответил")
        if (b0[1].toInt() != 0) error(when (b0[1].toInt()) { 4, 5 -> "неверный логин или пароль"; else -> "отказ ${b0[1]}" })

        // SUBSCRIBE <тема>/#
        val sub = java.io.ByteArrayOutputStream()
        sub.write(0); sub.write(1); sub.write(str(topic(c) + "/#")); sub.write(0)
        send(out, 0x82, sub.toByteArray())
        status = L.t("подключено") + " · $host"
        resetChannel(c)

        val pinger = thread(isDaemon = true) {
            try { while (!s.isClosed) { Thread.sleep(30_000); synchronized(out) { out.write(byteArrayOf(0xC0.toByte(), 0)); out.flush() } } } catch (e: Throwable) {}
        }
        try {
            while (worker === Thread.currentThread()) {
                val (t, b) = read(inp)
                if (t shr 4 != 3) continue  // нужны только PUBLISH
                val qos = (t shr 1) and 3
                val retained = t and 1 == 1
                val tl = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
                val name = String(b, 2, tl, Charsets.UTF_8)
                var pos = 2 + tl
                if (qos > 0) {
                    send(out, 0x40, byteArrayOf(b[pos], b[pos + 1]))  // PUBACK
                    pos += 2
                }
                // сохранённые брокером старые значения при подключении не выполняем
                if (!retained) handle(c, name.removePrefix(topic(c) + "/"), String(b, pos, b.size - pos, Charsets.UTF_8).trim())
            }
        } finally {
            pinger.interrupt()
            runCatching { s.close() }
        }
    }

    private fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b
    }

    private fun send(out: OutputStream, type: Int, body: ByteArray) {
        val h = java.io.ByteArrayOutputStream()
        h.write(type)
        var n = body.size
        do { var d = n % 128; n /= 128; if (n > 0) d = d or 0x80; h.write(d) } while (n > 0)
        synchronized(out) { out.write(h.toByteArray()); out.write(body); out.flush() }
    }

    private fun read(inp: DataInputStream): Pair<Int, ByteArray> {
        val t = inp.readUnsignedByte()
        var mul = 1; var len = 0
        while (true) {
            val d = inp.readUnsignedByte()
            len += (d and 127) * mul
            if (d and 128 == 0) break
            mul *= 128
            if (mul > 128 * 128 * 128) error("битый пакет")
        }
        val b = ByteArray(len)
        inp.readFully(b)
        return t to b
    }

    // ---------------- команды ----------------

    private fun yes(v: String) = v == "1" || v.equals("true", true) || v.equals("on", true)

    private fun key(name: String) {
        val a = PultAccessibility.inst ?: return
        a.input(P.KEY, name.toByteArray())
    }

    private fun handle(c: Context, what: String, v: String) {
        Dbg.log("alice: $what = $v")
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (what) {
            "power" -> when {
                yes(v) -> wake(c)
                v == "0" || v.equals("false", true) || v.equals("off", true) -> key("power_off")
                else -> Dbg.log("alice: в power пришло «$v» — проверьте тему умений в мосте")  // не гасим экран по ошибке
            }
            "volume" -> {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                when {
                    v.startsWith("+") || v.startsWith("-") -> {
                        val steps = v.toIntOrNull()?.let { (Math.abs(it) * max / 100).coerceAtLeast(1) } ?: 1
                        repeat(steps) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (v.startsWith("+")) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0) }
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                    }
                    else -> v.toFloatOrNull()?.let { pct ->
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, (pct.coerceIn(0f, 100f) * max / 100f).toInt(), AudioManager.FLAG_SHOW_UI)
                    }
                }
            }
            "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (yes(v)) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            "pause" -> {
                // Алиса присылает 1 — пауза, 0 — продолжить; плеер Kino понимает отдельные кнопки
                val code = if (yes(v)) android.view.KeyEvent.KEYCODE_MEDIA_PAUSE else android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
            }
            "channel" -> channel(c, v)
            "input" -> INPUTS.firstOrNull { it.first == v.lowercase() }?.let { key(p(c).getString("in_" + it.first, it.second) ?: it.second) }
            "key" -> key(v.lowercase())
            "text" -> PultAccessibility.inst?.input(P.TEXT, v.toByteArray())
            "open" -> kino(c, Intent("com.kino.app.OPEN").putExtra("url", v))
        }
    }

    /** Кнопки канала ▲▼: 0 — стрелки вверх/вниз, 1 — влево/вправо, 2 — серии в Kino. */
    val CH_MODES = listOf("стрелки ▲ ▼", "стрелки ◀ ▶", "серии в Kino")
    fun chMode(c: Context) = p(c).getInt("ch_mode", 0)

    /** Цифры пульта Яндекса = джойстик, как кнопки телефона: 2 ▲, 8 ▼, 4 ◀, 6 ▶, 5 ОК. */
    val DIGITS = listOf(
        "back", "nav_up", "home",
        "nav_left", "ok", "nav_right",
        "prev", "nav_down", "next"
    ) // 1…9; 0 — пауза
    private val DIGIT_NAMES = mapOf("back" to "назад", "nav_up" to "▲", "home" to "домой", "nav_left" to "◀", "ok" to "ОК",
        "nav_right" to "▶", "prev" to "пред. серия", "nav_down" to "▼", "next" to "след. серия", "play_pause" to "пауза")
    fun digitKey(d: Int) = if (d == 0) "play_pause" else DIGITS[d - 1]
    fun digitsLegend() = (1..9).joinToString("  ") { "$it ${DIGIT_NAMES[digitKey(it)]}" } + "  0 " + DIGIT_NAMES["play_pause"]

    /**
     * Номер канала «стоит» на 500: Пульт сам пишет 500 в <тема>/channel/status (в мосте это «топик статуса»).
     * Тогда ▲ присылает 501, ▼ — 499, а цифры 0…9 приходят как есть — и их не спутать.
     */
    private const val MID = 500
    private fun resetChannel(c: Context) {
        p(c).edit().putInt("ch_last", MID).apply()
        publish(topic(c) + "/channel/status", MID.toString())
    }

    private fun publish(t: String, v: String) {
        val out = outS ?: return
        runCatching {
            val b = java.io.ByteArrayOutputStream()
            b.write(str(t)); b.write(v.toByteArray(Charsets.UTF_8))
            send(out, 0x31, b.toByteArray())  // PUBLISH, QoS 0, retain
        }
    }

    private fun channel(c: Context, v: String) {
        val mode = chMode(c)
        val n = v.toFloatOrNull()?.toInt()
        val last = p(c).getInt("ch_last", MID)
        val dir = when {
            v.startsWith("+") -> 1
            v.startsWith("-") -> -1
            n == null -> 0
            n == last + 1 || n == MID + 1 -> 1
            n == last - 1 || n == MID - 1 -> -1
            else -> 0
        }
        when {
            dir != 0 -> key(when (mode) {
                0 -> if (dir > 0) "nav_up" else "nav_down"
                1 -> if (dir > 0) "nav_right" else "nav_left"
                else -> if (dir > 0) "next" else "prev"
            })
            n != null && n in 0..9 && mode != 2 -> key(digitKey(n))
            n != null && n > 0 -> kino(c, Intent("com.kino.app.CHANNEL").putExtra("n", n))  // «включи 12 канал» — 12‑я серия
        }
        resetChannel(c)
    }

    private fun kino(c: Context, i: Intent) {
        runCatching {
            if (i.action == "com.kino.app.OPEN") c.startActivity(i.setPackage("com.kino.app").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else c.sendBroadcast(i.setPackage("com.kino.app"))
        }
    }

    @Suppress("DEPRECATION")
    private fun wake(c: Context) {
        runCatching {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "pult:alice").acquire(3000)
        }
    }

    // ---------------- настройки ----------------

    fun label(c: Context) = if (!on(c)) L.t("выключено") else status

    fun menu(a: Activity) {
        val sp = p(a)
        val items = arrayOf(
            (if (sp.getBoolean("on", false)) "✓ " else "") + L.t("Включить"),
            L.t("Сервер MQTT: ") + sp.getString("host", "").orEmpty().ifBlank { "—" } + ":" + sp.getInt("port", 1883) + if (sp.getBoolean("tls", false)) " (TLS)" else "",
            L.t("Логин и пароль"),
            L.t("Тема: ") + topic(a),
            L.t("Входы one…ten → кнопки"),
            L.t("Кнопки канала: ") + L.t(CH_MODES[chMode(a)]),
            L.t("Как настроить")
        )
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Алиса: телевизор") + " · " + label(a))
            .setItems(items) { _, w ->
                when (w) {
                    0 -> { sp.edit().putBoolean("on", !sp.getBoolean("on", false)).apply(); start(a); menu(a) }
                    1 -> Ui.input(a, L.t("Сервер (например m5.wqtt.ru:1234)"), "host:port", false) { t ->
                        val host = t.substringBefore(':').trim()
                        val port = t.substringAfter(':', "1883").trim().toIntOrNull() ?: 1883
                        Ui.pick(a, L.t("Шифрование"), listOf(L.t("Без TLS"), "TLS")) { k ->
                            sp.edit().putString("host", host).putInt("port", port).putBoolean("tls", k == 1).apply(); start(a); menu(a)
                        }
                    }
                    2 -> Ui.input(a, L.t("Логин"), "", false) { u ->
                        Ui.input(a, L.t("Пароль"), "", false) { pw -> sp.edit().putString("user", u).putString("pass", pw).apply(); start(a); menu(a) }
                    }
                    3 -> Ui.input(a, L.t("Тема (как в мосте)"), "tv", false) { t -> sp.edit().putString("topic", t.trim('/')).apply(); start(a); menu(a) }
                    4 -> inputsMenu(a)
                    5 -> Ui.pick(a, L.t("Кнопки канала"), CH_MODES.map { L.t(it) }) { k -> sp.edit().putInt("ch_mode", k).apply(); menu(a) }
                    6 -> AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle(L.t("Как настроить"))
                        .setMessage(HELP.replace("{t}", topic(a)).replace("{d}", digitsLegend())).setPositiveButton(L.t("Понятно")) { _, _ -> menu(a) }.show()
                }
            }.show()
    }

    private fun inputsMenu(a: Activity) {
        val sp = p(a)
        val keys = INPUT_NAMES.keys.toList()
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle(L.t("Вход → кнопка"))
            .setItems(INPUTS.map { (inp, def) -> inp + " → " + L.t(INPUT_NAMES[sp.getString("in_$inp", def)] ?: "") }.toTypedArray()) { _, w ->
                val inp = INPUTS[w].first
                Ui.pick(a, inp, keys.map { L.t(INPUT_NAMES[it] ?: it) }) { k -> sp.edit().putString("in_$inp", keys[k]).apply(); inputsMenu(a) }
            }.setNegativeButton(L.t("Назад")) { _, _ -> menu(a) }.show()
    }

    private const val HELP = """1. Зарегистрируйтесь на wqtt.ru (или другом MQTT‑мосте для Алисы) и подключите его навык в приложении «Дом с Алисой».
2. Создайте устройство типа «Телевизор» с умениями: включение, громкость, канал, без звука, пауза, источник сигнала. Темы команд: {t}/power, {t}/volume, {t}/channel, {t}/mute, {t}/pause, {t}/input.
3. Здесь впишите адрес, порт, логин и пароль брокера из личного кабинета моста.
4. Включите службу Пульта в «Специальных возможностях» — без неё кнопки не нажимаются.

Что говорить:
• «Алиса, включи / выключи телевизор», «громче», «тише», «громкость 30», «выключи звук», «пауза», «продолжи»
• Цифры пульта в «Доме с Алисой» — джойстик: {d}
• ▲ ▼ канала — стрелки вверх/вниз (или влево/вправо, или серии — пункт «Кнопки канала»)
• В мосте у умения «Канал»: диапазон 0…999, топик статуса {t}/channel/status — без этого цифры и ▲▼ путаются
• Источник one…ten — все стрелки, ОК, назад, домой: в «Доме с Алисой» откройте «Источник» и жмите
• Стрелки: в «Доме с Алисой» сделайте сценарии «Алиса, вниз» → телевизор, источник «два» и т.д. Какие кнопки за какими входами — в пункте «Входы one…ten».
• Сценарий может слать в {t}/key любую кнопку, в {t}/text — текст, в {t}/open — ссылку для Kino.

Каждая команда идёт через облако Яндекса и мост, это 1–2 секунды."""
}
