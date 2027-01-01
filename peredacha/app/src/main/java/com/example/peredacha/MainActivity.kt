package com.example.peredacha

import android.app.Activity
import android.app.DownloadManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.MimeTypeMap
import android.widget.ImageView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class MainActivity : Activity(), TransferUi {

    companion object {
        const val PORT = 45454
        const val SERVICE = "_fsend._tcp."
        const val REQ_FILE = 1
        const val REQ_STORAGE = 2
        const val REQ_BTPERM = 3
        const val REQ_DISC = 4
        const val REQ_ENABLE = 5
        val BT_UUID: UUID = UUID.fromString("8f3d6a52-6b1e-4c1c-9a0e-5a2f4d2b7c10")
        val DEFAULT_ACCENT = Color.parseColor("#FF1744")
    }

    private val ui = Handler(Looper.getMainLooper())
    private var accent = DEFAULT_ACCENT

    /** Акцентный цвет берём у лаунчера, если он установлен: оформление совпадает. */
    private fun readAccent(): Int {
        try {
            contentResolver.query(Uri.parse("content://com.example.tvlauncher.theme/accent"), null, null, null, null)?.use {
                if (it.moveToFirst()) return it.getInt(0)
            }
        } catch (e: Throwable) {
        }
        return DEFAULT_ACCENT
    }
    private fun dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()

    // ---- вид ----
    private lateinit var tabWifi: TextView
    private lateinit var tabBt: TextView
    private lateinit var tabHist: TextView
    private lateinit var histPane: LinearLayout
    private lateinit var histBox: LinearLayout
    private lateinit var wifiPane: LinearLayout
    private lateinit var btPane: LinearLayout
    private lateinit var addrText: TextView
    private lateinit var wifiRecvBtn: TextView
    private lateinit var btRecvBtn: TextView
    private lateinit var masterBtn: TextView
    private lateinit var btRecvInfo: TextView
    private lateinit var peersBox: LinearLayout
    private lateinit var btBox: LinearLayout
    private lateinit var btInfo: TextView
    private lateinit var ipField: EditText
    private lateinit var progressText: TextView
    private lateinit var bar: ProgressBar
    private lateinit var card: LinearLayout
    private lateinit var cardDetail: TextView
    private lateinit var cardPercent: TextView
    private val onTransfer: (Transfers.State) -> Unit = { st -> ui.post { renderTransfer(st) } }
    private lateinit var logText: TextView
    private var tab = 0
    private val logLines = ArrayList<String>()

    // ---- Wi-Fi ----
    private var wifiServer: ServerSocket? = null
    private var wifiOn = false
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var ownName = ""
    private val peers = LinkedHashMap<String, WifiTarget>()
    private val resolveQ = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    // ---- Bluetooth ----
    private var btServer: BluetoothServerSocket? = null
    private var btOn = false

    private var pendingTarget: Target? = null
    private var sharedUris: List<Uri> = emptyList()
    private var sharedText: String? = null
    private lateinit var shareBanner: LinearLayout
    private lateinit var shareInfo: TextView
    private var askDialog: AlertDialog? = null

    private class WifiTarget(val name: String, val host: String, val port: Int) : Target(name + "  (" + host + ")") {
        override fun open(): Conn {
            val s = Socket()
            Proto.tune(s)
            s.connect(InetSocketAddress(host, port), 8000)
            s.soTimeout = 90_000
            return Conn(s.getInputStream(), s.getOutputStream()) { s.close() }
        }
    }

    private inner class BtTarget(val dev: BluetoothDevice, label: String) : Target(label) {
        override fun open(): Conn {
            val ad = btAdapter() ?: throw java.io.IOException(L.t("Нет Bluetooth"))
            try {
                ad.cancelDiscovery()
            } catch (e: Throwable) {
            }
            val s = dev.createInsecureRfcommSocketToServiceRecord(BT_UUID)
            s.connect()
            return Conn(s.inputStream, s.outputStream) { s.close() }
        }
    }

    // =====================================================================
    // Экран
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        CrashLog.offer(this)
        WhatsNew.check(this)
        accent = readAccent()
        try { Updater.auto(this, true, true) } catch (e: Throwable) {}
        val scroll = ScrollView(this)
        scroll.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#17123A"), Color.parseColor("#0D1B2A"), Color.parseColor("#08080F"))
        )
        scroll.isFillViewport = true
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18f), dp(24f), dp(18f), dp(24f))
        root.clipToPadding = false
        root.clipChildren = false
        scroll.addView(root)
        setContentView(scroll)
        Look.appear(this, root)

        val head = LinearLayout(this)
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(dp(4f), dp(8f), dp(4f), dp(4f))
        head.addView(android.widget.ImageView(this).also { it.setImageDrawable(applicationInfo.loadIcon(packageManager)) }, LinearLayout.LayoutParams(dp(52f), dp(52f)))
        val names = LinearLayout(this)
        names.orientation = LinearLayout.VERTICAL
        head.addView(names, LinearLayout.LayoutParams(0, -2, 1f).also { it.marginStart = dp(14f) })
        names.addView(label(L.t("Передача"), 26f, Color.WHITE, true))
        names.addView(label(L.t("Отправляйте файлы и текст между устройствами по Wi‑Fi или Bluetooth. Подойдёт и обычный роутер, и точка доступа с телефона."), 13f, Color.parseColor("#B3FFFFFF"), false))
        root.addView(head)

        // ---- карточка передачи: всегда сверху, видна сразу ----
        card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        card.background = bg(22f, Color.parseColor("#26FFFFFF"))
        val cardTop = LinearLayout(this)
        cardTop.orientation = LinearLayout.HORIZONTAL
        cardTop.gravity = Gravity.CENTER_VERTICAL
        progressText = label("", 16f, Color.WHITE, true)
        progressText.maxLines = 2
        cardTop.addView(progressText, LinearLayout.LayoutParams(0, -2, 1f))
        cardPercent = label("", 22f, accent, true)
        cardTop.addView(cardPercent)
        card.addView(cardTop)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        bar.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        bar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#33FFFFFF"))
        bar.scaleY = 2.2f
        card.addView(bar, LinearLayout.LayoutParams(-1, dp(14f)).also { it.topMargin = dp(10f); it.bottomMargin = dp(6f) })
        cardDetail = label("", 13f, Color.parseColor("#CCFFFFFF"), false)
        card.addView(cardDetail)
        card.isFocusable = true
        card.isClickable = true
        card.setOnClickListener { if ((Transfers.state?.result ?: 0) != 0) card.visibility = View.GONE }
        card.visibility = View.GONE
        root.addView(card, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(14f) })

        shareBanner = LinearLayout(this)
        shareBanner.orientation = LinearLayout.VERTICAL
        shareBanner.setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        shareBanner.background = bg(22f, tint(0x44))
        shareInfo = label("", 16f, Color.WHITE, true)
        shareBanner.addView(shareInfo)
        shareBanner.addView(button(L.t("Отмена")) { clearShared() }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(8f) })
        shareBanner.visibility = View.GONE
        val blp = LinearLayout.LayoutParams(-1, -2)
        blp.topMargin = dp(14f)
        root.addView(shareBanner, blp)

        val tabs = LinearLayout(this)
        tabs.orientation = LinearLayout.HORIZONTAL
        tabs.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        tabs.background = GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = dp(26f).toFloat() }
        tabWifi = tabView(L.t("Отправить")) { showTab(0) }
        tabBt = tabView(L.t("Получить")) { showTab(1) }
        tabs.addView(tabWifi, LinearLayout.LayoutParams(0, dp(46f), 1f))
        tabHist = tabView(L.t("Принятые")) { showTab(2) }
        tabs.addView(tabBt, LinearLayout.LayoutParams(0, dp(46f), 1f))
        tabs.addView(tabHist, LinearLayout.LayoutParams(0, dp(46f), 1f))
        root.addView(tabs, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(18f); it.bottomMargin = dp(8f) })

        wifiPane = buildWifiPane()
        btPane = buildBtPane()
        histPane = buildHistPane()
        root.addView(wifiPane)
        root.addView(btPane)
        root.addView(histPane)

        logText = label("", 14f, Color.parseColor("#CCFFFFFF"), false)
        logText.setPadding(0, dp(12f), 0, 0)
        root.addView(logText)
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Throwable) { "" }
        root.addView(button(L.t("Автоотправка фото и видео на ТВ: ") + AutoSync.label(this)) { showAutoSync() },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(18f) })
        root.addView(button(L.t("Приложения автора")) { Updater.family(this) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        root.addView(button(L.t("Облачная синхронизация: ") + (if (CloudLite.connected(this)) L.t("подключена") else L.t("через общий аккаунт Kino"))) { CloudLite.menu(this) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        root.addView(button(L.f("Проверить обновления (версия {})", ver)) { Updater.run(this, false) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        val betaText = { L.t("Бета-версии: ") + (if (Updater.beta(this)) L.t("вкл.") else L.t("выкл.")) }
        var betaBtn: TextView? = null
        betaBtn = button(betaText()) { Updater.setBeta(this, !Updater.beta(this)); betaBtn?.text = betaText() }
        val kinoText = { L.t("Принятое видео: ") + listOf(L.t("спросить"), L.t("сразу включать в Kino"), L.t("только сохранить"))[kinoMode()] }
        var kinoBtn: TextView? = null
        kinoBtn = button(kinoText()) { getSharedPreferences("kino_open", MODE_PRIVATE).edit().putInt("mode", (kinoMode() + 1) % 3).apply(); kinoBtn?.text = kinoText() }
        if (kinoInstalled()) root.addView(kinoBtn, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        root.addView(betaBtn, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        root.addView(button(L.t("Сообщить об ошибке")) { CrashLog.report(this) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })
        root.addView(label(L.t("Автор и другие приложения: github.com/Izak701/tvhub"), 14f, Color.parseColor("#99FFFFFF"), false).also { v ->
            v.setPadding(0, dp(12f), 0, 0)
            v.paintFlags = v.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            v.isFocusable = true
            v.setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CloudLite.REPO_URL))) } catch (e: Throwable) { toast(CloudLite.REPO_URL) } }
        })
        root.addView(button("Язык / Language / Тіл: " + L.label()) {
            AlertDialog.Builder(this, R.style.FamilyDialog)
                .setTitle("Язык / Language / Тіл")
                .setSingleChoiceItems(L.labels().toTypedArray(), L.index()) { d, i ->
                    d.dismiss()
                    L.set(this, L.CODES[i])
                    recreate()
                }.show()
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10f) })

        if (Build.VERSION.SDK_INT in 23..28 &&
            checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.WRITE_EXTERNAL_STORAGE"), REQ_STORAGE)
        }
        showTab(0)
        handleShare(intent)
        Transfers.listen(onTransfer)
        Transfers.checkInterrupted(this)
        Transfers.state?.let { renderTransfer(it) }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 6)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        if (i == null) return
        val a = i.action
        if (a != Intent.ACTION_SEND && a != Intent.ACTION_SEND_MULTIPLE) return
        val uris = ArrayList<Uri>()
        try {
            if (a == Intent.ACTION_SEND) {
                (i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let { uris.add(it) }
            } else {
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
            }
            val cd = i.clipData
            if (uris.isEmpty() && cd != null) for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { uris.add(it) }
        } catch (e: Throwable) {
        }
        val text = i.getStringExtra(Intent.EXTRA_TEXT)
        i.action = null
        if (uris.isNotEmpty()) {
            sharedUris = uris.distinct()
            sharedText = null
        } else if (!text.isNullOrEmpty()) {
            sharedUris = emptyList()
            sharedText = text
        } else {
            return
        }
        updateBanner()
    }

    private fun updateBanner() {
        val n = sharedUris.size
        if (n > 0) {
            shareInfo.text = L.t("К отправке: ") + (if (n == 1) L.t("1 файл") else L.f("{} файлов", n)) + L.t(".\nВыберите получателя ниже.")
            shareBanner.visibility = View.VISIBLE
        } else if (sharedText != null) {
            shareInfo.text = L.t("К отправке: текст.\nВыберите получателя ниже.")
            shareBanner.visibility = View.VISIBLE
        } else {
            shareBanner.visibility = View.GONE
        }
    }

    private fun clearShared() {
        sharedUris = emptyList()
        sharedText = null
        updateBanner()
    }

    private fun label(t: String, sp: Float, color: Int, bold: Boolean): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = sp
        v.setTextColor(color)
        if (bold) v.setTypeface(null, Typeface.BOLD)
        return v
    }

    private fun bg(radius: Float, base: Int, focusFill: Int = 0): StateListDrawable {
        val s = StateListDrawable()
        val f = GradientDrawable()
        f.orientation = GradientDrawable.Orientation.TL_BR
        f.colors = if (focusFill == 0) intArrayOf(tint(0x73), tint(0x38)) else intArrayOf(focusFill, focusFill)
        f.setStroke(dp(2f), accent)
        f.cornerRadius = dp(radius).toFloat()
        val half = (((base ushr 24) / 2) shl 24) or (base and 0x00FFFFFF)
        val n = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(base, half))
        n.setStroke(dp(1f), Color.parseColor("#1FFFFFFF"))
        n.cornerRadius = dp(radius).toFloat()
        s.addState(intArrayOf(android.R.attr.state_focused), f)
        s.addState(intArrayOf(android.R.attr.state_pressed), f)
        s.addState(intArrayOf(), n)
        return s
    }

    private fun tint(a: Int) = (accent and 0x00FFFFFF) or (a shl 24)

    private fun button(text: String, icon: android.graphics.drawable.Drawable? = null, onClick: () -> Unit): TextView {
        val b = TextView(this)
        b.text = text
        b.textSize = 17f
        b.setTextColor(Color.WHITE)
        b.gravity = Gravity.CENTER_VERTICAL
        b.setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
        b.isFocusable = true
        b.isClickable = true
        b.background = bg(20f, Color.parseColor("#24FFFFFF"))
        b.stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(this, R.animator.family_focus)
        (icon ?: Look.tile(this, text))?.let {
            b.textSize = 16f
            b.text = text.removePrefix("↻").trim()
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(it, null, null, null)
            b.compoundDrawablePadding = dp(14f)
            b.setPadding(dp(14f), dp(13f), dp(16f), dp(13f))
        }
        b.setOnClickListener { onClick() }
        return b
    }

    private fun addBtn(parent: LinearLayout, b: View) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = dp(8f)
        parent.addView(b, lp)
    }

    private fun tabView(text: String, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = 15f
        t.gravity = Gravity.CENTER
        t.isFocusable = true
        t.isClickable = true
        t.setOnClickListener { onClick() }
        return t
    }

    private fun section(parent: LinearLayout, text: String) {
        val l = label(text, 12f, Color.parseColor("#8CFFFFFF"), true)
        l.letterSpacing = 0.08f
        l.setPadding(0, dp(24f), 0, dp(4f))
        parent.addView(l)
    }

    private fun stepCard(title: String, body: String): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        c.background = bg(20f, tint(0x26))
        c.addView(label(title, 17f, Color.WHITE, true))
        val b = label(body, 15f, Color.parseColor("#E6FFFFFF"), false)
        b.setLineSpacing(0f, 1.15f)
        b.setPadding(0, dp(6f), 0, 0)
        c.addView(b)
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = dp(8f)
        c.layoutParams = lp
        return c
    }

    /** Вкладка «Отправить»: устройства по Wi‑Fi и Bluetooth в одном месте. */
    private fun buildWifiPane(): LinearLayout {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        p.addView(stepCard(L.t("Как отправить"), L.t("1. На втором устройстве откройте «Передача» и нажмите «Получить».\n2. Оно появится в списке ниже.\n3. Коснитесь его и выберите, что отправить.")))

        section(p, L.t("WI‑FI — БЫСТРО (рекомендуем)"))
        peersBox = LinearLayout(this)
        peersBox.orientation = LinearLayout.VERTICAL
        p.addView(peersBox)

        section(p, L.t("BLUETOOTH — МЕДЛЕННЕЕ, НО БЕЗ СЕТИ"))
        btInfo = label("", 14f, Color.parseColor("#B3FFFFFF"), false)
        btInfo.setPadding(0, dp(4f), 0, dp(2f))
        p.addView(btInfo)
        btBox = LinearLayout(this)
        btBox.orientation = LinearLayout.VERTICAL
        p.addView(btBox)

        addBtn(p, button(L.t("↻  Обновить список устройств")) { refreshAll() })

        section(p, L.t("НЕ НАХОДИТ УСТРОЙСТВО?"))
        val hint = label(
            L.t("• Оба устройства должны быть в одной Wi‑Fi сети.\n") +
                L.t("• Нет роутера? Включите на одном телефоне «Точку доступа», а второе подключите к ней — работает так же.\n") +
                L.t("• Или введите адрес второго устройства вручную (он написан на его вкладке «Получить»)."),
            14f, Color.parseColor("#B3FFFFFF"), false
        )
        hint.setLineSpacing(0f, 1.15f)
        p.addView(hint)
        ipField = EditText(this)
        ipField.hint = L.t("например 192.168.43.1")
        ipField.setHintTextColor(Color.parseColor("#66FFFFFF"))
        ipField.setTextColor(Color.WHITE)
        ipField.textSize = 18f
        ipField.setSingleLine()
        ipField.setText(getSharedPreferences("p", MODE_PRIVATE).getString("lastip", "") ?: "")
        ipField.inputType = android.text.InputType.TYPE_CLASS_PHONE
        ipField.setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        ipField.background = bg(24f, Color.parseColor("#26FFFFFF"), Color.parseColor("#33FFFFFF"))
        addBtn(p, ipField)
        addBtn(p, button(L.t("Отправить на этот адрес…")) {
            val ip = ipField.text.toString().trim()
            if (ip.isEmpty()) {
                toast(L.t("Введите адрес получателя"))
            } else {
                getSharedPreferences("p", MODE_PRIVATE).edit().putString("lastip", ip).apply()
                chooseWhat(WifiTarget(ip, ip, PORT))
            }
        })
        return p
    }

    /** Вкладка «Получить»: одна кнопка включает приём сразу по Wi‑Fi и Bluetooth. */
    private fun buildBtPane(): LinearLayout {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        p.addView(stepCard(L.t("Как получить"), L.t("1. Нажмите большую кнопку ниже.\n2. На втором устройстве откройте «Отправить» и выберите это устройство.\n3. Когда придёт запрос — нажмите «Принять».")))
        masterBtn = button(L.t("Включить приём")) { toggleAllReceive() }
        masterBtn.setCompoundDrawablesRelative(null, null, null, null)
        masterBtn.background = bg(24f, tint(0x80))
        masterBtn.textSize = 20f
        masterBtn.gravity = Gravity.CENTER
        masterBtn.setPadding(dp(18f), dp(22f), dp(18f), dp(22f))
        addBtn(p, masterBtn)
        addrText = label("", 15f, Color.WHITE, false)
        addrText.setLineSpacing(0f, 1.15f)
        addrText.setPadding(0, dp(12f), 0, dp(4f))
        p.addView(addrText)

        section(p, L.t("ЕСЛИ НЕТ РОУТЕРА"))
        val hint = label(
            L.t("Включите на одном телефоне «Точку доступа» (раздача Wi‑Fi), а второе устройство подключите к ней. ") +
                L.t("Дальше всё так же: здесь «Получить», там «Отправить»."),
            14f, Color.parseColor("#B3FFFFFF"), false
        )
        hint.setLineSpacing(0f, 1.15f)
        p.addView(hint)

        section(p, "BLUETOOTH")
        btRecvInfo = label(L.t("Для связи по Bluetooth сначала сопрягите устройства."), 14f, Color.parseColor("#B3FFFFFF"), false)
        p.addView(btRecvInfo)
        addBtn(p, button(L.t("Сопрячь устройства (настройки Bluetooth)")) { openBtSettings() })
        addBtn(p, button(L.t("Показать меня по Bluetooth (2 мин)")) { makeDiscoverable() })

        section(p, L.t("ОТДЕЛЬНО (для опытных)"))
        wifiRecvBtn = button(L.t("Только Wi‑Fi: включить")) { toggleWifiReceive() }
        addBtn(p, wifiRecvBtn)
        btRecvBtn = button(L.t("Только Bluetooth: включить")) { toggleBtReceive() }
        addBtn(p, btRecvBtn)
        return p
    }

    private fun refreshAll() {
        restartDiscovery()
        scanSubnet()
        refreshBt()
    }

    private fun toggleAllReceive() {
        if (wifiOn || btOn) {
            if (wifiOn) stopWifiReceive()
            if (btOn) stopBtReceive()
        } else {
            startWifiReceive()
            val ad = btAdapter()
            if (ad != null && hasBtPerm() && ad.isEnabled) startBtReceive()
            else btRecvInfo.text = L.t("Bluetooth не включён или нет разрешения — приём идёт только по Wi‑Fi.")
        }
        updateMaster()
    }

    private fun updateMaster() {
        if (!::masterBtn.isInitialized) return
        val on = wifiOn || btOn
        masterBtn.text = if (on) L.t("Приём включён ✓\n(нажмите, чтобы выключить)") else L.t("Включить приём")
        masterBtn.setTextColor(Color.WHITE)
        masterBtn.background = bg(24f, if (on) Color.parseColor("#802FB36A") else tint(0x99))
    }

    // ---- поиск по подсети: нужен, когда одно устройство раздаёт Wi‑Fi (там обычный поиск часто молчит) ----
    private var scanning = false

    private fun scanSubnet() {
        if (scanning) return
        val ip = myIp() ?: return
        val prefix = ip.substringBeforeLast('.', "")
        if (prefix.isEmpty()) return
        scanning = true
        renderPeers()
        thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(40)
            for (i in 1..254) {
                val h = "${prefix}.${i}"
                if (h == ip) continue
                pool.execute {
                    val name = Proto.probe(h, PORT)
                    if (name != null) ui.post {
                        if (peers.values.none { it.host == h }) {
                            peers["scan:${h}"] = WifiTarget(name, h, PORT)
                            renderPeers()
                        }
                    }
                }
            }
            pool.shutdown()
            try {
                pool.awaitTermination(25, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: Throwable) {
            }
            scanning = false
            ui.post { renderPeers() }
        }
    }

    private fun showTab(i: Int) {
        tab = i
        wifiPane.visibility = if (i == 0) View.VISIBLE else View.GONE
        btPane.visibility = if (i == 1) View.VISIBLE else View.GONE
        histPane.visibility = if (i == 2) View.VISIBLE else View.GONE
        for ((k, t) in listOf(tabWifi, tabBt, tabHist).withIndex()) {
            val on = k == i
            t.background = StateListDrawable().also { s ->
                fun fill(a: Int, b: Int, ring: Int) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a, b)).apply { cornerRadius = dp(23f).toFloat(); if (ring != 0) setStroke(dp(2f), ring) }
                s.addState(intArrayOf(android.R.attr.state_focused), if (on) fill(accent, tint(0xB3), Color.WHITE) else fill(tint(0x66), tint(0x33), accent))
                s.addState(intArrayOf(), if (on) fill(accent, tint(0xB3), 0) else fill(0, 0, 0))
            }
            t.setTextColor(if (on) Look.onAccent(accent) else Color.parseColor("#B3FFFFFF"))
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        if (i == 0) {
            startDiscovery()
            scanSubnet()
            if (hasBtPerm()) refreshBt() else btInfo.text = L.t("Нажмите «Обновить список», чтобы показать устройства Bluetooth.")
        } else if (i == 1) {
            stopDiscovery()
            updateAddr()
            updateMaster()
        } else {
            stopDiscovery()
            refreshHist()
        }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun log(msg: String) {
        ui.post {
            logLines.add(0, msg)
            while (logLines.size > 8) logLines.removeAt(logLines.size - 1)
            logText.text = logLines.joinToString("\n")
        }
    }

    private fun keepOn() {
        updateMaster()
        if (wifiOn || btOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // =====================================================================
    // TransferUi
    // =====================================================================

    override fun ask(from: String, name: String, size: Long, isText: Boolean): Boolean {
        val trusted = getSharedPreferences("trust", MODE_PRIVATE).getStringSet("from", emptySet()) ?: emptySet()
        if (from in trusted) {  // «Принимать всегда» — без вопроса (например, автоотправка фото)
            Transfers.receiving.set(true)
            Transfers.begin(this, if (isText) L.t("Приём текста") else L.f("Приём: {}", name), size)
            return true
        }
        val latch = CountDownLatch(1)
        val res = AtomicBoolean(false)
        ui.post {
            if (isFinishing) {
                latch.countDown()
            } else {
                val what = if (isText) L.t("текстовое сообщение") else L.f("файл «{}» ({})", name, Proto.fmt(size))
                askDialog = AlertDialog.Builder(this, R.style.FamilyDialog)
                    .setTitle(L.t("Входящая передача"))
                    .setMessage(L.f("{} хочет отправить вам {}.", from, what))
                    .setCancelable(false)
                    .setPositiveButton(L.t("Принять")) { _, _ ->
                        res.set(true)
                        latch.countDown()
                    }
                    .setNegativeButton(L.t("Отказать")) { _, _ -> latch.countDown() }
                    .setNeutralButton(L.t("Всегда от него")) { _, _ ->
                        val sp = getSharedPreferences("trust", MODE_PRIVATE)
                        sp.edit().putStringSet("from", (sp.getStringSet("from", emptySet()) ?: emptySet()) + from).apply()
                        res.set(true)
                        latch.countDown()
                    }
                    .show()
            }
        }
        latch.await(60, TimeUnit.SECONDS)
        ui.post { askDialog?.dismiss() }
        if (res.get()) {
            Transfers.receiving.set(true)
            Transfers.begin(this, if (isText) L.t("Приём текста") else L.f("Приём: {}", name), size)
        }
        return res.get()
    }

    override fun resumed(from: String, name: String, size: Long, offset: Long) {
        Transfers.receiving.set(true)
        Transfers.begin(this, L.f("Приём: {}", name), size)
        log(L.f("↻ Докачка «{}» от {} с {}", name, from, Proto.fmt(offset)))
    }

    override fun progress(label: String, done: Long, total: Long) {
        Transfers.progress(label, done, total)
    }

    /** Карточка передачи: шкала, проценты, скорость, сколько осталось, итог. */
    private fun renderTransfer(st: Transfers.State) {
        if (isFinishing) return
        card.visibility = View.VISIBLE
        progressText.text = when (st.result) {
            1 -> L.t("✓ Передача завершена")
            2 -> L.t("✗ Передача прервана")
            else -> st.label
        }
        bar.progress = if (st.total > 0) (st.done * 1000 / st.total).toInt() else if (st.result == 1) 1000 else 0
        val col = when (st.result) { 1 -> Color.parseColor("#00E676"); 2 -> Color.parseColor("#FF5252"); else -> accent }
        bar.progressTintList = android.content.res.ColorStateList.valueOf(col)
        cardPercent.setTextColor(col)
        cardPercent.text = when (st.result) { 1 -> "100%"; 2 -> if (st.total > 0) "${st.percent}%" else ""; else -> "${st.percent}%" }
        cardDetail.text = when (st.result) {
            0 -> listOf(
                Proto.fmt(st.done) + L.t(" из ") + Proto.fmt(st.total),
                if (st.speed > 1) Transfers.fmtSpeed(st.speed) else "",
                Transfers.fmtEta(st.etaSec).let { if (it.isEmpty()) "" else L.t("осталось ") + it }
            ).filter { it.isNotEmpty() }.joinToString("  ·  ") + "\n" + L.t("Можно выйти из приложения — передача продолжится, итог придёт в уведомлении.")
            else -> st.message + "\n" + L.t("Нажмите, чтобы скрыть")
        }
    }

    override fun received(name: String, size: Long, uri: String, where: String) {
        if (Transfers.receiving.get() == true) {
            Transfers.receiving.set(false)
            Transfers.end(true, L.f("Получено: {} ({}) → {}", name, Proto.fmt(size), where))
        }
        log(L.f("✓ Получено: {} ({}) → {}", name, Proto.fmt(size), where))
        addHistory(name, size, uri, where)
        ui.post {
            toast(L.f("Получено: {}\nПапка: {}", name, where))
            if (tab == 2) refreshHist()
            offerLauncher(name, uri)
            videoToKino(name, uri)
        }
    }

    override fun receivedText(text: String, from: String) {
        if (Transfers.receiving.get() == true) {
            Transfers.receiving.set(false)
            Transfers.end(true, L.f("Получен текст от {}", from))
        }
        log(L.f("✓ Получен текст от {}", from))
        val link = Regex("""https?://\S+""").find(text)?.value
        ui.post {
            if (isFinishing) return@post
            val b = AlertDialog.Builder(this, R.style.FamilyDialog)
            if (link != null) b.setNeutralButton(L.t("Открыть")) { _, _ -> openLink(link) }
            b
                .setTitle(L.f("Текст от {}", from))
                .setMessage(text)
                .setPositiveButton(L.t("Копировать")) { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(L.t("Передача"), text))
                    toast(L.t("Скопировано"))
                }
                .setNegativeButton(L.t("Закрыть"), null)
                .show()
        }
    }

    override fun error(msg: String) {
        if (Transfers.receiving.get() == true) {
            Transfers.receiving.set(false)
            Transfers.end(false, msg)
        }
        log("✗ ${msg}")
    }

    // =====================================================================
    // Отправка
    // =====================================================================

    private fun chooseWhat(t: Target) {
        val su = sharedUris
        val st = sharedText
        if (su.isNotEmpty() || st != null) {
            clearShared()
            if (su.isNotEmpty()) sendFiles(t, su) else sendText(t, st ?: "")
            return
        }
        AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(t.label)
            .setItems(
                (listOf(L.t("Мои файлы: приложения, фото, видео, музыка"), L.t("Файл из другого приложения"), L.t("Написать текст")) +
                    (if (clipText().isNotEmpty()) listOf(L.t("Отправить скопированный текст")) else emptyList())).toTypedArray()
            ) { _, which ->
                when (which) {
                    0 -> Library(this, accent).show({ list -> sendItems(t, list) }, { pickSystem(t) })
                    1 -> pickSystem(t)
                    2 -> askText(t)
                    else -> sendText(t, clipText())
                }
            }
            .show()
    }

    private fun pickSystem(t: Target) {
        pendingTarget = t
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            startActivityForResult(i, REQ_FILE)
        } catch (e: Throwable) {
            toast(L.t("Нет приложения для выбора файлов"))
        }
    }

    private fun sendItems(t: Target, items: List<LibItem>) {
        thread {
            for (it0 in items) {
                var c: Conn? = null
                try {
                    log(L.f("Отправка «{}» → {}…", it0.sendName, t.label))
                    Transfers.begin(this, L.f("Отправка: {}", it0.sendName), it0.size)
                    Proto.sendRetry(t, it0.sendName, it0.size, { it0.open(contentResolver) },
                        L.f("Отправка: {}", it0.sendName), this) { n -> log(L.f("Связь оборвалась, докачка (попытка {})…", n)) }
                    log(L.f("✓ Отправлено: {}", it0.sendName))
                    Transfers.end(true, L.f("Отправлено: {} → {}", it0.sendName, t.label))
                } catch (e: Throwable) {
                    log(L.t("✗ Не отправлено: ") + (e.message ?: e.javaClass.simpleName))
                    Transfers.end(false, L.f("Не отправлено «{}»: {}", it0.sendName, e.message ?: e.javaClass.simpleName))
                } finally {
                    c?.close()
                }
            }
        }
    }

    /** Текст из буфера обмена (на ТВ вставить вручную нельзя, поэтому берём сами). */
    private fun clipText(): String = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val c = cm.primaryClip
        if (c != null && c.itemCount > 0) c.getItemAt(0).coerceToText(this)?.toString()?.trim() ?: "" else ""
    } catch (e: Throwable) {
        ""
    }

    private fun askText(t: Target) {
        val et = EditText(this)
        et.setTextColor(Color.WHITE)
        et.minLines = 3
        et.gravity = Gravity.TOP
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val clip = clipText()
        if (clip.isNotEmpty()) {
            val plate = TextView(this)
            plate.text = L.t("📋 Скопированный текст — нажмите, чтобы вставить:\n") + (if (clip.length > 90) clip.take(90) + "…" else clip)
            plate.textSize = 14f
            plate.setTextColor(Color.WHITE)
            plate.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            val bg = GradientDrawable()
            bg.setColor(Color.parseColor("#33FFFFFF"))
            bg.setStroke(dp(2f), accent)
            bg.cornerRadius = dp(14f).toFloat()
            plate.background = bg
            plate.isFocusable = true
            plate.isClickable = true
            plate.setOnClickListener { et.setText(clip); et.setSelection(clip.length) }
            box.addView(plate)
        }
        box.addView(et)
        box.setPadding(dp(16f), dp(8f), dp(16f), 0)
        AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(L.t("Текст для отправки"))
            .setView(box)
            .setPositiveButton(L.t("Отправить")) { _, _ ->
                val s = et.text.toString()
                if (s.isNotEmpty()) sendText(t, s)
            }
            .setNegativeButton(L.t("Отмена"), null)
            .show()
    }

    private fun sendText(t: Target, text: String) {
        thread {
            var c: Conn? = null
            try {
                log(L.f("Отправка текста → {}…", t.label))
                val bytes = text.toByteArray(Charsets.UTF_8)
                if (bytes.size > 1_000_000) throw java.io.IOException(L.t("Текст слишком длинный"))
                Transfers.begin(this, L.t("Отправка текста"), bytes.size.toLong())
                c = t.open()
                Proto.send(c, 1, "text", bytes.size.toLong(), java.io.ByteArrayInputStream(bytes), L.t("Текст"), this)
                log(L.t("✓ Текст отправлен"))
                Transfers.end(true, L.f("Текст отправлен → {}", t.label))
            } catch (e: Throwable) {
                log(L.t("✗ Не отправлено: ") + (e.message ?: e.javaClass.simpleName))
                if (Transfers.active > 0) Transfers.end(false, L.t("Текст не отправлен: ") + (e.message ?: e.javaClass.simpleName))
            } finally {
                c?.close()
            }
        }
    }

    private fun sendFiles(t: Target, uris: List<Uri>) {
        thread {
            for (u in uris) {
                var c: Conn? = null
                var begun = false
                var fname = ""
                try {
                    val (name, size) = Storage.meta(this, u)
                    fname = name
                    if (size < 0) throw java.io.IOException(L.f("Не удалось узнать размер файла {}", name))
                    log(L.f("Отправка «{}» → {}…", name, t.label))
                    contentResolver.openInputStream(u)?.close() ?: throw java.io.IOException(L.f("Не удалось открыть {}", name))
                    Transfers.begin(this, L.f("Отправка: {}", name), size)
                    begun = true
                    Proto.sendRetry(t, name, size, {
                        contentResolver.openInputStream(u) ?: throw java.io.IOException(L.f("Не удалось открыть {}", name))
                    }, L.f("Отправка: {}", name), this) { n -> log(L.f("Связь оборвалась, докачка (попытка {})…", n)) }
                    log(L.f("✓ Отправлено: {}", name))
                    Transfers.end(true, L.f("Отправлено: {} → {}", name, t.label))
                    begun = false
                } catch (e: Throwable) {
                    log(L.t("✗ Не отправлено: ") + (e.message ?: e.javaClass.simpleName))
                    if (begun) Transfers.end(false, L.f("Не отправлено «{}»: {}", fname, e.message ?: e.javaClass.simpleName))
                } finally {
                    c?.close()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (CloudLite.onResult(this, requestCode, resultCode, data)) return
        if (requestCode == REQ_FILE && resultCode == RESULT_OK && data != null) {
            val list = ArrayList<Uri>()
            data.data?.let { list.add(it) }
            val cd = data.clipData
            if (cd != null) for (i in 0 until cd.itemCount) list.add(cd.getItemAt(i).uri)
            val t = pendingTarget
            if (t != null && list.isNotEmpty()) sendFiles(t, list.distinct())
        }
        if (requestCode == REQ_ENABLE) refreshBt()
    }

    // =====================================================================
    // Wi‑Fi: приём и поиск устройств в общей сети
    // =====================================================================

    private fun myIp(): String? {
        try {
            var best: String? = null
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) {
                    val h = a.hostAddress ?: continue
                    if (a.isSiteLocalAddress && !h.contains(':')) {
                        if (ni.name.startsWith("wlan") || ni.name.startsWith("eth") || ni.name.startsWith("ap") || ni.name.startsWith("swlan")) return h
                        if (best == null) best = h
                    }
                }
            }
            return best
        } catch (e: Throwable) {
            return null
        }
    }

    private fun updateAddr() {
        val ip = myIp()
        addrText.text = if (ip == null) L.t("Нет подключения к Wi‑Fi. Подключитесь к сети или к точке доступа второго устройства.")
        else L.f("Адрес этого устройства: {}\nЕсли второе устройство не видит это — введите этот адрес у него вручную.", ip)
    }

    private fun toggleWifiReceive() {
        if (wifiOn) stopWifiReceive() else startWifiReceive()
    }

    private fun startWifiReceive() {
        if (wifiOn) return
        wifiOn = true
        wifiRecvBtn.text = L.t("Только Wi‑Fi: приём включён ✓")
        wifiRecvBtn.setTextColor(accent)
        keepOn()
        thread {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(PORT))
                wifiServer = ss
                ui.post { registerNsd() }
                while (wifiOn) {
                    val s = ss.accept()
                    Proto.tune(s)
                    s.soTimeout = 30_000
                    thread {
                        val from = s.inetAddress?.hostAddress ?: L.t("устройство")
                        Proto.receive(Conn(s.getInputStream(), s.getOutputStream()) { s.close() }, from, this, this)
                    }
                }
            } catch (e: Throwable) {
                if (wifiOn) {
                    log(L.t("✗ Приём Wi‑Fi: ") + (e.message ?: e.javaClass.simpleName))
                    ui.post { stopWifiReceive() }
                }
            }
        }
    }

    private fun stopWifiReceive() {
        wifiOn = false
        try {
            wifiServer?.close()
        } catch (e: Throwable) {
        }
        wifiServer = null
        unregisterNsd()
        wifiRecvBtn.text = L.t("Только Wi‑Fi: включить")
        wifiRecvBtn.setTextColor(Color.WHITE)
        keepOn()
    }

    private fun nsdMgr(): NsdManager? {
        if (nsd == null) nsd = getSystemService(Context.NSD_SERVICE) as? NsdManager
        return nsd
    }

    private fun registerNsd() {
        val m = nsdMgr() ?: return
        try {
            val info = NsdServiceInfo()
            info.serviceName = "Peredacha-" + (Build.MODEL ?: "device").replace(Regex("[^A-Za-z0-9]"), "")
            info.serviceType = SERVICE
            info.port = PORT
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {
                    ownName = i.serviceName
                }

                override fun onRegistrationFailed(i: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, errorCode: Int) {}
            }
            regListener = l
            m.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Throwable) {
            log(L.t("Автопоиск недоступен, используйте адрес вручную"))
        }
    }

    private fun unregisterNsd() {
        try {
            regListener?.let { nsdMgr()?.unregisterService(it) }
        } catch (e: Throwable) {
        }
        regListener = null
    }

    private fun startDiscovery() {
        if (discListener != null) return
        val m = nsdMgr() ?: return
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (multicast == null) multicast = wm?.createMulticastLock("peredacha")
            multicast?.setReferenceCounted(false)
            multicast?.acquire()
        } catch (e: Throwable) {
        }
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discListener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(s: NsdServiceInfo) {
                if (s.serviceName == ownName) return
                synchronized(resolveQ) { resolveQ.addLast(s) }
                resolveNext()
            }

            override fun onServiceLost(s: NsdServiceInfo) {
                ui.post {
                    peers.remove(s.serviceName)
                    renderPeers()
                }
            }
        }
        discListener = l
        try {
            m.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Throwable) {
            discListener = null
        }
    }

    private fun resolveNext() {
        var next: NsdServiceInfo? = null
        synchronized(resolveQ) {
            if (!resolving && resolveQ.isNotEmpty()) {
                resolving = true
                next = resolveQ.removeFirst()
            }
        }
        val s = next ?: return
        try {
            nsdMgr()?.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, errorCode: Int) {
                    done()
                }

                override fun onServiceResolved(i: NsdServiceInfo) {
                    val h = i.host?.hostAddress
                    if (h != null && i.serviceName != ownName) {
                        ui.post {
                            peers[i.serviceName] = WifiTarget(
                                i.serviceName.removePrefix("Peredacha-"), h, i.port
                            )
                            renderPeers()
                        }
                    }
                    done()
                }

                private fun done() {
                    synchronized(resolveQ) { resolving = false }
                    resolveNext()
                }
            })
        } catch (e: Throwable) {
            synchronized(resolveQ) { resolving = false }
        }
    }

    private fun stopDiscovery() {
        try {
            discListener?.let { nsdMgr()?.stopServiceDiscovery(it) }
        } catch (e: Throwable) {
        }
        discListener = null
        try {
            multicast?.release()
        } catch (e: Throwable) {
        }
        synchronized(resolveQ) {
            resolveQ.clear()
            resolving = false
        }
    }

    private fun restartDiscovery() {
        stopDiscovery()
        peers.clear()
        renderPeers()
        updateAddr()
        ui.postDelayed({ if (tab == 0) startDiscovery() }, 400)
    }

    private fun renderPeers() {
        peersBox.removeAllViews()
        if (peers.isEmpty()) {
            val l = label(if (scanning) L.t("Ищу устройства…") else L.t("Пока никого не нашли. Проверьте, что на втором устройстве открыто «Получить» и включён приём."), 14f, Color.parseColor("#99FFFFFF"), false)
            l.setPadding(0, dp(6f), 0, 0)
            peersBox.addView(l)
            return
        }
        for (p in peers.values) addBtn(peersBox, button(p.label, Look.phone(this)) { chooseWhat(p) })
    }

    // =====================================================================
    // Bluetooth
    // =====================================================================

    private fun btAdapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasBtPerm(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED

    private fun askBtPerm(): Boolean {
        if (hasBtPerm()) return false
        requestPermissions(
            arrayOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE"),
            REQ_BTPERM
        )
        return true
    }

    private fun refreshBt() {
        btBox.removeAllViews()
        val ad = btAdapter()
        if (ad == null) {
            btInfo.text = L.t("На этом устройстве нет Bluetooth.")
            return
        }
        if (askBtPerm()) {
            btInfo.text = L.t("Разрешите доступ к Bluetooth в появившемся окне.")
            return
        }
        if (!ad.isEnabled) {
            btInfo.text = L.t("Bluetooth выключен.")
            addBtn(btBox, button(L.t("Включить Bluetooth")) {
                try {
                    startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE)
                } catch (e: Throwable) {
                    openBtSettings()
                }
            })
            return
        }
        btInfo.text = L.t("Устройства, уже сопряжённые с этим. Новое сопрягите на вкладке «Получить».")
        val list = try {
            ad.bondedDevices.toList()
        } catch (e: SecurityException) {
            emptyList()
        }
        if (list.isEmpty()) {
            val l = label(L.t("Сопряжённых устройств нет."), 14f, Color.parseColor("#80FFFFFF"), false)
            l.setPadding(0, dp(6f), 0, 0)
            btBox.addView(l)
        }
        for (d in list) {
            val nm = try {
                d.name ?: d.address
            } catch (e: SecurityException) {
                d.address
            }
            addBtn(btBox, button(nm + "  (" + d.address + ")", Look.bt(this)) { chooseWhat(BtTarget(d, nm)) })
        }
    }

    private fun toggleBtReceive() {
        if (btOn) stopBtReceive() else startBtReceive()
    }

    private fun startBtReceive() {
        val ad = btAdapter()
        if (ad == null) {
            toast(L.t("Нет Bluetooth"))
            return
        }
        if (askBtPerm()) return
        if (!ad.isEnabled) {
            refreshBt()
            return
        }
        btOn = true
        btRecvBtn.text = L.t("Только Bluetooth: приём включён ✓")
        btRecvBtn.setTextColor(accent)
        keepOn()
        thread {
            try {
                val ss = ad.listenUsingInsecureRfcommWithServiceRecord("Peredacha", BT_UUID)
                btServer = ss
                while (btOn) {
                    val s = ss.accept()
                    thread {
                        val from = try {
                            s.remoteDevice.name ?: s.remoteDevice.address
                        } catch (e: Throwable) {
                            L.t("устройство")
                        }
                        Proto.receive(Conn(s.inputStream, s.outputStream) { s.close() }, from, this, this)
                    }
                }
            } catch (e: Throwable) {
                if (btOn) {
                    log(L.t("✗ Приём Bluetooth: ") + (e.message ?: e.javaClass.simpleName))
                    ui.post { stopBtReceive() }
                }
            }
        }
    }

    private fun stopBtReceive() {
        btOn = false
        try {
            btServer?.close()
        } catch (e: Throwable) {
        }
        btServer = null
        btRecvBtn.text = L.t("Только Bluetooth: включить")
        btRecvBtn.setTextColor(Color.WHITE)
        keepOn()
    }

    private fun makeDiscoverable() {
        if (askBtPerm()) return
        try {
            val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
            startActivityForResult(i, REQ_DISC)
        } catch (e: Throwable) {
            openBtSettings()
        }
    }

    private fun openBtSettings() {
        val list = listOf(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
            Intent("android.settings.BLUETOOTH_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in list) {
            try {
                startActivity(i)
                return
            } catch (e: Throwable) {
            }
        }
        toast(L.t("Не удалось открыть настройки"))
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BTPERM && tab == 0) refreshBt()
    }

    // =====================================================================
    // Принятые файлы: список, просмотр внутри приложения, переход к папке
    // =====================================================================

    private class Item(val name: String, val size: Long, val uri: String, val where: String, val time: Long)

    private fun history(): MutableList<Item> {
        return try {
            val a = JSONArray(getSharedPreferences("p", MODE_PRIVATE).getString("hist", "[]"))
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Item(o.getString("n"), o.getLong("s"), o.getString("u"), o.optString("w", ""), o.getLong("t"))
            }.toMutableList()
        } catch (e: Throwable) {
            ArrayList()
        }
    }

    private fun saveHistory(l: List<Item>) {
        val a = JSONArray()
        l.take(100).forEach {
            a.put(JSONObject().put("n", it.name).put("s", it.size).put("u", it.uri).put("w", it.where).put("t", it.time))
        }
        getSharedPreferences("p", MODE_PRIVATE).edit().putString("hist", a.toString()).apply()
    }

    private fun addHistory(name: String, size: Long, uri: String, where: String) {
        val l = history()
        l.add(0, Item(name, size, uri, where, System.currentTimeMillis()))
        saveHistory(l)
    }

    private fun buildHistPane(): LinearLayout {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        p.visibility = View.GONE
        addBtn(p, button(L.t("Открыть папку с принятыми файлами")) { openFolder() })
        section(p, L.t("ПРИНЯТЫЕ ФАЙЛЫ (нажмите, чтобы посмотреть)"))
        histBox = LinearLayout(this)
        histBox.orientation = LinearLayout.VERTICAL
        p.addView(histBox)
        return p
    }

    private fun refreshHist() {
        histBox.removeAllViews()
        val l = history()
        if (l.isEmpty()) {
            val t = label(L.t("Пока ничего не принято."), 14f, Color.parseColor("#80FFFFFF"), false)
            t.setPadding(0, dp(6f), 0, 0)
            histBox.addView(t)
            return
        }
        val df = SimpleDateFormat("d MMM, HH:mm", Locale("ru"))
        for (it in l) {
            val b = button(it.name + "\n" + Proto.fmt(it.size) + "  ·  " + df.format(Date(it.time)), Look.file(this, isImage(it.name), isVideo(it.name))) { fileActions(it) }
            b.setLineSpacing(0f, 1.1f)
            addBtn(histBox, b)
        }
    }

    private fun extOf(name: String) = name.substringAfterLast('.', "").lowercase()

    private fun isImage(name: String) = extOf(name) in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    private fun isTextFile(name: String) =
        extOf(name) in listOf("txt", "log", "csv", "json", "xml", "md", "html", "htm", "ini", "conf", "m3u", "m3u8", "srt", "kt", "java", "py")

    private fun fileActions(it: Item) {
        val canView = isImage(it.name) || isTextFile(it.name)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (canView) {
            labels.add(L.t("Посмотреть здесь"))
            acts.add { preview(it) }
        }
        val kind = launcherKind(it.name)
        if (kind != null && launcherInstalled()) {
            labels.add(if (kind == "m3u") L.t("Добавить плейлист в лаунчер") else L.t("Применить в лаунчере"))
            acts.add { sendToLauncher(it.uri, kind) }
        }
        if (isVideo(it.name) && kinoInstalled()) {
            labels.add(L.t("Смотреть в Kino"))
            acts.add { playInKino(it.name, it.uri) }
        }
        labels.add(L.t("Открыть в другом приложении"))
        acts.add { openExternal(it) }
        labels.add(L.t("Показать в папке"))
        acts.add { openFolder() }
        labels.add(L.t("Убрать из списка"))
        acts.add {
            val l = history()
            l.removeAll { x -> x.uri == it.uri && x.time == it.time }
            saveHistory(l)
            refreshHist()
        }
        AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(it.name)
            .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
            .show()
    }

    private fun preview(it: Item) {
        val uri = Uri.parse(it.uri)
        if (isImage(it.name)) {
            thread {
                var bmp: Bitmap? = null
                try {
                    val o = BitmapFactory.Options()
                    o.inJustDecodeBounds = true
                    contentResolver.openInputStream(uri)?.use { s -> BitmapFactory.decodeStream(s, null, o) }
                    var sample = 1
                    while (o.outWidth / sample > 2048 || o.outHeight / sample > 2048) sample *= 2
                    val o2 = BitmapFactory.Options()
                    o2.inSampleSize = sample
                    contentResolver.openInputStream(uri)?.use { s -> bmp = BitmapFactory.decodeStream(s, null, o2) }
                } catch (e: Throwable) {
                }
                ui.post {
                    val b = bmp
                    if (b == null) {
                        missing(it)
                        return@post
                    }
                    val d = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                    val iv = ImageView(this)
                    iv.setImageBitmap(b)
                    iv.scaleType = ImageView.ScaleType.FIT_CENTER
                    iv.setBackgroundColor(Color.BLACK)
                    iv.isFocusable = true
                    iv.setOnClickListener { d.dismiss() }
                    d.setContentView(iv)
                    d.setOnDismissListener { iv.setImageDrawable(null) }
                    d.show()
                    toast(L.t("Нажмите на картинку, чтобы закрыть"))
                }
            }
        } else {
            thread {
                var text: String? = null
                try {
                    contentResolver.openInputStream(uri)?.use { s ->
                        val buf = ByteArray(200_000)
                        var n = 0
                        while (n < buf.size) {
                            val r = s.read(buf, n, buf.size - n)
                            if (r < 0) break
                            n += r
                        }
                        text = String(buf, 0, n, Charsets.UTF_8)
                    }
                } catch (e: Throwable) {
                }
                ui.post {
                    val t = text
                    if (t == null) {
                        missing(it)
                        return@post
                    }
                    val tv = TextView(this)
                    tv.text = t
                    tv.setTextColor(Color.WHITE)
                    tv.typeface = Typeface.MONOSPACE
                    tv.textSize = 13f
                    tv.setTextIsSelectable(true)
                    tv.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
                    val sv = ScrollView(this)
                    sv.addView(tv)
                    AlertDialog.Builder(this, R.style.FamilyDialog)
                        .setTitle(it.name)
                        .setView(sv)
                        .setPositiveButton(L.t("Закрыть"), null)
                        .show()
                }
            }
        }
    }

    private fun launcherKind(name: String): String? {
        val e = extOf(name)
        if (e == "m3u" || e == "m3u8") return "m3u"
        if (e == "json" && name.lowercase().contains("launcher")) return "backup"
        return null
    }

    // ---------- принятое видео → Kino ----------

    private fun isVideo(name: String) = extOf(name) in listOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "3gp", "wmv", "flv", "mpg", "mpeg")
    private fun kinoInstalled() = runCatching { packageManager.getPackageInfo("com.kino.app", 0) }.isSuccess

    /** 0 — спросить, 1 — сразу включить, 2 — ничего */
    private fun kinoMode() = getSharedPreferences("kino_open", MODE_PRIVATE).getInt("mode", 0)
    private var lastVideoAt = 0L

    private fun videoToKino(name: String, uri: String) {
        if (!isVideo(name) || kinoMode() == 2 || !kinoInstalled()) return
        // пришло несколько видео подряд (или автоотправка галереи) — не перебиваем то, что уже включили
        val now = System.currentTimeMillis(); val again = now - lastVideoAt < 30_000; lastVideoAt = now
        if (again) return
        if (kinoMode() == 1) { playInKino(name, uri); return }
        if (isFinishing || !hasWindowFocus()) return
        val d = AlertDialog.Builder(this, R.style.FamilyDialog).setTitle(L.t("Включить в Kino?")).setMessage(name)
            .setPositiveButton(L.t("Смотреть")) { _, _ -> playInKino(name, uri) }
            .setNeutralButton(L.t("Всегда включать сразу")) { _, _ -> getSharedPreferences("kino_open", MODE_PRIVATE).edit().putInt("mode", 1).apply(); playInKino(name, uri) }
            .setNegativeButton(L.t("Нет"), null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun playInKino(name: String, uri: String) {
        val i = Intent().setClassName("com.kino.app", "com.kino.app.ui.PlayerActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putStringArrayListExtra("uris", arrayListOf(uri)).putStringArrayListExtra("names", arrayListOf(name)).putExtra("index", 0)
        if (uri.startsWith("content")) runCatching { grantUriPermission("com.kino.app", Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        if (hasWindowFocus()) { runCatching { startActivity(i) }.onFailure { toast(L.t("Не удалось открыть Kino")) }; return }
        // Передача свёрнута: Android не даёт фоновому приложению открывать окна — просим лаунчер
        if (launcherInstalled()) sendBroadcast(Intent("com.example.tvlauncher.START_KINO").setPackage("com.example.tvlauncher").putExtra("play", i))
    }

    /** Ссылка с телефона: видео и сайты — в Kino (плеер или встроенный браузер), иначе — в браузер. */
    private fun openLink(url: String) {
        try {
            startActivity(Intent("com.kino.app.OPEN").setPackage("com.kino.app").putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Throwable) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Throwable) { toast(L.t("Нечем открыть ссылку")) }
        }
    }

    private fun showAutoSync() {
        if (AutoSync.on(this)) {
            AlertDialog.Builder(this, R.style.FamilyDialog)
                .setTitle(L.t("Автоотправка фото и видео"))
                .setMessage(AutoSync.label(this))
                .setPositiveButton(L.t("Выключить")) { _, _ -> AutoSync.disable(this); toast(L.t("Выключено")) }
                .setNegativeButton(L.t("Закрыть"), null).show()
            return
        }
        val list = peers.values.toList()
        if (list.isEmpty()) { toast(L.t("Сначала найдите устройство во вкладке Wi‑Fi (на ТВ включите приём)")); return }
        AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(L.t("Куда отправлять новые снимки с камеры?"))
            .setItems(list.map { it.label }.toTypedArray()) { _, i ->
                val t = list[i]
                AutoSync.enable(this, t.name, t.host, t.port)
                toast(L.t("Новые фото и видео будут уходить сами. На ТВ нажмите «Всегда от него» при первом приёме"))
            }.setNegativeButton(L.t("Отмена"), null).show()
    }

    private fun launcherInstalled(): Boolean = try {
        packageManager.getPackageInfo("com.example.tvlauncher", 0)
        true
    } catch (e: Throwable) {
        false
    }

    private fun sendToLauncher(uri: String, kind: String) {
        if (uri.startsWith("file:")) {
            toast(L.t("На Android 9 и старше откройте файл в лаунчере вручную"))
            return
        }
        try {
            val i = Intent("com.example.tvlauncher.IMPORT")
            i.component = android.content.ComponentName("com.example.tvlauncher", "com.example.tvlauncher.ImportActivity")
            i.data = Uri.parse(uri)
            i.putExtra("kind", kind)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Throwable) {
            toast(L.t("Лаунчер не найден или не обновлён до версии 11"))
        }
    }

    private fun offerLauncher(name: String, uri: String) {
        val kind = launcherKind(name) ?: return
        if (!launcherInstalled() || isFinishing) return
        AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(if (kind == "m3u") L.t("Получен плейлист") else L.t("Получены настройки лаунчера"))
            .setMessage(L.f("«{}» можно сразу применить в лаунчере.", name))
            .setPositiveButton(L.t("Применить")) { _, _ -> sendToLauncher(uri, kind) }
            .setNegativeButton(L.t("Позже"), null)
            .show()
    }

    private fun missing(it: Item) {
        toast(L.t("Файл не найден — возможно, удалён"))
        val l = history()
        l.removeAll { x -> x.uri == it.uri && x.time == it.time }
        saveHistory(l)
        refreshHist()
    }

    private fun openExternal(it: Item) {
        if (it.uri.startsWith("file:")) {
            toast(L.t("Откройте файл через файловый менеджер: ") + it.where)
            openFolder()
            return
        }
        try {
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extOf(it.name)) ?: "*/*"
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(Uri.parse(it.uri), mime)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, L.t("Открыть в…")))
        } catch (e: Throwable) {
            toast(L.t("Нет приложения для этого файла"))
        }
    }

    /** Открывает папку «Загрузки/Peredacha» в системном файловом менеджере. */
    private fun openFolder() {
        toast(L.t("Файлы лежат в: Загрузки/Peredacha"))
        val tries = ArrayList<Intent>()
        tries.add(
            Intent(Intent.ACTION_VIEW).setDataAndType(
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2FPeredacha"),
                "vnd.android.document/directory"
            )
        )
        tries.add(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        for (i in tries) {
            try {
                startActivity(i)
                return
            } catch (e: Throwable) {
            }
        }
        toast(L.t("Откройте приложение «Файлы» → Загрузки → Peredacha"))
    }

    // =====================================================================
    // Жизненный цикл
    // =====================================================================

    override fun onResume() {
        super.onResume()
        if (AutoSync.on(this)) {
            AutoSync.schedule(this)
            thread { val n = AutoSync.syncNow(applicationContext); if (n > 0) log(L.f("✓ Автоотправка: {} новых снимков", n)) }
        }
        if (readAccent() != accent) {
            recreate()
            return
        }
        if (tab == 0) {
            startDiscovery()
            scanSubnet()
        } else if (tab == 1) {
            updateAddr()
        }
    }

    override fun onPause() {
        CloudLite.autoUpload(this)
        stopDiscovery()
        super.onPause()
    }

    override fun onDestroy() {
        Transfers.unlisten(onTransfer)
        if (wifiOn) stopWifiReceive()
        if (btOn) stopBtReceive()
        super.onDestroy()
    }
}
