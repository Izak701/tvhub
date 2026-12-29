package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.kino.app.R
import com.kino.app.data.Catalogs
import com.kino.app.data.Title

class MainActivity : AppCompatActivity() {
    /** Кнопка поиска/микрофона на пульте — голос в Kino, а не в Ассистента. */
    override fun onSearchRequested(): Boolean { com.kino.app.ui.home.HomeActions.voice(this) { q: String -> com.kino.app.ui.home.HomeActions.searchOnSites(this, q) }; return true }

    /** Ушли из Kino с открытым мини-плеером — видео продолжается в «картинке в картинке». */
    override fun onUserLeaveHint() { super.onUserLeaveHint(); MiniPlayer.onLeave(this) }

    /** Переход внутри Kino — не «уход из приложения»: мини-плеер остаётся мини-плеером. */
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: android.os.Bundle?) {
        MiniPlayer.noteInternalNav(); super.startActivityForResult(intent, requestCode, options)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        com.kino.app.CrashLog.offer(this)
        com.kino.app.SafeMode.offer(this) { com.kino.app.data.Updater.check(this, manual = true) }
        if (savedInstanceState == null) com.kino.app.WhatsNew.check(this)
        val launched = savedInstanceState == null && intent.action == Intent.ACTION_MAIN && !intent.hasExtra("tab")
        if (launched && UiMode.chosen(this) && isTv(this)) { openTvHome(splash = true); return }
        if (UiMode.chosen(this)) Splash.maybeShow(this, savedInstanceState)
        if (launched && !UiMode.chosen(this)) UiMode.askFirstRun(this) { tv -> if (tv) openTvHome(splash = true) else if (autoTv(this)) recreate() }
        onBackPressedDispatcher.addCallback(this, backStep)
        val bottom = findViewById<BottomNavigationView>(R.id.bottomNav)
        // на ТВ — то же меню слева, что и на главной ТВ (TvRail), на телефоне — снизу
        if (isTv(this)) { setupTv(bottom, savedInstanceState); return }
        val nav: com.google.android.material.navigation.NavigationBarView = bottom
        navView = nav
        // повторное нажатие на вкладку — наверх
        nav.setOnItemReselectedListener { if (curTab == "downloads") show("files") else ScrollTop.toTop(supportFragmentManager.fragments.lastOrNull { it.isVisible }?.view) }
        nav.setOnItemSelectedListener { item ->
            if (isTv(this) && UiMode.chosen(this) && item.itemId == R.id.nav_main) { openTvHome(); return@setOnItemSelectedListener false }
            show(when (item.itemId) {
                R.id.nav_main -> "main"
                R.id.nav_files -> "files"
                R.id.nav_recent -> "recent"
                R.id.nav_home -> "home"
                R.id.nav_more -> "more"
                else -> "main"
            })
            true
        }
        if (savedInstanceState == null) {
            val tab = intent.getStringExtra("tab")
            if (tab == "downloads") openTab(tab)
            else if (tab == "favs") { nav.selectedItemId = R.id.nav_recent; show("favs") }
            else if (tab == "bookmarks") show("bookmarks") // закладки открываются из «Главной»/ТВ без своей вкладки
            else nav.selectedItemId = when (tab) {
                "files" -> R.id.nav_files
                "recent" -> R.id.nav_recent
                "home" -> R.id.nav_home
                "more" -> R.id.nav_more
                else -> if (isTv(this)) R.id.nav_files else R.id.nav_main
            }
            if (supportFragmentManager.fragments.isEmpty()) show(if (isTv(this)) "files" else "main")
            Catalogs.autoUpdate(this) { refreshVisible(); TmdbUi.fillMissing(this) { refreshVisible() } }
            TmdbUi.fillMissing(this) { refreshVisible() }
            com.kino.app.data.AdBlock.autoUpdate(this)
            com.kino.app.data.Updater.autoCheck(this)
            // уведомление-плеер в шторке (Android 13+)
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
    }

    private var navView: com.google.android.material.navigation.NavigationBarView? = null

    /** 🏠 из браузера: на главную Kino (на ТВ — ТВ-меню). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra("tab") == "downloads") { setIntent(intent); openTab("downloads"); return }   // нажали на загрузку в шторке
        if (!intent.getBooleanExtra("goHome", false)) return
        if (isTv(this)) openTvHome()
        else if (navView?.selectedItemId != R.id.nav_main) navView?.selectedItemId = R.id.nav_main else show("main")
    }

    /** «Назад» — на один шаг: из любой вкладки на главную (на ТВ — в ТВ-меню), и только потом выход. */
    private val backStep = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            val a = this@MainActivity
            val homeId = if (isTv(a)) R.id.nav_files else R.id.nav_main
            val homeTag = if (isTv(a)) "files" else "main"
            when {
                isTv(a) -> openTvHome()
                curTab.isNotEmpty() && curTab != homeTag -> { if (navView?.selectedItemId != homeId) navView?.selectedItemId = homeId else show(homeTag) }
                else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        }
    }

    private fun openTvHome(splash: Boolean = false) {
        startActivity(Intent(this, com.kino.app.ui.tv.TvMainActivity::class.java).putExtra("splash", splash)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private var tvRail: com.kino.app.ui.tv.TvRail? = null

    /** ТВ: разделы внутри, меню — как на главной ТВ; «Главная» возвращает на главную ТВ. */
    private fun setupTv(bottom: BottomNavigationView, saved: Bundle?) {
        // во весь экран, как главная ТВ
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val root = bottom.parent as android.widget.LinearLayout
        bottom.visibility = android.view.View.GONE
        root.orientation = android.widget.LinearLayout.HORIZONTAL
        root.setBackgroundColor(androidx.core.content.ContextCompat.getColor(this, R.color.bg))
        val container = findViewById<android.view.View>(R.id.container)
        container.layoutParams = android.widget.LinearLayout.LayoutParams(0, -1, 1f)
        val start = intent.getStringExtra("tab")?.takeIf { it in setOf("files", "downloads", "recent", "favs", "bookmarks", "more", "home") } ?: "files"
        val railId = { t: String -> if (t == "home") "catalog" else t }
        val rail = com.kino.app.ui.tv.TvRail(this, railId(start)) { id ->
            when (id) {
                "home" -> openTvHome()
                "files", "downloads", "recent", "favs", "bookmarks", "more" -> { show(id); tvRail?.select(id) }
                "catalog" -> com.kino.app.ui.home.HomeActions.action(this, "catalog") {}
                else -> com.kino.app.ui.home.HomeActions.action(this, id) { refreshVisible() }
            }
        }
        tvRail = rail
        root.addView(rail.view, 0, android.widget.LinearLayout.LayoutParams(-2, -1))
        if (saved == null) {
            show(start)
            com.kino.app.data.Updater.autoCheck(this)
        } else show(curTab.ifEmpty { start })
    }

    private var curTab = ""

    /** Раздел без своей кнопки внизу («Загрузки» живут рядом с «Файлами»). */
    fun openTab(tag: String) {
        if (tvRail != null) { show(tag); tvRail?.select(tag); return }
        navView?.menu?.findItem(R.id.nav_files)?.isChecked = true
        show(tag)
    }

    /** «Файлы» сразу в нужной папке. */
    fun openFolder(dir: java.io.File) {
        openTab("files")
        supportFragmentManager.executePendingTransactions()
        (supportFragmentManager.findFragmentByTag("files") as? FilesFragment)?.show(dir)
    }

    /** Сколько сейчас качается — числом на вкладке «Файлы». */
    private fun badge() {
        val n = com.kino.app.player.Downloads.active(); val v = navView ?: return
        if (n == 0) v.removeBadge(R.id.nav_files) else v.getOrCreateBadge(R.id.nav_files).number = n
    }

    private fun show(tag: String) {
        curTab = tag
        val fm = supportFragmentManager
        val tx = fm.beginTransaction()
        fm.fragments.forEach { tx.hide(it) }
        val f = fm.findFragmentByTag(tag)
        if (f != null) tx.show(f) else tx.add(R.id.container, create(tag), tag)
        tx.commitNow()
        (fm.findFragmentByTag(tag) as? Refreshable)?.refresh()
    }

    private fun create(tag: String): Fragment = when (tag) {
        "main" -> com.kino.app.ui.home.HomeFragment()
        "files" -> FilesFragment()
        "downloads" -> DownloadsFragment()
        "recent" -> RecentFragment()
        "favs" -> RecentFragment().apply { arguments = Bundle().apply { putBoolean("fav", true) } }
        "bookmarks" -> ListFragment.newInstance(ListFragment.MODE_BOOKMARKS)
        "more" -> MoreFragment()
        else -> ListFragment.newInstance(ListFragment.MODE_HOME)
    }

    override fun onResume() {
        super.onResume()
        refreshVisible()
        badge(); com.kino.app.player.Downloads.onChange = { if (!isDestroyed) badge() }
        com.kino.app.data.Sync.onChanged = { if (!isFinishing) refreshVisible() }
        com.kino.app.data.Sync.consumePending(this)
        com.kino.app.data.Sync.autoSync()
    }

    private fun refreshVisible() =
        supportFragmentManager.fragments.filter { it.isVisible }.forEach { (it as? Refreshable)?.refresh() }
}

interface Refreshable { fun refresh() }

fun openTitle(ctx: Context, t: Title) =
    ctx.startActivity(Intent(ctx, if (isTv(ctx)) com.kino.app.ui.tv.TvDetailsActivity::class.java else TitleActivity::class.java)
        .putExtra("id", t.id))

/** Режим интерфейса: выбранный вручную («tv»/«phone») или определённый автоматически. */
fun isTv(ctx: Context): Boolean = when (UiMode.get(ctx)) {
    "tv" -> true
    "phone" -> false
    else -> autoTv(ctx)
}

object UiMode {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun get(ctx: Context) = prefs(ctx).getString("ui_mode", "auto") ?: "auto"
    fun chosen(ctx: Context) = prefs(ctx).contains("ui_mode")
    fun set(ctx: Context, m: String) = prefs(ctx).edit().putString("ui_mode", m).apply()
    /** Меню на ТВ: слева или справа. */
    fun railRight(ctx: Context) = prefs(ctx).getBoolean("rail_right", false)
    fun setRailRight(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("rail_right", v).apply()

    /** Первый запуск: спросить, телевизор это или телефон (подсказка — что определилось само). */
    fun askFirstRun(a: android.app.Activity, onDone: (tv: Boolean) -> Unit) {
        val auto = autoTv(a)
        val opts = arrayOf(
            "📺  Телевизор / проектор (пульт)" + if (auto) "  — определено" else "",
            "📱  Телефон / планшет (касание)" + if (!auto) "  — определено" else ""
        )
        com.google.android.material.dialog.MaterialAlertDialogBuilder(a)
            .setTitle("Где вы пользуетесь Kino?")
            .setItems(opts) { _, w -> set(a, if (w == 0) "tv" else "phone"); onDone(w == 0) }
            .setCancelable(false)
            .show()
    }
}

/** Android TV / приставка (пульт вместо сенсора) — автоопределение. */
fun autoTv(ctx: Context): Boolean {
    val pm = ctx.packageManager
    val ui = ctx.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
    return ui?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
        pm.hasSystemFeature("android.software.leanback") ||
        !pm.hasSystemFeature("android.hardware.touchscreen")
}

/** Диалог «Открыть ссылку»: http(s), HLS, DASH, rtsp, rtmp, udp, smb, ftp… */
fun openUrlDialog(ctx: Context) {
    val input = android.widget.EditText(ctx).apply {
        hint = "https://… / rtsp://… / smb://…"
        inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        setSingleLine()
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
            ?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            ?.takeIf { it.contains("://") }?.let { setText(it) }
    }
    val box = android.widget.FrameLayout(ctx).apply {
        val p = (20 * ctx.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0); addView(input)
    }
    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
        .setTitle("Открыть ссылку").setView(box)
        .setNegativeButton("Отмена", null)
        .setPositiveButton("Открыть") { _, _ ->
            val u = input.text.toString().trim()
            if (!u.contains("://")) return@setPositiveButton
            // YouTube — разбор в наш плеер; остальное, как раньше, сразу в плеер (потоки, файлы, smb)
            if (com.kino.app.player.YouTube.isYoutube(u)) openLink(ctx, u)
            else PlayerActivity.open(ctx, listOf(u), listOf(u.substringAfterLast('/').ifBlank { u }), 0)
        }.show()
}

/** Ссылка любого вида: YouTube и видео — в плеер, страница — во встроенный браузер. */
fun openLink(ctx: Context, url: String) {
    if (!url.startsWith("http")) PlayerActivity.open(ctx, listOf(url), listOf(url.substringAfterLast('/').ifBlank { url }), 0)
    else ctx.startActivity(Intent(ctx, OpenLinkActivity::class.java).putExtra("url", url))
}

/**
 * «Открыть скопированное». На ТВ буфер обмена заполняет Пульт: скопируйте на телефоне
 * и нажмите в Пульте «📋 Открыть скопированное на устройстве» (или просто отправьте текст).
 */
fun openClipboard(ctx: Context) {
    val t = runCatching {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()
    }.getOrNull().orEmpty()
    val url = Regex("""(https?|rtsp|rtmp|smb|magnet)://\S+""").find(t)?.value
    if (url != null) { openLink(ctx, url); return }
    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
        .setTitle(if (t.isEmpty()) "Буфер обмена пуст" else "В буфере нет ссылки")
        .setMessage((if (t.isEmpty()) "" else "Скопировано: «${t.take(80)}»\n\n") +
            "На телевизоре: скопируйте ссылку на телефоне и в приложении Пульт нажмите «📋 Открыть скопированное на устройстве» — ссылка откроется здесь сразу.")
        .setPositiveButton("Понятно", null).show()
}

/** На широких экранах (планшет/TV) — сетка из нескольких колонок. */
fun RecyclerView.setupGrid() {
    val dp = resources.configuration.screenWidthDp
    layoutManager = GridLayoutManager(context, (dp / 380).coerceIn(1, 4))
}
