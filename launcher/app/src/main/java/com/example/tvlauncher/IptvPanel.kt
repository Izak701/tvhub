package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.text.CueGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Канал. alts — запасные источники того же канала (включаются сами, если основной не работает). */
class IptvChannel(
    val name: String,
    val url: String,
    val group: String,
    val quality: Int,
    val alts: List<String> = emptyList()
) {
    val urls: List<String> get() = listOf(url) + alts
}

/** Видео с выбранным форматом кадра. Первый дочерний элемент — картинка. */
class VideoBox(ctx: android.content.Context) : FrameLayout(ctx) {
    var vw = 0
    var vh = 0
    var mode = 0
        set(v) {
            field = v
            requestLayout()
        }

    /** Обрезка краёв кадра (доля), убирает полосы у края картинки. Только в полном экране. */
    var crop = 0f
        set(v) {
            field = v
            requestLayout()
        }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val c = getChildAt(0) ?: return
        var cw = w
        var ch = h
        if (vw > 0 && vh > 0 && w > 0 && h > 0) {
            val ar = when (mode) {
                3 -> 16f / 9f
                4 -> 4f / 3f
                else -> vw.toFloat() / vh
            }
            when (mode) {
                2 -> {
                    cw = w
                    ch = h
                }
                1 -> {
                    if (w.toFloat() / h > ar) {
                        cw = w
                        ch = (w / ar).toInt()
                    } else {
                        ch = h
                        cw = (h * ar).toInt()
                    }
                }
                else -> {
                    if (w.toFloat() / h > ar) {
                        ch = h
                        cw = (h * ar).toInt()
                    } else {
                        cw = w
                        ch = (w / ar).toInt()
                    }
                }
            }
        }
        if (crop > 0f) {
            val cw2 = (cw * (1f + crop)).toInt()
            val ch2 = (ch * (1f + crop)).toInt()
            // больше обрезаем слева: именно там чаще всего видна полоса
            val x2 = (w - cw2) / 2 - (cw2 - cw) / 4
            val y2 = (h - ch2) / 2
            c.layout(x2, y2, x2 + cw2, y2 + ch2)
            return
        }
        val x = (w - cw) / 2
        val y = (h - ch) / 2
        c.layout(x, y, x + cw, y + ch)
    }
}

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class IptvPanel(
    private val act: Activity,
    private val prefs: SharedPreferences,
    private val onExit: () -> Unit,
    private val pickFile: () -> Unit
) : FrameLayout(act) {

    companion object {
        val qualityNames = listOf(L.t("Авто"), "1080p", "720p", "576p", "480p", "360p", "240p")
        private val qualityH = intArrayOf(Int.MAX_VALUE, 1080, 720, 576, 480, 360, 240)
        private val qualityW = intArrayOf(Int.MAX_VALUE, 1920, 1280, 1024, 854, 640, 426)
        val aspectNames = listOf(L.t("Вписать"), L.t("Обрезать"), L.t("Растянуть"), "16:9", "4:3")
        val bufferNames = listOf(L.t("Минимум (меньше памяти)"), L.t("Обычный"), L.t("Большой (для слабого интернета)"))
        val scaleNames = listOf(L.t("Обычный"), L.t("Крупный"), L.t("Очень крупный"))
        private val bufMin = intArrayOf(1500, 3000, 10000)
        private val bufMax = intArrayOf(6000, 16000, 45000)
        private val bufPlay = intArrayOf(500, 1000, 2000)
        private val bufRe = intArrayOf(1200, 2500, 5000)
        private val bufBytes = intArrayOf(8, 20, 40)
        val delayNames = listOf(L.t("Выкл (прямой эфир)"), L.t("5 секунд"), L.t("10 секунд"), L.t("20 секунд"), L.t("30 секунд"))
        private val delaySec = intArrayOf(0, 5, 10, 20, 30)

        // размеры для трёх масштабов текста
        private val pillSp = floatArrayOf(15f, 17f, 19f)
        private val pillH = intArrayOf(44, 50, 56)
        private val rowH = intArrayOf(58, 68, 80)
        private val nameSp = floatArrayOf(18f, 21f, 24f)
        private val subSp = floatArrayOf(12f, 14f, 16f)
        private val osdName = floatArrayOf(20f, 24f, 28f)
        private val osdSub = floatArrayOf(14f, 16f, 18f)
        private val ctrlSp = floatArrayOf(16f, 18f, 20f)
    }

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun sc() = prefs.getInt("iptv_scale", 1).coerceIn(0, 2)

    private var player: ExoPlayer? = null
    private var all: List<IptvChannel> = emptyList()
    private var shown: List<IptvChannel> = emptyList()
    private var group = ""
    private var query = ""
    private var favOnly = false
    private var curCh: IptvChannel? = null
    private var altIdx = 0
    private var fullscreen = false
    private var touchMode = false
    private var retries = 0
    /** Канал уже показывал картинку — обрыв лечим переподключением, а не «не работает». */
    private var chPlayed = false
    private var loopedAlts = false
    private var loadToken = 0
    private var loadMsg = ""
    private var nowTitle = ""
    private var okLong = false
    private var prevCh: IptvChannel? = null
    private val numBuf = StringBuilder()
    private var resumePending = false
    private var sleepEnd = 0L
    private val tvClock = TextView(act)
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val numRun = Runnable {
        val n = numBuf.toString().toIntOrNull()
        numBuf.setLength(0)
        if (n != null && n in 1..shown.size) {
            play(n - 1)
        } else {
            osd(L.f("Канала {} нет в списке", n), 2500)
        }
    }
    private val sleepRun = Runnable {
        sleepEnd = 0L
        Toast.makeText(act, L.t("IPTV выключен по таймеру"), Toast.LENGTH_LONG).show()
        onHide()
        onExit()
    }
    private var everReady = false
    private var audioWarned = false
    private var audioProf = 0
    private var playerProf = 0
    private val welcome = TextView(act)
    private var deadCache: MutableMap<String, Long>? = null
    private val watchdogRun = Runnable { failOver(L.t("источник не отвечает")) }
    private var favCache: List<IptvChannel>? = null

    private val toolbar = LinearLayout(act)
    private val pills = ArrayList<TextView>()
    private val brand = TextView(act)
    private val body = LinearLayout(act)
    private val leftHost = FrameLayout(act)
    private val left = LinearLayout(act)
    private val listHeader = TextView(act)
    private val listHint = TextView(act)
    private val list = RecyclerView(act)
    private val playerHost = FrameLayout(act)
    private val box = VideoBox(act)
    private val surface = SurfaceView(act)
    private val status = TextView(act)
    private val emptyView = TextView(act)
    private val info = LinearLayout(act)
    private val subText = TextView(act)
    private val tvNum = TextView(act)
    private val tvTitle = TextView(act)
    private val tvHint = TextView(act)
    private val ctrl = LinearLayout(act)
    private val ctrlBtns = ArrayList<TextView>()
    private val pauseIcon = LinearLayout(act)
    private val tabChannels: TextView
    private val tabFav: TextView
    private val tabReset: TextView
    private var btnPlay: TextView? = null
    private val adapter = ChAdapter()

    private val hideOsd = Runnable { status.visibility = View.GONE }
    private val hideInfo = Runnable {
        if (player?.playWhenReady != false) info.visibility = View.GONE
    }

    private var tx = 0f
    private var ty = 0f
    private var lastZap = 0L

    init {
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#17123A"), Color.parseColor("#0D1B2A"), Color.parseColor("#08080F"))
        )
        keepScreenOn = true
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        addView(col, FrameLayout.LayoutParams(-1, -1))

        toolbar.orientation = LinearLayout.HORIZONTAL
        toolbar.gravity = Gravity.CENTER_VERTICAL
        toolbar.setPadding(dp(32f), dp(14f), dp(32f), dp(8f))
        val tbScroll = HorizontalScrollView(act)
        tbScroll.isHorizontalScrollBarEnabled = false
        tbScroll.addView(toolbar, FrameLayout.LayoutParams(-2, -2))
        col.addView(tbScroll, LinearLayout.LayoutParams(-1, -2))

        brand.text = L.t("●  ТВ")
        brand.setTextColor(Theme.accent)
        brand.setTypeface(null, Typeface.BOLD)
        brand.letterSpacing = 0.15f
        brand.gravity = Gravity.CENTER_VERTICAL
        val brlp = LinearLayout.LayoutParams(-2, -2)
        brlp.marginEnd = dp(22f)
        toolbar.addView(brand, brlp)

        pill(L.t("‹  Главная")) { onExit() }
        val seg = LinearLayout(act)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        seg.background = GradientDrawable().also {
            it.setColor(Color.parseColor("#26FFFFFF"))
            it.cornerRadius = dp(30f).toFloat()
        }
        val slp2 = LinearLayout.LayoutParams(-2, -2)
        slp2.marginEnd = dp(10f)
        toolbar.addView(seg, slp2)
        tabChannels = pill(L.t("Каналы"), seg) { setFavOnly(false) }
        tabFav = pill(L.t("★  Избранное"), seg) { setFavOnly(true) }
        pill(L.t("Группы")) { showGroups() }
        pill(L.t("Поиск")) { askSearch() }
        tabReset = pill(L.t("✕  Сброс")) { resetFilter() }
        tabReset.visibility = View.GONE
        pill(L.t("Настройки")) { showSettings() }

        body.orientation = LinearLayout.HORIZONTAL
        body.setPadding(dp(32f), dp(4f), dp(32f), dp(16f))
        col.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        // левая колонка: заголовок, список, подсказка
        left.orientation = LinearLayout.VERTICAL
        leftHost.addView(left, FrameLayout.LayoutParams(-1, -1))
        body.addView(leftHost, LinearLayout.LayoutParams(0, -1, 1f))

        listHeader.setTextColor(Color.parseColor("#CCFFFFFF"))
        listHeader.setTypeface(null, Typeface.BOLD)
        listHeader.setSingleLine()
        listHeader.ellipsize = android.text.TextUtils.TruncateAt.END
        listHeader.setPadding(dp(6f), 0, dp(6f), dp(6f))
        left.addView(listHeader, LinearLayout.LayoutParams(-1, -2))

        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        list.itemAnimator = null
        list.clipToPadding = false
        list.isFocusable = false
        left.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        listHint.setTextColor(Color.parseColor("#80FFFFFF"))
        listHint.text = L.t("Удерживайте ОК на канале — в избранное или скрыть")
        listHint.setPadding(dp(6f), dp(8f), dp(6f), 0)
        left.addView(listHint, LinearLayout.LayoutParams(-1, -2))

        emptyView.setTextColor(Color.parseColor("#CCFFFFFF"))
        emptyView.gravity = Gravity.CENTER
        emptyView.setPadding(dp(16f), 0, dp(16f), 0)
        emptyView.visibility = View.GONE
        leftHost.addView(emptyView, FrameLayout.LayoutParams(-1, -1))

        playerHost.setBackgroundColor(Color.BLACK)
        val lp = LinearLayout.LayoutParams(0, -1, 1.4f)
        lp.marginStart = dp(16f)
        body.addView(playerHost, lp)
        box.addView(surface, FrameLayout.LayoutParams(-1, -1))
        playerHost.addView(box, FrameLayout.LayoutParams(-1, -1))
        welcome.text = L.t("▶\n\nВыберите канал\nи нажмите ОК")
        welcome.setTextColor(Color.parseColor("#B3FFFFFF"))
        welcome.gravity = Gravity.CENTER
        welcome.setLineSpacing(0f, 1.15f)
        welcome.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#2A1F6B"), Color.parseColor("#0F3A4A"))
        )
        playerHost.addView(welcome, FrameLayout.LayoutParams(-1, -1))

        status.setTextColor(Color.WHITE)
        status.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        status.background = GradientDrawable().also {
            it.setColor(Color.parseColor("#B3000000"))
            it.cornerRadius = dp(12f).toFloat()
        }
        val slp = FrameLayout.LayoutParams(-2, -2)
        slp.gravity = Gravity.TOP or Gravity.START
        slp.setMargins(dp(12f), dp(12f), 0, 0)
        playerHost.addView(status, slp)
        status.visibility = View.GONE

        // Нижняя панель: название, что идёт, подсказка, кнопки для касаний
        info.orientation = LinearLayout.VERTICAL
        info.setPadding(dp(20f), dp(12f), dp(20f), dp(12f))
        info.background = GradientDrawable().also {
            it.setColor(Color.parseColor("#EE0E0F1C"))
            it.setStroke(dp(1f), Color.parseColor("#33FFFFFF"))
            it.cornerRadius = dp(22f).toFloat()
        }
        tvNum.setTextColor(Theme.accent)
        tvNum.setTypeface(null, Typeface.BOLD)
        tvNum.setSingleLine()
        tvNum.ellipsize = android.text.TextUtils.TruncateAt.END
        tvTitle.setTextColor(Color.parseColor("#E6FFFFFF"))
        tvTitle.setSingleLine()
        tvTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        tvHint.setTextColor(Color.parseColor("#99FFFFFF"))
        tvHint.textSize = 12f
        tvHint.setSingleLine()
        tvHint.ellipsize = android.text.TextUtils.TruncateAt.END
        tvHint.setPadding(0, dp(4f), 0, 0)
        val headRow = LinearLayout(act)
        headRow.orientation = LinearLayout.HORIZONTAL
        headRow.gravity = Gravity.CENTER_VERTICAL
        headRow.addView(tvNum, LinearLayout.LayoutParams(0, -2, 1f))
        tvClock.setTextColor(Color.parseColor("#B3FFFFFF"))
        headRow.addView(tvClock, LinearLayout.LayoutParams(-2, -2))
        info.addView(headRow)
        info.addView(tvTitle)
        info.addView(tvHint)

        ctrl.orientation = LinearLayout.HORIZONTAL
        ctrl.setPadding(0, dp(10f), 0, 0)
        ctrlBtn(L.t("‹ Список")) { setFullscreen(false) }
        ctrlBtn(L.t("▲ Канал")) { zap(-1) }
        btnPlay = ctrlBtn(L.t("Пауза")) { togglePause() }
        ctrlBtn(L.t("▼ Канал")) { zap(1) }
        ctrlBtn("★") { toggleFavCurrent() }
        ctrlBtn(L.t("Скрыть")) { curCh?.let { hideChannel(it) } }
        ctrlBtn(L.t("Меню")) { quickMenu() }
        info.addView(ctrl, LinearLayout.LayoutParams(-1, -2))
        ctrl.visibility = View.GONE

        val ilp = FrameLayout.LayoutParams(-1, -2)
        ilp.gravity = Gravity.BOTTOM
        ilp.setMargins(dp(16f), 0, dp(16f), dp(16f))
        playerHost.addView(info, ilp)
        info.visibility = View.GONE

        // Субтитры поверх картинки
        subText.setTextColor(Color.WHITE)
        subText.gravity = Gravity.CENTER
        subText.setShadowLayer(4f, 0f, 0f, Color.BLACK)
        subText.setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
        subText.background = GradientDrawable().also {
            it.setColor(Color.parseColor("#B3000000"))
            it.cornerRadius = dp(10f).toFloat()
        }
        val sublp = FrameLayout.LayoutParams(-2, -2)
        sublp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        sublp.setMargins(dp(40f), 0, dp(40f), dp(28f))
        playerHost.addView(subText, sublp)
        subText.visibility = View.GONE

        // Значок паузы по центру
        pauseIcon.gravity = Gravity.CENTER
        pauseIcon.background = GradientDrawable().also {
            it.shape = GradientDrawable.OVAL
            it.setColor(Color.parseColor("#99000000"))
            it.setStroke(dp(2f), Theme.accent)
        }
        for (k in 0..1) {
            val bar = View(act)
            bar.background = GradientDrawable().also {
                it.setColor(Color.WHITE)
                it.cornerRadius = dp(2f).toFloat()
            }
            val blp = LinearLayout.LayoutParams(dp(8f), dp(30f))
            if (k == 1) blp.marginStart = dp(9f)
            pauseIcon.addView(bar, blp)
        }
        val plp = FrameLayout.LayoutParams(dp(72f), dp(72f))
        plp.gravity = Gravity.CENTER
        playerHost.addView(pauseIcon, plp)
        pauseIcon.visibility = View.GONE

        playerHost.isClickable = true
        playerHost.isFocusable = true
        playerHost.setOnClickListener { if (curCh != null) setFullscreen(true) }
        playerHost.setOnFocusChangeListener { v, f -> v.foreground = if (f && !fullscreen) focusFrame() else null }
        playerHost.setOnTouchListener { _, ev ->
            if (!fullscreen) {
                false
            } else {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        tx = ev.x
                        ty = ev.y
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = ev.x - tx
                        val dy = ev.y - ty
                        val ax = Math.abs(dx)
                        val ay = Math.abs(dy)
                        val now = System.currentTimeMillis()
                        if (ax < dp(14f) && ay < dp(14f)) {
                            if (info.visibility == View.VISIBLE) {
                                ui.removeCallbacks(hideInfo)
                                info.visibility = View.GONE
                            } else {
                                showInfo(6000)
                            }
                        } else if (ay > dp(100f) && ay > ax * 1.5f) {
                            if (now - lastZap > 700) {
                                lastZap = now
                                zap(if (dy < 0) 1 else -1)
                            }
                        } else if (dx > dp(130f) && ax > ay * 1.5f) {
                            setFullscreen(false)
                        }
                    }
                }
                true
            }
        }

        if (!prefs.contains("iptv_lists")) {
            savePlaylists(
                listOf(
                    L.t("Русские каналы") to "https://iptv-org.github.io/iptv/languages/rus.m3u",
                    L.t("Россия") to "https://iptv-org.github.io/iptv/countries/ru.m3u",
                    L.t("Новости") to "https://iptv-org.github.io/iptv/categories/news.m3u",
                    L.t("Кино") to "https://iptv-org.github.io/iptv/categories/movies.m3u",
                    L.t("Детские") to "https://iptv-org.github.io/iptv/categories/kids.m3u",
                    L.t("Музыка") to "https://iptv-org.github.io/iptv/categories/music.m3u",
                    L.t("Все каналы мира") to "https://iptv-org.github.io/iptv/index.m3u"
                )
            )
            prefs.edit().putInt("iptv_active", 0).apply()
        }
        if (!prefs.getBoolean("iptv_multi_added", false)) {
            val cur = playlists().toMutableList()
            val extra = listOf(
                L.t("★ Все источники РУ/СНГ") to "multi:" + multiRu(),
                L.t("Украина") to "https://iptv-org.github.io/iptv/countries/ua.m3u",
                L.t("Казахстан") to "https://iptv-org.github.io/iptv/countries/kz.m3u",
                L.t("Беларусь") to "https://iptv-org.github.io/iptv/countries/by.m3u",
                "Free-TV" to "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
            )
            for (e in extra) if (cur.none { it.second == e.second }) cur.add(e)
            savePlaylists(cur)
            prefs.edit().putBoolean("iptv_multi_added", true).apply()
        }
        applyScale()
        loadActive(false)
    }

    // ---------- Оформление ----------

    private fun focusFrame(): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(Color.TRANSPARENT)
        g.setStroke(dp(3f), Theme.accent)
        return g
    }

    private fun itemBg(radius: Float, base: Int): StateListDrawable {
        val s = StateListDrawable()
        val f = GradientDrawable()
        f.setColor(Color.parseColor("#55FFFFFF"))
        f.setStroke(dp(3f), Theme.accent)
        f.cornerRadius = dp(radius).toFloat()
        val n = GradientDrawable()
        n.setColor(base)
        n.cornerRadius = dp(radius).toFloat()
        s.addState(intArrayOf(android.R.attr.state_focused), f)
        s.addState(intArrayOf(android.R.attr.state_pressed), f)
        s.addState(intArrayOf(), n)
        return s
    }

    private fun pill(text: String, parent: LinearLayout? = null, action: () -> Unit): TextView {
        val t = TextView(act)
        t.text = text
        t.setTextColor(Color.WHITE)
        t.gravity = Gravity.CENTER
        t.setPadding(dp(18f), 0, dp(18f), 0)
        t.isFocusable = true
        t.isClickable = true
        t.background = itemBg(24f, Color.parseColor("#26FFFFFF"))
        t.setOnClickListener { action() }
        val lp = LinearLayout.LayoutParams(-2, dp(48f))
        lp.marginEnd = dp(if (parent == null) 10f else 2f)
        (parent ?: toolbar).addView(t, lp)
        pills.add(t)
        return t
    }

    private fun ctrlBtn(text: String, action: () -> Unit): TextView {
        val t = TextView(act)
        t.text = text
        t.setTextColor(Color.WHITE)
        t.setTypeface(null, Typeface.BOLD)
        t.gravity = Gravity.CENTER
        t.isFocusable = true
        t.isClickable = true
        t.background = itemBg(16f, Color.parseColor("#33FFFFFF"))
        t.setOnClickListener { action() }
        val lp = LinearLayout.LayoutParams(0, dp(52f), 1f)
        lp.marginEnd = dp(8f)
        ctrl.addView(t, lp)
        ctrlBtns.add(t)
        return t
    }

    private fun applyScale() {
        val s = sc()
        for (p in pills) {
            p.textSize = pillSp[s]
            (p.layoutParams as LinearLayout.LayoutParams).height = dp(pillH[s].toFloat())
        }
        listHeader.textSize = subSp[s] + 1f
        brand.textSize = pillSp[s] + 4f
        welcome.textSize = nameSp[s] + 6f
        listHint.textSize = subSp[s]
        emptyView.textSize = nameSp[s]
        status.textSize = osdSub[s] + 2f
        tvNum.textSize = osdName[s]
        tvTitle.textSize = osdSub[s]
        tvClock.textSize = osdSub[s] + 2f
        subText.textSize = osdName[s]
        for (b in ctrlBtns) {
            b.textSize = ctrlSp[s]
            (b.layoutParams as LinearLayout.LayoutParams).height = dp(pillH[s].toFloat() + 6f)
        }
        toolbar.requestLayout()
        adapter.notifyDataSetChanged()
        updateTabs()
    }

    private fun updateTabs() {
        val soft = Theme.accent
        val idle = Color.TRANSPARENT
        tabChannels.setTextColor(if (!favOnly) Color.BLACK else Color.WHITE)
        tabFav.setTextColor(if (favOnly) Color.BLACK else Color.WHITE)
        tabChannels.background = itemBg(24f, if (!favOnly) soft else idle)
        tabChannels.setTypeface(null, if (!favOnly) Typeface.BOLD else Typeface.NORMAL)
        tabFav.background = itemBg(24f, if (favOnly) soft else idle)
        tabFav.setTypeface(null, if (favOnly) Typeface.BOLD else Typeface.NORMAL)
        val pl = playlists()
        val a = prefs.getInt("iptv_active", 0)
        val src = if (favOnly) L.t("Избранные") else (pl.getOrNull(a)?.first ?: L.t("нет плейлиста"))
        val g = if (group.isEmpty()) L.t("все группы") else group
        val sq = if (query.isBlank()) "" else "  ·  «${query.trim()}»"
        tabReset.visibility = if (query.isBlank() && group.isEmpty()) View.GONE else View.VISIBLE
        listHeader.text = "${src}  ·  ${g}${sq}  ·  ${shown.size}"
    }

    private fun osd(text: String, ms: Long = 3000) {
        status.text = text
        status.visibility = View.VISIBLE
        ui.removeCallbacks(hideOsd)
        if (ms > 0) ui.postDelayed(hideOsd, ms)
    }

    // ---------- Плейлисты ----------

    private fun playlists(): List<Pair<String, String>> {
        return try {
            val a = JSONArray(prefs.getString("iptv_lists", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("name") to o.getString("url") } }
        } catch (e: Throwable) {
            emptyList()
        }
    }

    private fun savePlaylists(l: List<Pair<String, String>>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("name", it.first).put("url", it.second)) }
        prefs.edit().putString("iptv_lists", a.toString()).apply()
    }

    private fun showLists() {
        val pl = playlists()
        val names = ArrayList<String>()
        pl.forEach { names.add(it.first) }
        names.add(L.t("＋ Добавить по ссылке"))
        names.add(L.t("＋ Файл .m3u из памяти"))
        if (pl.isNotEmpty()) {
            names.add(L.t("↻ Обновить текущий"))
            names.add(L.t("✕ Удалить текущий"))
        }
        UiDialogs.pick(act, L.t("Плейлисты"), names, prefs.getInt("iptv_active", 0)) { i ->
            val n = pl.size
            when {
                i < n -> {
                    prefs.edit().putInt("iptv_active", i).apply()
                    group = ""
                    query = ""
                    favOnly = false
                    loadActive(false)
                }
                i == n -> addByUrl()
                i == n + 1 -> pickFile()
                i == n + 2 -> loadActive(true)
                else -> removeActive()
            }
        }
    }

    private fun addByUrl() {
        UiDialogs.input(act, L.t("Ссылка на плейлист (http…)"), "http://") { raw ->
            val u = raw.trim()
            if (!u.startsWith("http", true)) {
                Toast.makeText(act, L.t("Нужна ссылка http или https"), Toast.LENGTH_SHORT).show()
                return@input
            }
            UiDialogs.input(act, L.t("Название"), L.f("Плейлист {}", playlists().size + 1)) { nm ->
                val l = playlists().toMutableList()
                l.add((nm.trim().ifEmpty { L.t("Плейлист") }) to u)
                savePlaylists(l)
                prefs.edit().putInt("iptv_active", l.size - 1).apply()
                group = ""
                query = ""
                favOnly = false
                loadActive(true)
            }
        }
    }

    fun importFile(uri: Uri) {
        Thread {
            try {
                val name = "iptv_" + System.currentTimeMillis() + ".m3u"
                act.contentResolver.openInputStream(uri)?.use { ins ->
                    File(act.filesDir, name).outputStream().use { out -> ins.copyTo(out) }
                }
                var label = uri.lastPathSegment ?: L.t("Файл")
                label = label.substringAfterLast('/').substringAfterLast(':').removeSuffix(".m3u").removeSuffix(".m3u8")
                ui.post {
                    val l = playlists().toMutableList()
                    l.add(label.ifEmpty { L.t("Файл") } to "local:${name}")
                    savePlaylists(l)
                    prefs.edit().putInt("iptv_active", l.size - 1).apply()
                    group = ""
                    query = ""
                    favOnly = false
                    loadActive(false)
                }
            } catch (e: Throwable) {
                ui.post { Toast.makeText(act, L.t("Не удалось прочитать файл"), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun removeActive() {
        val l = playlists().toMutableList()
        val a = prefs.getInt("iptv_active", 0)
        if (a !in l.indices) return
        val u = l[a].second
        if (u.startsWith("local:")) File(act.filesDir, u.removePrefix("local:")).delete()
        File(act.filesDir, cacheName(u)).delete()
        l.removeAt(a)
        savePlaylists(l)
        prefs.edit().putInt("iptv_active", 0).apply()
        group = ""
        query = ""
        loadActive(false)
    }

    private fun cacheName(url: String) = "iptv_cache_" + Integer.toHexString(url.hashCode()) + ".m3u"

    private fun loadActive(force: Boolean) {
        val pl = playlists()
        val a = prefs.getInt("iptv_active", 0)
        if (pl.isEmpty() || a !in pl.indices) {
            all = emptyList()
            loadMsg = L.t("Плейлистов нет\n\nНастройки → Плейлист →\nдобавить по ссылке или файл .m3u")
            applyFilter()
            return
        }
        val url = pl[a].second
        val token = ++loadToken
        loadMsg = L.t("Загрузка каналов…")
        all = emptyList()
        applyFilter()
        Thread {
            var text: String? = null
            var err = ""
            try {
                text = if (url.startsWith("multi:")) {
                    val sb = StringBuilder()
                    var okAny = false
                    for (u in url.removePrefix("multi:").split("|")) {
                        try {
                            sb.append(loadOne(u.trim(), force)).append('\n')
                            okAny = true
                        } catch (e: Throwable) {
                            err = e.message ?: ""
                        }
                    }
                    if (!okAny) throw RuntimeException(err.ifEmpty { L.t("ошибка сети") })
                    sb.toString()
                } else loadOne(url, force)
            } catch (e: Throwable) {
                err = e.message ?: L.t("ошибка сети")
            }
            var list = if (text != null) IptvParser.parse(text) else emptyList()
            if (list.isNotEmpty() && borrowAlts()) list = withBorrowed(list, pl, a)
            ui.post {
                if (token != loadToken) return@post
                all = list
                epgUrl = text?.let { Epg.tvgUrl(it) }
                loadEpg(false)
                loadMsg = if (text == null) L.f("Не удалось загрузить\n{}\n\nПроверьте интернет и Wi‑Fi,\nпотом: Настройки → Обновить плейлист", err) else L.t("В плейлисте нет каналов")
                applyFilter()
                if (list.isNotEmpty() && !favOnly) {
                    val last = prefs.getString("iptv_last", "") ?: ""
                    val idx = shown.indexOfFirst { it.url == last }
                    focusChannel(if (idx >= 0) idx else 0)
                }
                tryResume()
            }
        }.start()
    }

    // ---------- телепрограмма ----------

    private var epgUrl: String? = null
    private fun epgOn() = prefs.getBoolean("iptv_epg", true) && !SafeMode.on
    private fun epgCustom() = prefs.getString("iptv_epg_url", "").orEmpty()

    private fun loadEpg(force: Boolean) {
        if (!epgOn() || all.isEmpty()) { Epg.clear(); return }
        Epg.load(act, epgCustom().ifBlank { epgUrl ?: Epg.DEFAULT }, all.map { it.name } + favs().map { it.name }, force) {
            ui.post {
                adapter.notifyItemRangeChanged(0, shown.size, "epg")   // с пометкой: фокус пульта остаётся на месте
                if (info.visibility == View.VISIBLE) updateInfo()
            }
        }
    }

    private fun hm(t: Long) = clockFmt.format(Date(t))

    private fun showEpg(c: IptvChannel) {
        val l = Epg.shows(c.name)
        if (l.isEmpty()) {
            Toast.makeText(act, L.t("Телепрограмма: ") + if (!epgOn()) L.t("выключена") else Epg.status.ifEmpty { L.t("для этого канала её нет") }, Toast.LENGTH_LONG).show()
            return
        }
        val now = System.currentTimeMillis()
        UiDialogs.pick(act, c.name, l.map { hm(it.start) + "  " + it.title }, if (l[0].start <= now) 0 else -1) { }
    }

    private fun showEpgSettings() {
        menu(L.t("Телепрограмма") + if (Epg.status.isEmpty()) "" else " · " + Epg.status, listOf(
            (if (epgOn()) L.t("Выключить") else L.t("Включить")) to { prefs.edit().putBoolean("iptv_epg", !epgOn()).apply(); loadEpg(false); adapter.notifyItemRangeChanged(0, shown.size, "epg") },
            L.t("Своя ссылка (XMLTV): ") + epgCustom().ifBlank { L.t("нет") }.take(40) to {
                UiDialogs.input(act, L.t("Ссылка на программу .xml или .gz (пусто — подобрать самому)"), epgCustom(), allowEmpty = true) { s ->
                    prefs.edit().putString("iptv_epg_url", s.trim().takeIf { it.startsWith("http") }.orEmpty()).apply(); loadEpg(true)
                }
            },
            L.t("Обновить сейчас") to { loadEpg(true); Toast.makeText(act, L.t("Загружаю телепрограмму в фоне"), Toast.LENGTH_SHORT).show() }
        ))
    }

    /** Тот же канал из других плейлистов (их сохранённых копий, без сети) — запасными источниками. */
    private fun withBorrowed(list: List<IptvChannel>, pl: List<Pair<String, String>>, active: Int): List<IptvChannel> = try {
        val extra = HashMap<String, LinkedHashSet<String>>()
        for ((i, p) in pl.withIndex()) {
            if (i == active) continue
            for (u in p.second.removePrefix("multi:").split("|").map { it.trim() }) {
                val f = if (u.startsWith("local:")) File(act.filesDir, u.removePrefix("local:")) else File(act.filesDir, cacheName(u))
                if (!f.exists() || f.length() > 30_000_000) continue
                for (c in IptvParser.parse(f.readText())) extra.getOrPut(c.name.lowercase()) { LinkedHashSet() }.addAll(c.urls)
            }
        }
        if (extra.isEmpty()) list else list.map { c ->
            val more = extra[c.name.lowercase()]?.filter { it !in c.urls }.orEmpty()
            if (more.isEmpty()) c else IptvChannel(c.name, c.url, c.group, c.quality, c.alts + more.take(8))
        }
    } catch (e: Throwable) { list }

    private fun multiRu() = listOf(
        "https://iptv-org.github.io/iptv/languages/rus.m3u",
        "https://iptv-org.github.io/iptv/countries/ru.m3u",
        "https://iptv-org.github.io/iptv/countries/ua.m3u",
        "https://iptv-org.github.io/iptv/countries/kz.m3u",
        "https://iptv-org.github.io/iptv/countries/by.m3u",
        "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
    ).joinToString("|")

    private fun loadOne(url: String, force: Boolean): String {
        if (url.startsWith("local:")) return File(act.filesDir, url.removePrefix("local:")).readText()
        val cf = File(act.filesDir, cacheName(url))
        val fresh = cf.exists() && System.currentTimeMillis() - cf.lastModified() < 12 * 3600_000L
        if (fresh && !force) return cf.readText()
        return try {
            val t = IptvParser.download(url)
            cf.writeText(t)
            t
        } catch (e: Throwable) {
            if (cf.exists()) cf.readText() else throw e
        }
    }


    // ---------- Избранное ----------

    private fun favs(): List<IptvChannel> {
        favCache?.let { return it }
        val r = try {
            val a = JSONArray(prefs.getString("iptv_favs", "[]"))
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                IptvChannel(o.getString("n"), o.getString("u"), o.optString("g", L.t("Избранное")), o.optInt("q", 0))
            }
        } catch (e: Throwable) {
            emptyList()
        }
        favCache = r
        return r
    }

    private fun isFav(c: IptvChannel): Boolean {
        val f = favs()
        return f.any { it.url == c.url || it.name.equals(c.name, true) }
    }

    private fun toggleFav(c: IptvChannel) {
        val f = favs().toMutableList()
        val i = f.indexOfFirst { it.url == c.url || it.name.equals(c.name, true) }
        if (i >= 0) {
            f.removeAt(i)
            Toast.makeText(act, L.t("Убрано из избранного"), Toast.LENGTH_SHORT).show()
        } else {
            f.add(c)
            Toast.makeText(act, L.t("★ Добавлено в избранное"), Toast.LENGTH_SHORT).show()
        }
        val a = JSONArray()
        f.forEach { a.put(JSONObject().put("n", it.name).put("u", it.url).put("g", it.group).put("q", it.quality)) }
        prefs.edit().putString("iptv_favs", a.toString()).apply()
        favCache = f
        if (favOnly) applyFilter() else adapter.notifyDataSetChanged()
        if (info.visibility == View.VISIBLE) updateInfo()
    }

    // ---------- Скрытые вручную каналы ----------

    private var hiddenCache: MutableMap<String, String>? = null

    private fun hidden(): MutableMap<String, String> {
        hiddenCache?.let { return it }
        val m = LinkedHashMap<String, String>()
        try {
            val o = JSONObject(prefs.getString("iptv_hidden", "{}") ?: "{}")
            for (k in o.keys()) m[k] = o.optString(k, k)
        } catch (e: Throwable) {
        }
        hiddenCache = m
        return m
    }

    private fun saveHidden() {
        val o = JSONObject()
        for ((k, v) in hidden()) o.put(k, v)
        prefs.edit().putString("iptv_hidden", o.toString()).apply()
    }

    private val reAdult = Regex(L.t("xxx|porn|adult(?! swim)|erotic|\\bsex|18\\+|эрот|порно|взросл|playboy|hustler|brazzers"), RegexOption.IGNORE_CASE)
    private fun noAdult() = prefs.getBoolean("iptv_noadult", true)
    private fun isAdult(c: IptvChannel) = reAdult.containsMatchIn(c.name) || reAdult.containsMatchIn(c.group)

    private fun isHidden(c: IptvChannel) = hidden().containsKey(c.url) || hidden().values.any { it.equals(c.name, true) }

    private fun hideChannel(c: IptvChannel) {
        UiDialogs.pick(act, L.f("Скрыть «{}»?", c.name), listOf(L.t("Да, скрыть"), L.t("Отмена")), -1) { i ->
            if (i == 0) doHide(c)
        }
    }

    private fun doHide(c: IptvChannel) {
        val wasCur = curCh?.url == c.url
        if (wasCur && fullscreen) zap(1)
        hidden()[c.url] = c.name
        saveHidden()
        applyFilter()
        if (wasCur && !fullscreen) {
            player?.stop()
        }
        Toast.makeText(act, L.f("Скрыт: {}\nВернуть: Настройки → Скрытые каналы", c.name), Toast.LENGTH_LONG).show()
    }

    private fun showHiddenManager() {
        val h = hidden()
        if (h.isEmpty()) {
            Toast.makeText(act, L.t("Скрытых каналов нет"), Toast.LENGTH_SHORT).show()
            return
        }
        val keys = h.keys.toList()
        val names = listOf(L.f("Показать все ({})", keys.size)) + keys.map { h[it] ?: it }
        UiDialogs.pick(act, L.t("Скрытые каналы — выберите, что вернуть"), names, -1) { i ->
            if (i == 0) h.clear() else h.remove(keys[i - 1])
            saveHidden()
            applyFilter()
            Toast.makeText(act, L.t("Готово"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun channelMenu(c: IptvChannel) {
        val fav = isFav(c)
        val items = listOf(
            if (fav) L.t("★  Убрать из избранного") else L.t("★  Сохранить в избранном"),
            L.t("Скрыть канал"),
            L.t("Телепрограмма")
        )
        UiDialogs.pick(act, c.name, items, -1) { i ->
            if (i == 2) showEpg(c)
            else if (i == 0) {
                UiDialogs.pick(
                    act,
                    if (fav) L.f("Убрать «{}» из избранного?", c.name) else L.f("Сохранить «{}» в избранном?", c.name),
                    listOf(L.t("Да"), L.t("Отмена")), -1
                ) { k -> if (k == 0) toggleFav(c) }
            } else {
                hideChannel(c)
            }
        }
    }

    private fun toggleFavCurrent() {
        curCh?.let { toggleFav(it) }
    }

    private fun setFavOnly(on: Boolean) {
        favOnly = on
        group = ""
        applyFilter()
        focusChannel(0)
    }

    // ---------- Список каналов ----------

    private fun applyFilter() {
        val q = query.trim().lowercase()
        val src = if (favOnly) favs().map { f -> all.firstOrNull { it.name.equals(f.name, true) } ?: f } else all
        shown = src.filter {
            (group.isEmpty() || it.group == group) && (q.isEmpty() || it.name.lowercase().contains(q) || it.group.lowercase().contains(q)) &&
                (!noAdult() || !isAdult(it)) &&
                !isHidden(it) && (!hideDead() || !isDead(it) || it.url == curCh?.url)
        }
        adapter.notifyDataSetChanged()
        updateTabs()
        val msg = when {
            favOnly && favs().isEmpty() -> L.t("Избранных пока нет\n\nУдерживайте ОК на канале,\nчтобы добавить его сюда ★")
            shown.isEmpty() && all.isEmpty() && !favOnly -> loadMsg
            shown.isEmpty() -> L.t("Ничего не найдено")
            else -> ""
        }
        emptyView.text = msg
        emptyView.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
        list.visibility = if (msg.isEmpty()) View.VISIBLE else View.INVISIBLE
    }

    private fun showGroups() {
        val src = if (favOnly) favs() else all
        val gs = ArrayList<String>()
        gs.add(L.t("Все группы"))
        src.map { it.group }.distinct().sorted().forEach { gs.add(it) }
        UiDialogs.pick(act, L.t("Группа"), gs, if (group.isEmpty()) 0 else gs.indexOf(group)) { i ->
            group = if (i == 0) "" else gs[i]
            applyFilter()
            focusChannel(0)
        }
    }

    private fun resetFilter() {
        query = ""
        group = ""
        applyFilter()
        focusChannel(maxOf(0, curIndex()))
        Toast.makeText(act, L.t("Поиск и группа сброшены"), Toast.LENGTH_SHORT).show()
    }

    private fun askSearch() {
        UiDialogs.input(act, L.t("Поиск канала"), query) { q ->
            query = q
            applyFilter()
            focusChannel(0)
        }
    }

    private fun curIndex(): Int {
        val c = curCh ?: return -1
        return shown.indexOfFirst { it.url == c.url }
    }

    private fun focusChannel(i: Int) {
        if (shown.isEmpty()) return
        val p = i.coerceIn(0, shown.size - 1)
        list.scrollToPosition(p)
        list.post {
            val v = list.findViewHolderForAdapterPosition(p)?.itemView
            if (v != null) v.requestFocus() else list.postDelayed(
                { list.findViewHolderForAdapterPosition(p)?.itemView?.requestFocus() }, 120
            )
        }
    }

    private inner class ChAdapter : RecyclerView.Adapter<ChAdapter.VH>() {
        inner class VH(
            val row: LinearLayout,
            val badge: TextView,
            val name: TextView,
            val sub: TextView,
            val mark: TextView
        ) : RecyclerView.ViewHolder(row)

        private val palette = intArrayOf(
            Color.parseColor("#7C5CFF"), Color.parseColor("#00A3B4"), Color.parseColor("#E8537A"),
            Color.parseColor("#F0883E"), Color.parseColor("#3FA66B"), Color.parseColor("#3E86F0"),
            Color.parseColor("#B455D6"), Color.parseColor("#D2A128")
        )

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(act)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(12f), 0, dp(16f), 0)
            row.isFocusable = true
            row.isClickable = true
            row.isLongClickable = true
            row.background = itemBg(18f, Color.parseColor("#1AFFFFFF"))
            val lp = RecyclerView.LayoutParams(-1, dp(60f))
            lp.bottomMargin = dp(6f)
            row.layoutParams = lp

            val badge = TextView(act)
            badge.gravity = Gravity.CENTER
            badge.setTextColor(Color.WHITE)
            badge.setTypeface(null, Typeface.BOLD)
            val blp = LinearLayout.LayoutParams(dp(44f), dp(44f))
            blp.marginEnd = dp(14f)
            row.addView(badge, blp)

            val col = LinearLayout(act)
            col.orientation = LinearLayout.VERTICAL
            val name = TextView(act)
            name.setTextColor(Color.WHITE)
            name.setSingleLine()
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            val sub = TextView(act)
            sub.setTextColor(Color.parseColor("#99FFFFFF"))
            sub.setSingleLine()
            sub.ellipsize = android.text.TextUtils.TruncateAt.END
            col.addView(name)
            col.addView(sub)
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))

            val mark = TextView(act)
            mark.setTypeface(null, Typeface.BOLD)
            mark.setPadding(dp(8f), 0, 0, 0)
            row.addView(mark, LinearLayout.LayoutParams(-2, -2))
            return VH(row, badge, name, sub, mark)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val c = shown[position]
            val s = sc()
            val rh = dp(rowH[s].toFloat())
            (h.row.layoutParams as RecyclerView.LayoutParams).height = rh
            val bs = rh - dp(16f)
            (h.badge.layoutParams as LinearLayout.LayoutParams).also { it.width = bs; it.height = bs }
            h.name.textSize = nameSp[s]
            h.sub.textSize = subSp[s]
            h.badge.textSize = nameSp[s] + 1f
            h.mark.textSize = nameSp[s]
            val playing = curCh?.url == c.url
            val dead = isDead(c)
            var nm = c.name
            if (nm.length > 40) nm = nm.take(39) + "…"
            h.name.text = nm
            h.name.setTextColor(if (playing) Theme.accent else Color.WHITE)
            h.name.setTypeface(null, if (playing) Typeface.BOLD else Typeface.NORMAL)
            val onAir = if (epgOn()) Epg.now(c.name) else null
            h.sub.text = if (onAir != null && !dead) onAir.title else c.group + (if (c.quality > 0) "  ·  ${c.quality}p" else "") + (if (dead) L.t("  ·  не работает") else "")
            val ch = nm.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
            h.badge.text = if (playing) "▶" else ch
            h.badge.background = GradientDrawable().also {
                it.shape = GradientDrawable.OVAL
                it.setColor(if (playing) Theme.accent else palette[(c.name.hashCode() and 0x7fffffff) % palette.size])
            }
            h.row.alpha = if (dead) 0.55f else 1f
            h.mark.text = if (isFav(c)) "★" else ""
            h.mark.setTextColor(Theme.accent)
            h.row.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p < 0) return@setOnClickListener
                if (curCh?.url == shown[p].url && player != null) setFullscreen(true)
                else { play(p); if (instantFull()) setFullscreen(true) }
            }
            h.row.setOnLongClickListener {
                val p = h.bindingAdapterPosition
                if (p >= 0) channelMenu(shown[p])
                true
            }
        }

        override fun getItemCount() = shown.size
    }

    // ---------- Плеер ----------

    private val cropNames = listOf(L.t("Выкл"), L.t("Слабая (убирает полосу)"), L.t("Сильная"))
    private val cropVal = floatArrayOf(0f, 0.04f, 0.07f)
    private fun cropIdx() = prefs.getInt("iptv_crop", 1).coerceIn(0, 2)
    private fun applyCrop() {
        box.crop = if (fullscreen) cropVal[cropIdx()] else 0f
    }

    private fun showCrop() {
        UiDialogs.pick(act, L.t("Обрезка краёв кадра"), cropNames, cropIdx()) { i ->
            prefs.edit().putInt("iptv_crop", i).apply()
            applyCrop()
        }
    }

    private fun delayIdx() = prefs.getInt("iptv_delay", 0).coerceIn(0, delaySec.size - 1)
    private val lowRam: Boolean by lazy {
        try {
            (act.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
        } catch (e: Throwable) {
            false
        }
    }

    private fun delayMs(): Int {
        val d = delaySec[delayIdx()] * 1000
        return if (lowRam) minOf(d, 10_000) else d
    }

    private fun mediaItem(url: String, withDelay: Boolean = true): MediaItem {
        val d = delayMs()
        if (d <= 0 || !withDelay) return MediaItem.fromUri(url)
        return MediaItem.Builder()
            .setUri(url)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(d.toLong())
                    .setMinOffsetMs(maxOf(d - 3000, 0).toLong())
                    .setMaxOffsetMs((d + 6000).toLong())
                    .build()
            )
            .build()
    }

    private fun seekBy(ms: Long) {
        val p = player ?: return
        p.seekTo(maxOf(0L, p.currentPosition + ms))
        val off = p.currentLiveOffset
        osd((if (ms < 0) "−" else "+") + Math.abs(ms / 1000) + L.t(" с") +
            (if (off != C.TIME_UNSET) L.t("   ·   задержка ") + (off / 1000) + L.t(" с") else ""), 2500)
    }

    private fun showDelay() {
        UiDialogs.pick(act, L.t("Задержка (запись на несколько секунд)"), delayNames, delayIdx()) { i ->
            prefs.edit().putInt("iptv_delay", i).apply()
            if (player != null) {
                release()
                startCurrent()
            }
            Toast.makeText(
                act,
                if (i == 0) L.t("Прямой эфир без запаса") else L.t("Картинка идёт на ") + delaySec[i] + L.t(" с позже эфира. Можно перематывать назад."),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private var session: MediaSession? = null
    private val headset = Headset({ on -> if (on == null) togglePause() else playing(on) }, { zap(it) }, { seekBy(it) })
    private fun playing(on: Boolean) { if (player?.playWhenReady != on) togglePause() }
    private fun tellSession() {
        session?.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (player?.playWhenReady == true) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val b = prefs.getInt("iptv_buf", 1).coerceIn(0, 2)
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("VLC/3.0.18 LibVLC/3.0.18")
            .setConnectTimeoutMs(10000)
            .setReadTimeoutMs(15000)
        val d = delayMs()
        val lcb = DefaultLoadControl.Builder()
            .setBufferDurationsMs(maxOf(bufMin[b], d + 2000), maxOf(bufMax[b], d * 2 + 4000), bufPlay[b], bufRe[b])
            .setTargetBufferBytes(maxOf(bufBytes[b], minOf(64, d / 1000 * 2)) * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
        if (d > 0) lcb.setBackBuffer(d + 20000, true)
        val lc = lcb.build()
        val prof = audioProf
        playerProf = prof
        val rf = DefaultRenderersFactory(act)
        rf.setEnableDecoderFallback(true)
        // 0: аппаратный/системный декодер, FFmpeg — запасной; 1: FFmpeg в первую очередь
        rf.setExtensionRendererMode(
            if (prof == 0) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        )
        val p = ExoPlayer.Builder(act, rf)
            .setLoadControl(lc)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(act, http)))
            .build()
        p.setVideoSurfaceView(surface)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        osd(L.t("Ждём сигнал…"), 0)
                        startWatchdog()
                    }
                    Player.STATE_READY -> {
                        cancelWatchdog()
                        everReady = true
                        chPlayed = true
                        loopedAlts = false
                        retries = 0
                        curCh?.let { clearDead(it) }
                        status.visibility = View.GONE
                        showInfo(3500)
                        checkAudio()
                    }
                    else -> cancelWatchdog()
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                val t = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }.joinToString("\n")
                if (t.isEmpty()) {
                    subText.visibility = View.GONE
                } else {
                    subText.text = t
                    subText.visibility = View.VISIBLE
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (player?.playbackState == Player.STATE_READY) checkAudio()
            }

            override fun onMediaMetadataChanged(md: MediaMetadata) {
                val t = (md.title ?: md.displayTitle)?.toString()?.trim() ?: ""
                nowTitle = if (t.equals(curCh?.name, true)) "" else t
                if (info.visibility == View.VISIBLE) updateInfo()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                tellSession()
                updatePauseUi()
            }

            override fun onVideoSizeChanged(vs: VideoSize) {
                if (vs.width > 0 && vs.height > 0) {
                    box.vw = (vs.width * (if (vs.pixelWidthHeightRatio > 0f) vs.pixelWidthHeightRatio else 1f)).toInt()
                    box.vh = vs.height
                    box.requestLayout()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player?.let {
                        it.seekToDefaultPosition()
                        it.prepare()
                    }
                    return
                }
                val ee = error as? ExoPlaybackException
                val audioErr = ee != null && ee.type == ExoPlaybackException.TYPE_RENDERER &&
                    (ee.rendererFormat?.sampleMimeType ?: "").startsWith("audio")
                if (audioErr && nextAudioProfile(L.t("Звук не запустился"))) return
                failOver(failReason(error))
            }
        })
        applyQuality(p)
        player = p
        // гарнитура: 1 нажатие — пауза, 2 — следующий канал, 3 — предыдущий
        session = MediaSession(act, "TvHubIptv").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(i: android.content.Intent): Boolean =
                    @Suppress("DEPRECATION") (i.getParcelableExtra<KeyEvent>(android.content.Intent.EXTRA_KEY_EVENT))?.let(headset::handle) == true || super.onMediaButtonEvent(i)
                override fun onPlay() = playing(true)
                override fun onPause() = playing(false)
                override fun onSkipToNext() = zap(1)
                override fun onSkipToPrevious() = zap(-1)
            })
            isActive = true
        }
        tellSession()
        return p
    }

    private fun failReason(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> L.t("нет связи с источником")
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> L.t("канал закрыт или удалён")
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> L.t("доступ запрещён")
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> L.t("неверный формат потока")
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> L.t("устройство не умеет этот формат")
        else -> L.t("ошибка ") + e.errorCode
    }

    private fun startWatchdog() {
        ui.removeCallbacks(watchdogRun)
        ui.postDelayed(watchdogRun, if (everReady) 30_000L else 12_000L)
    }

    private fun cancelWatchdog() {
        ui.removeCallbacks(watchdogRun)
    }

    /** Повтор, затем запасной источник, затем честное сообщение о причине. */
    private fun failOver(reason: String) {
        val c = curCh ?: return
        cancelWatchdog()
        val maxR = if (chPlayed) 6 else 1
        if (retries < maxR) {
            retries++
            val wait = if (chPlayed) minOf(1500L shl (retries - 1), 20_000L) else 1200L
            osd(if (chPlayed) L.f("Связь пропала, переподключаюсь… ({} из {})", retries, maxR) else L.t("Нет сигнала, повтор…"), 0)
            ui.postDelayed({ if (curCh === c && player != null) startCurrent() }, wait)
        } else if (altIdx + 1 < c.urls.size) {
            altIdx++
            audioProf = baseProf(c)
            retries = 0
            osd(L.f("Другой источник {} из {}…", altIdx + 1, c.urls.size), 0)
            ui.postDelayed({ if (curCh === c && player != null) startCurrent() }, 600)
        } else if (chPlayed && c.urls.size > 1 && !loopedAlts) {
            loopedAlts = true
            altIdx = 0
            retries = 0
            osd(L.t("Пробую источники заново…"), 0)
            ui.postDelayed({ if (curCh === c && player != null) startCurrent() }, 2000)
        } else {
            markDead(c)
            osd(L.f("Не работает: {}.\nПереключите канал ▲ ▼", reason), 8000)
            player?.stop()
        }
    }

    private fun codecName(m: String): String = when {
        m.contains("eac3") -> "E-AC-3"
        m.contains("ac3") -> "AC-3"
        m.contains("mpeg-L2") || m.contains("mp2") -> "MP2"
        m.contains("dts") -> "DTS"
        m.contains("truehd") -> "TrueHD"
        else -> m.substringAfter('/')
    }

    /** Звук есть в потоке, но устройство не смогло его включить. */
    private fun checkAudio() {
        val p = player ?: return
        val c = curCh ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (groups.isEmpty() || audioWarned) return
        if (groups.any { it.isSelected }) {
            rememberProf(c)
            return
        }
        audioWarned = true
        val codec = codecName(groups[0].getTrackFormat(0).sampleMimeType ?: "?")
        if (nextAudioProfile(L.f("Нет звука ({})", codec))) return
        if (altIdx + 1 < c.urls.size) {
            altIdx++
            audioProf = baseProf(c)
            retries = 0
            osd(L.f("Нет звука ({}). Пробую другой источник…", codec), 0)
            startCurrent()
        } else {
            osd(L.f("На этом канале звук не поддерживается устройством ({}).\nПереключите канал ▲ ▼", codec), 9000)
        }
    }

    // ---------- Неработающие каналы ----------

    private fun dead(): MutableMap<String, Long> {
        deadCache?.let { return it }
        val m = HashMap<String, Long>()
        try {
            val o = JSONObject(prefs.getString("iptv_dead", "{}") ?: "{}")
            val now = System.currentTimeMillis()
            for (k in o.keys()) {
                val t = o.getLong(k)
                if (now - t < 24 * 3600_000L) m[k] = t
            }
        } catch (e: Throwable) {
        }
        deadCache = m
        return m
    }

    private fun saveDead() {
        val o = JSONObject()
        for ((k, v) in dead()) o.put(k, v)
        prefs.edit().putString("iptv_dead", o.toString()).apply()
    }

    private fun isDead(c: IptvChannel) = dead().containsKey(c.url)

    private fun markDead(c: IptvChannel) {
        dead()[c.url] = System.currentTimeMillis()
        saveDead()
        if (!fullscreen) applyFilter()
    }

    private fun clearDead(c: IptvChannel) {
        if (dead().remove(c.url) != null) saveDead()
    }

    private fun hideDead() = prefs.getBoolean("iptv_hidedead", true)
    private fun instantFull() = prefs.getBoolean("iptv_instant_full", true)
    private fun borrowAlts() = prefs.getBoolean("iptv_borrow", true)

    private fun showDead() {
        val items = listOf(L.t("Скрывать неработающие"), L.t("Показывать все каналы"), L.t("Сбросить отметки (проверить заново)"))
        UiDialogs.pick(act, L.t("Неработающие каналы"), items, if (hideDead()) 0 else 1) { i ->
            when (i) {
                0 -> prefs.edit().putBoolean("iptv_hidedead", true).apply()
                1 -> prefs.edit().putBoolean("iptv_hidedead", false).apply()
                else -> {
                    dead().clear()
                    saveDead()
                }
            }
            applyFilter()
        }
    }

    private fun applyQuality(p: ExoPlayer) {
        val q = prefs.getInt("iptv_q", 0).coerceIn(0, qualityNames.size - 1)
        val lang = prefs.getString("iptv_lang", "")?.ifEmpty { null }
        val sub = prefs.getString("iptv_sub", "off") ?: "off"
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(qualityW[q], qualityH[q])
            .setPreferredAudioLanguage(lang)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, sub == "off")
            .setPreferredTextLanguage(if (sub == "off" || sub == "any") null else sub)
            .setSelectUndeterminedTextLanguage(true)
            .build()
    }


    // ---------- Профили звука ----------
    // Профиль = набор битов: 1 — сначала программные декодеры, 2 — только стерео PCM (без passthrough/HDMI).
    // 0 обычный, 1 программные, 2 стерео PCM, 3 программные + стерео PCM.

    private val audioModeNames = listOf(
        L.t("Авто — подбирать самому (рекомендуется)"),
        L.t("Системный декодер (FFmpeg запасной)"),
        L.t("Только FFmpeg")
    )

    private fun amode() = prefs.getInt("iptv_amode", 0).coerceIn(0, 2)

    private fun profMap(): JSONObject = try {
        JSONObject(prefs.getString("iptv_aprof", "{}") ?: "{}")
    } catch (e: Throwable) {
        JSONObject()
    }

    private fun chKey(c: IptvChannel) = c.urls.getOrElse(altIdx) { c.url }

    /** С какого профиля начинать этот канал: выбранный вручную или тот, что уже сработал. */
    private fun baseProf(c: IptvChannel): Int {
        val m = amode()
        if (m > 0) return m - 1
        return profMap().optInt(chKey(c), 0).coerceIn(0, 1)
    }

    private fun rememberProf(c: IptvChannel) {
        if (amode() != 0) return
        val o = profMap()
        val k = chKey(c)
        if (audioProf == 0) {
            if (!o.has(k)) return
            o.remove(k)
        } else {
            if (o.optInt(k, -1) == audioProf) return
            if (o.length() > 150) {
                val it = o.keys()
                val del = ArrayList<String>()
                while (it.hasNext()) del.add(it.next())
                for (d in del) o.remove(d)
            }
            o.put(k, audioProf)
        }
        prefs.edit().putString("iptv_aprof", o.toString()).apply()
    }

    /** Следующий профиль при проблемах со звуком. false — все варианты уже перепробованы. */
    private fun nextAudioProfile(why: String): Boolean {
        if (amode() != 0 || audioProf >= 1) return false
        audioProf++
        osd(L.f("{}. Подбираю звук (вариант {} из 2)…", why, audioProf + 1), 0)
        val c = curCh
        ui.post { if (curCh === c && player != null) startCurrent() }
        return true
    }

    private fun showAudioMode() {
        UiDialogs.pick(act, L.t("Режим звука"), audioModeNames, amode()) { i ->
            prefs.edit().putInt("iptv_amode", i).apply()
            val c = curCh
            if (c != null) {
                audioProf = baseProf(c)
                if (player != null) startCurrent()
            }
        }
    }

    private fun playPrev() {
        val pc = prevCh
        if (pc == null) {
            Toast.makeText(act, L.t("Предыдущего канала пока нет"), Toast.LENGTH_SHORT).show()
            return
        }
        val cur = curCh
        curCh = pc
        prevCh = cur
        altIdx = 0
        audioProf = baseProf(pc)
        retries = 0
        prefs.edit().putString("iptv_last", pc.url).apply()
        if (!fullscreen) adapter.notifyDataSetChanged()
        startCurrent()
    }

    private fun showSleep() {
        val names = listOf(L.t("Выключить таймер"), L.t("Через 30 минут"), L.t("Через 1 час"), L.t("Через 1,5 часа"), L.t("Через 2 часа"))
        val mins = intArrayOf(0, 30, 60, 90, 120)
        UiDialogs.pick(act, L.t("Таймер выключения IPTV"), names, -1) { i ->
            ui.removeCallbacks(sleepRun)
            if (mins[i] > 0) {
                sleepEnd = System.currentTimeMillis() + mins[i] * 60_000L
                ui.postDelayed(sleepRun, mins[i] * 60_000L)
                Toast.makeText(act, L.t("IPTV выключится ") + names[i].lowercase(), Toast.LENGTH_LONG).show()
            } else {
                sleepEnd = 0L
            }
        }
    }

    private fun sleepLabel(): String {
        if (sleepEnd <= 0L) return L.t("выключен")
        val left = ((sleepEnd - System.currentTimeMillis()) / 60_000L).toInt() + 1
        return L.f("ещё {} мин", left)
    }

    private fun play(i: Int) {
        if (i !in shown.indices) return
        curCh?.let { if (it.url != shown[i].url) prevCh = it }
        curCh = shown[i]
        altIdx = 0
        audioProf = baseProf(shown[i])
        retries = 0
        chPlayed = false
        loopedAlts = false
        prefs.edit().putString("iptv_last", shown[i].url).apply()
        if (!fullscreen) adapter.notifyDataSetChanged()
        startCurrent()
    }

    private fun startCurrent() {
        val c = curCh ?: return
        if (player != null && playerProf != audioProf) {
            player?.release()
            player = null
        }
        val p = ensurePlayer()
        welcome.visibility = View.GONE
        nowTitle = ""
        showInfo(4000)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).build()
        everReady = false
        audioWarned = false
        p.setMediaItem(mediaItem(c.urls.getOrElse(altIdx) { c.url }, retries == 0))
        startWatchdog()
        p.prepare()
        p.playWhenReady = true
        updatePauseUi()
    }

    private fun zap(d: Int) {
        if (shown.isEmpty()) return
        var n = curIndex()
        for (k in 0 until shown.size) {
            n = if (n < 0) 0 else (n + d + shown.size) % shown.size
            if (!(hideDead() && isDead(shown[n]))) break
        }
        play(n)
    }

    fun release() {
        cancelWatchdog()
        ui.removeCallbacks(hideOsd)
        ui.removeCallbacks(hideInfo)
        player?.release()
        player = null
        headset.stop()
        session?.release()
        session = null
        retries = 0
        welcome.visibility = View.VISIBLE
        info.visibility = View.GONE
        subText.visibility = View.GONE
        pauseIcon.visibility = View.GONE
        btnPlay?.text = L.t("Пауза")
    }

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        toolbar.visibility = if (on) View.GONE else View.VISIBLE
        leftHost.visibility = if (on) View.GONE else View.VISIBLE
        body.setPadding(if (on) 0 else dp(32f), if (on) 0 else dp(4f), if (on) 0 else dp(32f), if (on) 0 else dp(16f))
        (playerHost.layoutParams as LinearLayout.LayoutParams).marginStart = if (on) 0 else dp(16f)
        playerHost.requestLayout()
        playerHost.foreground = null
        applyCrop()
        refreshTouchUi()
        if (on && !prefs.getBoolean("iptv_tip", false)) {
            prefs.edit().putBoolean("iptv_tip", true).apply()
            Toast.makeText(
                act,
                L.t("Подсказка: ▲ ▼ или свайп вверх/вниз — другой канал, ◀ или свайп вправо — список. Удерживайте ОК — в избранное."),
                Toast.LENGTH_LONG
            ).show()
        }
        if (on) {
            playerHost.requestFocus()
            showInfo(5000)
        } else {
            status.visibility = View.GONE
            info.visibility = View.GONE
            applyFilter()
            val i = curIndex()
            focusChannel(if (i >= 0) i else 0)
        }
    }

    // ---------- Панель «что играет», пауза, звук ----------

    private fun refreshTouchUi() {
        ctrl.visibility = if (touchMode && fullscreen) View.VISIBLE else View.GONE
        tvHint.visibility = if (!touchMode && fullscreen) View.VISIBLE else View.GONE
        listHint.text = if (touchMode) L.t("Нажмите на канал. Удерживайте — добавить в избранное ★")
        else L.t("Удерживайте ОК на канале — добавить в избранное ★")
    }

    private fun setTouch(on: Boolean) {
        if (touchMode == on) return
        touchMode = on
        refreshTouchUi()
        if (fullscreen && info.visibility == View.VISIBLE) showInfo(6000)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) setTouch(true)
        return super.dispatchTouchEvent(ev)
    }

    private fun updateInfo() {
        tvClock.text = clockFmt.format(Date()) +
            (if (sleepEnd > 0L) L.t("  ·  таймер ") + (((sleepEnd - System.currentTimeMillis()) / 60_000L).toInt() + 1) + L.t(" мин") else "")
        val c = curCh
        val i = curIndex()
        tvNum.text = if (c == null) "" else (if (i >= 0) "${i + 1}.  " else "") + c.name + (if (isFav(c)) "   ★" else "")
        val air = if (c == null || !epgOn()) emptyList() else Epg.shows(c.name).take(2)
        val cur = air.firstOrNull()?.takeIf { it.start <= System.currentTimeMillis() }
        tvTitle.text = if (cur != null) L.f("Сейчас: {} до {}", cur.title, hm(cur.stop)) + (air.getOrNull(1)?.let { "   ·   " + L.f("{} {}", hm(it.start), it.title) } ?: "")
        else if (nowTitle.isNotEmpty()) L.f("Сейчас: {}", nowTitle)
        else (c?.group ?: "") + (if ((c?.quality ?: 0) > 0) "  ·  ${c?.quality}p" else "")
        tvHint.text = L.t("ОК — пауза     ▲ ▼ — каналы     ▶ — меню     ◀ — список")
    }

    private fun showInfo(ms: Long) {
        if (curCh == null) return
        updateInfo()
        info.visibility = View.VISIBLE
        ui.removeCallbacks(hideInfo)
        if (ms > 0) ui.postDelayed(hideInfo, ms)
    }

    private fun updatePauseUi() {
        val paused = player?.playWhenReady == false
        pauseIcon.visibility = if (paused) View.VISIBLE else View.GONE
        btnPlay?.text = if (paused) L.t("Пуск") else L.t("Пауза")
    }

    private fun togglePause() {
        val p = player
        if (p == null) {
            if (curCh != null) startCurrent() else if (shown.isNotEmpty()) play(0)
            return
        }
        p.playWhenReady = !p.playWhenReady
        updatePauseUi()
        showInfo(if (p.playWhenReady) 3000 else 0)
    }

    private fun audioName(f: Format, n: Int, word: String = L.t("Дорожка")): String {
        val l = f.language
        var base = if (l.isNullOrEmpty() || l == "und") {
            f.label ?: "${word} ${n}"
        } else {
            val d = Locale(l).getDisplayLanguage(Locale("ru"))
            (if (d.isNullOrEmpty()) l else d).replaceFirstChar { it.uppercase() }
        }
        if (f.channelCount == 6) base += " · 5.1" else if (f.channelCount == 8) base += " · 7.1"
        return base
    }

    private fun showAudio() {
        val p = player
        if (p == null) {
            Toast.makeText(act, L.t("Сначала включите канал"), Toast.LENGTH_SHORT).show()
            return
        }
        val names = ArrayList<String>()
        val refs = ArrayList<Pair<Tracks.Group, Int>>()
        var marked = -1
        for (g in p.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                names.add(audioName(g.getTrackFormat(i), names.size + 1))
                refs.add(g to i)
                if (g.isTrackSelected(i)) marked = names.size - 1
            }
        }
        if (names.size < 2) {
            Toast.makeText(act, L.t("У этого канала одна звуковая дорожка"), Toast.LENGTH_LONG).show()
            return
        }
        UiDialogs.pick(act, L.t("Язык звука"), names, marked) { i ->
            val g = refs[i].first
            val t = refs[i].second
            val lang = g.getTrackFormat(t).language ?: ""
            prefs.edit().putString("iptv_lang", if (lang == "und") "" else lang).apply()
            player?.let {
                it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, t))
                    .build()
            }
            Toast.makeText(act, L.t("Звук: ") + names[i], Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Субтитры ----------

    private fun subLabel(): String {
        val v = prefs.getString("iptv_sub", "off") ?: "off"
        return if (v == "off") L.t("выключены") else L.t("включены")
    }

    private fun showSubs() {
        val p = player
        val names = ArrayList<String>()
        val refs = ArrayList<Pair<Tracks.Group, Int>>()
        names.add(L.t("Выключены"))
        var marked = 0
        if (p != null) {
            for (g in p.currentTracks.groups) {
                if (g.type != C.TRACK_TYPE_TEXT) continue
                for (i in 0 until g.length) {
                    names.add(audioName(g.getTrackFormat(i), names.size, L.t("Субтитры")))
                    refs.add(g to i)
                    if (g.isTrackSelected(i)) marked = names.size - 1
                }
            }
        }
        if (refs.isEmpty()) {
            if (p == null) {
                Toast.makeText(act, L.t("Сначала включите канал"), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(act, L.t("У этого канала нет субтитров. Они есть не у всех каналов."), Toast.LENGTH_LONG).show()
            }
            if (prefs.getString("iptv_sub", "off") != "off") showSubOff()
            return
        }
        if (prefs.getString("iptv_sub", "off") == "off") marked = 0
        UiDialogs.pick(act, L.t("Субтитры"), names, marked) { i ->
            if (i == 0) {
                showSubOff()
            } else {
                val g = refs[i - 1].first
                val t = refs[i - 1].second
                val lang = g.getTrackFormat(t).language ?: ""
                prefs.edit().putString("iptv_sub", if (lang.isEmpty() || lang == "und") "any" else lang).apply()
                player?.let {
                    it.trackSelectionParameters = it.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, t))
                        .build()
                }
                Toast.makeText(act, L.t("Субтитры: ") + names[i], Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showSubOff() {
        prefs.edit().putString("iptv_sub", "off").apply()
        player?.let { applyQuality(it) }
        subText.visibility = View.GONE
    }

    // ---------- Настройки ----------

    private fun menu(title: String, entries: List<Pair<String, () -> Unit>>) {
        UiDialogs.pick(act, title, entries.map { it.first }, -1) { i -> entries[i].second() }
    }

    private fun showSettings() {
        menu(
            L.t("Настройки IPTV"),
            listOf(
                L.t("Картинка и плавность") to { showPictureSettings() },
                L.t("Звук и субтитры") to { showSoundSettings() },
                L.t("Каналы и плейлисты") to { showListSettings() },
                L.t("Запуск и сон") to { showStartSettings() },
                L.t("Размер текста: ") + scaleNames[sc()] to { showScale() }
            )
        )
    }

    private fun showPictureSettings() {
        menu(
            L.t("Картинка и плавность"),
            listOf(
                L.t("Качество: ") + qualityNames[prefs.getInt("iptv_q", 0)] to { showQuality() },
                L.t("Размер картинки: ") + aspectNames[prefs.getInt("iptv_aspect", 0)] to { showAspect() },
                L.t("Обрезка краёв: ") + cropNames[cropIdx()].substringBefore(" (") to { showCrop() },
                L.t("Плавность (буфер): ") + bufferNames[prefs.getInt("iptv_buf", 1)].substringBefore(" (") to { showBuffer() },
                L.t("Задержка эфира (для перемотки): ") + delayNames[delayIdx()].substringBefore(" (") to { showDelay() }
            )
        )
    }

    private fun showSoundSettings() {
        menu(
            L.t("Звук и субтитры"),
            listOf(
                L.t("Язык звука") to { showAudio() },
                L.t("Субтитры: ") + subLabel() to { showSubs() },
                L.t("Если нет звука: ") + audioModeNames[amode()].substringBefore(" —") to { showAudioMode() }
            )
        )
    }

    private fun showListSettings() {
        val pl = playlists()
        val a = prefs.getInt("iptv_active", 0)
        menu(
            L.t("Каналы и плейлисты"),
            listOf(
                L.t("Плейлист: ") + (pl.getOrNull(a)?.first ?: L.t("нет")) to { showLists() },
                L.t("Неработающие: ") + (if (hideDead()) L.t("скрыты") else L.t("показаны")) to { showDead() },
                L.f("Скрытые каналы: {}", hidden().size) to { showHiddenManager() },
                L.t("Фильтр 18+: ") + (if (noAdult()) L.t("включён") else L.t("выключен")) to {
                    prefs.edit().putBoolean("iptv_noadult", !noAdult()).apply()
                    applyFilter()
                    Toast.makeText(act, if (noAdult()) L.t("Каналы 18+ скрыты") else L.t("Каналы 18+ показаны"), Toast.LENGTH_LONG).show()
                },
                L.t("Выбор канала: ") + (if (instantFull()) L.t("сразу на весь экран") else L.t("в окне")) to {
                    prefs.edit().putBoolean("iptv_instant_full", !instantFull()).apply()
                },
                L.t("Запасные источники из других плейлистов: ") + (if (borrowAlts()) L.t("да") else L.t("нет")) to {
                    prefs.edit().putBoolean("iptv_borrow", !borrowAlts()).apply()
                    loadActive(false)
                },
                L.t("Телепрограмма: ") + (if (epgOn()) Epg.status.ifEmpty { L.t("включена") } else L.t("выключена")) to { showEpgSettings() },
                L.t("Обновить плейлист") to { loadActive(true) }
            )
        )
    }

    private fun showStartSettings() {
        menu(
            L.t("Запуск и сон"),
            listOf(
                L.t("Продолжать с последнего канала: ") + (if (prefs.getBoolean("iptv_resume", true)) L.t("да") else L.t("нет")) to {
                    val on = !prefs.getBoolean("iptv_resume", true)
                    prefs.edit().putBoolean("iptv_resume", on).apply()
                    Toast.makeText(
                        act,
                        if (on) L.t("При открытии IPTV сразу включится последний канал") else L.t("Автозапуск канала выключен"),
                        Toast.LENGTH_LONG
                    ).show()
                },
                L.t("Таймер выключения: ") + sleepLabel() to { showSleep() }
            )
        )
    }

    private fun showScale() {
        UiDialogs.pick(act, L.t("Размер текста"), scaleNames, sc()) { i ->
            prefs.edit().putInt("iptv_scale", i).apply()
            applyScale()
        }
    }

    private fun showQuality() {
        UiDialogs.pick(act, L.t("Качество (максимум)"), qualityNames, prefs.getInt("iptv_q", 0)) { i ->
            prefs.edit().putInt("iptv_q", i).apply()
            player?.let { applyQuality(it) }
            Toast.makeText(
                act,
                if (i == 0) L.t("Авто: лучшее для вашей сети") else L.t("Максимум ") + qualityNames[i] + L.t(" (если у канала есть разные качества)"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showAspect() {
        UiDialogs.pick(act, L.t("Формат кадра"), aspectNames, prefs.getInt("iptv_aspect", 0)) { i ->
            prefs.edit().putInt("iptv_aspect", i).apply()
            box.mode = i
        }
    }

    private fun showBuffer() {
        UiDialogs.pick(act, L.t("Буфер"), bufferNames, prefs.getInt("iptv_buf", 1)) { i ->
            prefs.edit().putInt("iptv_buf", i).apply()
            if (player != null) {
                release()
                startCurrent()
            }
        }
    }

    private fun quickMenu() {
        val paused = player?.playWhenReady == false
        val c = curCh
        val items = listOf(
            if (paused) L.t("Продолжить") else L.t("Пауза"),
            L.t("Назад на 10 с"),
            L.t("Вперёд на 10 с"),
            if (c != null && isFav(c)) L.t("Убрать из избранного") else L.t("★ В избранное"),
            L.t("Язык звука"),
            L.t("Субтитры: ") + subLabel(),
            L.t("Качество: ") + qualityNames[prefs.getInt("iptv_q", 0)],
            L.t("Формат: ") + aspectNames[prefs.getInt("iptv_aspect", 0)],
            L.t("Задержка эфира (для перемотки): ") + delayNames[delayIdx()].substringBefore(" ("),
            L.t("Предыдущий канал"),
            L.t("Скрыть этот канал"),
            L.t("Список каналов"),
            L.t("Телепрограмма")
        )
        UiDialogs.pick(act, c?.name ?: "IPTV", items, -1) { i ->
            when (i) {
                0 -> togglePause()
                1 -> seekBy(-10_000)
                2 -> seekBy(10_000)
                3 -> toggleFavCurrent()
                4 -> showAudio()
                5 -> showSubs()
                6 -> showQuality()
                7 -> showAspect()
                8 -> showDelay()
                9 -> playPrev()
                10 -> curCh?.let { hideChannel(it) }
                11 -> setFullscreen(false)
                12 -> curCh?.let { showEpg(it) }
            }
        }
    }

    // ---------- Жизненный цикл и клавиши ----------

    /** Если включено «Продолжать с последнего канала» — сразу запускаем его на весь экран. */
    private fun tryResume() {
        if (!resumePending || shown.isEmpty()) return
        val last = prefs.getString("iptv_last", "") ?: ""
        val idx = shown.indexOfFirst { it.url == last }
        resumePending = false
        if (idx >= 0) {
            play(idx)
            setFullscreen(true)
        }
    }

    fun onShow() {
        box.mode = prefs.getInt("iptv_aspect", 0).coerceIn(0, 4)
        resumePending = prefs.getBoolean("iptv_resume", true) && curCh == null
        tryResume()
        applyScale()
        if (!fullscreen) {
            val i = curIndex()
            focusChannel(if (i >= 0) i else 0)
        }
    }

    fun onHide() {
        ui.removeCallbacks(sleepRun)
        ui.removeCallbacks(numRun)
        sleepEnd = 0L
        numBuf.setLength(0)
        if (fullscreen) setFullscreen(false)
        release()
    }

    /** true — клавиша обработана панелью. */
    fun handleKey(e: KeyEvent): Boolean {
        setTouch(false)
        if (e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || e.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
            e.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE
        ) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) togglePause()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_HEADSETHOOK || e.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT || e.keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) return headset.handle(e)
        if (fullscreen && (e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER)) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                if (e.repeatCount == 0) {
                    okLong = false
                } else if (!okLong) {
                    okLong = true
                    curCh?.let { channelMenu(it) }
                }
            } else if (e.action == KeyEvent.ACTION_UP) {
                if (!okLong) togglePause()
                okLong = false
            }
            return true
        }
        if (fullscreen && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            val k = e.keyCode
            val digit = when (k) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> k - KeyEvent.KEYCODE_0
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> k - KeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }
            if (digit >= 0) {
                if (numBuf.length < 4) numBuf.append(digit)
                osd(L.f("Канал: {}", numBuf), 0)
                ui.removeCallbacks(numRun)
                ui.postDelayed(numRun, 1600)
                return true
            }
            if (k == KeyEvent.KEYCODE_LAST_CHANNEL) {
                playPrev()
                return true
            }
        }
        if (e.keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            if (e.action == KeyEvent.ACTION_DOWN) showSubs()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || e.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            if (e.action == KeyEvent.ACTION_DOWN) seekBy(if (e.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) -10_000L else 10_000L)
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return false
        if (fullscreen) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> zap(-1)
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> zap(1)
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MENU -> quickMenu()
                KeyEvent.KEYCODE_DPAD_LEFT -> setFullscreen(false)
                else -> return false
            }
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && list.hasFocus() && curCh != null) {
            playerHost.requestFocus()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && playerHost.hasFocus()) {
            val i = curIndex()
            focusChannel(if (i >= 0) i else 0)
            return true
        }
        return false
    }

    fun onBack() {
        if (fullscreen) setFullscreen(false) else onExit()
    }
}
