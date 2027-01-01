package com.example.tvlauncher

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Dialog
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RowData(
    val id: String,
    var name: String,
    val pkgs: MutableList<String>,
    var style: Int = 0,
    var lines: Int = 1
)

class MainActivity : Activity() {

    companion object {
        const val TYPE_EDIT = 0
        const val TYPE_RECENT = 1
        const val TYPE_ALL = 2
        const val TYPE_KINO = 3
        const val REQ_IMAGE = 101
        const val REQ_ADMIN = 102
        const val REQ_ADMIN_SLEEP = 9341
        const val REQ_AUDIO = 201
        const val REQ_STORAGE = 301
        const val REQ_VIDEO = 311
        const val REQ_VIDEO_PERM = 312
        const val REQ_EXPORT = 103
        const val REQ_HOME = 105
        const val REQ_M3U = 401
        const val REQ_IMPORT = 104
    }

    private class RowUi(
        val type: Int,
        val data: RowData?,
        val root: View,
        val title: TextView,
        val rv: RecyclerView,
        val adapter: AppAdapter
    )

    private class Preset(val name: String, val c1: String, val c2: String)
    private class Pal(val name: String, val colors: IntArray)
    private class Glow(val x: Float, val y: Float, val color: Int, val r: Float)
    private class XBg(val name: String, val c1: Int, val c2: Int, val glows: List<Glow>)

    // Дополнительные обои. Индексы идут после «Неон» и «Океан», старые настройки не ломаются.
    private val extraBg = listOf(
        XBg(L.t("Аврора"), 0xFF03100C.toInt(), 0, listOf(
            Glow(0.3f, 0f, 0x9900E676.toInt(), 0.6f), Glow(0.9f, 0.3f, 0x6600B8D4.toInt(), 0.5f), Glow(0.6f, 1f, 0x558E24AA.toInt(), 0.5f))),
        XBg(L.t("Малина"), 0xFF12040A.toInt(), 0, listOf(
            Glow(0.2f, 0.1f, 0x99FF2D75.toInt(), 0.6f), Glow(0.9f, 0.9f, 0x66651FFF.toInt(), 0.5f))),
        XBg(L.t("Золотой час"), 0xFF140A02.toInt(), 0, listOf(
            Glow(0.5f, 0f, 0xAAFF9800.toInt(), 0.6f), Glow(1f, 0.8f, 0x66FF3D00.toInt(), 0.5f))),
        XBg(L.t("Кибер"), 0xFF05030F.toInt(), 0, listOf(
            Glow(0.1f, 0.2f, 0x9900E5FF.toInt(), 0.55f), Glow(0.9f, 0.8f, 0x99FF00E5.toInt(), 0.55f))),
        XBg(L.t("Лёд"), 0xFF030B14.toInt(), 0, listOf(
            Glow(0.5f, 0f, 0x9980D8FF.toInt(), 0.6f), Glow(0.1f, 1f, 0x554FC3F7.toInt(), 0.5f))),
        XBg(L.t("Лава"), 0xFF100302.toInt(), 0, listOf(
            Glow(0.5f, 1f, 0xAAFF3D00.toInt(), 0.6f), Glow(0.1f, 0.2f, 0x66FF6F00.toInt(), 0.45f))),
        XBg(L.t("Мята"), 0xFF02110D.toInt(), 0, listOf(
            Glow(0.8f, 0.1f, 0x9969F0AE.toInt(), 0.55f), Glow(0.2f, 0.9f, 0x6600BFA5.toInt(), 0.5f))),
        XBg(L.t("Индиго"), 0xFF05051A.toInt(), 0, listOf(
            Glow(0.3f, 0.1f, 0x993D5AFE.toInt(), 0.6f), Glow(0.9f, 0.9f, 0x66AA00FF.toInt(), 0.5f))),
        XBg(L.t("Изумруд"), 0xFF02140F.toInt(), 0xFF0B6B4A.toInt(), emptyList()),
        XBg(L.t("Бордо"), 0xFF1A0509.toInt(), 0xFF6B1B2E.toInt(), emptyList()),
        XBg(L.t("Сталь"), 0xFF0E141B.toInt(), 0xFF2C3E50.toInt(), emptyList()),
        XBg(L.t("Янтарь"), 0xFF1A0F02.toInt(), 0xFF7A4A0C.toInt(), emptyList()),
        XBg(L.t("Бирюза"), 0xFF021416.toInt(), 0xFF0F5F66.toInt(), emptyList())
    )

    private val presets = listOf(
        Preset(L.t("Тёмный"), "#101114", "#101114"),
        Preset(L.t("Чёрный"), "#000000", "#000000"),
        Preset(L.t("Графит"), "#1C1C1E", "#3A3A3C"),
        Preset(L.t("Полночь"), "#0B1026", "#1B2A5A"),
        Preset(L.t("Фиолетовый"), "#1A0F2E", "#4B2A7B"),
        Preset(L.t("Лес"), "#0A1F1A", "#1E5B4A"),
        Preset(L.t("Закат"), "#2B1020", "#8A3A3A")
    )

    private val tileStyles = listOf(
        Preset(L.t("Баннеры (как на Android TV)"), "", ""),
        Preset(L.t("Серый"), "#5A5D66", "#33353B"),
        Preset(L.t("Светлый"), "#F1F3F4", "#BDC1C6"),
        Preset(L.t("Синий"), "#4C8DF6", "#1A3FA0"),
        Preset(L.t("Фиолетовый"), "#9B6DFF", "#4B2A9B"),
        Preset(L.t("Зелёный"), "#3DDC97", "#0F6B4B"),
        Preset(L.t("Закат"), "#FF8A5B", "#B03A5B"),
        Preset(L.t("Тёмный"), "#2A2B30", "#0B0B0D"),
        Preset(L.t("Красный"), "#FF5252", "#B71C1C"),
        Preset(L.t("Оранжевый"), "#FFAB40", "#E65100"),
        Preset(L.t("Жёлтый"), "#FFE57F", "#F9A825"),
        Preset(L.t("Лайм"), "#CCFF90", "#558B2F"),
        Preset(L.t("Бирюзовый"), "#64FFDA", "#00796B"),
        Preset(L.t("Голубой"), "#80D8FF", "#0277BD"),
        Preset(L.t("Индиго"), "#8C9EFF", "#283593"),
        Preset(L.t("Розовый"), "#FF80AB", "#AD1457"),
        Preset(L.t("Золото"), "#FFD54F", "#8D6E00"),
        Preset(L.t("Мята"), "#B9F6CA", "#2E7D5B"),
        Preset(L.t("Сталь"), "#90A4AE", "#37474F"),
        Preset(L.t("Медь"), "#FFAB91", "#6D3A2A")
    )

    private val eqPalettes = listOf(
        Pal(L.t("Зелёный"), intArrayOf(0xFF00E676.toInt(), 0xFF1DE9B6.toInt())),
        Pal(L.t("Неон"), intArrayOf(0xFFFF4D6D.toInt(), 0xFFFFD166.toInt(), 0xFF06D6A0.toInt(), 0xFF118AB2.toInt())),
        Pal(L.t("Закат"), intArrayOf(0xFFFF8A5B.toInt(), 0xFFB03A5B.toInt())),
        Pal(L.t("Синий"), intArrayOf(0xFF4C8DF6.toInt(), 0xFF7B61FF.toInt())),
        Pal(L.t("Радуга"), intArrayOf(0xFFFF3B30.toInt(), 0xFFFFCC00.toInt(), 0xFF34C759.toInt(), 0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt())),
        Pal(L.t("Белый"), intArrayOf(0xFFFFFFFF.toInt(), 0xFF9AA0A6.toInt())),
        Pal(L.t("Лёд"), intArrayOf(0xFF80D8FF.toInt(), 0xFF2979FF.toInt())),
        Pal(L.t("Лава"), intArrayOf(0xFFFFEA00.toInt(), 0xFFFF3D00.toInt())),
        Pal(L.t("Мята"), intArrayOf(0xFFB9F6CA.toInt(), 0xFF00BFA5.toInt())),
        Pal(L.t("Розовый"), intArrayOf(0xFFFF80AB.toInt(), 0xFFE040FB.toInt())),
        Pal(L.t("Золото"), intArrayOf(0xFFFFE082.toInt(), 0xFFFF8F00.toInt())),
        Pal(L.t("Кибер"), intArrayOf(0xFF00E5FF.toInt(), 0xFFFF00E5.toInt())),
        Pal(L.t("Аврора"), intArrayOf(0xFF00E676.toInt(), 0xFF00B8D4.toInt(), 0xFFAA00FF.toInt())),
        Pal(L.t("Рассвет"), intArrayOf(0xFFFFD54F.toInt(), 0xFFFF7043.toInt(), 0xFFAB47BC.toInt())),
        Pal(L.t("Красный"), intArrayOf(0xFFFF5252.toInt(), 0xFFFF1744.toInt())),
        Pal(L.t("Лайм"), intArrayOf(0xFFEEFF41.toInt(), 0xFF76FF03.toInt())),
        Pal(L.t("Багрянец"), intArrayOf(0xFFF50057.toInt(), 0xFF651FFF.toInt()))
    )

    private val effectNames = listOf(
        L.t("Осциллограф (волна)"),
        L.t("Спектр (столбики)"),
        L.t("Огонь"),
        L.t("Радуга"),
        L.t("Конфетти"),
        L.t("Светлячки"),
        L.t("Плазма")
    )

    private val saverTimes = listOf(0, 1, 2, 5, 10, 15, 30, 60)
    private val smoothNames = listOf(L.t("Резкая"), L.t("Средняя"), L.t("Мягкая"))

