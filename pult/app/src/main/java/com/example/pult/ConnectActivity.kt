package com.example.pult

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Поиск устройств в сети и подключение (PIN или запомненный токен). */
class ConnectActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var list: android.widget.LinearLayout
    private lateinit var status: android.widget.TextView
    private var kind = "android"
    private val found = LinkedHashMap<String, JSONObject>()
    private var scanning = false
    private var wantId: String? = null
    private lateinit var savedBox: android.widget.LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.accent = Ui.readAccent(this)
        kind = intent.getStringExtra("kind") ?: "android"
        val pc = kind == "pc"
        val (sv, root) = Ui.page(this, if (pc) L.t("Управление компьютером") else L.t("Управление Android"),
            if (pc) L.t("Запустите pult_pc.py на компьютере") else L.t("На другом устройстве: Пульт → «Принять управление»"))
        Ui.section(root, L.t("МОИ УСТРОЙСТВА"))
        savedBox = android.widget.LinearLayout(this)
        savedBox.orientation = android.widget.LinearLayout.VERTICAL
        Ui.add(root, savedBox, 6f)
        Ui.section(root, L.t("НАЙДЕНО В СЕТИ"))
        status = Ui.label(this, "", 14f, Color.parseColor("#B3FFFFFF"))
        Ui.add(root, status, 8f)
        list = android.widget.LinearLayout(this)
        list.orientation = android.widget.LinearLayout.VERTICAL
        Ui.add(root, list, 8f)
        Ui.add(root, Ui.button(this, L.t("Искать снова")) { scan() }, 12f)
        Ui.add(root, Ui.button(this, L.t("Ввести адрес вручную")) {
            Ui.input(this, L.t("IP-адрес устройства"), L.t("например 192.168.1.25"), false) { ip -> if (ip.isNotEmpty()) tryConnect(ip.trim(), null, null) }
        }, 8f)
        Ui.hint(root, L.t("Оба устройства должны быть в одной Wi‑Fi сети. Если один из них раздаёт точку доступа — подключитесь к ней вторым."))
        setContentView(sv)
        renderSaved()
        scan()
    }

    private fun devices(): org.json.JSONArray = try {
        org.json.JSONArray(getSharedPreferences("pult", MODE_PRIVATE).getString("devices", "[]") ?: "[]")
    } catch (e: Throwable) {
        org.json.JSONArray()
    }

    private fun saveDevice(id: String, name: String, ip: String, os: String) {
        val old = devices()
        val a = org.json.JSONArray()
        a.put(JSONObject().put("id", id).put("name", name).put("ip", ip).put("os", os))
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (o.optString("id") != id) a.put(o)
        }
        getSharedPreferences("pult", MODE_PRIVATE).edit().putString("devices", a.toString()).apply()
    }

    private fun forgetDevice(id: String) {
        val old = devices()
        val a = org.json.JSONArray()
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (o.optString("id") != id) a.put(o)
        }
        getSharedPreferences("pult", MODE_PRIVATE).edit().putString("devices", a.toString()).remove("tok_${id}").apply()
        renderSaved()
    }

    private fun renderSaved() {
        savedBox.removeAllViews()
        val a = devices()
        var n = 0
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if ((o.optString("os") != "android") != (kind == "pc")) continue
            n++
            val id = o.optString("id")
            val row = Ui.row(this, o.optString("name"), o.optString("ip"), L.t("Нажмите — подключиться сразу, без PIN. Удерживайте — забыть.")) { connectSaved(o) }
            row.setOnLongClickListener {
                Ui.confirm(this, L.t("Забыть устройство?"), o.optString("name"), L.t("Забыть"), L.t("Отмена"), { forgetDevice(id) })
                true
            }
            Ui.add(savedBox, row, 8f)
        }
        if (n == 0) Ui.hint(savedBox, L.t("Пока пусто. Первый раз подключитесь через поиск ниже — устройство запомнится."))
    }

    /** Подключение к запомненному устройству: по старому адресу, а если он изменился — ищем в сети по номеру устройства. */
    private fun connectSaved(o: JSONObject) {
        val ip = o.optString("ip")
        val id = o.optString("id")
        status.text = L.f("Подключаюсь к {}…", o.optString("name"))
        thread(isDaemon = true) {
            val alive = try {
                val s = Socket()
                s.connect(InetSocketAddress(ip, P.PORT), 2500)
                s.close()
                true
            } catch (e: Throwable) {
                false
            }
            ui.post {
                if (alive) tryConnect(ip, o.optString("name"), id)
                else {
                    status.text = L.f("По адресу {} не отвечает. Ищу это устройство в сети…", ip)
                    wantId = id
                    scan()
                }
            }
        }
    }

    private fun myPrefix(): String? {
        try {
            for (ni in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                if (!(n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap") || n.startsWith("swlan"))) continue
                for (a in ni.inetAddresses) {
                    if (a is java.net.Inet4Address && !a.isLoopbackAddress) {
                        val s = a.hostAddress ?: continue
                        return s.substringBeforeLast(".") + "."
                    }
                }
            }
        } catch (e: Throwable) {
        }
        return null
    }

    private fun scan() {
        if (scanning) return
        val pre = myPrefix()
        if (pre == null) {
            status.text = L.t("Нет Wi‑Fi сети. Подключитесь к одной сети с устройством.")
            return
        }
        scanning = true
        found.clear()
        list.removeAllViews()
        status.text = L.t("Ищу устройства в сети…")
        thread(isDaemon = true) {
            val ex = Executors.newFixedThreadPool(48)
            val hello = JSONObject().put("probe", true).toString().toByteArray()
            for (i in 1..254) {
                val ip = pre + i
                ex.execute {
                    try {
                        val s = Socket()
                        s.connect(InetSocketAddress(ip, P.PORT), 350)
                        s.soTimeout = 1500
                        val l = Link(s)
                        l.sendDirect(P.HELLO, hello)
                        val (t, p) = l.readFrame()
                        s.close()
                        if (t == P.WELCOME) {
                            val o = JSONObject(String(p, Charsets.UTF_8))
                            val os = o.optString("os", "android")
                            if ((kind == "pc") == (os != "android")) {
                                synchronized(found) { found[ip] = o }
                                ui.post {
                                    render()
                                    val w = wantId
                                    if (w != null && o.optString("id") == w) {
                                        wantId = null
                                        tryConnect(ip, o.optString("name"), w)
                                    }
                                }
                            }
                        }
                    } catch (e: Throwable) {
                    }
                }
            }
            ex.shutdown()
            ex.awaitTermination(30, TimeUnit.SECONDS)
            scanning = false
            ui.post {
                if (wantId != null) {
                    wantId = null
                    Ui.toast(this, L.t("Устройство не найдено в этой сети. Подключитесь к той же сети или введите адрес вручную (подойдёт и адрес из VPN)."))
                }
                status.text = if (found.isEmpty()) L.t("Ничего не найдено. Проверьте, что на устройстве запущен приём управления, или введите адрес вручную.")
                else L.t("Выберите устройство:")
            }
        }
    }

    private fun render() {
        list.removeAllViews()
        synchronized(found) {
            for ((ip, o) in found) {
                val name = o.optString("name", ip)
                Ui.add(list, Ui.row(this, name, ip, if (kind == "pc") L.t("Компьютер") else L.t("Android-устройство")) { tryConnect(ip, name, o.optString("id")) }, 8f)
            }
        }
        status.text = L.t("Выберите устройство:")
    }

    private fun tok(ip: String, id: String?): String {
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        var t = if (!id.isNullOrEmpty()) p.getString("tok_${id}", "") ?: "" else ""
        if (t.isEmpty()) t = p.getString("tok_${ip}", "") ?: ""
        return t
    }

    private fun tryConnect(ip: String, name: String?, id: String? = null) {
        val t = tok(ip, id)
        if (t.isNotEmpty()) hello(ip, "", t) else Ui.input(this, L.t("PIN-код с экрана устройства"), L.t("6 цифр"), true) { pin -> hello(ip, pin, "") }
    }

    private fun hello(ip: String, pin: String, token: String) {
        status.text = L.f("Подключаюсь к {}…", ip)
        thread(isDaemon = true) {
            try {
                val s = Socket()
                s.connect(InetSocketAddress(ip, P.PORT), 4000)
                s.tcpNoDelay = true
                s.soTimeout = 10_000
                val l = Link(s)
                l.sendDirect(P.HELLO, JSONObject().put("role", "controller").put("name", android.os.Build.MODEL).put("pin", pin).put("token", token).toString().toByteArray())
                val (t, p) = l.readFrame()
                val o = JSONObject(String(p, Charsets.UTF_8))
                if (t != P.WELCOME || !o.optBoolean("ok")) {
                    s.close()
                    Dbg.log("отказ при входе: ${o.optString("why")}")
                    ui.post {
                        if (token.isNotEmpty()) {
                            getSharedPreferences("pult", MODE_PRIVATE).edit().remove("tok_${ip}").apply()
                            Ui.input(this, L.t("PIN-код изменился. Введите новый"), L.t("6 цифр"), true) { pn -> hello(ip, pn, "") }
                        } else {
                            status.text = L.t("Неверный PIN-код.")
                            Ui.toast(this, L.t("Неверный PIN-код"))
                        }
                    }
                    return@thread
                }
                s.soTimeout = 0
                val nt = o.optString("token", "")
                val did = o.optString("id", ip)
                if (nt.isNotEmpty()) getSharedPreferences("pult", MODE_PRIVATE).edit().putString("tok_${ip}", nt).putString("tok_${did}", nt).apply()
                saveDevice(did, o.optString("name", ip), ip, o.optString("os", "android"))
                Dbg.log("подключено к ${o.optString("name")} (${ip})")
                val target = Caps.fromJson(o.getJSONObject("caps"))
                val me = Hw.analyze(this)
                val prefs = getSharedPreferences("pult", MODE_PRIVATE)
                val sw = o.optInt("w", target.screenW)
                val sh = o.optInt("h", target.screenH)
                val dm = resources.displayMetrics
                val down = Planner.plan(target, me, sw, sh, me.linkMbps, prefs)
                val up = Planner.plan(me, target, dm.widthPixels, dm.heightPixels, me.linkMbps, prefs)
                val info = JSONObject().put("ip", ip).put("name", o.optString("name", ip)).put("os", o.optString("os", "android"))
                    .put("w", sw).put("h", sh).put("down", down.toJson()).put("up", up.toJson())
                ui.post { agree(l, target, me, info, down, up) }
            } catch (e: Throwable) {
                ui.post {
                    Dbg.log("ошибка подключения к ${ip}: ${e}")
                    status.text = L.f("Не удалось подключиться: {}", e.message ?: L.t("нет ответа"))
                }
            }
        }
    }

    private fun agree(l: Link, target: Caps, me: Caps, info: JSONObject, down: Plan, up: Plan) {
        val msg = L.f("Устройство: {}\n{}\n\nЭтот телефон:\n{}\n\n", target.name, target.report(), me.report()) +
            L.f("Картинка с устройства сюда: {}\n({})\n\n", down.text(), down.why) +
            L.f("Экран телефона на устройство: {}\n({})\n\nПрименить эти параметры?", up.text(), up.why)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Подобраны оптимальные параметры"))
            .setMessage(msg)
            .setCancelable(false)
            .setPositiveButton(L.t("Согласен")) { _, _ -> go(l, target, info) }
            .setNeutralButton(L.t("Изменить")) { _, _ ->
                go(l, target, info)
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            .setNegativeButton(L.t("Отмена")) { _, _ -> l.close() }
            .show()
    }

    private fun go(l: Link, target: Caps, info: JSONObject) {
        Session.out?.close()
        Session.out = l
        Session.outInfo = info
        Session.outCaps = target
        startActivity(Intent(this, ControlActivity::class.java))
        finish()
    }
}
