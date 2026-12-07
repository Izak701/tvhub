package com.kino.app.ui.tv

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.kino.app.R
import com.kino.app.data.Catalogs
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.TmdbUi
import com.kino.app.ui.home.Covers
import com.kino.app.ui.home.HomeActions
import com.kino.app.ui.home.HomeData
import com.kino.app.ui.home.HomeItem
import com.kino.app.ui.home.HomeView
import com.kino.app.ui.home.Tint

/**
 * Главный экран для ТВ и проекторов: слева меню-полоска, сверху крупная афиша выбранного,
 * ниже ряды карточек с картинками. Управление пультом.
 */
class TvMainActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var home: HomeView
    private lateinit var backdrop: ImageView
    private lateinit var backdrop2: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroMeta: TextView
    private lateinit var heroText: TextView
    private lateinit var rail: LinearLayout
    private val railLabels = mutableListOf<TextView>()
    private var shownKey: String? = null
    private var pendingHero: Runnable? = null

    private data class Nav(val id: String, val label: String, val icon: Int)
    private val nav = listOf(
        Nav("home", "Главная", R.drawable.ic_home),
        Nav("search", "Поиск", R.drawable.ic_search),
        Nav("url", "Открыть ссылку", R.drawable.ic_link),
        Nav("files", "Файлы", R.drawable.ic_folder),
        Nav("recent", "История", R.drawable.ic_history),
        Nav("catalog", "Каталог", R.drawable.ic_movie),
        Nav("bookmarks", "Закладки", R.drawable.ic_bookmark),
        Nav("more", "Настройки", R.drawable.ic_menu)
    )

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.kino.app.CrashLog.offer(this)
        if (savedInstanceState == null && com.kino.app.ui.UiMode.get(this) != "phone") com.kino.app.WhatsNew.check(this)
        // выбран режим телефона — открываем телефонный интерфейс
        if (savedInstanceState == null && com.kino.app.ui.UiMode.get(this) == "phone" && intent.action == Intent.ACTION_MAIN) {
            startActivity(Intent(this, com.kino.app.ui.MainActivity::class.java).putExtra("tab", "main")); finish(); return
        }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val bgCol = ContextCompat.getColor(this, R.color.bg)
        val root = FrameLayout(this).apply { setBackgroundColor(bgCol) }

        // фон: картинка выбранного (две для плавной смены) + затемнение слева и снизу
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        backdrop2 = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        val bh = (resources.displayMetrics.heightPixels * 0.72f).toInt()
        root.addView(backdrop, FrameLayout.LayoutParams(-1, bh, Gravity.TOP or Gravity.END))
        root.addView(backdrop2, FrameLayout.LayoutParams(-1, bh, Gravity.TOP or Gravity.END))
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(bgCol, (bgCol and 0x00FFFFFF) or 0xE6000000.toInt(), (bgCol and 0x00FFFFFF) or 0x33000000))
        }, FrameLayout.LayoutParams(-1, bh))
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf((bgCol and 0x00FFFFFF), (bgCol and 0x00FFFFFF) or 0x99000000.toInt(), bgCol))
        }, FrameLayout.LayoutParams(-1, bh))

        val rowLay = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(rowLay, FrameLayout.LayoutParams(-1, -1))

        rail = buildRail()
        rowLay.addView(rail, LinearLayout.LayoutParams(-2, -1))

        home = HomeView(this, tv = true, act = this)
        home.header = buildHero()
        home.onFocusItem = { item -> showHero(item) }
        rowLay.addView(home, LinearLayout.LayoutParams(0, -1, 1f))

        setContentView(root)

        if (savedInstanceState == null) {
            Catalogs.autoUpdate(this) { home.refresh() }
            TmdbUi.fillMissing(this) { home.refresh() }
            com.kino.app.data.AdBlock.autoUpdate(this)
            com.kino.app.data.Updater.autoCheck(this)
        }
        com.kino.app.data.News.load(this) { if (!isFinishing) home.refresh() }
        com.kino.app.data.Accounts.load(this) { if (!isFinishing) home.refresh() }
        home.refresh()
        home.focusFirst()
        showWelcome()
        if (savedInstanceState == null && !com.kino.app.ui.UiMode.chosen(this)) com.kino.app.ui.UiMode.askFirstRun(this) { tv ->
            if (!tv) { startActivity(Intent(this, com.kino.app.ui.MainActivity::class.java).putExtra("tab", "main")); finish() }
        }
    }

    override fun onResume() {
        super.onResume()
        home.refresh()
        com.kino.app.data.Accounts.load(this) { if (!isFinishing) home.refresh() }
        com.kino.app.data.Sync.onChanged = { if (!isFinishing) home.refresh() }
        com.kino.app.data.Sync.consumePending(this)
        com.kino.app.data.Sync.autoSync()
    }

    override fun onDestroy() {
        pendingHero?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }

    // ---------------- меню слева ----------------

    private fun buildRail(): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(24f), dp(10f), dp(24f))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF00E0E10.toInt(), 0x000E0E10))
        }
        r.addView(TextView(this).apply {
            // значок профиля: нажмите, чтобы сменить, кто смотрит
            text = com.kino.app.data.Profiles.current().emoji; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; textSize = 22f; gravity = Gravity.CENTER
            isFocusable = true; isClickable = true
            setOnClickListener { com.kino.app.ui.ProfileUi.switchDialog(this@TvMainActivity) { text = com.kino.app.data.Profiles.current().emoji; home.refresh() } }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFFF3D6E.toInt(), 0xFFB721FF.toInt())).apply { cornerRadius = dp(12f).toFloat() }
        }, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { bottomMargin = dp(26f); leftMargin = dp(4f) })
        nav.forEach { n ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(10f), dp(16f), dp(10f))
                isFocusable = true; isClickable = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(26f).toFloat(); setColor(Color.WHITE) })
                    addState(intArrayOf(), GradientDrawable().apply { cornerRadius = dp(26f).toFloat(); setColor(Color.TRANSPARENT) })
                }
            }
            val ic = ImageView(this).apply { setImageResource(n.icon); setColorFilter(0xFFB8B8C0.toInt()) }
            val lb = TextView(this).apply {
                text = n.label; textSize = 16f; setTextColor(0xFFE8E8EC.toInt()); typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14f), 0, 0, 0); visibility = View.GONE; maxLines = 1
            }
            railLabels += lb
            item.addView(ic, LinearLayout.LayoutParams(dp(24f), dp(24f)))
            item.addView(lb)
            item.setOnFocusChangeListener { _, f ->
                ic.setColorFilter(if (f) Color.BLACK else 0xFFB8B8C0.toInt())
                lb.setTextColor(if (f) Color.BLACK else 0xFFE8E8EC.toInt())
                handler.post { setRailOpen(rail.findFocus() != null) }
            }
            item.setOnClickListener {
                when (n.id) {
                    "home" -> home.focusFirst()
                    else -> HomeActions.action(this, n.id) { home.refresh() }
                }
            }
            r.addView(item, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6f) })
        }
        return r
    }

    private fun setRailOpen(open: Boolean) {
        railLabels.forEach { it.visibility = if (open) View.VISIBLE else View.GONE }
        rail.setBackgroundColor(if (open) 0xF2141418.toInt() else Color.TRANSPARENT)
        if (!open) rail.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF00E0E10.toInt(), 0x000E0E10))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // «Назад» на главном: из рядов — в меню слева
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && rail.findFocus() == null) {
            rail.getChildAt(1)?.requestFocus(); return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN && rail.findFocus() == null) return true
        return super.dispatchKeyEvent(event)
    }

    // ---------------- афиша ----------------

    private fun buildHero(): View {
        val h = (resources.displayMetrics.heightPixels / resources.displayMetrics.density * 0.46f)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            setPadding(dp(54f), dp(30f), dp(220f), dp(8f))
        }
        heroTitle = TextView(this).apply {
            setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif-black", Typeface.NORMAL); textSize = 38f
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setShadowLayer(18f, 0f, 2f, 0xAA000000.toInt())
        }
        heroMeta = TextView(this).apply {
            setTextColor(0xFFE0E0E6.toInt()); textSize = 15f; setPadding(0, dp(8f), 0, 0); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        heroText = TextView(this).apply {
            setTextColor(0xFFB8B8C2.toInt()); textSize = 15f; setPadding(0, dp(10f), 0, 0); maxLines = 3
            ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f)
        }
        box.addView(heroTitle); box.addView(heroMeta); box.addView(heroText)
        box.layoutParams = LinearLayout.LayoutParams(-1, dp(h))
        return box
    }

    private fun showWelcome() {
        heroTitle.text = "Что посмотрим?"
        heroMeta.text = "Сайты, файлы, ссылки и ваш каталог — в одном месте"
        heroText.text = "Выберите карточку пультом. Удержание «ОК» — дополнительные действия."
    }

    private fun showHero(item: HomeItem) {
        pendingHero?.let { handler.removeCallbacks(it) }
        pendingHero = Runnable {
            val info = HomeData.info(item)
            heroTitle.text = info.title
            heroMeta.text = info.meta
            heroText.text = info.text
            val key = info.title + info.image + info.videoUri
            if (key == shownKey) return@Runnable
            shownKey = key
            val img = info.image ?: info.videoUri?.let { Covers.known(it) }
            if (img == null) { setBackdrop(null, info.title); return@Runnable }
            if (img.startsWith("file:")) setBackdrop(android.graphics.BitmapFactory.decodeFile(img.removePrefix("file:")), info.title)
            else ImageLoader.loadBitmap(img) { b -> if (shownKey == key) setBackdrop(b, info.title) }
        }.also { handler.postDelayed(it, 180) }
    }

    /** Плавная смена фона. Без картинки — мягкий цветной градиент. */
    private fun setBackdrop(b: android.graphics.Bitmap?, name: String) {
        val (show, hide) = if (backdrop.alpha >= backdrop2.alpha) backdrop2 to backdrop else backdrop to backdrop2
        if (b != null) {
            show.setImageBitmap(b)
            if (Build.VERSION.SDK_INT >= 31) show.setRenderEffect(null)
        } else {
            show.setImageDrawable(Tint.gradient(name, 0f).apply { alpha = 90 })
        }
        show.animate().alpha(if (b != null) 1f else 0.6f).setDuration(450).start()
        hide.animate().alpha(0f).setDuration(450).start()
    }
}