    private val handler = Handler(Looper.getMainLooper())
    private var warnedA11y = false
    private val tick = object : Runnable {
        override fun run() {
            if (!saverShown) {
                updateStatus()
                updateDate()
            }
            handler.postDelayed(this, 5000)
        }
    }
    private val saverRunnable = Runnable {
        if (UiDialogs.isShowing() || moveData != null || cropOpen) resetSaverTimer() else startSaver()
    }
    private val eqGateRunnable = object : Runnable {
        override fun run() {
            eqGate()
            if (eqEnabled() && resumed && !saverShown) handler.postDelayed(this, 2000)
        }
    }
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            appsDirty = true
            IconStore.clear()
        }
    }

    private val fmtDay by lazy { SimpleDateFormat("dd", Locale.getDefault()) }
    private val fmtWeek by lazy { SimpleDateFormat("EEEE", Locale.getDefault()) }
    private val fmtMonth by lazy { SimpleDateFormat("LLLL", Locale.getDefault()) }

    private lateinit var root: View
    private lateinit var topBar: View
    private lateinit var clockView: ClockView
    private lateinit var scroll: ScrollView
    private lateinit var container: LinearLayout
    private lateinit var saverView: View
    private lateinit var spectro: SpectrometerView
    private lateinit var netIcon: ImageView
    private lateinit var btIcon: ImageView
    private lateinit var mainCol: View
    private var videoBg: VideoBg? = null
    private var swallowUp = -1
    private lateinit var iptvHost: FrameLayout
    private var iptv: IptvPanel? = null
    private val iptvOpen: Boolean get() = ::iptvHost.isInitialized && iptvHost.visibility == View.VISIBLE
    private lateinit var speedText: TextView
    private lateinit var dateDay: TextView
    private lateinit var dateWeek: TextView
    private lateinit var dateMonth: TextView

    private var fullApps: List<AppInfo> = emptyList()
    private var allApps: List<AppInfo> = emptyList()
    private var appsDirty = true
    private var pendingSleep = false
    private var sleepSaver = false
    private var autoApp: AppInfo? = null
    private var autoCancelled = false
    private var autoTries = 0
    private val autoRunnable = Runnable {
        val a = autoApp
        if (a != null && !autoCancelled && resumed) launch(a)
    }
    private val rows = mutableListOf<RowData>()
    private val uiRows = mutableListOf<RowUi>()
    private var rowsLoaded = false

    private var moveData: RowData? = null
    private var movePos = 0

    private var resumed = false
    private var saverShown = false
    private var cropOpen = false
    private var visualizer: Visualizer? = null
    /** Спектрометр слушает микрофон телефона по Wi‑Fi (вместо звука проектора). */
    private var phoneMic: PhoneMicFeed? = null
    private var phoneMicStatus = ""
    private var eqFailed = false
    private var bgBitmap: Bitmap? = null

    private var headerTarget = 0f
    private var headerFrac = 0f
    private var headerAnim: ValueAnimator? = null

    private val prefs by lazy { getSharedPreferences("launcher", MODE_PRIVATE) }

    private fun dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()

    // Автоподстройка под экран: ширина интерфейса ~960 dp на ТВ (540 dp на телефоне в портрете)
    override fun attachBaseContext(newBase: Context) {
        L.init(newBase)
        try {
            val dm = newBase.resources.displayMetrics
            val w = dm.widthPixels
            val h = dm.heightPixels
            val us = newBase.getSharedPreferences("launcher", MODE_PRIVATE).getInt("ui_scale", 100).coerceIn(60, 200)
            val targetDp = (if (w >= h) 960f else 540f) * 100f / us
            val dpi = (w * 160f / targetDp).toInt().coerceIn(80, 640)
            val c = Configuration(newBase.resources.configuration)
            c.densityDpi = dpi
            c.screenWidthDp = (w * 160f / dpi).toInt()
            c.screenHeightDp = (h * 160f / dpi).toInt()
            super.attachBaseContext(newBase.createConfigurationContext(c))
        } catch (e: Throwable) {
            super.attachBaseContext(newBase)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SafeMode.init(this)
        KinoRelay.wakeKino(this) // Kino в фоне ждёт видео с телефона
        CrashLog.install(this)
        setContentView(R.layout.activity_main)
        CrashLog.offer(this)
        SafeMode.offer(this) { Updater.run(this, false) }
        WhatsNew.check(this)
        window.decorView.postDelayed({ if (!isFinishing) Updater.familyOnce(this) }, 4000)

        root = findViewById(R.id.root)
        topBar = findViewById(R.id.topBar)
        clockView = findViewById(R.id.clockView)
        scroll = findViewById(R.id.scroll)
        container = findViewById(R.id.rowsContainer)
        saverView = findViewById(R.id.saver)
        spectro = findViewById(R.id.spectrometer)
        netIcon = findViewById(R.id.netIcon)
        btIcon = findViewById(R.id.btIcon)
        mainCol = findViewById(R.id.mainCol)
        videoBg = VideoBg(this, root as android.widget.FrameLayout, mainCol)
        iptvHost = findViewById(R.id.iptvHost)
        speedText = findViewById(R.id.speedText)
        dateDay = findViewById(R.id.dateDay)
        dateWeek = findViewById(R.id.dateWeek)
        dateMonth = findViewById(R.id.dateMonth)

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startSafe(Intent(Settings.ACTION_SETTINGS))
        }
        findViewById<View>(R.id.btIcon).setOnClickListener {
            BtPanel.show(this) { openBluetooth() } // своё окно: устройства, вкл/выкл; системные настройки — запасной путь
        }
        findViewById<View>(R.id.btnIptv).setOnClickListener { openIptv() }
        findViewById<View>(R.id.statusPill).setOnClickListener {
            startSafe(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
        findViewById<View>(R.id.btnClean).setOnClickListener { cleanMemory() }
        findViewById<View>(R.id.btnTune).setOnClickListener { showTuneMenu() }
        findViewById<View>(R.id.btnSleep).setOnClickListener { Power.sleep(this) { requestSleepAdmin() } }
        findViewById<View>(R.id.btnPower).setOnClickListener { Power.askOff(this) }

        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            onFocusMoved(newFocus)
        }

        // список приложений обновляем только при установке/удалении
        val f = IntentFilter()
        f.addAction(Intent.ACTION_PACKAGE_ADDED)
        f.addAction(Intent.ACTION_PACKAGE_REMOVED)
        f.addAction(Intent.ACTION_PACKAGE_CHANGED)
        f.addAction(Intent.ACTION_PACKAGE_REPLACED)
        f.addDataScheme("package")
        try {
            registerReceiver(pkgReceiver, f)
        } catch (e: Throwable) {
            appsDirty = true
        }

        Anim.load(prefs)
        Health.apply(prefs, this)
        Keys.migrate(this)
        Theme.load(prefs)
        applyChips()
        applyBackground()
        applyEqLook()
        handler.postDelayed({ checkAutostart() }, 1500)
        if (savedInstanceState == null) handler.postDelayed({ checkIptvAutostart() }, 900)
        handler.postDelayed({ handleImport(intent) }, 900)
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(pkgReceiver)
        } catch (e: Throwable) {
        }
        super.onDestroy()
    }

    /** автообновление: пока Лаунчер на экране — проверка раз в 3 часа (не чаще — внутри silent) */
    private val updTick = object : Runnable {
        override fun run() {
            try { if (Updater.silentOn(this@MainActivity)) Updater.silent(this@MainActivity, true) } catch (e: Throwable) {}
            window.decorView.postDelayed(this, 30 * 60_000L)
        }
    }

    override fun onResume() {
        Updater.beforeInstall = { LauncherAccessibilityService.allowAutoInstall() }
        try { Updater.auto(this, true, true) } catch (e: Throwable) {}
        window.decorView.removeCallbacks(updTick); window.decorView.postDelayed(updTick, 30 * 60_000L)
        super.onResume()
        resumed = true
        if (!warnedA11y && !Health.launcherService(this)) {
            warnedA11y = true
            handler.postDelayed({
                Toast.makeText(this, L.t("Служба лаунчера выключена: «Домой», кнопки пульта и видео с телефона не работают.\nНастройка → Устройство → Состояние системы"), Toast.LENGTH_LONG).show()
            }, 2500)
        }
        refresh()
        if (videoBg?.active == true && !iptvOpen) videoBg?.play()
        applyKeepOn()
        resetSaverTimer()
        applyEqLook()
        eqFailed = false
        scheduleEq()
        updateClockActive()
        handler.post(tick)
        if (pendingSleep) {
            pendingSleep = false
            handler.postDelayed({ startSaver(true) }, 600)
        }
        handler.postDelayed({ askHomeOnce() }, 1800)
    }

    /**
     * Лаунчер в фоне, а памяти мало (проектор, 1 ГБ): отдаём кэши картинок, иначе система закрывает Kino.
     * Вернётесь на главный экран — обложки подгрузятся снова.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) runCatching { Thumbs.trim() }
    }

    override fun onPause() {
        window.decorView.removeCallbacks(updTick)
        super.onPause()
        CloudLite.autoUpload(this)
        if (!UiDialogs.isShowing()) UiDialogs.resetNav()
        resumed = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(saverRunnable)
        handler.removeCallbacks(eqGateRunnable)
        hideSaverQuiet()
        stopEq()
        updateClockActive()
        moveData = null
        iptv?.release()
        videoBg?.pause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra("sleep", false) == true) pendingSleep = true
        // «Домой» из любого окна настроек — на главный экран, окна закрываем
        UiDialogs.resetNav()
        UiDialogs.dismissCurrent()
        if (iptvOpen) closeIptv()
        when (intent?.getStringExtra("keys_action")) {
            "apps" -> handler.postDelayed({ showAllApps() }, 300)
            "tune" -> handler.postDelayed({ showTuneMenu() }, 300)
            "iptv" -> handler.postDelayed({ openIptv() }, 300)
            "cursor" -> handler.postDelayed({ LauncherAccessibilityService.inst?.let { Cursor.show(it) } }, 300)
        }
        handleImport(intent)
        if (intent?.getBooleanExtra("video_bg", false) == true) applyBackground()
        setHeaderHidden(false)
        scroll.scrollTo(0, 0)
        focusFirst()
        playAppear()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (iptvOpen) iptv?.onBack()
        // Лаунчер не закрывается
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        cancelAutostart()
        if (videoBg?.intro == true && !UiDialogs.isShowing()) {
            if (e.action == KeyEvent.ACTION_DOWN) { videoBg?.skip(); swallowUp = e.keyCode }
            return true
        }
        if (swallowUp != -1 && e.keyCode == swallowUp) {
            if (e.action == KeyEvent.ACTION_UP) swallowUp = -1
            return true
        }
        if (saverShown) {
            if (e.action == KeyEvent.ACTION_DOWN) hideSaver()
            return true
        }
        resetSaverTimer()
        if (iptvOpen && !UiDialogs.isShowing() && iptv?.handleKey(e) == true) return true
        if (moveData != null) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                when (e.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> moveBy(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> moveBy(1)
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_BACK -> endMove()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        cancelAutostart()
        if (saverShown) {
            if (ev.action == MotionEvent.ACTION_DOWN) hideSaver()
            return true
        }
        resetSaverTimer()
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Шапка уезжает вверх, когда спускаешься по строкам ----------

    private fun isInside(v: View, ancestor: View): Boolean {
        if (v === ancestor) return true
        var p = v.parent
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    private fun onFocusMoved(v: View?) {
        if (v == null) return
        val firstVisible = uiRows.firstOrNull { it.root.visibility == View.VISIBLE }
        val inRow = uiRows.firstOrNull { it.root.visibility == View.VISIBLE && isInside(v, it.root) }
        if (inRow != null) {
            setHeaderHidden(inRow !== firstVisible)
            ensureRowVisible(inRow.root)
        } else if (isInside(v, topBar)) {
            setHeaderHidden(false)
        }
    }

    private var vAnim: ValueAnimator? = null

    /** Плавно подводит выбранную строку в видимую область; скорость и вид берутся из настроек анимации. */
    private fun ensureRowVisible(rowRoot: View) {
        val child = scroll.getChildAt(0) ?: return
        val maxScroll = (child.height - scroll.height).coerceAtLeast(0)
        val pad = dp(8f)
        var target = scroll.scrollY
        if (rowRoot.top - pad < target) {
            target = rowRoot.top - pad
        } else if (rowRoot.bottom + pad > target + scroll.height) {
            target = rowRoot.bottom + pad - scroll.height
        }
        target = target.coerceIn(0, maxScroll)
        if (target == scroll.scrollY) return
        vAnim?.cancel()
        if (!Anim.enabled) {
            scroll.scrollTo(0, target)
            return
        }
        val a = ValueAnimator.ofInt(scroll.scrollY, target)
        a.duration = Anim.dur(320).coerceAtLeast(1)
        a.interpolator = Anim.moveInterp()
        a.addUpdateListener { scroll.scrollTo(0, it.animatedValue as Int) }
        vAnim = a
        a.start()
    }

    private fun setHeaderHidden(hidden: Boolean) {
        val target = if (hidden) 1f else 0f
        if (headerTarget == target) return
        headerTarget = target
        updateClockActive()
        val h = topBar.height.toFloat()
        if (h <= 0f) return
        headerAnim?.cancel()
        val lp = topBar.layoutParams as LinearLayout.LayoutParams
        val a = ValueAnimator.ofFloat(headerFrac, target)
        a.duration = Anim.dur(360).coerceAtLeast(1)
        a.interpolator = Anim.moveInterp()
        a.addUpdateListener {
            val f = it.animatedValue as Float
            headerFrac = f
            topBar.translationY = -h * f
            topBar.alpha = 1f - f
            lp.bottomMargin = -(h * f).toInt()
            topBar.layoutParams = lp
        }
        headerAnim = a
        a.start()
    }

    private fun updateClockActive() {
        clockView.setActive(resumed && !saverShown && headerTarget == 0f)
    }

    // ---------- Дата и статус ----------

    private fun updateDate() {
        try {
            val now = Date()
            dateDay.text = fmtDay.format(now)
            dateWeek.text = fmtWeek.format(now).replaceFirstChar { it.uppercase() }
            dateMonth.text = fmtMonth.format(now).replaceFirstChar { it.uppercase() }
        } catch (e: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun updateStatus() {
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork
            val caps = if (net != null) cm.getNetworkCapabilities(net) else null
            val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val eth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

            netIcon.setImageResource(if (eth) R.drawable.ic_ethernet else R.drawable.ic_wifi)
            netIcon.alpha = if (wifi || eth) 1f else 0.35f

            val speed = when {
                wifi -> {
                    val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
                    val ls = wm.connectionInfo?.linkSpeed ?: 0
                    if (ls > 0) L.f("{} Мбит/с", ls) else "Wi-Fi"
                }
                eth -> {
                    val kb = caps?.linkDownstreamBandwidthKbps ?: 0
                    if (kb > 0) L.f("{} Мбит/с", kb / 1000) else "LAN"
                }
                else -> L.t("Нет сети")
            }
            speedText.text = speed
        } catch (e: Throwable) {
            speedText.text = "—"
        }

        try {
            val on = BluetoothAdapter.getDefaultAdapter()?.isEnabled == true
            btIcon.alpha = if (on) 1f else 0.35f
        } catch (e: Throwable) {
            btIcon.alpha = 0.35f
        }
    }

    // ---------- Загрузка приложений и строк ----------

    private fun loadApps(): List<AppInfo> {
        val pm = packageManager
        val result = LinkedHashMap<String, AppInfo>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val q = Intent(Intent.ACTION_MAIN).addCategory(cat)
            for (ri in pm.queryIntentActivities(q, 0)) {
                val ai = ri.activityInfo
                if (ai.packageName == packageName || result.containsKey(ai.packageName)) continue
                val hasBanner = cat == Intent.CATEGORY_LEANBACK_LAUNCHER &&
                    (ai.banner != 0 || ai.applicationInfo.banner != 0)
                val launch = Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(ai.packageName, ai.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                result[ai.packageName] = AppInfo(
                    label = ri.loadLabel(pm).toString(),
                    pkg = ai.packageName,
                    launch = launch,
                    hasBanner = hasBanner
                )
            }
        }
        return result.values.sortedBy { it.label.lowercase() }
    }

    private fun byPackage() = allApps.associateBy { it.pkg }

    private fun loadRows() {
        rows.clear()
        val s = prefs.getString("rows", null)
        if (s == null) {
            rows.add(RowData("fav", L.t("Избранное"), allApps.take(8).map { it.pkg }.toMutableList()))
            saveRows()
            return
        }
        try {
            val arr = JSONArray(s)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = o.getJSONArray("pkgs")
                val list = mutableListOf<String>()
                for (j in 0 until p.length()) list.add(p.getString(j))
                rows.add(RowData(o.getString("id"), o.getString("name"), list, o.optInt("style", 0), o.optInt("lines", 1).coerceIn(1, 4)))
            }
        } catch (e: Throwable) {
            prefs.edit().remove("rows").apply()
            loadRows()
        }
    }

    private fun saveRows() {
        val arr = JSONArray()
        for (r in rows) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("name", r.name)
            o.put("style", r.style)
            o.put("lines", r.lines)
            o.put("pkgs", JSONArray(r.pkgs))
            arr.put(o)
        }
        prefs.edit().putString("rows", arr.toString()).apply()
    }

    private fun recentPackages(): MutableList<String> {
        val saved = prefs.getString("recent", "") ?: ""
        return saved.split(",").filter { it.isNotEmpty() }.toMutableList()
    }

    private fun saveRecent(list: List<String>) {
        prefs.edit().putString("recent", list.take(10).joinToString(",")).apply()
    }

    private fun refresh() {
        try {
            if (appsDirty || fullApps.isEmpty()) {
                fullApps = loadApps()
                appsDirty = false
            }
            val hid = hiddenSet()
            allApps = fullApps.filter { it.pkg !in hid }
            if (!rowsLoaded) {
                loadRows()
                rowsLoaded = true
            }
            if (uiRows.isEmpty()) {
                buildRows()
                playAppear()
            } else {
                fillRows()
            }
            if (currentFocus == null) focusFirst()
        } catch (e: Throwable) {
            Toast.makeText(this, L.f("Ошибка: {}", e), Toast.LENGTH_LONG).show()
        }
    }

    private fun appVersion() = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (e: Throwable) { "?" }

    private fun openRepo() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CloudLite.REPO_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("Откройте на телефоне: ") + CloudLite.REPO_URL, Toast.LENGTH_LONG).show()
        }
    }

    private fun showParentalMenu() {
        UiDialogs.screen { showParentalMenu() }
        val entries = listOf(
            MenuEntry(L.t("PIN-код"), if (Parental.hasPin(this)) L.t("задан · изменить или выключить") else L.t("не задан")),
            MenuEntry(L.t("Какие приложения закрыть"), L.f("выбрано: {}", Parental.locked(this).size))
        )
        UiDialogs.menuEx(this, L.t("Детский замок"), entries) { i ->
            if (i == 0) Parental.setPin(this) { showParentalMenu() }
            else {
                if (!Parental.hasPin(this)) { Toast.makeText(this, L.t("Сначала задайте PIN"), Toast.LENGTH_SHORT).show(); return@menuEx }
                val cur = Parental.locked(this)
                val checked = BooleanArray(fullApps.size) { fullApps[it].pkg in cur }
                UiDialogs.multi(this, L.t("Открывать только по PIN"), fullApps.map { it.label }, checked, apps = fullApps) {
                    Parental.setLocked(this, fullApps.filterIndexed { k, _ -> checked[k] }.map { it.pkg }.toSet())
                }
            }
        }
    }

    // ---------- «Продолжить в Kino» ----------

    private val KINO = "com.kino.app"
    private val KINO_OPEN = "com.kino.app.OPEN"

    private fun isInstalled(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Throwable) { false }

    /** Недосмотренное из Kino (Kino отдаёт список только своим приложениям). */
    private fun kinoContinue(): MutableList<AppInfo> {
        val out = mutableListOf<AppInfo>()
        try {
            val hidden = prefs.getStringSet("kino_hidden", emptySet())!!
            val max = prefs.getInt("kino_max", 15)
            contentResolver.query(android.net.Uri.parse("content://com.kino.app.recent/recent"), null, null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < max) {
                    val name = c.getString(0).orEmpty()
                    val uri = c.getString(1).orEmpty()
                    val page = c.getString(2).orEmpty()
                    if (uri in hidden) continue
                    // что показывать — настраивается: «Продолжить в Kino» → долгое нажатие на название строки
                    val kind = when {
                        Regex("(?i)youtube\\.com|youtu\\.be|^youtube:").containsMatchIn(uri) -> "kino_show_yt"
                        page.startsWith("http") -> "kino_show_site"
                        else -> "kino_show_local"
                    }
                    if (!prefs.getBoolean(kind, true)) continue
                    val pos = c.getLong(4) / 1000
                    val dur = c.getLong(5) / 1000
                    val left = if (dur > 0) " · " + L.f("ещё {} мин", ((dur - pos) / 60).coerceAtLeast(1)) else ""
                    val img = if (c.columnCount > 6) c.getString(6)?.takeIf { it.isNotBlank() } else null // обложка (Kino 3.66+)
                    out += AppInfo(name + left, KINO,
                        Intent(KINO_OPEN).setPackage(KINO).putExtra("resume", c.getString(1)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), false, image = img)
                }
            }
        } catch (e: Throwable) {
        }
        // YouTube в Kino — подписки и поиск в один клик (новые версии Kino)
        val yt = Intent("com.kino.app.YOUTUBE").setPackage(KINO).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (prefs.getBoolean("kino_show_yttile", true) && packageManager.resolveActivity(yt, 0) != null) out += AppInfo(L.t("YouTube · подписки"), KINO, yt, false)
        return out
    }

    // ---------- Построение строк ----------

    private fun buildRows() {
        container.removeAllViews()
        uiRows.clear()
        if (prefs.getBoolean("kino_row", true) && isInstalled(KINO)) addRowUi(TYPE_KINO, null, L.t("Продолжить в Kino"))
        for (r in rows) addRowUi(TYPE_EDIT, r, r.name)
        addRowUi(TYPE_RECENT, null, L.t("Недавние"))
        addRowUi(TYPE_ALL, null, L.t("Все приложения"))
        fillRows()
    }

    private fun addRowUi(type: Int, data: RowData?, name: String) {
        val rowRoot = LayoutInflater.from(this).inflate(R.layout.section_row, container, false)
        val title = rowRoot.findViewById<TextView>(R.id.title)
        val rv = rowRoot.findViewById<RecyclerView>(R.id.rv)
        title.text = name
        title.setOnClickListener { showRowSettings(type, data) }
        val adapter = AppAdapter(
            { app ->
                if (app.isAll) showAllApps()
                else if (app.isAdd && data != null) showAppPicker(data)
                else launch(app)
            },
            { app, pos -> if (type == TYPE_KINO) kinoTileMenu(app) else showTileMenu(type, data, app, pos) },
            { showRowSettings(type, data) }
        )
        rv.layoutManager = AnimLayoutManager(this, linesOf(type, data))
        rv.adapter = adapter
        rv.itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
            supportsChangeAnimations = false
            addDuration = 0; removeDuration = 0; changeDuration = 0
            moveDuration = Anim.dur(260)
        }
        container.addView(rowRoot)
        uiRows.add(RowUi(type, data, rowRoot, title, rv, adapter))
    }

    private fun linesOf(type: Int, data: RowData?): Int =
        (data?.lines ?: prefs.getInt("lines_${type}", 1)).coerceIn(1, 4)

    private fun showLinesPicker(type: Int, data: RowData?) {
        UiDialogs.screen { showLinesPicker(type, data) }
        val cur = linesOf(type, data)
        val names = listOf(L.t("Один ряд"), L.t("Два ряда"), L.t("Три ряда"), L.t("Четыре ряда"))
        UiDialogs.pick(this, L.t("Сколько рядов в строке"), names, cur - 1) { i ->
            if (data != null) {
                data.lines = i + 1
                saveRows()
            } else {
                prefs.edit().putInt("lines_${type}", i + 1).apply()
            }
            buildRows()
            refocusIfLost()
        }
    }

    private fun styleIndex(ui: RowUi): Int = ui.data?.style ?: prefs.getInt("style_${ui.type}", 0)

    private fun styleObj(i: Int): TileStyle? {
        if (i <= 0 || i >= tileStyles.size) return null
        val p = tileStyles[i]
        return TileStyle(Color.parseColor(p.c1), Color.parseColor(p.c2))
    }

    private fun fillRows() {
        val by = byPackage()
        for (ui in uiRows) {
            val list: MutableList<AppInfo> = when (ui.type) {
                TYPE_EDIT -> ui.data!!.pkgs.mapNotNull { by[it] }.toMutableList()
                TYPE_RECENT -> recentPackages().mapNotNull { by[it] }.toMutableList()
                TYPE_KINO -> kinoContinue()
                else -> allApps.toMutableList()
            }
            val empty = list.isEmpty()
            if (ui.type == TYPE_EDIT) {
                list.add(AppInfo(L.t("Добавить"), "", Intent(), false, true))
                if (ui.data === rows.firstOrNull()) {
                    list.add(0, AppInfo(L.t("Приложения"), "", Intent(), false, false, true))
                }
            }
            ui.adapter.style = styleObj(styleIndex(ui))
            ui.adapter.submit(list)
            ui.root.visibility =
                if ((ui.type == TYPE_RECENT || ui.type == TYPE_KINO) && empty) View.GONE else View.VISIBLE
        }
    }

    private fun focusFirst() {
        for (ui in uiRows) {
            if (ui.root.visibility == View.VISIBLE && ui.adapter.itemCount > 0) {
                ui.rv.postDelayed({
                    ui.rv.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }, 150)
                return
            }
        }
    }

    private fun refocusIfLost() {
        container.postDelayed({ if (currentFocus == null) focusFirst() }, 200)
    }

    // ---------- Настройки строки (влево на первой плитке) ----------

    /** Долгое нажатие на карточку «Продолжить в Kino»: убрать её или настроить строку. */
    private fun kinoTileMenu(app: AppInfo) {
        val uri = app.launch.getStringExtra("resume")
        val names = mutableListOf<String>(); val acts = mutableListOf<() -> Unit>()
        if (uri != null) {
            names += L.t("Убрать из строки"); acts += {
                prefs.edit().putStringSet("kino_hidden", prefs.getStringSet("kino_hidden", emptySet())!! + uri).apply()
                fillRows(); refocusIfLost()
            }
        }
        names += L.t("Настроить строку…"); acts += { showRowSettings(TYPE_KINO, null) }
        UiDialogs.pick(this, app.label, names, -1) { i -> acts[i]() }
    }

    private fun showRowSettings(type: Int, data: RowData?) {
        UiDialogs.screen { showRowSettings(type, data) }
        val title = data?.name ?: when (type) { TYPE_RECENT -> L.t("Недавние"); TYPE_KINO -> L.t("Продолжить в Kino"); else -> L.t("Все приложения") }
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (type == TYPE_EDIT && data != null) {
            labels.add(L.t("Переименовать"))
            actions.add {
                UiDialogs.input(this, L.t("Новое название"), data.name) { name ->
                    data.name = name
                    saveRows()
                    buildRows()
                    refocusIfLost()
                }
            }
            labels.add(L.t("Приложения в строке…"))
            actions.add { showAppPicker(data) }
        }

        labels.add(L.f("Рядов в строке: {}", linesOf(type, data)))
        actions.add { showLinesPicker(type, data) }

        labels.add(L.t("Цвет плиток"))
        actions.add {
            val cur = if (data != null) data.style else prefs.getInt("style_${type}", 0)
            showStylePicker(L.f("Цвет плиток: {}", title), cur) { i -> setStyle(type, data, i) }
        }

        labels.add(L.t("Цвет плиток во всех строках"))
        actions.add { showStylePicker(L.t("Цвет всех строк"), -1) { i -> setStyleAll(i) } }

        if (type == TYPE_KINO) {
            labels.add(L.t("Что показывать…"))
            actions.add {
                val keys = listOf("kino_show_site", "kino_show_yt", "kino_show_local", "kino_show_yttile")
                val names = listOf(L.t("Видео с сайтов"), L.t("Ролики YouTube"), L.t("Файлы и ссылки"), L.t("Плитка «YouTube · подписки»"))
                val checked = keys.map { prefs.getBoolean(it, true) }.toBooleanArray()
                UiDialogs.multi(this, L.t("Продолжить в Kino: что показывать"), names, checked) {
                    prefs.edit().apply { keys.forEachIndexed { i, k -> putBoolean(k, checked[i]) } }.apply()
                    fillRows()
                }
            }
            val maxNow = prefs.getInt("kino_max", 15)
            labels.add(L.f("Сколько карточек: {}", maxNow))
            actions.add {
                val opts = listOf(3, 5, 8, 10, 15)
                UiDialogs.pick(this, L.t("Сколько карточек"), opts.map { it.toString() }, opts.indexOf(maxNow).coerceAtLeast(0)) { i ->
                    prefs.edit().putInt("kino_max", opts[i]).apply(); fillRows()
                }
            }
            val hiddenN = prefs.getStringSet("kino_hidden", emptySet())!!.size
            if (hiddenN > 0) {
                labels.add(L.f("Вернуть скрытые карточки ({})", hiddenN))
                actions.add { prefs.edit().remove("kino_hidden").apply(); fillRows() }
            }
            labels.add(L.t("Скрыть строку (вернуть — в настройках)"))
            actions.add {
                prefs.edit().putBoolean("kino_row", false).apply()
                buildRows()
                refocusIfLost()
            }
        }

        if (type == TYPE_RECENT) {
            labels.add(L.t("Очистить список"))
            actions.add {
                saveRecent(emptyList())
                fillRows()
                refocusIfLost()
            }
        }

        if (type == TYPE_EDIT && data != null) {
            val idx = rows.indexOf(data)
            if (idx > 0) {
                labels.add(L.t("Поднять выше"))
                actions.add { swapRows(idx, idx - 1) }
            }
            if (idx >= 0 && idx < rows.size - 1) {
                labels.add(L.t("Опустить ниже"))
                actions.add { swapRows(idx, idx + 1) }
            }
            labels.add(L.t("Удалить строку"))
            actions.add {
                rows.remove(data)
                saveRows()
                buildRows()
                refocusIfLost()
                Toast.makeText(this, L.t("Строка удалена"), Toast.LENGTH_SHORT).show()
            }
        }

        UiDialogs.menu(this, title, labels) { i -> actions[i]() }
    }

    private fun swapRows(a: Int, b: Int) {
        val t = rows[a]
        rows[a] = rows[b]
        rows[b] = t
        saveRows()
        buildRows()
        refocusIfLost()
    }

    private fun showStylePicker(title: String, current: Int, onPick: (Int) -> Unit) {
        val swatches: List<IntArray?> = tileStyles.mapIndexed { i, p ->
            if (i == 0) null else intArrayOf(Color.parseColor(p.c1), Color.parseColor(p.c2))
        }
        UiDialogs.menu(this, title, tileStyles.map { it.name }, swatches, current) { i -> onPick(i) }
    }

    private fun setStyle(type: Int, data: RowData?, i: Int) {
        if (data != null) {
            data.style = i
            saveRows()
        } else {
            prefs.edit().putInt("style_${type}", i).apply()
        }
        fillRows()
        refocusIfLost()
    }

    private fun setStyleAll(i: Int) {
        for (r in rows) r.style = i
        saveRows()
        prefs.edit().putInt("style_${TYPE_RECENT}", i).putInt("style_${TYPE_ALL}", i).apply()
        fillRows()
        refocusIfLost()
    }

    private fun showAppPicker(data: RowData) {
        val names = allApps.map { it.label }
        val checked = BooleanArray(allApps.size) { data.pkgs.contains(allApps[it].pkg) }
        UiDialogs.multi(this, L.f("Приложения: {}", data.name), names, checked, apps = allApps) {
            val installed = allApps.map { it.pkg }.toSet()
            val selected = allApps.filterIndexed { i, _ -> checked[i] }.map { it.pkg }
            data.pkgs.removeAll { it in installed && it !in selected }
            for (p in selected) if (!data.pkgs.contains(p)) data.pkgs.add(p)
            saveRows()
            fillRows()
            refocusIfLost()
        }
    }

    // ---------- Меню плитки (долгое нажатие OK) ----------

    private fun showTileMenu(type: Int, data: RowData?, app: AppInfo, pos: Int) {
        val entries = ArrayList<MenuEntry>()
        val actions = ArrayList<() -> Unit>()
        fun add(t: String, sub: String?, danger: Boolean = false, a: () -> Unit) {
            entries.add(MenuEntry(t, sub, false, danger))
            actions.add(a)
        }
        if (type == TYPE_EDIT && data != null) {
            add(L.t("Переместить"), L.t("стрелки влево и вправо")) { startMove(data, pos) }
            add(L.t("Убрать из строки"), null) { removeFromRow(data, app) }
        }
        if (type == TYPE_RECENT) {
            add(L.t("Убрать из недавних"), null) { removeFromRecent(app) }
        }
        add(L.t("Добавить в строку…"), null) { chooseRowToAdd(app) }
        add(L.t("Сведения о приложении"), L.t("память, разрешения, остановка")) { openAppInfo(app) }
        add(L.t("Скрыть из списка"), L.t("вернуть можно в настройках")) { hideApp(app) }
        add(L.t("Удалить"), L.t("убрать приложение с устройства"), true) { uninstallApp(app) }
        UiDialogs.menuEx(this, app.label, entries) { i -> actions[i]() }
    }

    private fun startMove(data: RowData, pos: Int) {
        moveData = data
        movePos = pos
        Toast.makeText(this, L.t("Перемещение: стрелки ← →, OK — готово"), Toast.LENGTH_LONG).show()
    }

    private fun moveBy(d: Int) {
        val data = moveData ?: return
        val ui = uiRows.firstOrNull { it.data === data } ?: return
        val to = movePos + d
        if (to < ui.adapter.leadCount() || to > ui.adapter.itemCount - 2) return
        (ui.rv.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)?.moveDuration = Anim.dur(260)
        ui.adapter.move(movePos, to)
        val by = byPackage()
        val shown = ui.adapter.packages()
        val missing = data.pkgs.filter { !by.containsKey(it) }
        data.pkgs.clear()
        data.pkgs.addAll(shown)
        data.pkgs.addAll(missing)
        saveRows()
        movePos = to
        ui.rv.scrollToPosition(to)
        ui.rv.post { ui.rv.findViewHolderForAdapterPosition(to)?.itemView?.requestFocus() }
    }

    private fun endMove() {
        moveData = null
        Toast.makeText(this, L.t("Готово"), Toast.LENGTH_SHORT).show()
    }

    private fun removeFromRow(data: RowData, app: AppInfo) {
        data.pkgs.remove(app.pkg)
        saveRows()
        fillRows()
        refocusIfLost()
    }

    private fun removeFromRecent(app: AppInfo) {
        val r = recentPackages()
        r.remove(app.pkg)
        saveRecent(r)
        fillRows()
        refocusIfLost()
    }

    private fun chooseRowToAdd(app: AppInfo) {
        val names = rows.map { it.name }.toMutableList()
        names.add(L.t("+ Новая строка…"))
        UiDialogs.menu(this, L.t("Добавить в строку"), names) { i ->
            if (i < rows.size) {
                addToRow(rows[i], app)
            } else {
                UiDialogs.input(this, L.t("Название новой строки"), "") { name ->
                    rows.add(RowData("r" + System.currentTimeMillis(), name, mutableListOf(app.pkg)))
                    saveRows()
                    buildRows()
                    refocusIfLost()
                    Toast.makeText(this, L.f("Строка создана: {}", name), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun addToRow(data: RowData, app: AppInfo) {
        if (data.pkgs.contains(app.pkg)) {
            Toast.makeText(this, L.f("Уже есть в строке «{}»", data.name), Toast.LENGTH_SHORT).show()
            return
        }
        data.pkgs.add(app.pkg)
        saveRows()
        fillRows()
        Toast.makeText(this, L.f("Добавлено в «{}»", data.name), Toast.LENGTH_SHORT).show()
    }

    // ---------- Общая настройка ----------

    private fun bgLabel(i: Int): String = when {
        i < presets.size -> presets[i.coerceAtLeast(0)].name
        i == presets.size -> L.t("Неон")
        i == presets.size + 1 -> L.t("Океан")
        else -> extraBg[(i - presets.size - 2).coerceIn(0, extraBg.size - 1)].name
    }

    private fun bgName(): String {
        val bg = prefs.getString("bg", "preset:0") ?: "preset:0"
        if (bg == "image") return L.t("своя картинка")
        if (bg == "video") return L.t("видео из Kino")
        val i = if (bg.startsWith("preset:")) bg.substring(7).toIntOrNull() ?: 0 else 0
        return bgLabel(i).lowercase()
    }

    private fun showTuneMenu() {
        UiDialogs.screen { showTuneMenu() }
        val gNames = ArrayList<String>()
        val gEntries = ArrayList<List<MenuEntry>>()
        val gActions = ArrayList<ArrayList<() -> Unit>>()
        fun head(t: String) {
            gNames.add(t)
            gEntries.add(ArrayList<MenuEntry>())
            gActions.add(ArrayList())
        }
        fun add(t: String, sub: String?, a: () -> Unit) {
            (gEntries.last() as ArrayList<MenuEntry>).add(MenuEntry(t, sub))
            gActions.last().add(a)
        }
        val autoPkg = prefs.getString("auto_pkg", "") ?: ""
        val autoLabel = fullApps.firstOrNull { it.pkg == autoPkg }?.label

        head(L.t("Внешний вид"))
        add(L.t("Фон"), bgName()) { showBackgroundMenu() }
        add("Язык / Language / Тіл", L.label()) { showLangPicker() }
        add(L.t("Размер интерфейса"), "${prefs.getInt("ui_scale", 100)}%") { showScalePicker(L.t("Размер интерфейса"), "ui_scale", true) }
        add(L.t("Размер значков"), "${prefs.getInt("tile_scale", 100)}%") { showScalePicker(L.t("Размер значков"), "tile_scale", false) }
        add(L.t("Ракурс обоев"), L.t("подвинуть и приблизить кадр")) {
            if (File(filesDir, "bg_src.jpg").exists()) {
                showCropEditor()
            } else {
                Toast.makeText(this, L.t("Сначала выберите свою картинку: Фон → Своя картинка…"), Toast.LENGTH_LONG).show()
            }
        }
        add(L.t("Яркость обоев"), "${prefs.getInt("bright", 100)}%") { showBrightnessDialog() }
        add(L.t("Акцентный цвет"), Theme.accentName()) { showAccentMenu() }
        add(L.t("Спектрометр"), if (eqEnabled()) effectNames[eqEffect()] else L.t("выключен")) { showEqMenu() }
        add(L.t("Спектр на весь экран"), L.t("8 эффектов, свои стили, лента ESP32")) { SpectrumSaver.open(this) }
        add(L.t("Анимация"), "${Anim.speedNames[Anim.speed]} · ${Anim.styleNames[Anim.style]}") { showAnimMenu() }

        head(L.t("Приложения"))
        add(L.t("Новая строка"), L.t("своя подборка приложений")) {
            UiDialogs.input(this, L.t("Название новой строки"), "") { name ->
                rows.add(RowData("r" + System.currentTimeMillis(), name, mutableListOf()))
                saveRows()
                buildRows()
                refocusIfLost()
            }
        }
        add(L.t("Скрытые приложения"), L.f("скрыто: {}", hiddenSet().size)) { showHiddenPicker() }
        add(L.t("Детский замок"), Parental.label(this)) { Parental.ask(this, L.t("Введите PIN")) { showParentalMenu() } }
        add(L.t("Строка «Продолжить в Kino»"), if (prefs.getBoolean("kino_row", true)) L.t("показывать") else L.t("скрыта")) {
            prefs.edit().putBoolean("kino_row", !prefs.getBoolean("kino_row", true)).apply()
            buildRows()
            refocusIfLost()
        }
        add(L.t("Сбросить строки"), L.t("вернуть исходные")) {
            prefs.edit().remove("rows").apply()
            loadRows()
            buildRows()
            refocusIfLost()
            Toast.makeText(this, L.t("Строки сброшены"), Toast.LENGTH_SHORT).show()
        }

        head(L.t("Обновления"))
        add(L.t("Обновить приложения"), L.t("Лаунчер, Пульт, Передача — по интернету")) { Updater.run(this, true) }
        add(L.t("Автообновление") + ": " + (if (Updater.silentOn(this)) L.t("вкл.") else L.t("выкл.")),
            L.t("вышел релиз — Лаунчер, Kino и др. обновятся сами, раз в 3 ч")) {
            val on = !Updater.silentOn(this)
            Updater.setSilent(this, on)
            if (on && android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, L.t("Разрешите Лаунчеру устанавливать приложения"), Toast.LENGTH_LONG).show()
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) }
            } else Toast.makeText(this, if (on) L.t("Автообновление включено") else L.t("Автообновление выключено"), Toast.LENGTH_SHORT).show()
            if (on) Updater.silent(this, true)
        }
        add(L.t("Бета-версии") + ": " + (if (Updater.beta(this)) L.t("вкл.") else L.t("выкл.")),
            L.t("новое раньше всех, но возможны ошибки. Только на этом устройстве")) {
            val on = !Updater.beta(this)
            Updater.setBeta(this, on)
            Toast.makeText(this, if (on) L.t("Бета-версии включены") else L.t("Бета-версии выключены: следующая версия придёт вместе со всеми"), Toast.LENGTH_LONG).show()
            if (on) Updater.run(this, true)
        }
        add(L.t("Адрес файла обновлений"), Updater.url(this)) { Updater.setUrl(this) }
        add(L.t("Приложения автора"), L.t("установить Kino, Пульт, Передачу")) { Updater.family(this) }
        add(L.t("Облачная синхронизация"), if (CloudLite.connected(this)) L.t("подключена · общий аккаунт") else L.t("перенос настроек через общий аккаунт Kino")) { CloudLite.menu(this) }
        add(L.f("Версия {}", appVersion()), "github.com/Izak701/tvhub · " + L.t("автор и другие приложения")) { openRepo() }

        head(L.t("Устройство"))
        add(L.t("Сообщить об ошибке"), L.t("описание + журнал → GitHub, Telegram или скопировать")) { CrashLog.report(this) }
        add(L.t("Состояние системы"), if (Health.launcherService(this)) L.t("всё ли работает · облегчённый режим") else L.t("⚠ служба лаунчера выключена")) {
            Health.show(this, prefs, isDefaultLauncher(), { requestHome() }) { openA11ySettings() }
        }
        add(L.t("Найти телефон"), L.t("телефон с Пультом зазвонит, даже если звук выключен")) {
            val i = Intent("com.example.pult.FIND_PHONE").setPackage("com.example.pult").addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (runCatching { packageManager.getPackageInfo("com.example.pult", 0) }.isSuccess) sendBroadcast(i)
            else Toast.makeText(this, L.t("Нужен Пульт на этом устройстве и на телефоне"), Toast.LENGTH_LONG).show()
        }
        add(L.t("Главный экран"), if (isDefaultLauncher()) L.t("этот лаунчер уже главный") else L.t("сделать этот лаунчер главным")) { requestHome() }
        add(L.t("Кнопка «Домой»"), homeKeyLabel()) { showHomeKeyMenu() }
        add(L.t("Управление: пульт, клавиатура, геймпад"), Keys.label(this)) { Keys.menu(this) }
        add(L.t("Заставка"), timeLabel(prefs.getInt("saver_min", 0))) { showSaverMenu() }
        add(L.t("Таймер сна"), sleepLabel()) { showSleepMenu() }
        add(L.t("Автозапуск лаунчера"), if (prefs.getBoolean("launcher_boot", true)) L.t("включён") else L.t("выключен")) { toggleLauncherBoot() }
        add(L.t("Автозапуск приложений"), autoLabel ?: L.t("выключен")) { showAutostartMenu() }
        add(L.t("Автозапуск IPTV (режим телевизора)"), if (prefs.getBoolean("iptv_autostart", false)) L.t("включён") else L.t("выключен")) {
            val on = !prefs.getBoolean("iptv_autostart", false)
            prefs.edit().putBoolean("iptv_autostart", on).apply()
            Toast.makeText(
                this,
                if (on) L.t("При включении сразу откроется IPTV с последним каналом") else L.t("Автозапуск IPTV выключен"),
                Toast.LENGTH_LONG
            ).show()
        }
        add(L.t("Резервная копия"), L.t("сохранить и восстановить настройки")) { showBackupMenu() }

        UiDialogs.twoPane(this, L.t("Настройка"), gNames, gEntries) { g, e -> gActions[g][e]() }
    }

    // ---------- Фон, ракурс и яркость обоев ----------

    private fun bgCount() = presets.size + 2 + extraBg.size

    private fun currentBgIndex(): Int {
        val bg = prefs.getString("bg", "preset:0") ?: "preset:0"
        if (bg == "image") return bgCount()
        if (bg == "video") return bgCount() + 2
        return if (bg.startsWith("preset:")) bg.substring(7).toIntOrNull() ?: 0 else 0
    }

    private fun showBackgroundMenu() {
        UiDialogs.screen { showBackgroundMenu() }
        val tw = dp(110f).toFloat()
        val items = ArrayList<GridItem>()
        for (i in 0 until bgCount()) items.add(GridItem(bgLabel(i), bgDrawable(i, tw)))
        items.add(GridItem(L.t("Своя картинка"), ColorDrawable(0xFF2B2D31.toInt()), true))
        items.add(GridItem(L.t("Своё видео…"), ColorDrawable(0xFF1A1030.toInt()), true))
        val hasVideo = VideoBg.file(this).exists()
        if (hasVideo) items.add(GridItem(L.t("Видео (последнее)"), ColorDrawable(0xFF24123A.toInt()), false))
        UiDialogs.grid(this, L.t("Фон"), items, currentBgIndex()) { i ->
            if (i < bgCount()) {
                prefs.edit().putString("bg", "preset:${i}").apply()
                applyBackground()
            } else if (i == bgCount() + 1) {
                pickVideo()
            } else if (i == bgCount() + 2 && hasVideo) {
                prefs.edit().putString("bg", "video").apply()
                applyBackground()
                videoBg?.play()
            } else {
                pickImage()
            }
        }
    }

    /** Все приложения сеткой с иконками и поиском; удержание ОК — меню приложения. */
    private fun showAllApps() {
        UiDialogs.screen { showAllApps() }
        AppsPanel.show(this, allApps, { launch(it) }, { showTileMenu(TYPE_ALL, null, it, -1) })
    }

    /** Верхняя строка в акцентном цвете. */
    private fun applyChips() {
        val dn = resources.displayMetrics.density
        for ((id, oval) in listOf(R.id.statusPill to false, R.id.btnIptv to false, R.id.btIcon to true,
            R.id.btnSettings to true, R.id.btnClean to true, R.id.btnTune to true, R.id.btnSleep to true, R.id.btnPower to true)) {
            findViewById<View>(id)?.background = Theme.chip(dn, oval)
        }
    }

    private fun showAccentMenu() {
        UiDialogs.screen { showAccentMenu() }
        UiDialogs.menu(
            this, L.t("Акцентный цвет"), Theme.names,
            Theme.colors.map { intArrayOf(it) as IntArray? }, Theme.index
        ) { i ->
            Theme.set(prefs, i)
            applyChips()
            fillRows()
            refocusIfLost()
        }
    }

    private fun showBrightnessDialog() {
        val cur = prefs.getInt("bright", 100).coerceIn(10, 100)
        UiDialogs.slider(
            this, L.t("Яркость обоев"), cur, 10, 100, 5,
            { "${it}%" },
            { v ->
                prefs.edit().putInt("bright", v).apply()
                applyBackground()
            },
            { }
        )
    }

    private fun glow(cx: Float, cy: Float, color: Int, radius: Float): GradientDrawable {
        val g = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color, color and 0x00FFFFFF)
        )
        g.gradientType = GradientDrawable.RADIAL_GRADIENT
        g.gradientRadius = radius
        g.setGradientCenter(cx, cy)
        return g
    }

    private fun bgDrawable(idx: Int, w: Float): Drawable {
        val layers = ArrayList<Drawable>()
        val n = presets.size
        when {
            idx == n -> {
                layers.add(ColorDrawable(0xFF05060A.toInt()))
                layers.add(glow(0.45f, 0.0f, 0xAAFF8A3D.toInt(), w * 0.55f))
                layers.add(glow(1.0f, 0.25f, 0x990A84FF.toInt(), w * 0.50f))
                layers.add(glow(0.85f, 1.0f, 0x6630D158.toInt(), w * 0.45f))
            }
            idx == n + 1 -> {
                layers.add(ColorDrawable(0xFF030812.toInt()))
                layers.add(glow(0.2f, 0.1f, 0x990A84FF.toInt(), w * 0.60f))
                layers.add(glow(0.9f, 0.9f, 0x6630D5C8.toInt(), w * 0.50f))
                layers.add(glow(0.6f, 0.5f, 0x335E5CE6.toInt(), w * 0.50f))
            }
            idx >= n + 2 && idx - (n + 2) < extraBg.size -> {
                val b = extraBg[idx - (n + 2)]
                if (b.c2 != 0) {
                    layers.add(GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(b.c1, b.c2)))
                } else {
                    layers.add(ColorDrawable(b.c1))
                }
                for (g in b.glows) layers.add(glow(g.x, g.y, g.color, w * g.r))
            }
            else -> {
                val p = presets[idx.coerceIn(0, n - 1)]
                layers.add(
                    GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.parseColor(p.c1), Color.parseColor(p.c2))
                    )
                )
            }
        }
        return LayerDrawable(layers.toTypedArray())
    }

    private fun applyBackground() {
        try {
            val layers = ArrayList<Drawable>()
            val bg = prefs.getString("bg", "preset:0") ?: "preset:0"
            if (bg == "video" && !SafeMode.on && VideoBg.file(this).exists()) {
                videoBg?.attach(prefs.getInt("bright", 100).coerceIn(10, 100))
                return
            }
            videoBg?.detach()
            var done = false
            if (bg == "image") {
                val f = File(filesDir, "bg.jpg")
                if (bgBitmap == null && f.exists()) {
                    val o = BitmapFactory.Options()
                    o.inPreferredConfig = Bitmap.Config.RGB_565
                    bgBitmap = BitmapFactory.decodeFile(f.absolutePath, o)
                }
                val bmp = bgBitmap
                if (bmp != null) {
                    layers.add(BitmapDrawable(resources, bmp))
                    layers.add(ColorDrawable(0x40000000))
                    done = true
                }
            }
            if (!done) {
                val idx = if (bg.startsWith("preset:")) bg.substring(7).toIntOrNull() ?: 0 else 0
                layers.add(bgDrawable(idx, resources.displayMetrics.widthPixels.toFloat()))
            }
            val bright = prefs.getInt("bright", 100).coerceIn(10, 100)
            val dim = (100 - bright) * 255 / 100
            layers.add(ColorDrawable(Color.argb(dim, 0, 0, 0)))
            root.background = LayerDrawable(layers.toTypedArray())
        } catch (e: Throwable) {
            root.setBackgroundColor(Color.parseColor("#101114"))
        }
    }

    private fun storagePerm(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun pickImage() {
        if (checkSelfPermission(storagePerm()) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(storagePerm()), REQ_STORAGE)
            return
        }
        PhotoPicker(this).show({ uri -> importImage(uri) }, { systemPickImage() })
    }

    /** Видеофон: свой выбор из памяти/флешки (системное окно на ТВ часто показывает только фото). */
    private fun pickVideo() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), REQ_VIDEO_PERM)
            return
        }
        PhotoPicker(this, video = true).show({ uri -> importVideo(uri) }, { systemPickVideo() })
    }

    private fun systemPickVideo() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "video/*"
            startActivityForResult(i, REQ_VIDEO)
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("На этом устройстве нет выбора файлов"), Toast.LENGTH_LONG).show()
        }
    }

    private fun importVideo(uri: Uri) {
        Toast.makeText(this, L.t("Ставлю видеофон…"), Toast.LENGTH_SHORT).show()
        Thread {
            val ok = VideoBg.importFrom(applicationContext, uri)
            runOnUiThread {
                if (ok) {
                    applyBackground()
                    videoBg?.play()
                    Toast.makeText(this, L.t("Видеофон установлен"), Toast.LENGTH_SHORT).show()
                } else Toast.makeText(this, L.t("Не удалось поставить видеофон"), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun systemPickImage() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "image/*"
            startActivityForResult(i, REQ_IMAGE)
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("На этом устройстве нет выбора файлов"), Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (CloudLite.onResult(this, requestCode, resultCode, data)) return
        if (requestCode == REQ_VIDEO) {
            if (resultCode == RESULT_OK) data?.data?.let { importVideo(it) }
            return
        }
        if (requestCode == REQ_M3U) {
            if (resultCode == RESULT_OK) data?.data?.let { iptv?.importFile(it) }
            return
        }
        if (requestCode == REQ_HOME) {
            val ok = isDefaultLauncher()
            Toast.makeText(this, if (ok) L.t("Готово: лаунчер теперь главный экран") else L.t("Лаунчер пока не главный"), Toast.LENGTH_LONG).show()
            return
        }
        if (requestCode == REQ_EXPORT && resultCode == RESULT_OK) {
            data?.data?.let { exportTo(it) }
            return
        }
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK) {
            data?.data?.let { importFrom(it) }
            return
        }
        if (requestCode == REQ_IMAGE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            importImage(uri)
        }
        if (requestCode == REQ_ADMIN_SLEEP) {
            if (isAdminActive()) handler.postDelayed({ Power.sleep(this) { startSaver(sleep = true) } }, 500)
            return
        }
        if (requestCode == REQ_ADMIN) {
            if (isAdminActive()) {
                prefs.edit().putInt("saver_mode", 1).apply()
                Toast.makeText(this, L.t("Готово: экран будет выключаться полностью"), Toast.LENGTH_LONG).show()
            } else {
                prefs.edit().putInt("saver_mode", 0).apply()
                Toast.makeText(this, L.t("Права не выданы, оставлен чёрный экран"), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Картинка уменьшается (≤ ~2400 px, экономия памяти) и открывается редактор ракурса. */
    private fun importImage(uri: Uri) {
        Thread {
            try {
                val bounds = BitmapFactory.Options()
                bounds.inJustDecodeBounds = true
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
                val o = BitmapFactory.Options()
                o.inSampleSize = sample
                o.inPreferredConfig = Bitmap.Config.RGB_565
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, o)
                } ?: throw Exception(L.t("не удалось прочитать картинку"))
                FileOutputStream(File(filesDir, "bg_src.jpg")).use {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
                }
                prefs.edit().putFloat("bg_zoom", 1f).putFloat("bg_cx", 0.5f).putFloat("bg_cy", 0.5f).apply()
                runOnUiThread { showCropEditor() }
            } catch (e: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, L.f("Не удалось открыть картинку: {}", e), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Полноэкранный выбор ракурса: двигаем и масштабируем картинку, затем сохраняем. */
    private fun showCropEditor() {
        try {
            val f = File(filesDir, "bg_src.jpg")
            if (!f.exists()) {
                Toast.makeText(this, L.t("Нет картинки для настройки"), Toast.LENGTH_SHORT).show()
                return
            }
            val o = BitmapFactory.Options()
            o.inPreferredConfig = Bitmap.Config.RGB_565
            val bmp = BitmapFactory.decodeFile(f.absolutePath, o)
            if (bmp == null) {
                Toast.makeText(this, L.t("Не удалось открыть картинку"), Toast.LENGTH_SHORT).show()
                return
            }
            val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            dialog.setCancelable(false)

            val frame = FrameLayout(this)
            val cv = CropView(this, bmp)
            cv.setInitial(
                prefs.getFloat("bg_zoom", 1f),
                prefs.getFloat("bg_cx", 0.5f),
                prefs.getFloat("bg_cy", 0.5f)
            )
            frame.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

            val hint = TextView(this)
            hint.setTextColor(Color.WHITE)
            hint.textSize = 13f
            hint.gravity = Gravity.CENTER
            hint.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
            val hb = GradientDrawable()
            hb.shape = GradientDrawable.RECTANGLE
            hb.cornerRadius = dp(18f).toFloat()
            hb.setColor(0xB3000000.toInt())
            hint.background = hb
            val hl = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            hl.bottomMargin = dp(20f)
            frame.addView(hint, hl)

            fun updateHint() {
                hint.text = if (cv.mode == 0)
                    L.t("СДВИГ: стрелки двигают кадр · OK — масштаб · Назад — меню")
                else
                    L.t("МАСШТАБ: вверх/вправо — ближе, вниз/влево — дальше · OK — сдвиг · Назад — меню")
            }
            updateHint()
            cv.onModeChanged = { updateHint() }

            dialog.setContentView(frame)
            dialog.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) showCropMenu(dialog, cv)
                    true
                } else false
            }
            dialog.setOnDismissListener { cropOpen = false }
            cropOpen = true
            dialog.show()
            cv.requestFocus()
        } catch (e: Throwable) {
            cropOpen = false
            Toast.makeText(this, L.f("Ошибка редактора: {}", e), Toast.LENGTH_LONG).show()
        }
    }

    private fun showCropMenu(dialog: Dialog, cv: CropView) {
        UiDialogs.menu(this, L.t("Ракурс обоев"), listOf(L.t("Сохранить"), L.t("Продолжить"), L.t("Отмена"))) { i ->
            when (i) {
                0 -> saveCrop(dialog, cv)
                2 -> dialog.dismiss()
            }
        }
    }

    private fun saveCrop(dialog: Dialog, cv: CropView) {
        val st = cv.state()
        val out = cv.render(minOf(1280, resources.displayMetrics.widthPixels))
        Thread {
            try {
                FileOutputStream(File(filesDir, "bg.jpg")).use {
                    out.compress(Bitmap.CompressFormat.JPEG, 88, it)
                }
                prefs.edit()
                    .putString("bg", "image")
                    .putFloat("bg_zoom", st[0])
                    .putFloat("bg_cx", st[1])
                    .putFloat("bg_cy", st[2])
                    .apply()
                bgBitmap = null
                runOnUiThread {
                    applyBackground()
                    dialog.dismiss()
                    Toast.makeText(this, L.t("Обои установлены"), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, L.f("Не удалось сохранить: {}", e), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ---------- Заставка: экран выключается ----------

    private fun timeLabel(m: Int) = if (m == 0) L.t("выключена") else L.f("{} мин", m)

    private fun adminComponent() = ComponentName(this, AdminReceiver::class.java)

    private fun isAdminActive(): Boolean = try {
        (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(adminComponent())
    } catch (e: Throwable) {
        false
    }

    /** Право «выключать экран» для кнопки «Сон» — нужно, только если служба лаунчера этого не умеет. */
    private fun requestSleepAdmin() {
        if (isAdminActive()) {   // право есть, но устройство экран не выключило — гасим сами
            startSaver(sleep = true)
            return
        }
        try {
            startActivityForResult(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent())
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, L.t("Нужно, чтобы лаунчер мог полностью выключать экран.")), REQ_ADMIN_SLEEP)
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("Включите службу лаунчера в «Специальных возможностях» — кнопка «Сон» выключает экран через неё"), Toast.LENGTH_LONG).show()
        }
    }

    private fun requestAdmin() {
        try {
            val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent())
            i.putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                L.t("Нужно, чтобы лаунчер мог полностью выключать экран.")
            )
            startActivityForResult(i, REQ_ADMIN)
        } catch (e: Throwable) {
            prefs.edit().putInt("saver_mode", 0).apply()
            Toast.makeText(
                this,
                L.t("На этом устройстве нельзя выдать права. Работает чёрный экран."),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showSaverMenu() {
        UiDialogs.screen { showSaverMenu() }
        val min = prefs.getInt("saver_min", 0)
        val mode = prefs.getInt("saver_mode", 0)
        val entries = mutableListOf(
            MenuEntry(L.t("Включать через"), timeLabel(min)),
            MenuEntry(L.t("Режим"), when (mode) {
                1 -> L.t("полное выключение экрана")
                2 -> L.t("«Спектр» поверх приложений")
                ClockSaver.MODE -> L.t("часы и погода") + ClockSaver.city(this).takeIf { it.isNotBlank() }?.let { " · " + it.substringBefore(',') }.orEmpty()
                else -> L.t("чёрный экран")
            }),
            MenuEntry(L.t("Проверить сейчас"), L.t("любая кнопка пульта вернёт экран"))
        )
        if (mode == 2) entries.add(2, MenuEntry(L.t("Эффект «Спектра»"), SpectrumSaver.modeLabel(this)))
        if (mode == ClockSaver.MODE) entries.add(2, MenuEntry(L.t("Город для погоды"), ClockSaver.city(this).ifBlank { L.t("не выбран") }))
        val extra = mode == 2 || mode == ClockSaver.MODE
        UiDialogs.menuEx(this, L.t("Заставка"), entries) { i ->
            when (if (extra && i >= 2) i - 1 else i) {
                0 -> pickSaverTime()
                1 -> if (extra && i == 2) { if (mode == 2) pickSpectrumEffect() else pickWeatherCity() } else pickSaverMode()
                2 -> handler.postDelayed({ startSaver() }, 500)
            }
        }
    }

    private fun pickSaverTime() {
        UiDialogs.screen { pickSaverTime() }
        val cur = prefs.getInt("saver_min", 0)
        UiDialogs.menu(
            this, L.t("Включать через"),
            saverTimes.map { if (it == 0) L.t("Выключена") else L.f("{} мин", it) },
            null, saverTimes.indexOf(cur)
        ) { i ->
            prefs.edit().putInt("saver_min", saverTimes[i]).apply()
            applyKeepOn()
            resetSaverTimer()
            Toast.makeText(this, L.t("Любая кнопка пульта выключает заставку"), Toast.LENGTH_LONG).show()
        }
    }

    private fun pickSpectrumEffect() {
        UiDialogs.screen { pickSpectrumEffect() }
        val names = listOf(L.t("Как в «Спектре» (последний)")) + SpectrumSaver.NAMES.map { L.t(it) }
        UiDialogs.menu(this, L.t("Эффект «Спектра»"), names, null, SpectrumSaver.mode(this) + 1) { i ->
            prefs.edit().putInt("saver_spec_mode", i - 1).apply()
            showSaverMenu()
        }
    }

    private fun pickWeatherCity() {
        UiDialogs.input(this, L.t("Город для погоды"), ClockSaver.city(this).substringBefore(',')) { name ->
            ClockSaver.setCity(this, name) { found ->
                Toast.makeText(this, found ?: L.t("Город не найден или нет интернета"), Toast.LENGTH_SHORT).show()
                showSaverMenu()
            }
        }
    }

    private fun pickSaverMode() {
        UiDialogs.screen { pickSaverMode() }
        val mode = prefs.getInt("saver_mode", 0)
        val names = mutableListOf(L.t("Чёрный экран"), L.t("Полное выключение экрана"))
        val ids = mutableListOf(0, 1)
        names += L.t("«Спектр» поверх приложений"); ids += 2
        names += L.t("Часы и погода"); ids += ClockSaver.MODE
        UiDialogs.menu(
            this, L.t("Режим заставки"),
            names, null, ids.indexOf(mode).coerceAtLeast(0)
        ) { k ->
            val i = ids[k]
            if (i == ClockSaver.MODE) {
                prefs.edit().putInt("saver_mode", ClockSaver.MODE).apply()
                if (LauncherAccessibilityService.inst == null)
                    Toast.makeText(this, L.t("Чтобы заставка появлялась и в других приложениях, включите службу лаунчера в «Специальных возможностях»"), Toast.LENGTH_LONG).show()
                if (ClockSaver.city(this).isBlank()) pickWeatherCity()
            } else if (i == 2) {
                prefs.edit().putInt("saver_mode", 2).apply()
                if (LauncherAccessibilityService.inst == null)
                    Toast.makeText(this, L.t("Чтобы заставка появлялась и в других приложениях, включите службу лаунчера в «Специальных возможностях»"), Toast.LENGTH_LONG).show()
                pickSpectrumEffect()
            } else if (i == 1) {
                if (isAdminActive()) {
                    prefs.edit().putInt("saver_mode", 1).apply()
                } else {
                    requestAdmin()
                }
            } else {
                prefs.edit().putInt("saver_mode", 0).apply()
            }
        }
    }

    private fun applyKeepOn() {
        if (prefs.getInt("saver_min", 0) > 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun resetSaverTimer() {
        handler.removeCallbacks(saverRunnable)
        val m = prefs.getInt("saver_min", 0)
        if (m > 0 && resumed && !saverShown && !iptvOpen) handler.postDelayed(saverRunnable, m * 60_000L)
    }

    private fun setWindowBrightness(v: Float) {
        val lp = window.attributes
        lp.screenBrightness = v
        window.attributes = lp
    }

    private fun startSaver(sleep: Boolean = false) {
        if (!resumed || saverShown) return
        UiDialogs.dismissCurrent()
        // «Спектр» поверх экрана (кроме таймера сна — там гасим экран)
        if (!sleep && !SafeMode.on && SpectrumSaver.active(this) && SpectrumSaver.launch(this)) return
        if (!sleep && ClockSaver.active(this) && ClockSaver.launch(this)) return
        if (prefs.getInt("saver_mode", 0) == 1 && isAdminActive()) {
            try {
                Power.stayAwake(this)
                (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).lockNow()
                return
            } catch (e: Throwable) {
            }
        }
        saverShown = true
        if (sleep) {
            sleepSaver = true
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        saverView.animate().cancel()
        saverView.alpha = if (Anim.enabled) 0f else 1f
        saverView.visibility = View.VISIBLE
        if (Anim.enabled) {
            saverView.animate().alpha(1f).setDuration(Anim.dur(700)).withEndAction {
                if (saverShown) setWindowBrightness(0f)
            }.start()
        } else {
            setWindowBrightness(0f)
        }
        stopEq()
        handler.removeCallbacks(eqGateRunnable)
        updateClockActive()
    }

    private fun hideSaverQuiet() {
        if (!saverShown) return
        saverShown = false
        if (sleepSaver) {
            sleepSaver = false
            applyKeepOn()
        }
        saverView.animate().cancel()
        saverView.alpha = 1f
        saverView.visibility = View.GONE
        setWindowBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    private fun hideSaver() {
        hideSaverQuiet()
        updateClockActive()
        scheduleEq()
        resetSaverTimer()
    }

    // ---------- Спектрометр ----------

    private fun eqEnabled() = !SafeMode.on && prefs.getBoolean("eq_on", false)

    private fun eqEffect() = prefs.getInt("eq_effect", 0).coerceIn(0, effectNames.size - 1)

    /** 0 — звук этого устройства, 1 — микрофон телефона по Wi‑Fi. */
    private fun eqSource() = prefs.getInt("eq_src", 0).coerceIn(0, 1)

    private fun eqSourceNames() = listOf(L.t("Звук этого устройства"), L.t("Микрофон телефона по Wi‑Fi"))

    private fun startPhoneMic() {
        if (phoneMic != null) { phoneMic?.waveMode = eqEffect() == 0; return }
        val feed = PhoneMicFeed(this, spectro) { st ->
            runOnUiThread {
                if (st != phoneMicStatus && resumed && !saverShown) {
                    phoneMicStatus = st
                    Toast.makeText(this, st, Toast.LENGTH_SHORT).show()
                }
            }
        }
        feed.waveMode = eqEffect() == 0
        phoneMic = feed
        feed.start()
    }

    private fun applyEqLook() {
        val idx = prefs.getInt("eq_colors", 0).coerceIn(0, eqPalettes.size - 1)
        spectro.setPalette(eqPalettes[idx].colors)
        spectro.lineWidthDp = prefs.getInt("eq_width", 3).coerceIn(1, 12).toFloat()
        spectro.smoothness = prefs.getInt("eq_smooth", 2).coerceIn(0, 2)
        spectro.effect = eqEffect()
        spectro.visibility = if (eqEnabled()) View.VISIBLE else View.GONE
    }

    private fun showEqMenu() {
        UiDialogs.screen { showEqMenu() }
        val on = eqEnabled()
        val palName = eqPalettes[prefs.getInt("eq_colors", 0).coerceIn(0, eqPalettes.size - 1)].name
        val entries = listOf(
            MenuEntry(if (on) L.t("Выключить спектрометр") else L.t("Включить спектрометр"), if (on) L.t("сейчас включён") else L.t("сейчас выключен")),
            MenuEntry(L.t("Эффект"), effectNames[eqEffect()]),
            MenuEntry(L.t("Цвет"), L.f("{} (не влияет на огонь и радугу)", palName)),
            MenuEntry(L.t("Ширина линии"), "${prefs.getInt("eq_width", 3)} dp"),
            MenuEntry(L.t("Плавность осциллографа"), smoothNames[prefs.getInt("eq_smooth", 2).coerceIn(0, 2)]),
            MenuEntry(L.t("Источник звука"), eqSourceNames()[eqSource()])
        )
        UiDialogs.menuEx(this, L.t("Спектрометр"), entries) { i ->
            when (i) {
                0 -> {
                    prefs.edit().putBoolean("eq_on", !on).apply()
                    eqFailed = false
                    applyEqLook()
                    if (!on) {
                        scheduleEq()
                    } else {
                        handler.removeCallbacks(eqGateRunnable)
                        stopEq()
                    }
                }
                1 -> UiDialogs.menu(
                    this, L.t("Эффект спектрометра"),
                    effectNames, null, eqEffect()
                ) { e ->
                    prefs.edit().putInt("eq_effect", e).putBoolean("eq_on", true).apply()
                    eqFailed = false
                    applyEqLook()
                    stopEq()
                    scheduleEq()
                }
                2 -> UiDialogs.menu(
                    this, L.t("Цвет спектрометра"),
                    eqPalettes.map { it.name },
                    eqPalettes.map { it.colors as IntArray? },
                    prefs.getInt("eq_colors", 0)
                ) { c ->
                    prefs.edit().putInt("eq_colors", c).apply()
                    applyEqLook()
                }
                3 -> UiDialogs.slider(
                    this, L.t("Ширина линии"), prefs.getInt("eq_width", 3).coerceIn(1, 12), 1, 12, 1,
                    { "${it} dp" },
                    { v ->
                        prefs.edit().putInt("eq_width", v).apply()
                        applyEqLook()
                    },
                    { }
                )
                4 -> UiDialogs.menu(
                    this, L.t("Плавность осциллографа"),
                    smoothNames, null, prefs.getInt("eq_smooth", 2).coerceIn(0, 2)
                ) { k ->
                    prefs.edit().putInt("eq_smooth", k).apply()
                    applyEqLook()
                }
                5 -> UiDialogs.menu(
                    this, L.t("Источник звука"),
                    eqSourceNames(), null, eqSource()
                ) { k ->
                    prefs.edit().putInt("eq_src", k).putBoolean("eq_on", true).apply()
                    eqFailed = false
                    applyEqLook()
                    stopEq()
                    scheduleEq()
                    if (k == 1) Toast.makeText(this, L.t("На телефоне: Пульт → Настройки → «Раздавать микрофон по Wi‑Fi»"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun scheduleEq() {
        handler.removeCallbacks(eqGateRunnable)
        if (eqEnabled() && resumed && !saverShown && !iptvOpen) handler.post(eqGateRunnable)
    }

    /** Захват звука включается только пока что-то играет, в тишине процессор не нагружается. */
    private fun eqGate() {
        if (!eqEnabled() || saverShown || !resumed) {
            stopEq()
            return
        }
        if (eqSource() == 1) {
            if (phoneMic == null) startEq()
            return
        }
        val active = try {
            (getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive
        } catch (e: Throwable) {
            true
        }
        if (active) {
            if (visualizer == null && !eqFailed) startEq()
        } else if (visualizer != null) {
            stopEq()
        }
    }

    private fun startEq() {
        stopEq()
        if (!eqEnabled() || saverShown || !resumed) return
        if (eqSource() == 1) { startPhoneMic(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            eqFailed = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        try {
            val wave = eqEffect() == 0
            val v = Visualizer(0)
            v.enabled = false
            val range = Visualizer.getCaptureSizeRange()
            val want = if (wave) 512 else 256
            v.captureSize = want.coerceIn(range[0], range[1])
            val rate = minOf(Visualizer.getMaxCaptureRate(), 20000)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vis: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                    if (waveform != null) spectro.feedWave(waveform)
                }

                override fun onFftDataCapture(vis: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft != null) spectro.feedFft(fft, samplingRate)
                }
            }, rate, wave, !wave)
            v.enabled = true
            visualizer = v
        } catch (e: Throwable) {
            visualizer = null
            eqFailed = true
            Toast.makeText(this, L.t("Устройство не даёт получить звук для спектрометра"), Toast.LENGTH_LONG).show()
        }
    }

    private fun stopEq() {
        phoneMic?.stop()
        phoneMic = null
        phoneMicStatus = ""
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (e: Throwable) {
        }
        visualizer = null
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_STORAGE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) pickImage()
            else systemPickImage()
            return
        }
        if (requestCode == REQ_VIDEO_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) pickVideo()
            else systemPickVideo()
            return
        }
        if (requestCode == REQ_AUDIO) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                eqFailed = false
                scheduleEq()
            } else {
                Toast.makeText(this, L.t("Без доступа к звуку спектрометр не работает"), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------- Анимация ----------

    /** Строки приложений мягко выезжают снизу одна за другой. */
    private fun playAppear() {
        if (!Anim.enabled) return
        var delay = 0L
        for (ui in uiRows) {
            if (ui.root.visibility != View.VISIBLE) continue
            ui.root.animate().cancel()
            ui.root.alpha = 0f
            ui.root.translationY = dp(28f).toFloat()
            ui.root.animate().alpha(1f).translationY(0f)
                .setStartDelay(delay)
                .setDuration(Anim.dur(420).coerceAtLeast(1))
                .setInterpolator(Anim.moveInterp())
                .start()
            delay += Anim.dur(80)
        }
    }

    private fun showAnimMenu() {
        UiDialogs.screen { showAnimMenu() }
        val entries = listOf(
            MenuEntry(L.t("Скорость"), Anim.speedNames[Anim.speed]),
            MenuEntry(L.t("Вид анимации"), Anim.styleNames[Anim.style]),
            MenuEntry(L.t("Показать пример"), L.t("строки приложений выедут снизу"))
        )
        UiDialogs.menuEx(this, L.t("Анимация"), entries) { i ->
            when (i) {
                0 -> UiDialogs.menu(this, L.t("Скорость анимации"), Anim.speedNames, null, Anim.speed) { s ->
                    prefs.edit().putInt("anim_speed", s).apply()
                    Anim.load(prefs)
                    playAppear()
                }
                1 -> UiDialogs.menu(
                    this, L.t("Вид анимации"),
                    Anim.styleNames.mapIndexed { k, n -> n + " — " + Anim.styleSubs[k] },
                    null, Anim.style
                ) { s ->
                    prefs.edit().putInt("anim_style", s).apply()
                    Anim.load(prefs)
                    playAppear()
                }
                2 -> playAppear()
            }
        }
    }

    // ---------- Главный экран (как у Projectivy Launcher) ----------

    private fun isDefaultLauncher(): Boolean = try {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    } catch (e: Throwable) {
        false
    }

    /** Просит у системы сделать лаунчер главным: системное окно выбора, настройки или выбор при нажатии Home. */
    private fun requestHome() {
        if (isDefaultLauncher()) {
            Toast.makeText(this, L.t("Этот лаунчер уже главный экран"), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME)
                    return
                }
            }
        } catch (e: Throwable) {
        }
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            Toast.makeText(this, L.t("Выберите «Лаунчер» в списке главных экранов"), Toast.LENGTH_LONG).show()
            return
        } catch (e: Throwable) {
        }
        UiDialogs.menuEx(
            this, L.t("Сделать главным через ADB"),
            listOf(
                MenuEntry(L.t("Команда для ADB (надёжно, окно выбора больше не появится)"), "adb shell cmd package set-home-activity ${packageName}/.MainActivity"),
                MenuEntry(L.t("Понятно"))
            )
        ) { }
    }

    /** Один раз при первом запуске предлагаем сделать лаунчер главным. */
    private fun askHomeOnce() {
        if (!resumed || cropOpen || UiDialogs.isShowing()) return
        if (prefs.getBoolean("home_asked", false) || isDefaultLauncher()) return
        prefs.edit().putBoolean("home_asked", true).apply()
        val entries = listOf(
            MenuEntry(L.t("Да, сделать главным"), L.t("кнопка Home будет открывать этот лаунчер")),
            MenuEntry(L.t("Позже"), L.t("можно сделать в Настройка → Главный экран"))
        )
        UiDialogs.menuEx(this, L.t("Сделать лаунчер главным экраном?"), entries) { i ->
            if (i == 0) requestHome()
        }
    }

    // ---------- Скрытие, сведения и удаление приложений ----------

    private fun hiddenSet(): Set<String> =
        (prefs.getString("hidden", "") ?: "").split(",").filter { it.isNotEmpty() }.toSet()

    private fun saveHidden(s: Collection<String>) {
        prefs.edit().putString("hidden", s.joinToString(",")).apply()
    }

    private fun hideApp(app: AppInfo) {
        val h = hiddenSet().toMutableSet()
        h.add(app.pkg)
        saveHidden(h)
        allApps = fullApps.filter { it.pkg !in h }
        fillRows()
        refocusIfLost()
        Toast.makeText(this, L.f("«{}» скрыто. Вернуть: Настройка → Скрытые приложения", app.label), Toast.LENGTH_LONG).show()
    }

    private fun showHiddenPicker() {
        val names = fullApps.map { it.label }
        val h0 = hiddenSet()
        val checked = BooleanArray(fullApps.size) { fullApps[it].pkg in h0 }
        val gone = h0.filter { p -> fullApps.none { it.pkg == p } }
        fun apply() {
            val chosen = fullApps.filterIndexed { i, _ -> checked[i] }.map { it.pkg }
            saveHidden(chosen + gone)
            val nh = hiddenSet()
            allApps = fullApps.filter { it.pkg !in nh }
            fillRows()
        }
        UiDialogs.multi(this, L.t("Скрытые приложения (отмечены — скрыты)"), names, checked, { apply() }, apps = fullApps) {
            apply()
            refocusIfLost()
        }
    }

    private fun openAppInfo(app: AppInfo) {
        startSafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
    }

    private fun uninstallApp(app: AppInfo) {
        try {
            val ai = packageManager.getApplicationInfo(app.pkg, 0)
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (system) {
                Toast.makeText(this, L.t("Системное приложение нельзя удалить, но его можно скрыть"), Toast.LENGTH_LONG).show()
                return
            }
        } catch (e: Throwable) {
        }
        UiDialogs.menu(this, L.f("Удалить «{}»?", app.label), listOf(L.t("Да, удалить"), L.t("Отмена"))) { i ->
            if (i == 0) startSafe(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
        }
    }

    // ---------- Таймер сна ----------

    private fun sleepEnd(): Long = prefs.getLong("sleep_end", 0L)

    private fun sleepLabel(): String {
        val left = sleepEnd() - System.currentTimeMillis()
        return if (left > 0) L.f("осталось {} мин", (left / 60000L).toInt() + 1) else L.t("выключен")
    }

    private fun sleepPending(): PendingIntent = PendingIntent.getBroadcast(
        this, 7, Intent(this, SleepReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun setSleep(min: Int) {
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        am.cancel(sleepPending())
        if (min <= 0) {
            prefs.edit().remove("sleep_end").apply()
            Toast.makeText(this, L.t("Таймер сна выключен"), Toast.LENGTH_SHORT).show()
            return
        }
        val at = System.currentTimeMillis() + min * 60_000L
        prefs.edit().putLong("sleep_end", at).apply()
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, sleepPending())
        } catch (e: Throwable) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, sleepPending())
        }
        Toast.makeText(this, L.f("Через {} мин музыка остановится, экран погаснет", min), Toast.LENGTH_LONG).show()
    }

    private fun showSleepMenu() {
        UiDialogs.screen { showSleepMenu() }
        val times = listOf(15, 30, 45, 60, 90, 120)
        val labels = listOf(L.t("15 минут"), L.t("30 минут"), L.t("45 минут"), L.t("1 час"), L.t("1,5 часа"), L.t("2 часа"))
        val entries = ArrayList<MenuEntry>()
        entries.add(MenuEntry(L.t("Выключить через"), header = true))
        for (l in labels) entries.add(MenuEntry(l))
        entries.add(MenuEntry(L.t("Управление"), header = true))
        entries.add(MenuEntry(L.t("Отключить таймер"), L.f("сейчас: {}", sleepLabel())))
        UiDialogs.menuEx(this, L.t("Таймер сна"), entries) { i ->
            if (i in 1..times.size) setSleep(times[i - 1]) else if (i == entries.size - 1) setSleep(0)
        }
    }

    // ---------- Автозапуск приложения при включении ----------

    private fun showLangPicker() {
        UiDialogs.pick(this, "Язык / Language / Тіл", L.labels(), L.index()) { i ->
            L.set(this, L.CODES[i])
            recreate()
        }
    }

    private fun showScalePicker(title: String, key: String, recreateAfter: Boolean) {
        val vals = listOf(70, 80, 90, 100, 115, 130, 150, 175)
        val cur = prefs.getInt(key, 100)
        UiDialogs.pick(this, title, vals.map { "${it}%" + if (it == 100) L.t(" (обычный)") else "" }, vals.indexOf(cur)) { i ->
            prefs.edit().putInt(key, vals[i]).apply()
            if (recreateAfter) recreate() else {
                buildRows()
                refocusIfLost()
            }
        }
    }

    private fun toggleLauncherBoot() {
        val on = !prefs.getBoolean("launcher_boot", true)
        prefs.edit().putBoolean("launcher_boot", on).apply()
        if (on) {
            var msg = L.t("Лаунчер будет открываться сам после включения")
            try {
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    msg = L.t("Включите «Поверх других окон» для лаунчера, иначе система может не пустить его при загрузке")
                }
            } catch (e: Throwable) {
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, L.t("Автозапуск лаунчера выключен"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAutostartMenu() {
        UiDialogs.screen { showAutostartMenu() }
        val names = ArrayList<String>()
        names.add(L.t("Не запускать"))
        names.addAll(fullApps.map { it.label })
        val cur = prefs.getString("auto_pkg", "") ?: ""
        val marked = if (cur.isEmpty()) 0 else fullApps.indexOfFirst { it.pkg == cur } + 1
        UiDialogs.pick(this, L.t("Запускать при включении"), names, marked) { i ->
            if (i == 0) {
                prefs.edit().putString("auto_pkg", "").apply()
                Toast.makeText(this, L.t("Автозапуск выключен"), Toast.LENGTH_SHORT).show()
            } else {
                val app = fullApps[i - 1]
                prefs.edit().putString("auto_pkg", app.pkg).apply()
                Toast.makeText(this, L.f("При включении запустится «{}»", app.label), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun cancelAutostart() {
        if (autoApp != null && !autoCancelled) {
            autoCancelled = true
            handler.removeCallbacks(autoRunnable)
        }
    }

    /** Лаунчер сам стартует при включении устройства, поэтому открываем выбранное приложение из него. */
    /** Режим телевизора: при каждом новом запуске лаунчера сразу открываем IPTV. */
    private fun checkIptvAutostart() {
        if (SafeMode.on || !prefs.getBoolean("iptv_autostart", false)) return
        if (!(prefs.getString("auto_pkg", "") ?: "").isEmpty()) return
        if (iptvOpen) return
        openIptv()
    }

    private fun checkAutostart() {
        val pkg = prefs.getString("auto_pkg", "") ?: ""
        if (pkg.isEmpty() || SafeMode.on) return
        if (fullApps.isEmpty()) {
            if (autoTries++ < 5) handler.postDelayed({ checkAutostart() }, 2000)
            return
        }
        val boot = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val last = prefs.getLong("auto_boot", 0L)
        if (Math.abs(boot - last) < 60_000L) return
        prefs.edit().putLong("auto_boot", boot).apply()
        if (SystemClock.elapsedRealtime() > 10 * 60_000L) return
        val app = fullApps.firstOrNull { it.pkg == pkg } ?: return
        autoApp = app
        autoCancelled = false
        Toast.makeText(this, L.f("Запуск «{}» через 4 секунды. Любая кнопка отменяет", app.label), Toast.LENGTH_LONG).show()
        handler.postDelayed(autoRunnable, 4000)
    }

    // ---------- Резервная копия настроек ----------

    private fun showBackupMenu() {
        UiDialogs.screen { showBackupMenu() }
        val entries = listOf(
            MenuEntry(L.t("Сохранить настройки в файл"), L.t("строки, цвета, фон, заставка, спектрометр")),
            MenuEntry(L.t("Восстановить из файла"), L.t("заменит текущие настройки")),
            MenuEntry(L.t("Отправить копию через «Передача»"), L.t("на другое устройство по Wi‑Fi или Bluetooth")),
            MenuEntry(L.t("Открыть «Передача»"), L.t("файлы и плейлисты между устройствами"))
        )
        UiDialogs.menuEx(this, L.t("Резервная копия"), entries) { i ->
            when (i) {
                0 -> startExport()
                1 -> startImport()
                2 -> sendBackupToPeredacha()
                else -> openPeredacha()
            }
        }
    }

    // ---------- Связь с приложением «Передача» ----------

    private fun handleImport(i: Intent?) {
        val kind = i?.getStringExtra("import_kind") ?: return
        val uri = i.data ?: return
        i.removeExtra("import_kind")
        if (kind == "m3u") {
            openIptv()
            iptv?.importFile(uri)
            Toast.makeText(this, L.t("Плейлист добавлен в IPTV"), Toast.LENGTH_LONG).show()
        } else {
            UiDialogs.menu(this, L.t("Применить полученные настройки?"), listOf(L.t("Да, заменить настройки"), L.t("Отмена"))) { n ->
                if (n == 0) importFrom(uri)
            }
        }
    }

    private fun sendBackupToPeredacha() {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(this, L.t("Нужен Android 10 или новее. Сохраните копию в файл и отправьте вручную."), Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            try {
                val name = "launcher-backup-" +
                    java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date()) + ".json"
                val cv = android.content.ContentValues()
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                    ?: throw Exception(L.t("не удалось создать файл"))
                contentResolver.openOutputStream(uri)?.use { it.write(buildBackup().toByteArray(Charsets.UTF_8)) }
                runOnUiThread {
                    try {
                        val i = Intent(Intent.ACTION_SEND)
                        i.type = "application/json"
                        i.putExtra(Intent.EXTRA_STREAM, uri)
                        i.setPackage("com.example.peredacha")
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(i)
                    } catch (e: Throwable) {
                        Toast.makeText(this, L.t("Установите приложение «Передача»"), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, L.f("Не удалось подготовить копию: {}", e), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun openPeredacha() {
        val i = packageManager.getLaunchIntentForPackage("com.example.peredacha")
        if (i == null) {
            Toast.makeText(this, L.t("Приложение «Передача» не установлено"), Toast.LENGTH_LONG).show()
        } else {
            startSafe(i)
        }
    }

    private fun backupFile() = File(getExternalFilesDir(null) ?: filesDir, "launcher-backup.json")

    private fun buildBackup(): String {
        val root = JSONObject()
        root.put("v", 1)
        val p = JSONObject()
        for ((k, v) in prefs.all) {
            if (k == "auto_boot" || k == "sleep_end") continue
            val o = JSONObject()
            when (v) {
                is String -> { o.put("t", "s"); o.put("v", v) }
                is Int -> { o.put("t", "i"); o.put("v", v) }
                is Long -> { o.put("t", "l"); o.put("v", v) }
                is Float -> { o.put("t", "f"); o.put("v", v.toDouble()) }
                is Boolean -> { o.put("t", "b"); o.put("v", v) }
                else -> continue
            }
            p.put(k, o)
        }
        root.put("prefs", p)
        val img = File(filesDir, "bg.jpg")
        if (img.exists() && img.length() < 3_000_000L) {
            root.put("bg_image", Base64.encodeToString(img.readBytes(), Base64.NO_WRAP))
        }
        return root.toString()
    }

    private fun startExport() {
        try {
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "application/json"
            i.putExtra(Intent.EXTRA_TITLE, "launcher-backup.json")
            startActivityForResult(i, REQ_EXPORT)
        } catch (e: Throwable) {
            try {
                val f = backupFile()
                f.writeText(buildBackup())
                Toast.makeText(this, L.f("Сохранено: {}", f.absolutePath), Toast.LENGTH_LONG).show()
            } catch (e2: Throwable) {
                Toast.makeText(this, L.f("Не удалось сохранить: {}", e2), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportTo(uri: Uri) {
        Thread {
            try {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(buildBackup().toByteArray(Charsets.UTF_8))
                }
                runOnUiThread { Toast.makeText(this, L.t("Копия сохранена"), Toast.LENGTH_SHORT).show() }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, L.f("Не удалось сохранить: {}", e), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun startImport() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            startActivityForResult(i, REQ_IMPORT)
        } catch (e: Throwable) {
            val f = backupFile()
            if (f.exists()) {
                applyBackup(f.readText())
            } else {
                Toast.makeText(this, L.t("Нет выбора файлов и нет копии в папке приложения"), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importFrom(uri: Uri) {
        Thread {
            try {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw Exception(L.t("файл пустой"))
                runOnUiThread { applyBackup(text) }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, L.f("Не удалось прочитать файл: {}", e), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun applyBackup(text: String) {
        try {
            val root = JSONObject(text)
            val p = root.getJSONObject("prefs")
            val keepBoot = prefs.getLong("auto_boot", 0L)
            val ed = prefs.edit()
            ed.clear()
            val keys = p.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = p.getJSONObject(k)
                when (o.getString("t")) {
                    "s" -> ed.putString(k, o.getString("v"))
                    "i" -> ed.putInt(k, o.getInt("v"))
                    "l" -> ed.putLong(k, o.getLong("v"))
                    "f" -> ed.putFloat(k, o.getDouble("v").toFloat())
                    "b" -> ed.putBoolean(k, o.getBoolean("v"))
                }
            }
            ed.putLong("auto_boot", keepBoot)
            ed.apply()
            if (root.has("bg_image")) {
                File(filesDir, "bg.jpg").writeBytes(Base64.decode(root.getString("bg_image"), Base64.DEFAULT))
            }
            Anim.load(prefs)
            bgBitmap = null
            val hid = hiddenSet()
            allApps = fullApps.filter { it.pkg !in hid }
            loadRows()
            buildRows()
            applyBackground()
            applyEqLook()
            applyKeepOn()
            resetSaverTimer()
            eqFailed = false
            scheduleEq()
            refocusIfLost()
            Toast.makeText(this, L.t("Настройки восстановлены"), Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            Toast.makeText(this, L.f("Это не файл резервной копии: {}", e), Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Очистка быстрой памяти ----------

    private fun cleanMemory() {
        try {
            Toast.makeText(this, L.t("Очистка"), Toast.LENGTH_SHORT).show()
            Cleaner.run(this, null) { freed ->
                val got = if (freed > 0) L.f("Освобождено ≈ {} МБ.", freed) else L.t("Почти ничего не освободилось.")
                Toast.makeText(this, got, Toast.LENGTH_LONG).show()
            }
            fillRows()
        } catch (e: Throwable) {
            Toast.makeText(this, L.f("Ошибка очистки: {}", e), Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Запуск ----------

    private fun launch(app: AppInfo) {
        if (app.launch.action == KINO_OPEN) { startSafe(app.launch); return }  // «Продолжить» из Kino
        if (!Parental.allow(this, app.pkg) { startSafe(app.launch) }) return
        val recent = recentPackages()
        recent.remove(app.pkg)
        recent.add(0, app.pkg)
        saveRecent(recent)
        startSafe(app.launch)
    }

    // ---------- Bluetooth ----------

    private fun openBluetooth() {
        // сначала экраны настроек со списком устройств, а не поиск новых
        val list = ArrayList<Intent>()
        for (c in listOf(
            "com.android.settings" to "com.android.settings.Settings\$BluetoothSettingsActivity",
            "com.android.settings" to "com.android.settings.bluetooth.BluetoothSettings",
            "com.android.settings" to "com.android.settings.Settings\$ConnectedDeviceDashboardActivity",
            "com.android.tv.settings" to "com.android.tv.settings.accessories.AccessoriesActivity",
            "com.android.tv.settings" to "com.android.tv.settings.connectivity.ConnectedDevicesActivity"
        )) {
            list.add(Intent().setClassName(c.first, c.second))
        }
        list.add(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        list.add(Intent("com.android.tv.settings.accessories.ADD_ACCESSORY_SETTINGS"))
        list.add(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        for (i in list) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Throwable) {
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(this, L.t("Откройте раздел Bluetooth / Пульты и аксессуары"), Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("На этом устройстве нет настроек Bluetooth"), Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Кнопка «Домой» (специальные возможности) ----------

    private fun a11yEnabled(): Boolean {
        return try {
            val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            s.contains(packageName + "/", true) && s.contains("LauncherAccessibilityService")
        } catch (e: Throwable) {
            false
        }
    }

    private fun openA11ySettings() {
        Toast.makeText(this, L.t("Сервисы → «Лаунчер: кнопка «Домой»» → Включить"), Toast.LENGTH_LONG).show()
        for (x in listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SETTINGS)) {
            if (runCatching { startActivity(Intent(x).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }

    private fun homeKeyLabel(): String =
        if (!a11yEnabled()) L.t("служба выключена") else if (prefs.getBoolean("home_override", true)) L.t("включена") else L.t("служба на паузе")

    private fun showHomeKeyMenu() {
        UiDialogs.screen { showHomeKeyMenu() }
        val items = listOf(
            L.t("Открыть «Специальные возможности»"),
            if (prefs.getBoolean("home_override", true)) L.t("Пауза службы") else L.t("Включить службу")
        )
        UiDialogs.pick(act = this, title = L.t("Кнопка «Домой»"), names = items, marked = -1) { i ->
            if (i == 0) {
                Toast.makeText(this, L.t("Сервисы → «Лаунчер: кнопка «Домой»» → Включить"), Toast.LENGTH_LONG).show()
                var ok = false
                for (a in listOf(Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SETTINGS)) {
                    try {
                        startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        ok = true
                        break
                    } catch (e: Throwable) {
                    }
                }
                if (!ok) Toast.makeText(this, L.t("Не удалось открыть"), Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putBoolean("home_override", !prefs.getBoolean("home_override", true)).apply()
            }
        }
    }

    // ---------- Вкладка IPTV ----------

    private fun openIptv() {
        try {
            if (iptv == null) {
                iptv = IptvPanel(this, prefs, { closeIptv() }, { pickM3u() })
                iptvHost.addView(iptv, FrameLayout.LayoutParams(-1, -1))
            }
            handler.removeCallbacks(saverRunnable)
            stopEq()
            mainCol.visibility = View.GONE
            iptvHost.visibility = View.VISIBLE
            updateClockActive()
            iptv?.onShow()
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("IPTV не запустился: ") + e.message, Toast.LENGTH_LONG).show()
            closeIptv()
        }
    }

    private fun closeIptv() {
        iptv?.onHide()
        iptvHost.visibility = View.GONE
        mainCol.visibility = View.VISIBLE
        scheduleEq()
        resetSaverTimer()
        updateClockActive()
        findViewById<View>(R.id.btnIptv).requestFocus()
    }

    private fun pickM3u() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            startActivityForResult(i, REQ_M3U)
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("Нет файлового менеджера. Используйте ссылку."), Toast.LENGTH_LONG).show()
        }
    }

    private fun startSafe(intent: Intent) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, L.t("Не удалось открыть"), Toast.LENGTH_SHORT).show()
        }
    }
}
