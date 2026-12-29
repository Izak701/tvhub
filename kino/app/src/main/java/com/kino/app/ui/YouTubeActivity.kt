package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.Vk
import com.kino.app.player.VkVideo
import com.kino.app.player.YtAccount
import com.kino.app.ui.home.px

/**
 * YouTube в Kino: подписки, популярное, поиск, каналы, «Смотреть позже», история — всё играет наш плеер.
 * Без входа в аккаунт: подписки свои (можно перенести из Google Takeout).
 */
class YouTubeActivity : AppCompatActivity() {
    /** Кнопка поиска/микрофона на пульте — голосовой поиск по YouTube в Kino. */
    override fun onSearchRequested(): Boolean { voiceSearch(); return true }

    /** Ушли из Kino с открытым мини-плеером — видео продолжается в «картинке в картинке». */
    override fun onUserLeaveHint() { super.onUserLeaveHint(); MiniPlayer.onLeave(this) }

    /** Переход внутри Kino — не «уход из приложения»: мини-плеер остаётся мини-плеером. */
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: android.os.Bundle?) {
        MiniPlayer.noteInternalNav(); super.startActivityForResult(intent, requestCode, options)
    }


    private sealed class Cell {
        data class V(val v: YouTube.Vid) : Cell()
        data class C(val c: YouTube.Chan) : Cell()
        data class A(val id: String, val label: String, val sub: String) : Cell()
        data class H(val text: String) : Cell()
        data class P(val p: YtAccount.Post) : Cell()
        /** полоса аватаров каналов над «Подписками» (телефон) */
        data class S(val chans: List<YouTube.Chan>) : Cell()
        /** «Вы»: заголовок + «Все» + лента карточек вбок (История, Плейлисты) */
        data class R(val title: String, val allId: String, val items: List<RItem>) : Cell()
        /** «Вы → Библиотека»: строка с большой обложкой слева */
        data class L(val item: RItem) : Cell()
        /** «Сообщество» на Главной (телефон/планшет): полка записей каналов вбок, как в YouTube */
        data class Q(val posts: List<YtAccount.Post>) : Cell()
        /** полка Shorts в ленте (телефон/планшет), как в YouTube */
        data class Sh(val items: List<YouTube.Vid>) : Cell()
        /** чипы «Подписок»: Все · Сегодня · Видео · Shorts · Трансляции · Продолжить просмотр · Непросмотренные */
        data class F(val sel: String) : Cell()
    }
    private class RItem(val title: String, val sub: String, val thumb: String?, val click: () -> Unit)

    private val VK_TABS = listOf(Tab.HOME, Tab.CHANNELS, Tab.PLAYLISTS, Tab.HISTORY)

    private enum class Tab(val title: String, val icon: Int) {
        HOME("Главная", R.drawable.ic_home), TRENDING("В тренде", R.drawable.ic_star), SHORTS("Shorts", R.drawable.ic_shorts), SUBS("Подписки", R.drawable.ic_layers), LATER("Смотреть позже", R.drawable.ic_bookmark), COMMUNITY("Записи", R.drawable.ic_comment),
        HISTORY("История", R.drawable.ic_history), PLAYLISTS("Плейлисты", R.drawable.ic_list), CHANNELS("Каналы", R.drawable.ic_people)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val tv by lazy { isTv(this) }
    /** Раздел «ВК Видео»: тот же интерфейс, данные — из ВК. */
    private val vk by lazy { intent.getBooleanExtra("vk", false) }
    private val brand get() = if (vk) "ВК Видео" else "YouTube"
    private val brandIcon get() = if (vk) R.drawable.ic_play_circle else R.drawable.ic_youtube
    private fun mine(uri: String) = if (vk) VkVideo.isVk(uri) else YouTube.isYoutube(uri)
    private var tab = Tab.SUBS
    private var channel: YouTube.Chan? = null
    private var query: String? = null
    private var token = 0
    private var cells: List<Cell> = emptyList()

    private lateinit var grid: RecyclerView
    private lateinit var loading: View
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private lateinit var tabs: LinearLayout
    private lateinit var chanBar: LinearLayout
    private lateinit var accountItem: LinearLayout
    /** Телефон, лента в одну колонку. */
    private var phoneOneCol = false
    private var logoRow: LinearLayout? = null
    private var searchHead: LinearLayout? = null
    private var chips: LinearLayout? = null
    private var chipsBox: View? = null

    /** Телефон: строка поиска вместо логотипа (как в YouTube) и обратно. */
    private fun openSearchBar(open: Boolean) {
        // телефон/планшет: поиск — свой экран, как в приложении YouTube (история, подсказки, фильтры)
        if (open && !tv && !vk) { YtSearchActivity.open(this); return }
        val h = searchHead ?: return
        h.visibility = if (open) View.VISIBLE else View.GONE
        logoRow?.visibility = if (open) View.GONE else View.VISIBLE
        if (open) { search.requestFocus(); showKeyboard() }
        else {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
            if (query != null) { search.setText(""); show(tab) }
        }
    }

    private fun paintChips(sel: String?) {
        val c = chips ?: return
        for (i in 0 until c.childCount) (c.getChildAt(i) as TextView).let { t ->
            val on = t.text == sel
            t.setTextColor(if (on || tv) Color.WHITE else 0xE6FFFFFF.toInt())
            t.background = if (on) GradientDrawable().apply { setColor(0x2EFFFFFF); setStroke(px(1f), 0x1AFFFFFF); cornerRadius = px(19f).toFloat() } else null
        }
    }
    private var youItem: LinearLayout? = null
    private lateinit var sectionTitle: TextView
    private lateinit var swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private val railTabs = ArrayList<Pair<Tab, LinearLayout>>()
    private var syncedAccount = false
    private val adapter = Adapter()

    /** Файл: архив Takeout (.zip) целиком или отдельный .csv. */
    private val pickTakeout = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        importAsync { readUri(uri) }
    }

    /** Распакованная папка Takeout — ищем нужные файлы во всех вложенных папках. */
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        importAsync { readTree(uri) }
    }

    private fun importAsync(read: () -> List<Pair<String, String>>) {
        loading.visibility = View.VISIBLE
        Thread {
            val files = runCatching(read).getOrDefault(emptyList())
            val r = YtStore.importFiles(this, files)
            ui.post {
                loading.visibility = View.GONE
                val msg = when {
                    files.isEmpty() -> "Не удалось прочитать — выберите папку Takeout или архив .zip"
                    r.files == 0 -> "В выбранном не нашлось подписок (subscriptions.csv / подписки.csv)"
                    else -> "Готово: каналов +${r.subs}" + if (r.later > 0) ", «Смотреть позже» +${r.later}" else ""
                }
                MaterialAlertDialogBuilder(this).setTitle("Перенос из Google").setMessage(msg).setPositiveButton("ОК", null).show()
                YtStore.feedDirty = true
                show(Tab.SUBS)
                if (r.later > 0) YtStore.fillTitles(this) { }
            }
        }.start()
    }

    private val wanted = Regex("""(?i)\.(csv)$""")

    private fun readUri(uri: android.net.Uri): List<Pair<String, String>> {
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull().orEmpty()
        val head = contentResolver.openInputStream(uri)?.use { i -> ByteArray(2).also { i.read(it) } } ?: return emptyList()
        // zip: «PK»
        if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            val out = ArrayList<Pair<String, String>>()
            contentResolver.openInputStream(uri)?.use { raw ->
                java.util.zip.ZipInputStream(raw).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        if (!e.isDirectory && wanted.containsMatchIn(e.name) && e.size < 20_000_000)
                            out += e.name to z.readBytes().toString(Charsets.UTF_8)
                    }
                }
            }
            return out
        }
        val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return emptyList()
        return listOf(name.ifBlank { "subscriptions.csv" } to text)
    }

    private fun readTree(tree: android.net.Uri): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val rootId = android.provider.DocumentsContract.getTreeDocumentId(tree)
        fun walk(docId: String, path: String, depth: Int) {
            if (depth > 8 || out.size > 200) return
            val kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            contentResolver.query(kids, arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val name = c.getString(1).orEmpty(); val mime = c.getString(2).orEmpty()
                    if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$path/$name", depth + 1)
                    else if (wanted.containsMatchIn(name)) {
                        val u = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        runCatching { contentResolver.openInputStream(u)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                            ?.let { out += "$path/$name" to it }
                    }
                }
            }
        }
        walk(rootId, "", 0)
        return out
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ТВ: YouTube как на телевизорах — свой экран (этот остаётся для ВК Видео и настроек)
        if (tv && !vk && !intent.getBooleanExtra("classic", false)) {
            YtTvActivity.open(this, intent.getStringExtra("channel"), intent.getBooleanExtra("search", false))
            finish(); return
        }
        val accent = ContextCompat.getColor(this, R.color.accent)
        // ТВ: слева — меню разделов (как в Kino); телефон: разделы внизу, как в приложении YouTube
        // планшет — как приложение YouTube на планшете: разделы в узкой колонке слева, а не внизу
        val tabletRail = !tv && resources.configuration.smallestScreenWidthDp >= 600
        val outer = LinearLayout(this).apply {
            orientation = if (tv || tabletRail) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@YouTubeActivity, R.color.bg))
        }
        val railW = if (tv) px(210f) else if (tabletRail) px(76f) else 0
        if (tv) {
            tabs = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0x0DFFFFFF)
                setPadding(px(14f), px(22f), px(14f), px(12f))
            }
            tabs.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(px(10f), 0, 0, px(18f))
                addView(ImageView(this@YouTubeActivity).apply { setImageResource(brandIcon) }, LinearLayout.LayoutParams(px(32f), px(32f)))
                addView(TextView(this@YouTubeActivity).apply {
                    text = brand; textSize = 20f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(px(10f), 0, 0, 0)
                })
            }, LinearLayout.LayoutParams(-1, -2))
            tabs.addView(railItem(R.drawable.ic_search, "Поиск") { search.requestFocus(); showKeyboard() })
            // на ТВ Shorts и «Сообщество» не нужны
            // «Смотреть позже» — в «Плейлистах», число в ряд и аккаунт — в ⚙ Настройках
            for (t in (if (vk) VK_TABS else Tab.values().filter { it != Tab.SHORTS && it != Tab.COMMUNITY && it != Tab.LATER })) tabs.addView(railItem(t.icon, t.title) { if (!reselect(t)) show(t) }.also { railTabs += t to it })
            tabs.addView(railItem(R.drawable.ic_refresh, "Обновить") { refresh() })
            tabs.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f)) // настройки — внизу меню
            accountItem = railItem(R.drawable.ic_settings, "Настройки") { ytSettings() }
            tabs.addView(accountItem)
            // зажали «вниз»/«вверх» — фокус останавливается на краю меню, а не улетает в ленту
            (0 until tabs.childCount).map { tabs.getChildAt(it) }.filter { it.isFocusable }.let { l ->
                l.firstOrNull()?.setOnKeyListener { _, k, e -> k == KeyEvent.KEYCODE_DPAD_UP && e.action == KeyEvent.ACTION_DOWN }
                l.lastOrNull()?.setOnKeyListener { _, k, e -> k == KeyEvent.KEYCODE_DPAD_DOWN && e.action == KeyEvent.ACTION_DOWN }
            }
            railBox = android.widget.ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(tabs) }
            outer.addView(railBox, LinearLayout.LayoutParams(railW, -1))
        } else {
            // нижняя панель: разделы + аккаунт; обновить — потянуть ленту вниз, поиск — строка сверху
            tabs = LinearLayout(this).apply {
                orientation = if (tabletRail) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                setBackgroundColor(if (tabletRail) 0xFF0F0F0F.toInt() else 0xFF161618.toInt())
                if (tabletRail) setPadding(0, px(8f), 0, px(8f)) else setPadding(px(2f), px(4f), px(2f), px(4f))
            }
            fun bottom(v: LinearLayout) = v.also {
                it.layoutParams = if (tabletRail) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6f) }
                    else LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(1f); marginEnd = px(1f) }
                tabs.addView(it) }
            // телефон: «В тренде» — значком у строки поиска (как «Навигатор» в YouTube), внизу места мало
            // телефон — как в YouTube: Главная · Shorts · Подписки · Вы (остальное — в «Вы»)
            // значки как в YouTube: выбранный — залитый, остальные — контуром
            val ytIcons = mapOf(Tab.HOME to (R.drawable.ic_yt_home to R.drawable.ic_yt_home_outline),
                Tab.SHORTS to (R.drawable.ic_shorts to R.drawable.ic_shorts), Tab.SUBS to (R.drawable.ic_yt_subs to R.drawable.ic_yt_subs_outline))
            for (t in if (vk) listOf(Tab.HOME) else listOf(Tab.HOME, Tab.SHORTS)) bottom(railItem(ytIcons.getValue(t).second, t.title) {
                if (t == Tab.SHORTS) openShortsFeed() else if (!reselect(t)) show(t) }).also { it.tag = ytIcons[t]; railTabs += t to it }
            youItem = bottom(railItem(R.drawable.ic_yt_account, "Вы") { showYou() })
            // телефон: только значки, без подписей — как в новом YouTube; планшет: значок и подпись под ним (как rail в YouTube)
            for (i in 0 until tabs.childCount) (tabs.getChildAt(i) as? LinearLayout)?.let { v ->
                v.contentDescription = (v.getChildAt(1) as? TextView)?.text
                if (tabletRail) { v.setPadding(0, px(14f), 0, px(12f)); return@let }
                v.getChildAt(1)?.visibility = View.GONE
                (v.getChildAt(0) as ImageView).layoutParams = LinearLayout.LayoutParams(px(28f), px(28f)); v.setPadding(0, px(12f), 0, px(12f)) }
            accountItem = youItem!!
        }
        val oneCol = !tv && resources.displayMetrics.widthPixels / resources.displayMetrics.density < 600
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = px(if (tv) 28f else if (oneCol) 0f else 10f)   // телефон — превью от края до края, как в YouTube
            setPadding(side, px(if (tv) 22f else 10f), side, 0)
        }
        if (tv) outer.addView(root, LinearLayout.LayoutParams(0, -1, 1f))
        else if (tabletRail) {
            outer.addView(tabs, LinearLayout.LayoutParams(railW, -1))
            outer.addView(root, LinearLayout.LayoutParams(0, -1, 1f))
        } else {
            outer.addView(root, LinearLayout.LayoutParams(-1, 0, 1f))
            outer.addView(View(this).apply { setBackgroundColor(0x1AFFFFFF) }, LinearLayout.LayoutParams(-1, px(1f)))
            outer.addView(tabs, LinearLayout.LayoutParams(-1, -2))
        }
        // поиск сверху
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        search = EditText(this).apply {
            hint = "Поиск на YouTube"; setSingleLine(); textSize = if (tv) 16f else 14.5f
            setTextColor(Color.WHITE); setHintTextColor(0x88FFFFFF.toInt())
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(px(16f), px(10f), px(16f), px(10f))
            background = pill(0x22FFFFFF, 0)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = px(8f)
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_SEARCH || e?.keyCode == KeyEvent.KEYCODE_ENTER) { doSearch(); true } else false
            }
            focusBg(this, pill(0x22FFFFFF, 0), pill(0x33FFFFFF, accent))
        }
        head.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic); contentDescription = "Голосовой поиск"
            setBackgroundColor(Color.TRANSPARENT); setColorFilter(Color.WHITE); isFocusable = true
            setPadding(px(10f), px(10f), px(10f), px(10f)); setOnClickListener { voiceSearch() }
            focusBg(this, pill(0x00000000, 0), pill(0x33FFFFFF, accent))
        }, LinearLayout.LayoutParams(px(48f), px(48f)).apply { marginStart = px(6f) })
        setupSuggest()
        if (!tv) {
            // телефон — шапка как в YouTube: логотип слева, 🎤 и 🔍 справа; поиск открывается по значку
            fun icon(res: Int, desc: String, click: () -> Unit) = android.widget.ImageButton(this).apply {
                setImageResource(res); contentDescription = desc; setBackgroundColor(Color.TRANSPARENT); setColorFilter(Color.WHITE)
                setPadding(px(11f), px(11f), px(11f), px(11f)); setOnClickListener { click() }
            }
            logoRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), px(2f), px(4f), px(2f)) }
            logoRow!!.addView(ImageView(this).apply { setImageResource(brandIcon) }, LinearLayout.LayoutParams(px(30f), px(30f)))
            logoRow!!.addView(TextView(this).apply { text = brand; setTextColor(Color.WHITE); textSize = 20f
                typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD); setPadding(px(4f), 0, 0, 0) })
            logoRow!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            logoRow!!.addView(icon(R.drawable.ic_yt_cast, "Продолжить на проекторе или ТВ") { cast() }, LinearLayout.LayoutParams(px(46f), px(46f)))
            logoRow!!.addView(icon(R.drawable.ic_search, "Поиск") { openSearchBar(true) }, LinearLayout.LayoutParams(px(46f), px(46f)))
            gearBtn = icon(R.drawable.ic_settings, "Настройки YouTube") { ytSettings() }.apply { visibility = View.GONE }
            logoRow!!.addView(gearBtn, LinearLayout.LayoutParams(px(46f), px(46f)))
            root.addView(logoRow, LinearLayout.LayoutParams(-1, -2))
            head.addView(icon(R.drawable.ic_back, "Назад") { openSearchBar(false) }, 0, LinearLayout.LayoutParams(px(46f), px(46f)))
            head.visibility = View.GONE
            head.setPadding(px(4f), 0, px(8f), 0)
            searchHead = head
        }
        root.addView(head, LinearLayout.LayoutParams(-1, -2))
        // темы под шапкой, как в YouTube: «Все», «Музыка», «Игры»…
        if (!tv && !vk) {
            chips = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), px(6f), px(12f), px(8f)) }
            // как в новом YouTube: текстовые вкладки, выбранная — в тёмной «таблетке»
            for (c in listOf("Главная", "Подписки", "Музыка", "Игры", "Новости", "Спорт", "Фильмы", "Мультфильмы", "Подкасты", "Кулинария", "Наука"))
                chips!!.addView(TextView(this).apply {
                    text = c; textSize = 15.5f; setPadding(px(14f), 0, px(14f), 0); isClickable = true; gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setOnClickListener { when (c) { "Главная" -> if (!reselect(Tab.HOME)) show(Tab.HOME); "Подписки" -> if (!reselect(Tab.SUBS)) show(Tab.SUBS); else -> { search.setText(c); doSearch(); paintChips(c) } } }
                }, LinearLayout.LayoutParams(-2, px(38f)).apply { marginEnd = px(2f) })
            chipsBox = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
            root.addView(chipsBox, LinearLayout.LayoutParams(-1, -2))
            paintChips("Главная")
        }
        // заголовок раздела
        sectionTitle = TextView(this).apply {
            textSize = if (tv) 22f else 18f; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(px(if (oneCol) 16f else 4f), px(14f), 0, px(6f))
        }
        root.addView(sectionTitle)

        // шапка канала (вместо вкладок, когда открыт канал)
        chanBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(0, px(12f), 0, px(8f)) }
        root.addView(chanBar, LinearLayout.LayoutParams(-1, -2))

        val box = FrameLayout(this)
        grid = RecyclerView(this).apply {
            clipToPadding = false; setPadding(0, px(4f), 0, px(40f))
            itemAnimator = null
            adapter = this@YouTubeActivity.adapter
        }
        // планшет — как YouTube на планшете: 3 колонки в горизонтали (~960 dp), 2 в вертикали; телефон — как было
        val cols = if (tv) tvCols() else maxOf(1, ((resources.displayMetrics.widthPixels - railW) / resources.displayMetrics.density / (if (tabletRail) 270f else 300f)).toInt())
        phoneOneCol = !tv && cols == 1
        val span = cols * 6   // ролик — 6 частей, канал-кружок — 2 (ТВ) / 2 (телефон: по 3 в ряд при 1 колонке)
        grid.layoutManager = GridLayoutManager(this, span).apply {
            val glm = this
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                // ширина «на весь ряд» — текущая (число в ряд меняется на ходу), а не та, что была при создании
                override fun getSpanSize(p: Int) = when (cells.getOrNull(p)) {
                    is Cell.V -> 6
                    is Cell.C -> if (isPl((cells[p] as Cell.C).c)) 6 else if (tv) 3 else 2   // плейлист — как ролик; канал — плитка: по 3 (телефон) / по 2 на колонку (ТВ)
                    else -> glm.spanCount
                }.coerceAtMost(glm.spanCount)
            }
        }
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) { if (dy > 0) checkMore() }
        })
        // на телефоне — потянуть ленту вниз, чтобы обновить
        swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this).apply {
            setColorSchemeColors(accent); setProgressBackgroundColorSchemeColor(0xFF232327.toInt())
            setOnRefreshListener { refresh() }
            addView(grid, ViewGroup.LayoutParams(-1, -1))
        }
        box.addView(swipe, FrameLayout.LayoutParams(-1, -1))
        if (tv) {
            loading = ProgressBar(this).apply { visibility = View.GONE }
            box.addView(loading, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.CENTER))
        } else {
            loading = skeleton(oneCol).apply { visibility = View.GONE }
            box.addView(loading, FrameLayout.LayoutParams(-1, -1))
        }
        empty = TextView(this).apply { setTextColor(0xAAFFFFFF.toInt()); textSize = 15f; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(px(24f), 0, px(24f), 0) }
        box.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(box, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(outer)
        // ТВ: перешли на ролики — меню слева уезжает (место отдаётся роликам)
        if (tv) outer.viewTreeObserver.addOnGlobalFocusChangeListener { _, n -> if (inGrid(n)) setRail(false) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    channel != null -> { channel = null; show(tab) }
                    query != null -> { query = null; search.setText(""); show(tab) }
                    tab != Tab.HOME -> show(Tab.HOME)
                    // открыли из лаунчера — «Назад» ведёт в Kino, а не обратно в лаунчер
                    isTaskRoot -> {
                        (packageManager.getLeanbackLaunchIntentForPackage(packageName) ?: packageManager.getLaunchIntentForPackage(packageName))
                            ?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        finish()
                    }
                    else -> finish()
                }
            }
        })
        intent.getStringExtra("channel")?.let { openChannel(YouTube.Chan(it, "", null)) }
            ?: show(Tab.HOME)
        if (intent.getBooleanExtra("search", false) && !tv) ui.post { openSearchBar(true) }
        if (intent.getBooleanExtra("settings", false)) ui.post { ytSettings() }   // 🔍 из Shorts
        // на ТВ начинаем с меню слева, как в Kino: ▶ — к роликам
        if (tv) railTabs.firstOrNull()?.second?.post { railTabs.first().second.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged() // отметки «досмотрено»
        // нижнее меню на странице канала: Главная / Shorts / Вы
        YtChannelActivity.navTo?.let { n -> YtChannelActivity.navTo = null
            when {
                n == "shorts" -> openShortsFeed()
                n == "you" -> showYou()
                n == "search" -> openSearchBar(true)
                n == "settings" -> ytSettings()
                n.startsWith("act:") -> action(n.removePrefix("act:"))
                else -> { channel = null; query = null; show(Tab.HOME) }
            } }
        if (!vk && (exportWait != null || YtAccount.hasSnapshot())) { finishExport(); return }
        if (!vk && YtAccountSheet.consume()) { accountChanged(); return }
        if (vk) {   // вернулись со входа в ВК — показать раздел заново
            if (vkWasIn != Vk.signedIn()) { vkWasIn = Vk.signedIn(); if (channel == null && query == null) show(tab, fresh = true) }
            return
        }
        // вход в аккаунт проверяем не на экране (браузерный модуль на слабой приставке запускается долго)
        Thread {
            val on = runCatching { YtAccount.signedIn() }.getOrDefault(false)
            ui.post { signedIn = on; renderAccount() }
            // вошли в аккаунт — подтягиваем подписки с YouTube (один раз за открытие)
            if (on && !syncedAccount) {
                syncedAccount = true
                val l = runCatching { YtAccount.channels() }.getOrNull()
                // объединяем списки здесь, в фоне — не на экране
                if (!l.isNullOrEmpty()) { YtStore.replaceSubs(this, l); ui.post { avatars = null; if (tab == Tab.CHANNELS && channel == null && query == null) show(Tab.CHANNELS) } }
            }
        }.start()
    }

    @Volatile private var signedIn = false
    private var vkWasIn = false
    /** аватары каналов из подписок — один раз, а не на каждую карточку */
    private var avatars: Map<String, String>? = null
    private fun avatarOf(channelUrl: String): String? =
        (avatars ?: YtStore.subs(this).mapNotNull { c -> c.avatar?.let { c.url to it } }.toMap().also { avatars = it })[channelUrl]

    private fun renderAccount() {
        val on = signedIn
        // (на ТВ внизу меню — «Настройки»: аккаунт там)
        styleRail(accountItem, false)
    }

    private fun accountMenu() {
        if (!vk) { YtAccountSheet.show(this) { accountChanged() }; return }
        if (signedIn) {
            MaterialAlertDialogBuilder(this).setTitle("Аккаунт YouTube")
                .setMessage("Вы вошли на youtube.com во встроенном браузере Kino. Отсюда берутся рекомендации на «Главной» и подписки; подписка в Kino оформляется и на YouTube.")
                .setPositiveButton("Обновить подписки") { _, _ -> syncedAccount = false; onResume() }
                .setNeutralButton("Открыть youtube.com") { _, _ -> openLogin("https://www.youtube.com/") }
                .setNegativeButton("Закрыть", null).show()
        } else {
            MaterialAlertDialogBuilder(this).setTitle("Войти в YouTube")
                .setMessage("Откроется youtube.com во встроенном браузере Kino — войдите в свой аккаунт и вернитесь сюда кнопкой «Назад». Пароль Kino не видит: работает сессия браузера.")
                .setPositiveButton("Войти") { _, _ -> openLogin("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F") }
                .setNegativeButton("Не сейчас", null).show()
        }
    }

    /** Сменили / добавили аккаунт или вышли — всё, что было от прежнего, загрузить заново. */
    private fun accountChanged() {
        syncedAccount = false; saved.clear(); avatars = null; chanShorts = null
        signedIn = runCatching { YtAccount.signedIn() }.getOrDefault(false); renderAccount()
        channel = null; query = null; homeChip = null
        show(Tab.HOME, fresh = true)
        onResume()
    }

    private var gearBtn: View? = null

    /** ⚙ Настройки YouTube — всё в одном месте (из общих настроек Kino сюда переехало). */
    private fun ytSettings() {
        if (vk) { vkSettings(); return }
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        fun on(k: String, d: Boolean = true) = sp.getBoolean(k, d)
        fun flip(k: String, d: Boolean = true) { sp.edit().putBoolean(k, !on(k, d)).apply(); ytSettings() }
        val items = ArrayList<YtSheet.Item>()
        items += YtSheet.Item(R.drawable.ic_key, if (signedIn) "Сменить аккаунт" else "Войти в аккаунт", if (signedIn) "Вход выполнен" else null) { accountMenu() }
        if (tv) items += YtSheet.Item(R.drawable.ic_layers, "Роликов в ряд", "${tvCols()}") {
            val v = listOf(3, 4, 5, 6)
            YtSheet.choice(this, "Роликов в ряд", v.map { "$it в ряд" }, v.indexOf(tvCols())) { w -> setCols(v[w]) }
        }
        items += YtSheet.Item(R.drawable.ic_skip_next, "Автовоспроизведение", if (on("yt_autoplay")) "Вкл." else "Выкл.") { flip("yt_autoplay") }
        val qs = listOf(0 to "Авто", 1080 to "1080p", 720 to "720p", 480 to "480p")
        val qCur = qs.indexOfFirst { it.first == sp.getInt("yt_max_h", 0) }.coerceAtLeast(0)
        items += YtSheet.Item(R.drawable.ic_layers, "Качество по умолчанию", qs[qCur].second) {
            YtSheet.choice(this, "Качество по умолчанию", qs.map { it.second }, qCur) { w -> sp.edit().putInt("yt_max_h", qs[w].first).apply() }
        }
        items += YtSheet.Item(R.drawable.ic_skip_next, "Пропуск рекламных вставок", if (on("sponsorblock")) "Вкл." else "Выкл.") { flip("sponsorblock") }
        items += YtSheet.Item(R.drawable.ic_edit, "Что пропускать") { sponsorCats() }
        items += YtSheet.Item(R.drawable.ic_yt_like, "Счётчик дизлайков", if (on("ryd")) "Вкл. · Return YouTube Dislike" else "Выкл.") { flip("ryd") }
        items += YtSheet.Item(R.drawable.ic_link, "Ссылки YouTube из «Поделиться»", if (on("yt_player")) "В Kino" else "Как сайт") { flip("yt_player") }
        items += YtSheet.Item(R.drawable.ic_history, "История в аккаунте YouTube", if (on("yt_history")) "Вкл." else "Выкл.") { flip("yt_history") }
        if (signedIn && !tv) items += YtSheet.Item(R.drawable.ic_key, "Вход для автотестов", "только тестовый аккаунт") { exportTestLogin() }
        items += YtSheet.Item(R.drawable.ic_delete, "Очистить историю YouTube") {
            MaterialAlertDialogBuilder(this).setMessage("Удалить историю просмотров YouTube в Kino? История фильмов не изменится.")
                .setNegativeButton("Отмена", null).setPositiveButton("Очистить") { _, _ ->
                    with(Repo) { recent.removeWhere { YouTube.isYoutube(it.uri) } }; Repo.saveRecent()
                    Toast.makeText(this, "История YouTube очищена", Toast.LENGTH_SHORT).show()
                    if (tab == Tab.HISTORY) show(Tab.HISTORY, fresh = true)
                }.show()
        }
        YtSheet.menu(this, items, "Настройки YouTube")
    }

    /** Скопировать вход для секрета GitHub YT_TEST_COOKIES — тесты на эмуляторе пойдут с этим аккаунтом. */
    /** Вход для автотестов — ТОЛЬКО текущего аккаунта, сколько бы их ни было в Kino.
     *  Google хранит вход всех аккаунтов одним набором, поэтому при нескольких: откладываем весь вход,
     *  вы входите только в текущий, копируем, и все аккаунты возвращаются. */
    private fun exportTestLogin() {
        Thread {
            val cur = runCatching { YtAccount.accounts() }.getOrDefault(emptyList())
                .let { l -> l.firstOrNull { it.selected } ?: l.firstOrNull { it.authUser == YtAccount.authUser && it.pageId == YtAccount.pageId } }
            val many = YtAccount.googleCount() > 1
            ui.post {
                val name = cur?.name ?: "текущий аккаунт"
                MaterialAlertDialogBuilder(this).setTitle("Вход для автотестов")
                    .setMessage((if (many) "В Kino вошло несколько аккаунтов. Скопируется вход ТОЛЬКО «$name»:\n\n" +
                        "1. Kino на минуту выйдет из всех аккаунтов.\n2. Войдите только в «$name» и нажмите «Назад».\n" +
                        "3. Вход скопируется, а все аккаунты вернутся без паролей.\n\n"
                        else "Скопируется вход «$name».\n\n") +
                        "Вставьте его в GitHub → tvhub → Settings → Secrets and variables → Actions, секрет YT_TEST_COOKIES. " +
                        "Никуда больше не отправляйте. Скриншоты тестов публичные — на аккаунте не должно быть ничего личного.")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton(if (many) "Продолжить" else "Скопировать") { _, _ ->
                        if (!many) { copyTestLogin(); return@setPositiveButton }
                        YtAccount.saveSnapshot(); YtAccount.signOut()
                        exportWait = cur?.name ?: ""
                        openLogin(YtAccountSheet.LOGIN)
                    }.show()
            }
        }.start()
    }

    /** Ждём входа в один аккаунт для автотестов (имя — какой просили). */
    private var exportWait: String? = null

    private fun copyTestLogin(): Boolean {
        val r = runCatching { YtAccount.exportLogin() }
        r.onSuccess { s ->
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("YT_TEST_COOKIES", s)
            // Android 13+: не показывать содержимое во всплывающем превью буфера
            if (android.os.Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            cm.setPrimaryClip(clip)
        }.onFailure { Toast.makeText(this, it.message ?: "Не получилось", Toast.LENGTH_LONG).show() }
        if (r.isSuccess) Toast.makeText(this, "Скопировано. Вставьте в секрет YT_TEST_COOKIES и очистите буфер", Toast.LENGTH_LONG).show()
        return r.isSuccess
    }

    /** Вернулись со входа для автотестов: копируем вход (только если вошёл ровно один аккаунт) и возвращаем все. */
    private fun finishExport() {
        exportWait = null
        Thread {
            val n = if (YtAccount.signedIn()) YtAccount.googleCount() else 0
            ui.post {
                when {
                    n == 0 -> Toast.makeText(this, "Вход не выполнен — ничего не скопировано", Toast.LENGTH_LONG).show()
                    n > 1 -> Toast.makeText(this, "Вошло несколько аккаунтов — ничего не скопировано, попробуйте снова", Toast.LENGTH_LONG).show()
                    else -> copyTestLogin()
                }
                YtAccount.restoreSnapshot()
                accountChanged()
            }
        }.start()
    }

    private fun sponsorCats() {
        val S = com.kino.app.player.Segments
        val cats = S.CATS.keys.toList()
        YtSheet.menu(this, cats.map { c -> YtSheet.Item(R.drawable.ic_skip_next, S.name(c), S.modeName(S.mode(this, c)).substringBefore(" (")) {
            YtSheet.choice(this, S.name(c), S.MODES.map { it.second }, S.MODES.indexOfFirst { it.first == S.mode(this, c) }) { m ->
                S.setMode(this, c, S.MODES[m].first); sponsorCats() }
        } }, "Что пропускать")
    }

    private fun openLogin(url: String) =
        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", url))

    // ---------- экраны ----------

    // вкладки помнят, что было на экране: переход между ними не грузит всё заново
    private class Saved(val cells: List<Cell>, val more: (() -> List<Cell>)?, val pos: Int, val off: Int, val at: Long)
    private val saved = HashMap<Tab, Saved>()
    private val cacheable = setOf(Tab.HOME, Tab.TRENDING, Tab.SUBS, Tab.COMMUNITY)
    private var shownTab: Tab? = null

    private fun stash() {
        if (homeChip != null) return   // лента чипа — не «Главная»
        val t = shownTab ?: return
        shownTab = null
        if (t !in cacheable || cells.isEmpty() || loading.visibility == View.VISIBLE) return
        val lm = grid.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        val pos = lm?.findFirstVisibleItemPosition()?.coerceAtLeast(0) ?: 0
        val off = (lm?.findViewByPosition(pos)?.top ?: 0) - grid.paddingTop
        saved[t] = Saved(cells, more, pos, off, System.currentTimeMillis())
    }

    // ---------- Shorts в ленте, чипы «Главной» и «Подписок» (телефон/планшет) ----------

    /** Shorts из ленты — не крупными карточками, а полкой после 4-го ролика, как в YouTube */
    private fun withShorts(l: List<Cell>, extra: List<YouTube.Vid>): List<Cell> {
        if (tv || vk) return l
        val sh = l.filter { it is Cell.V && "/shorts/" in it.v.url }.map { (it as Cell.V).v }
        val rest = l.filterNot { it is Cell.V && "/shorts/" in it.v.url }
        val shelf = (sh + extra).distinctBy { YouTube.videoId(it.url) ?: it.url }
        if (shelf.size < 2) return rest
        val i = rest.withIndex().filter { it.value is Cell.V }.getOrNull(3)?.index?.plus(1) ?: rest.size
        return rest.take(i) + Cell.Sh(shelf.take(20)) + rest.drop(i)
    }

    private fun shortsShelf(items: List<YouTube.Vid>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(6f), 0, px(18f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(16f), px(12f)) }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_shorts); setColorFilter(0xFFFF0033.toInt()) }, LinearLayout.LayoutParams(px(26f), px(26f)).apply { marginEnd = px(8f) })
        head.addView(TextView(this).apply { text = "Shorts"; setTextColor(Color.WHITE); textSize = 19f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
        box.addView(head)
        val sw = resources.displayMetrics.widthPixels
        val w = if (phoneOneCol) (sw - px(40f)) / 2 else minOf(px(190f), sw / 4)
        val rv = RecyclerView(this).apply { layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@YouTubeActivity, RecyclerView.HORIZONTAL, false)
            clipToPadding = false; setPadding(px(12f), 0, px(12f), 0); isNestedScrollingEnabled = false }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val v = items[i]
                val f = h.itemView as FrameLayout; f.removeAllViews()
                f.layoutParams = RecyclerView.LayoutParams(w, w * 16 / 9).apply { setMargins(px(4f), 0, px(4f), 0) }
                f.clipToOutline = true; f.outlineProvider = rounded(10f); f.setBackgroundColor(0xFF272727.toInt())
                f.addView(ImageView(this@YouTubeActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP
                    ImageLoader.load(this, v.thumb ?: YouTube.videoId(v.url)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }) }, FrameLayout.LayoutParams(-1, -1))
                f.addView(View(this@YouTubeActivity).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0)) },
                    FrameLayout.LayoutParams(-1, px(90f), Gravity.BOTTOM))
                val c = LinearLayout(this@YouTubeActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10f), 0, px(10f), px(10f)) }
                c.addView(TextView(this@YouTubeActivity).apply { text = v.title; setTextColor(Color.WHITE); textSize = 14f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
                v.dateText.substringBefore(" · ").takeIf { it.isNotBlank() }?.let { m -> c.addView(TextView(this@YouTubeActivity).apply { text = m; setTextColor(0xFFDDDDDD.toInt()); textSize = 12.5f; maxLines = 1 }) }
                f.addView(c, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                f.setOnClickListener { ShortsActivity.open(this@YouTubeActivity, items.map { it.url }, items.map { it.title.ifBlank { "Shorts" } }, i) }
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, w * 16 / 9))
        return box
    }

    /** «Главная» → чип темы YouTube: своя лента, как в приложении */
    private var homeChip: String? = null

    /** 🏠 из браузера: на «Главную» YouTube, наверх. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (!intent.getBooleanExtra("goHome", false)) return
        channel = null; query = null; homeChip = null
        show(Tab.HOME)
    }
    private fun chipFeed(c: com.kino.app.player.YtChannel.Chip) {
        if (homeChip == null) stash()   // настоящая «Главная» — в кэш, вернёмся к ней чипом «Главная»
        shownTab = null
        homeChip = c.text; tab = Tab.HOME; channel = null; query = null
        paintChips(c.text)
        var nx: String? = null
        fun vids(p: com.kino.app.player.YtChannel.Page) = p.items.mapNotNull { (it as? com.kino.app.player.YtChannel.Item.Video)?.v }.map { Cell.V(it) as Cell }
        load(emptyText = "YouTube ничего не показал по теме «${c.text}»", more = {
            nx?.let { t -> val p = com.kino.app.player.YtChannel.homeMore(t); nx = p.next; withShorts(vids(p), emptyList()) } ?: emptyList()
        }) {
            val p = com.kino.app.player.YtChannel.homeMore(c.token); nx = p.next
            withShorts(vids(p), emptyList())
        }
    }

    /** чипы «Главной»: Главная, Подписки и темы из вашего YouTube (без входа — запасные темы через поиск) */
    private fun rebuildChips() {
        val box = chips ?: return
        if (tv || vk) return
        val topics = YtAccount.homeChips.filter { !it.text.equals("Все", true) && !it.text.equals("All", true) }
        if (topics.isEmpty() || box.tag == topics.joinToString { it.text }) return
        box.tag = topics.joinToString { it.text }
        val keep = (0 until minOf(2, box.childCount)).map { box.getChildAt(it) }
        box.removeAllViews(); keep.forEach { box.addView(it) }
        topics.forEach { c ->
            box.addView(TextView(this).apply {
                text = c.text; textSize = 15.5f; setPadding(px(14f), 0, px(14f), 0); isClickable = true; gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setOnClickListener { chipFeed(c) }
            }, LinearLayout.LayoutParams(-2, px(38f)).apply { marginEnd = px(2f) })
        }
        paintChips(homeChip ?: if (tab == Tab.SUBS) "Подписки" else "Главная")
    }

    // ---- «Подписки»: чипы-фильтры над лентой ----
    private var subsAll: List<YouTube.Vid> = emptyList()
    private val subsFilters = listOf("Все", "Сегодня", "Видео", "Shorts", "Трансляции", "Продолжить просмотр", "Непросмотренные")

    private fun isLive(v: YouTube.Vid) = v.duration <= 0 && Regex("(?i)смотрят|в эфире|зрител|трансляц|watching|live").containsMatchIn(v.dateText)
    private fun isToday(v: YouTube.Vid) = Regex("(?i)\\d+\\s*(сек|мин|час|second|minute|hour)|сегодня|today").containsMatchIn(v.dateText)
    private fun progressOf(v: YouTube.Vid) = v.progress.takeIf { it > 0 }
        ?: Repo.savedPosition(v.url, v.title, "")?.let { p -> if (p.duration > 0) (p.position * 100 / p.duration).toInt() else -1 } ?: -1

    private fun subsCells(sel: String): List<Cell> {
        val strip = YtStore.subs(this)
        val all = subsAll
        val shorts = (all.filter { "/shorts/" in it.url } + YtAccount.subsShorts).distinctBy { YouTube.videoId(it.url) ?: it.url }
        val vids = all.filter { "/shorts/" !in it.url }
        val list: List<Cell> = when (sel) {
            "Сегодня" -> withShorts(all.filter { isToday(it) }.map { Cell.V(it) }, emptyList())
            "Видео" -> vids.filter { !isLive(it) }.map { Cell.V(it) }
            "Shorts" -> {
                // в ленте подписок Shorts бывает мало — добираем с вкладок «Shorts» самих каналов, как YouTube
                val more = chanShorts ?: emptyList<YouTube.Vid>().also { loadChanShorts(strip) }
                val all2 = (shorts + more).distinctBy { YouTube.videoId(it.url) ?: it.url }
                if (all2.isEmpty()) (if (chanShorts == null) listOf(Cell.H("Загрузка Shorts…")) else emptyList()) else listOf(Cell.Sh(all2))
            }
            "Трансляции" -> vids.filter { isLive(it) }.map { Cell.V(it) }
            "Продолжить просмотр" -> vids.filter { progressOf(it) in 3..95 }.map { Cell.V(it) }
            "Непросмотренные" -> vids.filter { progressOf(it) <= 0 }.map { Cell.V(it) }
            else -> withShorts(vids.map { Cell.V(it) }, shorts)
        }
        val head = ArrayList<Cell>()
        if (strip.isNotEmpty()) head += Cell.S(strip)
        head += Cell.F(sel)
        return head + list.ifEmpty { listOf(Cell.H("Здесь пока ничего нет")) }
    }

    /** Shorts с каналов, на которые подписаны (null — ещё не загружали). */
    @Volatile private var chanShorts: List<YouTube.Vid>? = null
    private var chanShortsLoading = false

    private fun loadChanShorts(strip: List<YouTube.Chan>) {
        if (chanShortsLoading) return
        chanShortsLoading = true
        Thread {
            val per = strip.take(12).map { c -> runCatching { YtAccount.channelId(c.url)?.let { YtAccount.channelShorts(it).take(8) } }.getOrNull().orEmpty() }
            // по очереди с каждого канала — чтобы не шли подряд шорты одного
            val out = ArrayList<YouTube.Vid>()
            for (i in 0 until 8) per.forEach { l -> l.getOrNull(i)?.let { out += it } }
            android.util.Log.i("KinoYT", "subs shorts from channels: ${out.size} (${strip.size} ch)")
            ui.post { chanShorts = out; chanShortsLoading = false
                if (tab == Tab.SUBS && channel == null && query == null && cells.any { it is Cell.F && it.sel == "Shorts" }) { cells = subsCells("Shorts"); adapter.notifyDataSetChanged() } }
        }.start()
    }

    private fun subsChips(sel: String): View {
        val sc = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { setPadding(px(12f), px(2f), px(12f), px(10f)) }
        subsFilters.forEach { f ->
            val on = f == sel
            row.addView(TextView(this).apply {
                text = f; textSize = 14f; gravity = Gravity.CENTER; setPadding(px(12f), 0, px(12f), 0)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(if (on) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply { setColor(if (on) Color.WHITE else 0xFF272727.toInt()); cornerRadius = px(8f).toFloat() }
                isClickable = true
                setOnClickListener { if (tab == Tab.SUBS) { cells = subsCells(f); adapter.notifyDataSetChanged() } }
            }, LinearLayout.LayoutParams(-2, px(34f)).apply { marginEnd = px(8f) })
        }
        sc.addView(row)
        return sc
    }

    /** телефон/планшет: нажали на уже открытую вкладку — быстро листаем наверх, как в YouTube */
    private fun reselect(t: Tab): Boolean {
        if (tv || t != tab || channel != null || query != null || homeChip != null) return false
        ScrollTop.toTop(grid)
        return true
    }

    private fun show(t: Tab, fresh: Boolean = false) {
        stash()
        homeChip = null
        gearBtn?.visibility = View.GONE
        tab = t; channel = null; query = null
        chanBar.visibility = View.GONE; sectionTitle.visibility = View.VISIBLE
        sectionTitle.text = t.title
        for ((tt, v) in railTabs) styleRail(v, tt == t || (!tv && tt == Tab.HOME && t == Tab.SUBS))
        youItem?.let { styleRail(it, false) }
        chipsBox?.visibility = if (t == Tab.HOME || t == Tab.SUBS) View.VISIBLE else View.GONE
        if (!tv && (t == Tab.HOME || t == Tab.SUBS)) sectionTitle.visibility = View.GONE   // как в YouTube: без заголовка
        if (t == Tab.HOME) paintChips("Главная")
        if (t == Tab.SUBS) paintChips("Подписки")
        shownTab = t
        val sv = saved.remove(t)
        if (!fresh && sv != null && System.currentTimeMillis() - sv.at < 30 * 60_000L) {
            token++; moreBusy = false
            loading.visibility = View.GONE; empty.visibility = View.GONE
            if (::swipe.isInitialized) swipe.isRefreshing = false
            cells = sv.cells; adapter.notifyDataSetChanged(); more = sv.more
            (grid.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)?.scrollToPositionWithOffset(sv.pos, sv.off)
            return
        }
        if (vk) { vkShow(t); return }
        // телефон: шапку прячем у Shorts (они открываются во весь экран)
        when (t) {
            Tab.SUBS -> {
                val strip = YtStore.subs(this)
                fun top(l: List<Cell>): List<Cell> {
                    if (tv) return l
                    subsAll = l.filterIsInstance<Cell.V>().map { it.v }
                    return subsCells("Все")
                }
                if (signedIn) {
                    // новое в подписках — прямо с YouTube
                    val cached = YtStore.cachedFeed(this)
                    if (cached.isNotEmpty()) set(top(cached.map { Cell.V(it) }), "")
                    load(quiet = cached.isNotEmpty(), emptyText = "В подписках пока пусто") {
                        val l = runCatching { YtAccount.subsFeed() }.getOrDefault(emptyList())
                            .ifEmpty { YouTube.feed(YtStore.subs(this).map { it.url }) }
                        if (l.isNotEmpty()) YtStore.saveFeed(this, l)
                        top(l.map { Cell.V(it) })
                    }
                    return
                }
                val subs = YtStore.subs(this)
                if (subs.isEmpty()) {
                    set(listOf(Cell.H("Подписок пока нет")) + importCells(), "")
                    return
                }
                val cached = YtStore.cachedFeed(this)
                if (cached.isNotEmpty()) set(top(cached.map { Cell.V(it) }), "")
                if (cached.isEmpty() || YtStore.feedDirty || YtStore.feedAge(this) > 20 * 60_000L)
                    load(quiet = cached.isNotEmpty(), emptyText = "Каналов: ${subs.size}, но YouTube не отдал их ролики.\nПроверьте интернет и откройте вкладку ещё раз; список каналов — во вкладке «Каналы».") {
                        top(YouTube.feed(subs.map { it.url }).also { if (it.isNotEmpty()) YtStore.saveFeed(this, it) }.map { Cell.V(it) })
                    }
            }
            Tab.HOME -> {
                // лента без конца: долистали вниз — подгружаем следующую порцию
                val shown = java.util.Collections.synchronizedSet(HashSet<String>())
                val hidden = hiddenSet()
                fun uniq(l: List<YouTube.Vid>) = l.filter { Repo.bare(it.url) !in hidden && it.channelUrl !in hidden && shown.add(Repo.bare(it.url)) }.map { Cell.V(it) }
                var cont: String? = null
                var seedIdx = 0
                var pages = 0
                val next: () -> List<Cell> = {
                    var out: List<Cell> = emptyList()
                    // вошли в аккаунт — следующая страница ваших рекомендаций
                    if (cont != null) runCatching { YtAccount.homePage(cont) }.getOrNull()?.let { p -> cont = p.next; out = uniq(p.items) }
                    // иначе — похожие на уже показанные ролики, по 3 за раз
                    var tries = 0
                    while (out.size < 8 && tries++ < 3) {
                        val seeds = cells.filterIsInstance<Cell.V>().map { it.v.url }
                        if (seedIdx >= seeds.size) break
                        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
                        val got = try {
                            seeds.drop(seedIdx).take(3).map { u -> pool.submit<List<YouTube.Vid>> { YouTube.related(u) } }
                                .flatMap { f -> runCatching { f.get(20, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
                        } finally { pool.shutdownNow() }
                        seedIdx += 3
                        out = out + uniq(got.shuffled())
                    }
                    // раз в несколько роликов — снова полка «Сообщество», с другими записями
                    if (!tv && out.size >= 6 && ++pages % 2 == 0) nextShelfPosts().takeIf { it.isNotEmpty() }?.let { ps -> out = out.take(5) + Cell.Q(ps) + out.drop(5) }
                    withShorts(out, if (cont != null) YtAccount.homeShorts else emptyList())
                }
                load(emptyText = "Пока нечего показать — подпишитесь на каналы или посмотрите пару роликов", more = next) {
                    // вошли в аккаунт — ваши настоящие рекомендации YouTube
                    val acc = if (YtAccount.signedIn()) runCatching { YtAccount.homePage(null) }.getOrNull() else null
                    cont = acc?.next
                    var base = acc?.items.orEmpty()
                    // YouTube часто отдаёт ту же первую страницу — добираем новое со следующих
                    if (base.isNotEmpty()) {
                        val seen = homeSeen().toHashSet()
                        var tries = 0
                        while (base.count { Repo.bare(it.url) !in seen } < 16 && cont != null && tries++ < 2) {
                            val p = runCatching { YtAccount.homePage(cont) }.getOrNull() ?: break
                            cont = p.next; base = base + p.items
                        }
                    }
                    val l = freshFirst(base.ifEmpty { forYou() })
                    markHomeSeen(l)
                    if (!tv) addCommunityShelf(l, token)
                    withShorts(uniq(l), YtAccount.homeShorts)
                }
            }
            Tab.SHORTS -> {
                var cont: String? = null
                val shown = java.util.Collections.synchronizedSet(HashSet<String>())
                val more: () -> List<Cell> = {
                    val p = cont?.let { c -> runCatching { YtAccount.shortsPage(c) }.getOrNull() }
                    cont = p?.next
                    p?.items.orEmpty().filter { shown.add(it.url) }.map { Cell.V(it) }
                }
                load(emptyText = "Не удалось загрузить Shorts", more = more) {
                    val p = runCatching { YtAccount.shortsPage(null) }.getOrNull()
                    cont = p?.next
                    val l = p?.items.orEmpty().filter { shown.add(it.url) }
                    // как в YouTube: «Shorts» сразу открывает вертикальную ленту во весь экран
                    if (l.isNotEmpty()) ui.post {
                        if (tab == Tab.SHORTS && channel == null && query == null && !isFinishing)
                            PlayerActivity.open(this, l.take(60).map { it.url }, l.take(60).map { it.title.ifBlank { "Shorts" } }, 0, shorts = true)
                    }
                    l.map { Cell.V(it) }
                }
            }
            Tab.COMMUNITY -> load(emptyText = "Записей сообщества пока нет") { communityCells() }
            Tab.TRENDING -> load(emptyText = "Не удалось загрузить «В тренде»") { YouTube.trending().map { Cell.V(it) } }
            Tab.LATER -> {
                set(YtStore.later(this).map { Cell.V(it) }, "Здесь будут ролики, отложенные на потом.\nДолгое нажатие на ролик → «Смотреть позже».")
                YtStore.fillTitles(this) { ui.post { if (tab == Tab.LATER && channel == null && query == null) set(YtStore.later(this).map { Cell.V(it) }, "") } }
            }
            // вошли в аккаунт — настоящая история YouTube (та же, что в приложении YouTube и на сайте), постранично
            Tab.HISTORY -> if (YtAccount.signedIn()) {
                var hcont: String? = null
                val page: () -> List<Cell> = { YtAccount.historyPage(hcont).let { p -> hcont = p.next; p.items.map { Cell.V(it) } } }
                load(emptyText = "История YouTube пуста (или приостановлена в аккаунте)", more = { if (hcont == null) emptyList() else page() }) {
                    hcont = null; page()
                }
            } else set(Repo.recent.filter { YouTube.isYoutube(it.uri) }.map { r ->
                Cell.V(YouTube.Vid(r.uri, r.name, "", "", thumbOf(r.uri), -1, -1, r.time, ""))
            }, "Войдите в аккаунт YouTube (⚙ → Аккаунт) — здесь будет ваша история YouTube. Пока — то, что смотрели в Kino.")
            Tab.PLAYLISTS -> load(emptyText = "Плейлистов пока нет — в меню ролика ⋮ «Сохранить в плейлист» → «Новый плейлист»") {
                // свои плейлисты Kino + плейлисты аккаунта, как в «Вы → Плейлисты» в YouTube
                // «Смотреть позже» — первым; все плейлисты — карточками 16:9, как в YouTube
                val later = YtStore.later(this)
                val mine = listOf<Cell>(Cell.C(YouTube.Chan("tab:LATER", "Смотреть позже", later.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }, later.size.toLong()))) +
                    YtStore.lists(this).map { p -> Cell.C(YouTube.Chan("plist:" + p.id, p.name, p.vids.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }, p.vids.size.toLong())) }
                val acc = if (!YtAccount.signedIn()) emptyList() else runCatching { YtAccount.playlists() }.getOrDefault(emptyList()).map { Cell.C(it) }
                (if (mine.isNotEmpty()) listOf<Cell>(Cell.H("Мои плейлисты")) + mine else emptyList()) +
                    (if (acc.isNotEmpty()) listOf<Cell>(Cell.H("Плейлисты аккаунта")) + acc else emptyList())
            }
            Tab.CHANNELS -> {
                val subs = YtStore.subs(this).sortedBy { it.name.lowercase() }
                set((if (subs.isNotEmpty()) listOf(Cell.H("Ваши каналы · ${subs.size}")) else emptyList()) + subs.map { Cell.C(it) } + Cell.H("Добавить") + importCells(), "")
            }
        }
    }

    /**
     * Без аккаунта: «для вас» из того, что вы смотрели (похожие на последние ролики) и нового в подписках,
     * вперемешку, без повторов и без уже досмотренного.
     */
    // что уже показывали на «Главной»: при обновлении это уходит вниз, сверху — новое
    private fun homePrefs() = getSharedPreferences("yt_home", MODE_PRIVATE)
    private fun homeSeen(): MutableList<String> =
        homePrefs().getString("seen", "").orEmpty().split('\n').filter { it.isNotBlank() }.toMutableList()
    private fun freshFirst(l: List<YouTube.Vid>): List<YouTube.Vid> {
        val seen = homeSeen().toHashSet()
        val (old, new) = l.partition { Repo.bare(it.url) in seen }
        return new + old.shuffled()
    }
    private fun markHomeSeen(l: List<YouTube.Vid>) {
        val s = homeSeen()
        l.take(24).forEach { val k = Repo.bare(it.url); s.remove(k); s.add(k) }
        homePrefs().edit().putString("seen", s.takeLast(500).joinToString("\n")).apply()
    }

    // «Не интересует» / «Не рекомендовать канал» — больше не показываем на «Главной»
    private fun hiddenSet(): Set<String> = homePrefs().getStringSet("hidden", emptySet()).orEmpty().toHashSet()
    private fun hide(key: String, msg: String, v: YouTube.Vid) {
        homePrefs().edit().putStringSet("hidden", hiddenSet() + key).apply()
        val i = cells.indexOfFirst { it is Cell.V && (Repo.bare(it.v.url) == key || it.v.channelUrl == key) }
        cells = cells.filterNot { it is Cell.V && (Repo.bare(it.v.url) == key || it.v.channelUrl == key) }
        if (i >= 0) adapter.notifyDataSetChanged()
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun forYou(): List<YouTube.Vid> {
        // каждый раз — от других просмотренных роликов и в другом порядке
        val watched = Repo.recent.filter { YouTube.isYoutube(it.uri) }.take(12).shuffled().take(4)
        val seen = Repo.recent.map { Repo.bare(it.uri) }.toHashSet()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val rel = try {
            watched.map { r -> pool.submit<List<YouTube.Vid>> { YouTube.related(r.uri).shuffled().take(12) } }
                .map { f -> runCatching { f.get(20, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
        } finally { pool.shutdownNow() }
        val subs = YtStore.cachedFeed(this).take(40).shuffled().take(20)
        val out = LinkedHashMap<String, YouTube.Vid>()
        val lists = rel + listOf(subs)
        var i = 0
        while (lists.any { i < it.size }) {
            for (l in lists) l.getOrNull(i)?.let { v -> val k = Repo.bare(v.url); if (k !in seen && k !in out) out[k] = v }
            i++
        }
        return out.values.toList().ifEmpty { runCatching { YouTube.trending() }.getOrDefault(emptyList()) }
    }

    /** Подписка в Kino; вошли в аккаунт — та же подписка и на YouTube. */
    private fun toggleSub(ch: YouTube.Chan, after: () -> Unit = {}) {
        val was = YtStore.subscribed(this, ch.url)
        if (was) YtStore.unsubscribe(this, ch.url) else YtStore.subscribe(this, ch)
        after()
        if (!signedIn) {
            Toast.makeText(this, if (was) "Отписались (в Kino)" else "Подписались в Kino. Войдите в YouTube — и подписка будет и там", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            val r = runCatching {
                val id = YtAccount.channelId(ch.url) ?: error("не нашёл ID канала")
                if (was) YtAccount.unsubscribe(id) else YtAccount.subscribe(id)
            }
            ui.post {
                Toast.makeText(this, when {
                    r.isSuccess && was -> "Отписались — и на YouTube тоже"
                    r.isSuccess -> "Подписка оформлена и на YouTube"
                    else -> "В Kino — да, YouTube не принял: ${r.exceptionOrNull()?.message}"
                }, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun importCells() = listOf(
        Cell.A("takeout", "Перенести подписки из Google", "Takeout → YouTube → subscriptions.csv"),
        Cell.A("addlink", "Добавить канал по ссылке", "youtube.com/@имя или /channel/…"),
        Cell.A("search", "Найти канал", "через поиск")
    )

    /** Подсказки при наборе (как в YouTube). На ТВ — тоже: список выбирается пультом. */
    private var suggestPop: android.widget.ListPopupWindow? = null
    private val suggestRun = Runnable { fetchSuggest() }
    private fun setupSuggest() {
        // пульт: ↓ из поля поиска — фокус переходит в список подсказок (сам список ловит пульт), OK выбирает,
        // ↑ с первой подсказки — обратно в поле, «Назад» закрывает. Раньше фокус «проваливался» под список,
        // и OK нажимал то, что под ним (например, популярный запрос) — искалось не то.
        search.setOnKeyListener { _, k, e ->
            val pop = suggestPop?.takeIf { it.isShowing } ?: return@setOnKeyListener false
            when (k) {
                KeyEvent.KEYCODE_BACK -> { if (e.action == KeyEvent.ACTION_UP) pop.dismiss(); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (e.action == KeyEvent.ACTION_DOWN) suggestFocus(pop, true); true }
                else -> false
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                ui.removeCallbacks(suggestRun)
                if (search.hasFocus() && (s?.length ?: 0) >= 2) ui.postDelayed(suggestRun, 350) else suggestPop?.dismiss()
            }
        })
    }

    /** true — фокус в список подсказок (модально), false — обратно в поле поиска, список остаётся видимым. */
    private fun suggestFocus(pop: android.widget.ListPopupWindow, inList: Boolean) {
        pop.dismiss()
        pop.isModal = inList
        pop.inputMethodMode = if (inList) android.widget.ListPopupWindow.INPUT_METHOD_NOT_NEEDED else android.widget.ListPopupWindow.INPUT_METHOD_NEEDED
        runCatching { pop.show() }
        if (inList) pop.listView?.let { lv ->
            lv.isFocusable = true; lv.requestFocus(); lv.setSelection(0)
            lv.setOnKeyListener { _, k, e ->
                if (k == KeyEvent.KEYCODE_DPAD_UP && e.action == KeyEvent.ACTION_DOWN && lv.selectedItemPosition <= 0) {
                    suggestFocus(pop, false); search.requestFocus(); true
                } else false
            }
        } else search.requestFocus()
    }

    private fun fetchSuggest() {
        val q = search.text.toString().trim()
        // только что искали это (выбрали подсказку / нажали «Поиск») — список заново не показываем
        if (q.length < 2 || YouTube.isYoutube(q) || q == query) return
        Thread {
            val l = YouTube.suggest(q)
            ui.post {
                if (isFinishing || l.isEmpty() || search.text.toString().trim() != q || q == query || !search.hasFocus()) return@post
                val pop = suggestPop ?: android.widget.ListPopupWindow(this).also { p ->
                    suggestPop = p
                    p.setOnDismissListener { if (p.isModal) { p.isModal = false; search.requestFocus() } }
                }
                pop.anchorView = search
                pop.setAdapter(android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, l))
                pop.setOnItemClickListener { _, _, pos, _ ->
                    val t = l[pos]
                    query = t   // до setText: чтобы подсказки не всплыли снова поверх результатов
                    pop.dismiss(); search.setText(t); search.setSelection(t.length); doSearch()
                }
                if (!pop.isShowing) { pop.isModal = false; pop.inputMethodMode = android.widget.ListPopupWindow.INPUT_METHOD_NEEDED }
                runCatching { pop.show() }
            }
        }.start()
    }

    private fun voiceSearch() = Voice.listen(this, "Что найти на YouTube?") { q -> search.setText(q); doSearch() }

    private fun doSearch() {
        suggestPop?.dismiss()
        chips?.let { c -> val q = search.text.toString().trim()
            val isChip = (0 until c.childCount).any { (c.getChildAt(it) as TextView).text == q }
            chipsBox?.visibility = if (isChip) View.VISIBLE else View.GONE }
        val q = search.text.toString().trim()
        if (q.isEmpty()) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        stash()
        query = q; channel = null
        for ((_, v) in railTabs) styleRail(v, false)
        sectionTitle.text = "Поиск: $q"
        if (vk) {
            if (VkVideo.isVk(q)) { PlayerActivity.open(this, listOf(q), listOf(brand), 0); return }
            if (!Vk.signedIn()) { vkLogin(); return }
            load { Vk.search(q).map { Cell.V(it) } }
            return
        }
        // ссылка на ролик или канал — сразу открываем
        if (YouTube.isYoutube(q)) {
            if (Regex("/(@|channel/|c/|user/)").containsMatchIn(q)) openChannel(YouTube.Chan(q, "", null))
            else PlayerActivity.open(this, listOf(q), listOf("YouTube"), 0)
            return
        }
        load {
            val (feed, c) = YouTube.search(q)
            (if (c.isNotEmpty()) listOf(Cell.H("Каналы")) + c.take(4).map { Cell.C(it) } + Cell.H("Ролики и плейлисты") else emptyList()) +
                feed.map { if (it is YouTube.Vid) Cell.V(it) else Cell.C(it as YouTube.Chan) }
        }
    }

    private fun openChannel(c: YouTube.Chan) {
        // телефон/планшет: канал — отдельный экран, как в приложении YouTube (ТВ — пока здесь)
        // плейлист YouTube (не микс) — своя страница, как в YouTube
        if (!tv && !vk && c.url.contains("list=") && !c.url.contains("list=RD") && c.url.contains("youtube.com", true)) {
            YtPlaylistActivity.open(this, c.url)
            if (cells.isEmpty() && intent.getStringExtra("channel") == c.url) finish()
            return
        }
        if (!tv && !vk && !isPl(c) && c.url.contains("youtube.com", true)) {
            YtChannelActivity.open(this, c.url)
            if (cells.isEmpty() && intent.getStringExtra("channel") == c.url) finish()   // открыли только ради канала
            return
        }
        stash()
        channel = c
        sectionTitle.visibility = View.GONE
        for ((_, v) in railTabs) styleRail(v, false)
        renderChanBar(c)
        if (vk) { load { (if (c.url.startsWith("vkalbum:")) Vk.album(c.url) else Vk.channel(c.url)).map { Cell.V(it) } }; return }
        load {
            // плейлист: от имени аккаунта (видны и закрытые, и «Понравившиеся»), иначе — открытый
            val list = Regex("[?&]list=([\\w-]+)").find(c.url)?.groupValues?.get(1)
            if (list != null) {
                val vids = (if (YtAccount.signedIn()) runCatching { YtAccount.playlist(list) }.getOrNull() else null)
                    ?.takeIf { it.isNotEmpty() } ?: YouTube.playlist(c.url).second
                return@load vids.map { Cell.V(it) }
            }
            val (ch, vids) = YouTube.channel(c.url)
            ui.post { if (channel?.url == c.url) { channel = ch; renderChanBar(ch) } }
            vids.map { Cell.V(it) }
        }
    }

    private fun renderChanBar(c: YouTube.Chan) {
        chanBar.removeAllViews(); chanBar.visibility = View.VISIBLE
        val av = ImageView(this).apply { clipToOutline = true; outlineProvider = round(); setBackgroundColor(0x22FFFFFF) }
        ImageLoader.load(av, c.avatar)
        chanBar.addView(av, LinearLayout.LayoutParams(px(48f), px(48f)))
        chanBar.addView(TextView(this).apply {
            text = c.name.ifBlank { if (c.url.contains("list=")) "Плейлист" else "Канал" } + if (c.subs > 0) "\n" + count(c.subs) + " подписчиков" else ""
            setTextColor(Color.WHITE); textSize = if (tv) 18f else 16f; setPadding(px(12f), 0, px(12f), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (c.url.contains("list=") || vk) return  // плейлист — подписываться не на что; ВК — подписки ведёт сам ВК
        val subbed = YtStore.subscribed(this, c.url)
        chanBar.addView(chip(if (subbed) "✓ Вы подписаны" else "Подписаться") {
            toggleSub(channel ?: c) { renderChanBar(channel ?: c) }
        }.also { styleChip(it, !subbed) })
    }

    /** Обновить то, что на экране: ленту, канал, поиск — заново с YouTube, без кэша. */
    private fun refresh() {
        YtStore.feedDirty = true
        YouTube.forgetCaches()
        when {
            channel != null -> openChannel(channel!!)
            query != null -> doSearch()
            else -> show(tab, fresh = true)
        }
        Toast.makeText(this, "Обновляю…", Toast.LENGTH_SHORT).show()
    }

    private fun checkMore() {
        val lm = grid.layoutManager as? GridLayoutManager ?: return
        if (more != null && cells.isNotEmpty() && lm.findLastVisibleItemPosition() >= cells.size - 8) loadMore()
    }

    /** На ТВ Shorts не показываем нигде (вертикальное видео на проекторе — узкая полоска). */
    private fun noShorts(l: List<Cell>) = if (tv) l.filterNot { it is Cell.V && it.v.url.contains("/shorts/") } else l

    // ---------- ТВ: роликов в ряд и левая панель, которая уезжает ----------
    private var railBox: View? = null
    private fun tvCols() = getSharedPreferences("settings", MODE_PRIVATE).getInt("yt_tv_cols", 3).coerceIn(3, 6)
    private fun setCols(n: Int) {
        getSharedPreferences("settings", MODE_PRIVATE).edit().putInt("yt_tv_cols", n).apply()
        (grid.layoutManager as? GridLayoutManager)?.let { it.spanCount = n * 6; it.spanSizeLookup.invalidateSpanIndexCache() }
        adapter.notifyDataSetChanged()
    }
    private fun railShown() = railBox?.visibility == View.VISIBLE
    private fun setRail(show: Boolean) {
        val r = railBox ?: return
        if (show == railShown()) return
        if (show) { r.visibility = View.VISIBLE; r.translationX = -r.width.toFloat(); r.animate().translationX(0f).setDuration(160).start() }
        else r.animate().translationX(-r.width.toFloat()).setDuration(160).withEndAction { r.visibility = View.GONE; r.translationX = 0f }.start()
    }
    private fun inGrid(v: View?): Boolean { var p = v?.parent; while (p != null) { if (p === grid) return true; p = p.parent }; return false }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // ТВ: стрелка влево с крайнего левого ролика — панель выезжает и получает фокус
        if (tv && e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !railShown()) {
            val f = currentFocus
            val holder = f?.let { runCatching { grid.findContainingViewHolder(it) }.getOrNull() }
            val lm = grid.layoutManager as? GridLayoutManager
            if (holder != null && lm != null && lm.spanSizeLookup.getSpanIndex(holder.bindingAdapterPosition.coerceAtLeast(0), lm.spanCount) == 0) {
                setRail(true)
                railBox?.post { (railTabs.firstOrNull { it.first == tab }?.second ?: tabs.getChildAt(1))?.requestFocus() }
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun set(list: List<Cell>, emptyText: String) {
        if (!tv && !vk && tab == Tab.HOME && homeChip == null) rebuildChips()   // темы из вашего YouTube
        more = null
        token++
        loading.visibility = View.GONE
        if (::swipe.isInitialized) swipe.isRefreshing = false
        cells = noShorts(list); adapter.notifyDataSetChanged()
        // для ночной проверки: только раздел и число карточек — без названий
        android.util.Log.i("KinoYT", "feed tab=$tab chip=${homeChip != null} ch=${channel != null} q=${query != null} n=${list.size} signed=$signedIn")
        empty.text = emptyText; empty.visibility = if (cells.isEmpty() && emptyText.isNotEmpty()) View.VISIBLE else View.GONE
        // на ТВ — фокус на первый ролик, но только если вы не листаете список и не в меню слева
        // (иначе тихое обновление ленты выдёргивало бы фокус наверх)
        if (tv) grid.post {
            val f = currentFocus
            val inGrid = f != null && generateSequence(f) { it.parent as? View }.any { it === grid }
            val inRail = f != null && generateSequence(f) { it.parent as? View }.any { it === tabs }
            if (!inGrid && !inRail && f !== search) grid.getChildAt(0)?.requestFocus()
        }
    }

    // ---------- подгрузка при прокрутке ----------
    private var more: (() -> List<Cell>)? = null
    private var moreBusy = false

    private fun loadMore() {
        val m = more ?: return
        if (moreBusy) return
        moreBusy = true
        val my = token
        Thread {
            val r = runCatching(m).getOrDefault(emptyList())
            ui.post {
                moreBusy = false
                if (my != token || isFinishing || more !== m) return@post
                if (r.isEmpty()) { more = null; return@post }
                val add = noShorts(r)
                val start = cells.size
                cells = cells + add
                adapter.notifyItemRangeInserted(start, add.size)
            }
        }.start()
    }

    private fun load(quiet: Boolean = false, emptyText: String = "Ничего не нашлось", more: (() -> List<Cell>)? = null, f: () -> List<Cell>) {
        this.more = null
        val my = ++token
        if (!quiet) { cells = emptyList(); adapter.notifyDataSetChanged(); loading.visibility = View.VISIBLE }
        empty.visibility = View.GONE
        Thread {
            val r = runCatching(f)
            ui.post {
                if (my != token || isFinishing) return@post
                loading.visibility = View.GONE
                swipe.isRefreshing = false
                r.onSuccess { l -> set(l, emptyText); this.more = more; if (more != null) grid.post { checkMore() } }
                r.onFailure { e ->
                    if (!quiet) set(emptyList(), "$brand не ответил: ${e.message ?: e.javaClass.simpleName}\nПроверьте интернет. Если не проходит — обновите Kino: $brand мог поменять сайт.")
                }
            }
        }.start()
    }

    // ---------- действия ----------

    private fun play(at: Int) {
        val vids = cells.filterIsInstance<Cell.V>().map { it.v }
        val v = (cells[at] as Cell.V).v
        val i = vids.indexOf(v).coerceAtLeast(0)
        // открыт плейлист (сезоны, микс…) — играем весь плейлист с этого ролика, на экране просмотра будет карточка «Плейлист»
        val pl = channel?.takeIf { isPl(it) }
        if (pl != null && "/shorts/" !in v.url) {
            val all = vids.take(300)
            YtWatchActivity.setList(all, null)
            PlayerActivity.open(this, all.map { it.url }, all.map { it.title }, i.coerceAtMost(all.lastIndex), listTitle = pl.name.ifBlank { "Плейлист" }); return
        }
        // очередь — со следующими роликами списка
        val q = vids.drop(i).take(50)
        if ("/shorts/" in v.url) PlayerActivity.open(this, q.map { it.url }, q.map { it.title.ifBlank { "Shorts" } }, 0, shorts = true)
        else PlayerActivity.open(this, q.map { it.url }, q.map { it.title }, 0)
    }

    private fun videoMenu(v: YouTube.Vid) {
        val later = YtStore.isLater(this, v.url)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += "Добавить в очередь" to { YtQueue.add(this, v) }
        items += (if (later) "Убрать из «Смотреть позже»" else "Смотреть позже") to {
            val on = YtStore.toggleLater(this, v)
            Toast.makeText(this, if (on) "Добавлено в «Смотреть позже»" else "Убрано", Toast.LENGTH_SHORT).show()
            if (tab == Tab.LATER && channel == null && query == null) show(Tab.LATER)
        }
        items += (if (com.kino.app.data.Repo.isFav(v.url, "")) "Убрать из избранного Kino" else "В избранное Kino") to {
            Favs.say(this, com.kino.app.data.Repo.toggleFav(v.url, v.title, "")) }
        items += "Сохранить в плейлист" to { YtSave.show(this, v) }
        if (v.channelUrl.isNotBlank()) {
            items += "Канал: ${v.channel}" to { openChannel(YouTube.Chan(v.channelUrl, v.channel, null)) }
            val s = YtStore.subscribed(this, v.channelUrl)
            if (!vk) items += (if (s) "Отписаться от канала" else "Подписаться на канал") to {
                toggleSub(YouTube.Chan(v.channelUrl, v.channel, v.avatar))
            }
        }
        if (!vk && tab == Tab.HOME && channel == null && query == null) {
            items += "Не интересует" to { hide(Repo.bare(v.url), "Ролик скрыт", v) }
            if (v.channelUrl.isNotBlank()) items += "Не рекомендовать канал" to { hide(v.channelUrl, "Канал больше не будет в рекомендациях", v) }
        }
        items += "Поделиться ссылкой" to {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v.url), null))
        }
        // меню как в YouTube: панель снизу со значками
        fun icon(l: String) = when {
            "позже" in l -> R.drawable.ic_bookmark
            "плейлист" in l -> R.drawable.ic_list
            l.startsWith("Канал") -> R.drawable.ic_people
            "Отписаться" in l -> R.drawable.ic_block
            "Подписаться" in l -> R.drawable.ic_add
            "Поделиться" in l -> R.drawable.ic_share
            l == "Скачать" -> R.drawable.ic_download
            "Не интересует" in l -> R.drawable.ic_block
            "Не рекомендовать" in l -> R.drawable.ic_close_x
            else -> R.drawable.ic_more_vert
        }
        YtSheet.menu(this, items.map { YtSheet.Item(icon(it.first), it.first, action = it.second) })
    }

    /** «Вы» (телефон): библиотека и всё, что не влезло вниз. */
    private fun showYou() {
        // телефон/планшет: «Вы» — отдельный экран, как в приложении YouTube
        if (!tv && !vk) { YtYouActivity.open(this); return }
        stash()   // запомнить вкладку и сбросить shownTab — иначе «Вы» сохранится как «Главная» и та перестанет открываться
        channel = null; query = null
        chanBar.visibility = View.GONE; sectionTitle.visibility = View.VISIBLE
        sectionTitle.text = "Вы"
        for ((_, v) in railTabs) styleRail(v, false)
        youItem?.let { styleRail(it, true) }
        gearBtn?.visibility = View.VISIBLE
        chipsBox?.visibility = View.GONE   // у «Вы» нет вкладок «Главная · Подписки…»
        if (!tv) sectionTitle.visibility = View.GONE
        if (vk) { vkYou(); return }
        // как «Вы» в YouTube: История и Плейлисты — лентами вбок, ниже — список
        val hist = Repo.recent.filter { YouTube.isYoutube(it.uri) }.take(20).map { r ->
            RItem(r.name, "", thumbOf(r.uri)) { PlayerActivity.open(this, listOf(r.uri), listOf(r.name), 0) } }
        val later = YtStore.later(this)
        val lists = listOf(RItem("Смотреть позже", "${later.size} видео · Kino", later.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }) { show(Tab.LATER) }) +
            YtStore.lists(this).map { p -> RItem(p.name, "${p.vids.size} видео", p.vids.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }) { action("plist:" + p.id) } }
        set((if (hist.isNotEmpty()) listOf<Cell>(Cell.R("История", "tab:HISTORY", hist)) else emptyList()) +
            listOf<Cell>(Cell.R("Библиотека", "tab:PLAYLISTS", emptyList())) + lists.map { Cell.L(it) } + listOf(
            Cell.A("tab:PLAYLISTS", "Плейлисты аккаунта", "Ваши плейлисты на YouTube"),
            Cell.A("tab:CHANNELS", "Каналы", "Подписки списком"),
            Cell.A("tab:COMMUNITY", "Сообщество", "Записи каналов"),
            Cell.A("tab:TRENDING", "Навигатор", "Популярное сейчас")), "")
    }

    // ---------------- ВК Видео ----------------

    private fun vkLogin() = startActivity(Intent(this, VkLoginActivity::class.java))

    private fun vkLoginCells() = listOf<Cell>(Cell.A("vklogin", "Войти через ВК",
        "Подписки, поиск, каналы и ваши видео — после входа в аккаунт ВК (официальная страница ВК)"))

    private fun vkShow(t: Tab) {
        if (!Vk.signedIn() && t != Tab.HISTORY) { vkWasIn = false; set(vkLoginCells(), ""); return }
        vkWasIn = Vk.signedIn()
        when (t) {
            Tab.HISTORY -> set(Repo.recent.filter { VkVideo.isVk(it.uri) }.map { r ->
                Cell.V(YouTube.Vid(r.uri, r.name, "", "", null, -1, -1, r.time, "")) }, "История пуста")
            Tab.CHANNELS -> load(emptyText = "Вы ни на кого не подписаны") { Vk.channels().map { Cell.C(it) } }
            Tab.PLAYLISTS -> load(emptyText = "Видео пока нет") { Vk.albums().map { Cell.C(it) } }
            else -> load(emptyText = "В подписках пока нет видео") { Vk.feed().map { Cell.V(it) } }
        }
    }

    /** «Вы» в ВК Видео: история лентой, ниже — разделы и аккаунт. */
    private fun vkYou() {
        val hist = Repo.recent.filter { VkVideo.isVk(it.uri) }.take(20).map { r ->
            RItem(r.name, "", null) { PlayerActivity.open(this, listOf(r.uri), listOf(r.name), 0) } }
        set((if (hist.isNotEmpty()) listOf<Cell>(Cell.R("История", "tab:HISTORY", hist)) else emptyList()) + listOf(
            Cell.A("tab:PLAYLISTS", "Мои видео и плейлисты", "Ваши видео и альбомы ВК"),
            Cell.A("tab:CHANNELS", "Каналы", "Сообщества, на которые вы подписаны")) +
            (if (Vk.signedIn()) emptyList() else vkLoginCells()), "")
    }

    private fun vkSettings() {
        val items = ArrayList<YtSheet.Item>()
        items += YtSheet.Item(R.drawable.ic_key, "Аккаунт ВК", if (Vk.signedIn()) Vk.userName().ifBlank { "Вход выполнен" } else "Войти") {
            if (!Vk.signedIn()) vkLogin()
            else MaterialAlertDialogBuilder(this).setTitle("Выйти из ВК?").setNegativeButton("Отмена", null)
                .setPositiveButton("Выйти") { _, _ -> Vk.signOut(); vkWasIn = false; show(Tab.HOME, fresh = true) }.show()
        }
        if (tv) items += YtSheet.Item(R.drawable.ic_layers, "Роликов в ряд", "${tvCols()}") {
            YtSheet.choice(this, "Роликов в ряд", (3..6).map { "$it" }, tvCols() - 3) { w -> setCols(w + 3) } }
        items += YtSheet.Item(R.drawable.ic_link, "Открыть сайт ВК Видео") {
            startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", "https://vkvideo.ru/")) }
        YtSheet.menu(this, items, "Настройки ВК Видео")
    }

    private fun commentsSheet(url: String) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val wait = TextView(this).apply { text = "Загружаю…"; setTextColor(0xFFAAAAAA.toInt()); textSize = 15f; setPadding(px(16f), px(16f), 0, 0) }
        body.addView(wait)
        val d = YtSheet.show(this, "Комментарии", body)
        Thread {
            val r = runCatching { YouTube.comments(url) }
            ui.post {
                if (!d.isShowing) return@post
                val l = r.getOrNull()
                if (l.isNullOrEmpty()) { wait.text = if (r.isFailure) "Не удалось загрузить комментарии" else "Комментариев нет"; return@post }
                body.removeAllViews()
                l.forEach { c -> body.addView(YtSheet.comment(this, c.author, c.date, c.text, c.likes, c.avatar)) }
            }
        }.start()
    }

    /** Shorts в нижней панели — сразу вертикальная лента во весь экран, как в YouTube (экран под ней не меняется). */
    private fun openShortsFeed() {
        Toast.makeText(this, "Открываю Shorts…", Toast.LENGTH_SHORT).show()
        Thread {
            // каждый раз свежие: случайные темы, без уже просмотренных
            val l = runCatching { ShortsActivity.freshFeed(ShortsActivity.seen(this)) }.getOrDefault(emptyList()).take(60)
            ui.post {
                if (isFinishing) return@post
                if (l.isEmpty()) { show(Tab.SHORTS); return@post }   // не открылось — список, как раньше
                ShortsActivity.open(this, l.map { it.url }, l.map { it.title.ifBlank { "Shorts" } }, 0)
            }
        }.start()
    }

    /** «Трансляция»: продолжить то, что играет, на проекторе/ТВ с Kino. */
    private fun cast() {
        if (!MiniPlayer.active) {
            MaterialAlertDialogBuilder(this).setTitle("Продолжить на проекторе")
                .setMessage("Включите видео — потом нажмите этот значок (или «Продолжить на…» в плеере), и оно продолжится на проекторе или ТВ с Kino в той же Wi‑Fi сети.")
                .setPositiveButton("Понятно", null).show()
            return
        }
        if (MiniPlayer.ytWatch(this)) { MiniPlayer.castFrom(this); return }
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true)
            .putExtra(PlayerActivity.EXTRA_HANDOFF, true))
    }

    /** Полоса каналов над «Подписками»: кружки с именами и «Все» справа. */
    private fun chanStrip(chans: List<YouTube.Chan>): View {
        val sc = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(8f), px(8f), px(12f)) }
        for (ch in chans.take(30)) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true
                setPadding(px(6f), 0, px(6f), 0); setOnClickListener { openChannel(ch) } }
            val av = ImageView(this).apply { clipToOutline = true; outlineProvider = round(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF) }
            ImageLoader.load(av, ch.avatar)
            col.addView(av, LinearLayout.LayoutParams(px(56f), px(56f)))
            col.addView(TextView(this).apply { text = ch.name; setTextColor(0xFFAAAAAA.toInt()); textSize = 11.5f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; setPadding(0, px(4f), 0, 0) }, LinearLayout.LayoutParams(px(64f), -2))
            row.addView(col)
        }
        row.addView(TextView(this).apply { text = "Все"; setTextColor(0xFF3EA6FF.toInt()); textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(px(12f), px(8f), px(12f), px(20f)); setOnClickListener { show(Tab.CHANNELS) } })
        sc.addView(row)
        return sc
    }

    /** «История» / «Плейлисты» в «Вы»: заголовок, «Все» и карточки вбок. */
    private fun shelf(r: Cell.R): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(14f), 0, px(8f)) }
        // как «Вы» в новом YouTube: «История ›» — заголовок со стрелкой
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(12f), px(12f))
            isClickable = true; setOnClickListener { action(r.allId) } }
        head.addView(TextView(this).apply { text = r.title; setTextColor(Color.WHITE); textSize = 22f; typeface = android.graphics.Typeface.DEFAULT_BOLD })
        if (r.items.isNotEmpty()) head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_chevron); setColorFilter(Color.WHITE) },
            LinearLayout.LayoutParams(px(28f), px(28f)).apply { marginStart = px(2f) })
        box.addView(head)
        if (r.items.isEmpty()) return box
        val sc = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { setPadding(px(12f), 0, px(12f), 0) }
        val w = px(if (tv) 220f else 190f)
        for (it in r.items) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setPadding(px(4f), 0, px(4f), 0)
                setOnClickListener { _ -> it.click() } }
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF)
                clipToOutline = true; outlineProvider = rounded(12f) }
            ImageLoader.load(img, it.thumb)
            col.addView(img, LinearLayout.LayoutParams(w, w * 9 / 16))
            col.addView(TextView(this).apply { text = it.title; setTextColor(Color.WHITE); textSize = 15f; maxLines = 2
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(6f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            if (it.sub.isNotBlank()) col.addView(TextView(this).apply { text = it.sub; setTextColor(0xFFAAAAAA.toInt()); textSize = 12f },
                LinearLayout.LayoutParams(w, -2))
            row.addView(col, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8f) })
        }
        sc.addView(row)
        box.addView(sc)
        return box
    }

    /** «Библиотека»: большая обложка слева, справа название и подпись. */
    private fun libRow(it: RItem): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(8f), px(16f), px(8f)); isClickable = true
            setOnClickListener { _ -> it.click() } }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF); clipToOutline = true; outlineProvider = rounded(12f) }
        ImageLoader.load(img, it.thumb)
        val w = px(150f)
        row.addView(img, LinearLayout.LayoutParams(w, w * 9 / 16).apply { marginEnd = px(14f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply { text = it.title; setTextColor(Color.WHITE); textSize = 17f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) })
        if (it.sub.isNotBlank()) col.addView(TextView(this).apply { text = it.sub; setTextColor(0xFFAAAAAA.toInt()); textSize = 13.5f; setPadding(0, px(3f), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    /** Заглушки, пока лента грузится — серые карточки, как в YouTube (вместо кружка). */
    private fun skeleton(oneCol: Boolean): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, 0) }
        repeat(3) {
            box.addView(Ratio(this).apply { setBackgroundColor(0xFF272727.toInt()) },
                LinearLayout.LayoutParams(-1, -2).apply { if (!oneCol) setMargins(px(6f), 0, px(6f), 0) })
            val row = LinearLayout(this).apply { setPadding(px(12f), px(12f), px(12f), px(22f)) }
            row.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF272727.toInt()) } },
                LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun bar(wf: Float) = View(this).apply { background = GradientDrawable().apply { setColor(0xFF272727.toInt()); cornerRadius = px(4f).toFloat() } }
                .also { v -> col.addView(v, LinearLayout.LayoutParams(-1, px(14f)).apply { bottomMargin = px(8f); rightMargin = ((1 - wf) * px(300f)).toInt() }) }
            bar(1f); bar(0.6f)
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(row)
        }
        return box
    }

    private fun action(id: String) {
        if (id.startsWith("tab:")) { runCatching { show(Tab.valueOf(id.removePrefix("tab:"))) }; return }
        if (id == "account") { accountMenu(); return }
        if (id == "vklogin") { vkLogin(); return }
        if (id.startsWith("plist:")) {
            val p = YtStore.lists(this).firstOrNull { it.id == id.removePrefix("plist:") } ?: return
            sectionTitle.visibility = View.VISIBLE; sectionTitle.text = p.name
            set(p.vids.map { Cell.V(it) } + Cell.A("pdel:" + p.id, "Удалить плейлист", "Ролики останутся на YouTube"),
                if (p.vids.isEmpty()) "В плейлисте пока нет видео" else "")
            return
        }
        if (id.startsWith("pdel:")) {
            MaterialAlertDialogBuilder(this).setTitle("Удалить плейлист?").setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить") { _, _ -> YtStore.deleteList(this, id.removePrefix("pdel:")); show(Tab.PLAYLISTS) }.show()
            return
        }
        when (id) {
            "takeout" -> {
                MaterialAlertDialogBuilder(this).setTitle("Подписки из Google")
                    .setMessage("1. На телефоне откройте takeout.google.com\n2. Снимите все галочки, оставьте «YouTube и YouTube Music»\n3. Скачайте архив\n4. Выберите здесь сам архив .zip или распакованную папку — Kino сам найдёт подписки и «Смотреть позже»")
                    .setPositiveButton("Выбрать папку") { _, _ -> runCatching { pickFolder.launch(null) } }
                    .setNeutralButton("Архив или файл") { _, _ -> runCatching { pickTakeout.launch(arrayOf("application/zip", "application/x-zip-compressed", "text/*", "text/csv", "application/octet-stream", "*/*")) } }
                    .setNegativeButton("Отмена", null).show()
            }
            "addlink" -> {
                val et = EditText(this).apply { hint = "https://www.youtube.com/@канал"; setSingleLine() }
                MaterialAlertDialogBuilder(this).setTitle("Ссылка на канал").setView(FrameLayout(this).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(et) })
                    .setPositiveButton("Открыть") { _, _ -> et.text.toString().trim().takeIf { it.isNotEmpty() }?.let { openChannel(YouTube.Chan(it, "", null)) } }
                    .setNegativeButton("Отмена", null).show()
            }
            "search" -> search.requestFocus().also {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search, 0)
            }
        }
    }

    // ---------- карточки ----------

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = cells.size
        override fun getItemViewType(p: Int) = when (cells[p]) { is Cell.V -> 0; is Cell.C -> if (isPl((cells[p] as Cell.C).c)) 8 else 1; is Cell.A -> 2; is Cell.H -> 3; is Cell.P -> 4; is Cell.S -> 5; is Cell.R -> 6; is Cell.L -> 7; is Cell.Q -> 9; is Cell.Sh -> 10; is Cell.F -> 11 }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = when (type) {
            0 -> VideoHolder(parent.context)
            1 -> ChanHolder(parent.context)
            8 -> PlHolder(parent.context)
            4 -> if (tv) PostHolder(parent.context) else object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
            5, 6, 7, 9, 10, 11 -> object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
            3 -> object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                setTextColor(0xCCFFFFFF.toInt()); textSize = if (tv) 17f else 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(px(if (phoneOneCol) 16f else 6f), px(14f), 0, px(6f))
            }) {}
            else -> TileHolder(parent.context)
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (val c = cells[p]) {
                is Cell.V -> (h as VideoHolder).bind(c.v, p)
                is Cell.C -> if (h is PlHolder) h.bind(c.c) else (h as ChanHolder).bind(c.c)
                is Cell.A -> (h as TileHolder).bindAction(c)
                is Cell.H -> (h.itemView as TextView).text = c.text
                is Cell.P -> if (h is PostHolder) h.bind(c.p) else (h.itemView as FrameLayout).let { f -> f.removeAllViews()
                    // телефон/планшет — запись точь-в-точь как в YouTube
                    f.addView(PostView.make(this@YouTubeActivity, c.p) { p -> openChannel(YouTube.Chan(p.channelUrl, p.channel, p.avatar)) }) }
                is Cell.S -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(chanStrip(c.chans)) }
                is Cell.R -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(shelf(c)) }
                is Cell.L -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(libRow(c.item)) }
                is Cell.Q -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(postShelf(c.posts)) }
                is Cell.Sh -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(shortsShelf(c.items)) }
                is Cell.F -> (h.itemView as FrameLayout).let { f -> f.removeAllViews(); f.addView(subsChips(c.sel)) }
            }
        }
    }

    /** Пост из «Сообщества» — как в YouTube: аватар, канал и время, текст, фото, опрос, 👍 👎 💬 снизу. */
    private inner class PostHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val root = (itemView as LinearLayout).apply {
            orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(14f), px(16f), px(10f))
            isFocusable = true; isClickable = true
            focusBg(this, pill(0x00000000, 0), pill(0x1AFFFFFF, ContextCompat.getColor(c, R.color.accent)))
            layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, px(8f)) }
        }
        val av = ImageView(c).apply { clipToOutline = true; outlineProvider = round(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF) }
        val name = TextView(c).apply { setTextColor(Color.WHITE); textSize = if (tv) 15f else 13.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD; maxLines = 1 }
        val time = TextView(c).apply { setTextColor(0xFFAAAAAA.toInt()); textSize = if (tv) 14f else 12.5f; setPadding(px(6f), 0, 0, 0); maxLines = 1 }
        val text = TextView(c).apply { setTextColor(Color.WHITE); textSize = if (tv) 16f else 14.5f; setPadding(0, px(10f), 0, px(8f)); maxLines = 12; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }
        val imgBox = FrameLayout(c).apply { clipToOutline = true; outlineProvider = rounded(12f) }
        val img = ImageView(c).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF) }
        val count = TextView(c).apply { setTextColor(Color.WHITE); textSize = 12f; setPadding(px(8f), px(3f), px(8f), px(3f)); background = pill(0xAA000000.toInt(), 0) }
        val poll = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val acts = TextView(c).apply { setTextColor(0xFFDDDDDD.toInt()); textSize = if (tv) 14f else 13f; setPadding(0, px(10f), 0, 0) }
        init {
            val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(av, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(10f) })
            head.addView(name); head.addView(time)
            root.addView(head); root.addView(text)
            imgBox.addView(img, FrameLayout.LayoutParams(-1, -2))
            imgBox.addView(count, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
            root.addView(imgBox, LinearLayout.LayoutParams(-1, -2))
            root.addView(poll); root.addView(acts)
        }
        fun bind(p: YtAccount.Post) {
            name.text = p.channel.ifBlank { "Канал" }; time.text = p.time
            if (p.avatar != null) ImageLoader.load(av, p.avatar) else av.setImageDrawable(null)
            text.text = p.text; text.visibility = if (p.text.isBlank()) View.GONE else View.VISIBLE
            val pic = p.images.firstOrNull() ?: p.videoUrl?.let { thumbOf(it) }
            if (pic != null) { imgBox.visibility = View.VISIBLE; ImageLoader.load(img, pic) } else imgBox.visibility = View.GONE
            count.visibility = if (p.images.size > 1) View.VISIBLE else View.GONE; count.text = "1/${p.images.size}"
            poll.removeAllViews()
            p.poll.forEach { o -> poll.addView(TextView(root.context).apply {
                text = o; setTextColor(Color.WHITE); textSize = 14f; setPadding(px(14f), px(10f), px(14f), px(10f))
                background = GradientDrawable().apply { setStroke(px(1f), 0x55FFFFFF); cornerRadius = px(8f).toFloat() }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) }) }
            acts.text = "👍  ${p.likes}        👎        💬" + if (p.videoTitle != null) "        ▶ ${p.videoTitle}" else ""
            root.setOnClickListener {
                when {
                    p.videoUrl != null -> PlayerActivity.open(this@YouTubeActivity, listOf(p.videoUrl), listOf(p.videoTitle ?: "YouTube"), 0)
                    p.images.isNotEmpty() -> showImages(p)
                    p.channelUrl.isNotBlank() -> openChannel(YouTube.Chan(p.channelUrl, p.channel, p.avatar))
                }
            }
            root.setOnLongClickListener { if (p.channelUrl.isNotBlank()) openChannel(YouTube.Chan(p.channelUrl, p.channel, p.avatar)); true }
            // картинка: нажатие — на весь экран, удержание — «Сохранить» (как в YouTube); аватар и имя — на канал
            if (p.images.isNotEmpty() && !tv) {
                img.setOnClickListener { ImageSave.viewer(this@YouTubeActivity, p.images, 0) }
                img.setOnLongClickListener { ImageSave.menu(this@YouTubeActivity, p.images[0]); true }
            } else { img.setOnClickListener(null); img.setOnLongClickListener(null); img.isClickable = false; img.isLongClickable = false }
            val toCh = p.channelUrl.takeIf { it.isNotBlank() }?.let { u -> View.OnClickListener { openChannel(YouTube.Chan(u, p.channel, p.avatar)) } }
            av.setOnClickListener(toCh); name.setOnClickListener(toCh)
        }
    }

    /** Картинки поста во весь экран, листаются. */
    private fun showImages(p: YtAccount.Post) {
        if (!tv) { ImageSave.viewer(this, p.images, 0); return }
        var i = 0
        val iv = ImageView(this).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; isFocusable = true }
        fun showI() { ImageLoader.load(iv, p.images[i]) }
        showI()
        val d = MaterialAlertDialogBuilder(this).setView(iv).setNegativeButton("Закрыть", null)
        if (p.images.size > 1) d.setPositiveButton("Дальше ›", null)
        val dlg = d.show()
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { i = (i + 1) % p.images.size; showI() }
    }

    /** «Сообщество»: записи каналов из ваших подписок (и канала, если он открыт). */
    private fun communityCells(): List<Cell> {
        // как в YouTube: записи каналов из подписок и похожих (из ваших рекомендаций), свежие сверху
        val posts = com.kino.app.player.YtCommunity.feed(this, force = communityFresh)
        communityFresh = false
        if (posts.isEmpty()) return listOf(Cell.H(if (YtStore.subs(this).isEmpty()) "Подпишитесь на каналы или посмотрите пару роликов — здесь появятся записи сообщества" else "Записей сообщества пока нет"))
        // открыли с полки на Главной — нажатая запись первой
        val first = communityFirst; communityFirst = null
        val l = if (first != null) listOf(first) + posts.filter { it !== first } else posts
        return l.map { Cell.P(it) }
    }
    private var communityFresh = false
    private var communityFirst: YtAccount.Post? = null
    private var postShelfIdx = 0

    /** Каналы из рекомендаций → «похожие» записи; записи грузятся в фоне и встают полкой после 5-го ролика. */
    private fun addCommunityShelf(l: List<YouTube.Vid>, tk: Int) {
        com.kino.app.player.YtCommunity.recChannels = l.filter { it.channelUrl.isNotBlank() }.map { YouTube.Chan(it.channelUrl, it.channel, it.avatar) }.distinctBy { it.url }
        Thread {
            runCatching { com.kino.app.player.YtCommunity.feed(this) }
            ui.post {
                if (isFinishing || tab != Tab.HOME || channel != null || query != null || cells.any { it is Cell.Q }) return@post
                val ps = nextShelfPosts().takeIf { it.isNotEmpty() } ?: return@post
                val i = cells.withIndex().filter { it.value is Cell.V }.getOrNull(5)?.index ?: return@post
                cells = cells.toMutableList().apply { add(i, Cell.Q(ps)) }
                adapter.notifyItemInserted(i)
            }
        }.start()
    }

    /** следующие записи для полки на Главной (по кругу) */
    private fun nextShelfPosts(): List<YtAccount.Post> {
        val all = com.kino.app.player.YtCommunity.cached()
        if (all.size < 2) return emptyList()
        val n = minOf(8, all.size)
        val out = (0 until n).map { all[(postShelfIdx + it) % all.size] }
        postShelfIdx = (postShelfIdx + n) % all.size
        return out
    }

    /** Полка «Сообщество» на Главной: заголовок с «Все ›» и карточки записей вбок. */
    private fun postShelf(posts: List<YtAccount.Post>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10f), 0, px(18f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(4f), px(8f), px(10f)); isClickable = true
            setOnClickListener { openCommunity(null) } }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_comment); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(10f) })
        head.addView(TextView(this).apply { text = "Сообщество"; setTextColor(Color.WHITE); textSize = 20f; typeface = android.graphics.Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply { text = "Все"; setTextColor(Color.WHITE); textSize = 14f; setPadding(px(14f), px(6f), px(14f), px(6f))
            background = GradientDrawable().apply { setStroke(px(1f), 0x55FFFFFF); cornerRadius = px(16f).toFloat() } })
        box.addView(head)
        val sw = resources.displayMetrics.widthPixels
        val w = if (phoneOneCol) (sw * 0.86f).toInt() else minOf(px(380f), (sw * 0.45f).toInt())
        val rv = RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@YouTubeActivity, RecyclerView.HORIZONTAL, false)
            clipToPadding = false; setPadding(px(12f), 0, px(12f), 0); isNestedScrollingEnabled = false
            androidx.recyclerview.widget.PagerSnapHelper().attachToRecyclerView(this)
        }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = posts.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val f = h.itemView as FrameLayout; f.removeAllViews()
                f.layoutParams = RecyclerView.LayoutParams(w, -1).apply { setMargins(px(4f), 0, px(4f), 0) }
                f.addView(postCard(posts[i]), FrameLayout.LayoutParams(-1, -1))
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, px(236f)))
        return box
    }

    /** Карточка записи в полке: канал и время, текст, картинка справа, 👍 и 💬 — как в YouTube. */
    private fun postCard(p: YtAccount.Post): View {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), px(12f), px(14f), px(10f)); isClickable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF),
                GradientDrawable().apply { setColor(0xFF1F1F1F.toInt()); cornerRadius = px(14f).toFloat(); setStroke(px(1f), 0x22FFFFFF) }, null)
            setOnClickListener { openCommunity(p) } }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val av = ImageView(this).apply { clipToOutline = true; outlineProvider = round(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF) }
        ImageLoader.load(av, p.avatar)
        head.addView(av, LinearLayout.LayoutParams(px(30f), px(30f)).apply { marginEnd = px(8f) })
        head.addView(TextView(this).apply { text = p.channel.ifBlank { "Канал" }; setTextColor(Color.WHITE); textSize = 13.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-2, -2).apply { weight = 0f })
        head.addView(TextView(this).apply { text = "  ·  " + p.time; setTextColor(0xFFAAAAAA.toInt()); textSize = 12.5f; maxLines = 1 })
        val toCh = p.channelUrl.takeIf { it.isNotBlank() }?.let { u -> View.OnClickListener { openChannel(YouTube.Chan(u, p.channel, p.avatar)) } }
        av.setOnClickListener(toCh)
        card.addView(head)
        val body = LinearLayout(this).apply { setPadding(0, px(10f), 0, 0) }
        val pic = p.images.firstOrNull() ?: p.videoUrl?.let { thumbOf(it) }
        body.addView(TextView(this).apply {
            text = p.text.ifBlank { p.videoTitle ?: if (p.poll.isNotEmpty()) "Опрос: " + p.poll.joinToString(" / ") else "" }
            setTextColor(Color.WHITE); textSize = 14.5f; maxLines = if (pic != null) 6 else 7; ellipsize = android.text.TextUtils.TruncateAt.END; setLineSpacing(0f, 1.08f)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (pic != null) {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = rounded(10f); setBackgroundColor(0x22FFFFFF) }
            ImageLoader.load(img, pic)
            if (p.images.isNotEmpty()) { img.setOnClickListener { ImageSave.viewer(this, p.images, 0) }; img.setOnLongClickListener { ImageSave.menu(this, p.images[0]); true } }
            body.addView(img, LinearLayout.LayoutParams(px(96f), px(96f)).apply { marginStart = px(12f) })
        }
        card.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        card.addView(TextView(this).apply { text = "👍  ${p.likes.ifBlank { "" }}        👎        💬"; setTextColor(0xFFDDDDDD.toInt()); textSize = 13f; setPadding(0, px(6f), 0, 0) })
        return card
    }

    /** Полная лента «Сообщества» (нажатая запись — первой). */
    private fun openCommunity(first: YtAccount.Post?) {
        communityFirst = first
        show(Tab.COMMUNITY, fresh = true)
    }

    /** «3 дня назад» → минуты (для порядка «сначала новые»). */
    private fun ageMinutes(t: String): Long {
        val n = Regex("\\d+").find(t)?.value?.toLongOrNull() ?: 1
        val l = t.lowercase()
        return n * when {
            "мин" in l || "minute" in l -> 1L; "час" in l || "hour" in l -> 60L; "дн" in l || "день" in l || "day" in l -> 1440L
            "недел" in l || "week" in l -> 10080L; "месяц" in l || "month" in l -> 43200L; "год" in l || "лет" in l || "year" in l -> 525600L
            else -> 999999L
        }
    }

    private inner class VideoHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val root = itemView as LinearLayout
        val img = Ratio(c)
        val dur = TextView(c)
        val bar = View(c)
        val title = TextView(c)
        val sub = TextView(c)
        val av = ImageView(c)
        val more = android.widget.ImageButton(c).apply {
            setImageResource(R.drawable.ic_more_vert); setBackgroundColor(Color.TRANSPARENT); setColorFilter(0xCCFFFFFF.toInt())
            setPadding(px(8f), px(8f), px(8f), px(8f)); contentDescription = "Ещё"
        }
        val meta = TextView(c)
        val playIc = ContextCompat.getDrawable(c, R.drawable.ic_yt_play_small)?.mutate()?.apply { setTint(0xFFAAAAAA.toInt()); setBounds(0, 0, px(14f), px(14f)) }
        val acts = ArrayList<android.widget.ImageButton>()   // 👍 💬 🔖 ⋯ — в карточке нового YouTube
        val edge = !tv && phoneOneCol

        init {
            root.orientation = LinearLayout.VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(-1, -2)
            // телефон в одну колонку — превью от края до края, как в YouTube
            val edge = !tv && phoneOneCol
            root.setPadding(if (edge) 0 else px(6f), px(6f), if (edge) 0 else px(6f), px(if (tv) 14f else 18f))
            root.isFocusable = true; root.isClickable = true
            if (edge) root.setPadding(0, 0, 0, px(20f))
            cardFocus(root)
            val frame = FrameLayout(c).apply { if (!edge) { clipToOutline = true; outlineProvider = rounded(12f) } }
            img.scaleType = ImageView.ScaleType.CENTER_CROP; img.setBackgroundColor(0x22FFFFFF)
            frame.addView(img, FrameLayout.LayoutParams(-1, -2))
            dur.setTextColor(Color.WHITE); dur.textSize = 12f; dur.setPadding(px(6f), px(2f), px(6f), px(2f))
            dur.background = pill(0xCC000000.toInt(), 0)
            frame.addView(dur, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6f), px(6f)) })
            bar.setBackgroundColor(ContextCompat.getColor(c, R.color.accent))
            frame.addView(bar, FrameLayout.LayoutParams(0, px(3f), Gravity.BOTTOM or Gravity.START))
            root.addView(frame, LinearLayout.LayoutParams(-1, -2))
            if (edge) buildCard(c) else {
            // как в YouTube: аватар канала слева, название и подробности справа
                val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(if (edge) px(12f) else 0, px(10f), if (edge) px(4f) else 0, 0) }
                av.clipToOutline = true; av.outlineProvider = round(); av.scaleType = ImageView.ScaleType.CENTER_CROP
                av.setBackgroundColor(0x22FFFFFF)
                row.addView(av, LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(10f) })
                val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                title.setTextColor(0xFFF1F1F1.toInt()); title.textSize = if (tv) 15f else 14.5f; title.maxLines = 2
                title.ellipsize = TextUtils.TruncateAt.END; title.setLineSpacing(0f, 1.1f)
                col.addView(title)
                sub.setTextColor(0x8AFFFFFF.toInt()); sub.textSize = 12f; sub.maxLines = 2
                sub.ellipsize = TextUtils.TruncateAt.END; sub.setPadding(0, px(3f), 0, 0)
                col.addView(sub)
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                if (!tv) row.addView(more, LinearLayout.LayoutParams(px(36f), px(36f)))   // ⋮ — как в YouTube
                root.addView(row)
            }
        }

        /** Телефон: под обложкой тёмная плашка — название, аватар, @канал, «▷ просмотры  дата» и 👍 💬 🔖 ⋯. */
        private fun buildCard(c: Context) {
            val card = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(12f), px(8f), px(12f))
                background = GradientDrawable().apply { setColor(0xFF212121.toInt())
                    val r = px(16f).toFloat(); cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) } }
            title.setTextColor(0xFFF1F1F1.toInt()); title.textSize = 16f; title.maxLines = 2; title.ellipsize = TextUtils.TruncateAt.END
            title.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            card.addView(title, LinearLayout.LayoutParams(-1, -2).apply { marginEnd = px(8f) })
            val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10f), 0, 0) }
            av.clipToOutline = true; av.outlineProvider = round(); av.scaleType = ImageView.ScaleType.CENTER_CROP; av.setBackgroundColor(0x22FFFFFF)
            row.addView(av, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(10f) })
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            sub.setTextColor(0xFFAAAAAA.toInt()); sub.textSize = 13f; sub.maxLines = 1; sub.ellipsize = TextUtils.TruncateAt.END
            meta.setTextColor(0xFFAAAAAA.toInt()); meta.textSize = 13f; meta.maxLines = 1
            meta.compoundDrawablePadding = px(3f)
            col.addView(sub); col.addView(meta)
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            for ((ic, d) in listOf(R.drawable.ic_yt_like to "Нравится", R.drawable.ic_yt_comment to "Комментарии", R.drawable.ic_yt_save to "Сохранить", R.drawable.ic_yt_more_h to "Ещё")) {
                val b = android.widget.ImageButton(c).apply { setImageResource(ic); setColorFilter(Color.WHITE); contentDescription = d
                    setBackgroundColor(Color.TRANSPARENT); setPadding(px(9f), px(9f), px(9f), px(9f)); scaleType = ImageView.ScaleType.FIT_CENTER }
                row.addView(b, LinearLayout.LayoutParams(px(42f), px(42f)))
                acts += b
            }
            card.addView(row)
            root.addView(card, LinearLayout.LayoutParams(-1, -2))
        }

        fun bind(v: YouTube.Vid, p: Int) {
            more.setOnClickListener { videoMenu(v) }
            if (acts.size == 4) {
                YtActions(this@YouTubeActivity, v).bind(acts[0], null, acts[2], sync = false)
                acts[1].setOnClickListener { commentsSheet(v.url) }
                acts[3].setOnClickListener { videoMenu(v) }
            }
            ImageLoader.load(img, v.thumb ?: thumbOf(v.url))
            dur.text = time(v.duration); dur.visibility = if (v.duration > 0) View.VISIBLE else View.GONE
            title.text = v.title.ifBlank { "Видео YouTube" }
            val avatar = v.avatar ?: avatarOf(v.channelUrl)
            av.visibility = if (avatar != null || v.channelUrl.isNotBlank()) View.VISIBLE else View.GONE
            if (avatar != null) ImageLoader.load(av, avatar) else av.setImageDrawable(null)
            // как в YouTube: аватар и имя автора — на его канал (телефон, планшет)
            val toChannel = v.channelUrl.takeIf { !tv && it.isNotBlank() && !vk }?.let { u -> View.OnClickListener { openChannel(YouTube.Chan(u, v.channel, avatar)) } }
            av.setOnClickListener(toChannel); av.isClickable = toChannel != null
            sub.setOnClickListener(toChannel); sub.isClickable = toChannel != null
            if (edge) {
                sub.text = v.channel
                val views = if (v.views > 0) count(v.views) else ""
                meta.text = listOf(views, v.dateText.ifBlank { ago(v.date) }).filter { it.isNotBlank() }.joinToString("    ")
                meta.visibility = if (meta.text.isBlank()) View.GONE else View.VISIBLE
                meta.setCompoundDrawables(if (views.isNotEmpty()) playIc else null, null, null, null)
            } else
            sub.text = listOf(v.channel, if (v.views > 0) count(v.views) + " просм." else "", v.dateText.ifBlank { ago(v.date) })
                .filter { it.isNotBlank() }.joinToString(" · ")
            // сколько уже посмотрено
            val pr = Repo.savedPosition(v.url, v.title, "")
            val f = if (pr != null && pr.duration > 0) (pr.position.toFloat() / pr.duration).coerceIn(0f, 1f) else 0f
            bar.visibility = if (f > 0.02f) View.VISIBLE else View.GONE
            img.post { bar.layoutParams = bar.layoutParams.apply { width = (img.width * (if (pr?.watched == true) 1f else f)).toInt() }; bar.requestLayout() }
            root.setOnClickListener { play(bindingAdapterPosition.takeIf { it >= 0 } ?: p) }
            root.setOnLongClickListener { videoMenu(v); true }
        }
    }

    private inner class TileHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val root = itemView as LinearLayout
        val icon = ImageView(c)
        val name = TextView(c)
        val sub = TextView(c)

        init {
            root.orientation = LinearLayout.HORIZONTAL; root.gravity = Gravity.CENTER_VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(px(6f), px(6f), px(6f), px(6f)) }
            root.setPadding(px(12f), px(12f), px(12f), px(12f))
            root.isFocusable = true; root.isClickable = true
            root.background = pill(0x14FFFFFF, 0)
            cardFocus(root)
            icon.clipToOutline = true; icon.outlineProvider = round(); icon.scaleType = ImageView.ScaleType.CENTER_CROP
            root.addView(icon, LinearLayout.LayoutParams(px(52f), px(52f)))
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), 0, 0, 0) }
            name.setTextColor(Color.WHITE); name.textSize = if (tv) 16f else 15f; name.maxLines = 2
            sub.setTextColor(0x99FFFFFF.toInt()); sub.textSize = 12f; sub.maxLines = 2
            col.addView(name); col.addView(sub)
            root.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }

        fun bindChan(ch: YouTube.Chan) {
            icon.setPadding(0, 0, 0, 0); icon.setBackgroundColor(0x22FFFFFF); icon.setImageDrawable(null)
            ImageLoader.load(icon, ch.avatar)
            name.text = ch.name.ifBlank { ch.url.substringAfterLast('/') }
            sub.text = when {
                ch.subs > 0 -> count(ch.subs) + " подписчиков"
                YtStore.subscribed(this@YouTubeActivity, ch.url) -> "Вы подписаны"
                else -> ""
            }
            root.setOnClickListener { openChannel(ch) }
            root.setOnLongClickListener {
                val s = YtStore.subscribed(this@YouTubeActivity, ch.url)
                MaterialAlertDialogBuilder(this@YouTubeActivity).setTitle(name.text)
                    .setItems(arrayOf(if (s) "Отписаться" else "Подписаться")) { _, _ ->
                        toggleSub(ch) { if (tab == Tab.CHANNELS && query == null) show(Tab.CHANNELS) else adapter.notifyDataSetChanged() }
                    }.show()
                true
            }
        }

        fun bindAction(a: Cell.A) {
            icon.setImageResource(when (a.id) { "takeout" -> R.drawable.ic_upload; "addlink" -> R.drawable.ic_link
                "tab:HISTORY" -> R.drawable.ic_history; "tab:LATER" -> R.drawable.ic_bookmark; "tab:PLAYLISTS" -> R.drawable.ic_list
                "tab:CHANNELS" -> R.drawable.ic_people; "tab:COMMUNITY" -> R.drawable.ic_comment; "tab:TRENDING" -> R.drawable.ic_star
                "account" -> R.drawable.ic_key
                else -> when { a.id.startsWith("plist:") -> R.drawable.ic_list; a.id.startsWith("pdel:") -> R.drawable.ic_close_x; else -> R.drawable.ic_search } })
            icon.setBackgroundColor(0x00000000); icon.setPadding(px(12f), px(12f), px(12f), px(12f))
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            name.text = a.label; sub.text = a.sub
            if (!tv) {   // телефон — ровный список без плашек, как в YouTube
                root.background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(0x1AFFFFFF)) }
                (root.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(0, 0, 0, 0)
                root.setPadding(px(4f), px(2f), px(16f), px(2f))
                icon.layoutParams = icon.layoutParams.apply { width = px(56f); height = px(48f) }
                icon.setPadding(px(16f), px(12f), px(16f), px(12f))
                sub.visibility = View.GONE
            }
            root.setOnClickListener { action(a.id) }
            root.setOnLongClickListener(null)
        }
    }

    /** Канал — кружок с аватаром и имя под ним (как список каналов в YouTube). */
    private fun isPl(c: YouTube.Chan) = c.url.startsWith("vkalbum:") || c.url.startsWith("plist:") || c.url.startsWith("tab:") || c.url.contains("list=")

    /** Плейлист — как в YouTube: обложка 16:9, сверху «стопка», в углу «≡ N видео», ниже название. */
    private inner class PlHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val root = itemView as LinearLayout
        val img = Ratio(c)
        val badge = TextView(c)
        val title = TextView(c)
        val sub = TextView(c)

        init {
            root.orientation = LinearLayout.VERTICAL
            root.layoutParams = RecyclerView.LayoutParams(-1, -2)
            root.setPadding(px(if (phoneOneCol) 12f else 6f), px(6f), px(if (phoneOneCol) 12f else 6f), px(14f))
            root.isFocusable = true; root.isClickable = true
            cardFocus(root)
            root.addView(View(c).apply { background = GradientDrawable().apply { setColor(0x40FFFFFF); cornerRadius = px(6f).toFloat() } },
                LinearLayout.LayoutParams(-1, px(5f)).apply { setMargins(px(14f), 0, px(14f), px(3f)) })   // «стопка»
            val fr = FrameLayout(c).apply { clipToOutline = true; outlineProvider = rounded(12f) }
            img.scaleType = ImageView.ScaleType.CENTER_CROP; img.setBackgroundColor(0xFF272727.toInt())
            fr.addView(img, FrameLayout.LayoutParams(-1, -2))
            badge.setTextColor(Color.WHITE); badge.textSize = 12f; badge.typeface = android.graphics.Typeface.DEFAULT_BOLD
            badge.setPadding(px(6f), px(2f), px(6f), px(2f))
            badge.background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() }
            badge.setCompoundDrawablesWithIntrinsicBounds(ContextCompat.getDrawable(c, R.drawable.ic_list)?.mutate()?.apply {
                setTint(Color.WHITE); setBounds(0, 0, px(14f), px(14f)) }, null, null, null)
            badge.compoundDrawablePadding = px(4f)
            fr.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6f), px(6f)) })
            root.addView(fr, LinearLayout.LayoutParams(-1, -2))
            title.setTextColor(0xFFF1F1F1.toInt()); title.textSize = if (tv) 15f else 15.5f; title.maxLines = 2; title.ellipsize = TextUtils.TruncateAt.END
            title.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            title.setPadding(0, px(8f), 0, 0)
            root.addView(title)
            sub.setTextColor(0xFFAAAAAA.toInt()); sub.textSize = 12.5f
            root.addView(sub)
        }

        fun bind(ch: YouTube.Chan) {
            title.text = ch.name
            val own = ch.url.startsWith("plist:") || ch.url.startsWith("tab:")
            sub.text = if (own) "Kino · плейлист" else "Плейлист"
            badge.text = if (ch.subs >= 0) "${ch.subs} видео" else "Плейлист"
            img.setImageDrawable(null)
            ch.avatar?.let { ImageLoader.load(img, it) }
            root.setOnClickListener { if (own) action(ch.url) else openChannel(ch) }
            root.setOnLongClickListener(null)
        }
    }

    private inner class ChanHolder(c: Context) : RecyclerView.ViewHolder(LinearLayout(c)) {
        val root = itemView as LinearLayout
        val icon = ImageView(c)
        val letter = TextView(c)
        val name = TextView(c)
        var url = ""

        init {
            root.orientation = LinearLayout.VERTICAL; root.gravity = Gravity.CENTER_HORIZONTAL
            root.layoutParams = RecyclerView.LayoutParams(-1, -2)
            root.setPadding(px(6f), px(10f), px(6f), px(10f))
            root.isFocusable = true; root.isClickable = true
            cardFocus(root)
            // квадратная плитка со скруглёнными углами; без аватара — первая буква на цветном фоне
            val box = object : FrameLayout(c) { override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w) }
            box.clipToOutline = true; box.outlineProvider = rounded(14f)
            box.addView(letter, FrameLayout.LayoutParams(-1, -1))
            letter.gravity = Gravity.CENTER; letter.setTextColor(Color.WHITE); letter.textSize = if (tv) 30f else 26f
            letter.typeface = android.graphics.Typeface.DEFAULT_BOLD
            icon.scaleType = ImageView.ScaleType.CENTER_CROP
            box.addView(icon, FrameLayout.LayoutParams(-1, -1))
            root.addView(box, LinearLayout.LayoutParams(-1, -2))
            name.setTextColor(0xFFF1F1F1.toInt()); name.textSize = 12.5f; name.maxLines = 2; name.gravity = Gravity.CENTER
            name.ellipsize = TextUtils.TruncateAt.END; name.setPadding(0, px(8f), 0, 0)
            root.addView(name, LinearLayout.LayoutParams(-1, -2))
        }

        fun bind(ch: YouTube.Chan) {
            url = ch.url
            name.text = ch.name.ifBlank { ch.url.substringAfterLast('/') }
            letter.text = name.text.toString().trim().trimStart('@').take(1).uppercase()
            val hues = intArrayOf(0xFFC62828.toInt(), 0xFF6A1B9A.toInt(), 0xFF1565C0.toInt(), 0xFF00838F.toInt(), 0xFF2E7D32.toInt(), 0xFFEF6C00.toInt(), 0xFF4E342E.toInt())
            letter.setBackgroundColor(hues[(ch.url.hashCode() and 0x7fffffff) % hues.size])
            icon.setImageDrawable(null)
            val a = ch.avatar
            if (a != null) ImageLoader.load(icon, a)
            else {
                icon.setImageDrawable(null)
                // аватаров нет в выгрузке Google — узнаём по одному в фоне
                avatarFor(ch.url) { found -> if (url == ch.url) ImageLoader.load(icon, found) }
            }
            root.setOnClickListener { openChannel(ch) }
            root.setOnLongClickListener {
                val s = YtStore.subscribed(this@YouTubeActivity, ch.url)
                MaterialAlertDialogBuilder(this@YouTubeActivity).setTitle(name.text)
                    .setItems(arrayOf(if (s) "Отписаться" else "Подписаться")) { _, _ ->
                        toggleSub(ch) { if (tab == Tab.CHANNELS && query == null) show(Tab.CHANNELS) else adapter.notifyDataSetChanged() }
                    }.show()
                true
            }
        }
    }

    private val avatarPool = java.util.concurrent.Executors.newFixedThreadPool(3)
    private val avatarAsked = HashSet<String>()

    private fun avatarFor(url: String, done: (String) -> Unit) {
        if (!avatarAsked.add(url)) return
        avatarPool.execute {
            val a = YouTube.channelAvatar(url) ?: return@execute
            ui.post { YtStore.setAvatar(this, url, a); done(a) }
        }
    }

    override fun onDestroy() { avatarPool.shutdownNow(); super.onDestroy() }

    /** Картинка 16:9. */
    private class Ratio(c: Context) : ImageView(c) {
        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            setMeasuredDimension(width, width * 9 / 16)
        }
    }

    // ---------- оформление ----------

    private fun pill(color: Int, stroke: Int) = GradientDrawable().apply {
        cornerRadius = px(22f).toFloat(); setColor(color); if (stroke != 0) setStroke(px(2f), stroke)
    }

    private fun focusBg(v: View, normal: android.graphics.drawable.Drawable, focused: android.graphics.drawable.Drawable) {
        v.background = normal
        v.setOnFocusChangeListener { _, f -> v.background = if (f) focused else normal }
    }

    /** Пункт меню слева: значок и подпись (на ТВ — в строку, на телефоне — подпись под значком). */
    private fun railItem(icon: Int, label: String, click: () -> Unit) = LinearLayout(this).apply {
        orientation = if (tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = if (tv) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
        setPadding(px(if (tv) 14f else 2f), px(if (tv) 11f else 6f), px(if (tv) 14f else 2f), px(if (tv) 11f else 6f))
        isFocusable = true; isClickable = true
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(4f) }
        addView(ImageView(this@YouTubeActivity).apply { setImageResource(icon); setColorFilter(Color.WHITE) },
            LinearLayout.LayoutParams(px(if (tv) 24f else 24f), px(if (tv) 24f else 24f)))
        addView(TextView(this@YouTubeActivity).apply {
            text = label; setTextColor(0xDDFFFFFF.toInt())
            textSize = if (tv) 16f else 10.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = if (tv) Gravity.START else Gravity.CENTER
            setPadding(if (tv) px(14f) else 0, if (tv) 0 else px(4f), 0, 0)
        })
        setOnClickListener { click() }
        styleRail(this, false)
    }

    private fun styleRail(v: LinearLayout, on: Boolean) {
        if (!tv) {
            // телефон — как нижнее меню YouTube: без подложки, выбранный раздел — белый и жирный
            v.background = null
            (v.tag as? Pair<*, *>)?.let { ic -> (v.getChildAt(0) as ImageView).setImageResource((if (on) ic.first else ic.second) as Int) }
            (v.getChildAt(0) as ImageView).setColorFilter(Color.WHITE)
            (v.getChildAt(1) as TextView).apply { setTextColor(if (on) Color.WHITE else 0xB3FFFFFF.toInt())
                typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT }
            return
        }
        val accent = ContextCompat.getColor(this, R.color.accent)
        val r = px(14f).toFloat()
        val n = GradientDrawable().apply { cornerRadius = r; setColor(if (on) (accent and 0x00FFFFFF) or 0x33000000 else 0) }
        val f = GradientDrawable().apply { cornerRadius = r; setColor(if (on) accent else 0x26FFFFFF); setStroke(px(2f), if (on) Color.WHITE else accent) }
        val icon = v.getChildAt(0) as ImageView
        val label = v.getChildAt(1) as TextView
        fun paint(focused: Boolean) {
            v.background = if (focused) f else n
            icon.setColorFilter(if (on && !focused) accent else Color.WHITE)
            label.setTextColor(if (on || focused) Color.WHITE else 0xB3FFFFFF.toInt())
            label.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
        paint(v.isFocused)
        v.setOnFocusChangeListener { _, has -> paint(has) }
    }

    private fun showKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search, 0)
    }

    private fun chip(text: String, click: () -> Unit) = TextView(this).apply {
        this.text = text; textSize = if (tv) 15f else 13.5f; setTextColor(Color.WHITE)
        setPadding(px(14f), px(7f), px(14f), px(7f)); isFocusable = true; isClickable = true
        setOnClickListener { click() }
        styleChip(this, false)
    }

    private fun styleChip(v: TextView, on: Boolean) {
        val accent = ContextCompat.getColor(this, R.color.accent)
        val n = pill(if (on) accent else 0x1FFFFFFF, 0)
        val f = pill(if (on) accent else 0x33FFFFFF, Color.WHITE)
        v.background = if (v.isFocused) f else n
        v.setOnFocusChangeListener { _, has -> v.background = if (has) f else n }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun cardFocus(v: View) {
        val accent = ContextCompat.getColor(this, R.color.accent)
        val base = v.background
        val ring = GradientDrawable().apply { cornerRadius = px(14f).toFloat(); setColor(0x14FFFFFF); setStroke(px(3f), accent) }
        v.setOnFocusChangeListener { _, f ->
            v.background = if (f) ring else base
            v.animate().scaleX(if (f) 1.04f else 1f).scaleY(if (f) 1.04f else 1f).setDuration(120).start()
            v.elevation = if (f) px(8f).toFloat() else 0f
        }
    }

    private fun round() = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height)
    }

    private fun rounded(r: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, px(r).toFloat())
    }

    private fun thumbOf(url: String): String? =
        Repo.bare(url).takeIf { it.startsWith("youtube:") }?.let { "https://i.ytimg.com/vi/${it.removePrefix("youtube:")}/mqdefault.jpg" }

    private fun time(s: Long): String = if (s <= 0) "" else if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

    private fun count(n: Long): String = when {
        n >= 1_000_000_000 -> String.format(java.util.Locale.US, "%.1f млрд", n / 1e9)
        n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f млн", n / 1e6)
        n >= 1_000 -> "${n / 1000} тыс."
        else -> n.toString()
    }.replace(".0 ", " ").replace('.', ',')

    private fun ago(ms: Long): String {
        if (ms <= 0) return ""
        val d = (System.currentTimeMillis() - ms) / 1000
        return when {
            d < 3600 -> "${maxOf(1, d / 60)} мин назад"
            d < 86400 -> "${d / 3600} ч назад"
            d < 86400 * 30 -> "${d / 86400} дн назад"
            d < 86400 * 365 -> "${d / 86400 / 30} мес назад"
            else -> "${d / 86400 / 365} г назад"
        }
    }
}
