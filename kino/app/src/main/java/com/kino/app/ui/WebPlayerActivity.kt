package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.AdBlock
import com.kino.app.data.Progress
import com.kino.app.data.Repo
import com.kino.app.data.Formats
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * Встроенный браузер сайта: блокировка рекламы (списки доменов + CSS + оверлеи + попапы),
 * оформление под приложение, скрытие элементов касанием, перехват видео в плеер VLC.
 */
class WebPlayerActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var full: FrameLayout
    private var chrome: WebChromeClient? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private var startHost = ""
    /** домен открытой страницы — для фонового потока (web.url там читать нельзя) */
    @Volatile private var pageHost = ""
    /** версия для компьютера на текущем сайте */
    private var desktop = false
    /** полноэкранный режим (без панели и системных строк) */
    private var fullMode = false
    private var lastBarToggle = 0L
    /** варианты качества, найденные в ответах сайта: подпись → ссылка */
    private val pageQualities = LinkedHashMap<String, String>()
    /** позиция видео на сайте в момент запуска (сек) */
    @Volatile private var siteTime = 0.0
    /** что последним ушло в плеер: (ключ прогресса, адрес потока, страница) */
    private var lastHandoff: Triple<String, String, String>? = null
    private var referer = ""
    private var block = true
    private var mode = "app"
    private var picking = false
    private var blockedCount = 0
    private var allowOnce: String? = null
    private var pageJs = ""
    /** Поиск названия на сайте (из «Новинок»). */
    private var searchQuery: String? = null
    private var searchDone = false
    private var searchTries = 0

    /** найденные видео: url → название */
    private val found = LinkedHashMap<String, String>()
    /** уже переданные в плеер (чтобы не открывать повторно) */
    private val handed = HashSet<String>()
    private var autoPlayer = true
    private val handoff = Runnable { handOff() }
    private val askHandoff = Runnable { askHandOff() }
    /** страница, где уже спросили (или отказались) — больше не спрашиваем */
    private var askedPage = ""
    private val askedStreams = HashSet<String>()
    private var askDialog: androidx.appcompat.app.AlertDialog? = null
    @Volatile private var lastTouch = 0L
    private val adLike = listOf("vast", "vpaid", "preroll", "midroll", "/ads", "advert", "banner", "promo", "reklama", "/ad/")

    private val modes = listOf("orig" to "Оригинал", "dark" to "Тёмная тема", "app" to "Как в Kino", "video" to "Только видео")

    private fun prefs() = getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun host() = baseHost(Uri.parse(web.url ?: "").host).ifEmpty { startHost }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_web)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val url = com.kino.app.data.Sites.moved(intent.getStringExtra("url") ?: run { finish(); return })
        referer = intent.getStringExtra("referer").orEmpty()
        // плеер Kino не смог показать поток этого сайта — смотрим на сайте, не перекидываем обратно
        if (intent.getBooleanExtra("stay", false)) {
            stayOnSite = true
            Toast.makeText(this, "Это видео идёт только в плеере сайта — нажмите ▶ на странице", Toast.LENGTH_LONG).show()
        }
        startHost = baseHost(Uri.parse(url).host)
        pageHost = startHost
        pageJs = runCatching { assets.open("kino.js").bufferedReader().readText() }.getOrDefault("")
        loadSiteSettings(startHost)
        autoPlayer = prefs().getBoolean("autoPlayer", true)

        web = findViewById(R.id.web)
        full = findViewById(R.id.fullscreen)
        val progress = findViewById<ProgressBar>(R.id.webProgress)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true) // окна перехватываем и блокируем в onCreateWindow
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = Play.UA // тот же UA, что у плеера — токены CDN совпадут
        }
        // быстрее показывать страницу: рисовать заранее и держать отрисовку важной для системы
        if (android.os.Build.VERSION.SDK_INT >= 23) web.settings.offscreenPreRaster = true
        if (android.os.Build.VERSION.SDK_INT >= 26) web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        web.setBackgroundColor(ContextCompat.getColor(this, R.color.bg))
        web.addJavascriptInterface(Bridge(), "KinoApp")
        web.addJavascriptInterface(object {
            @JavascriptInterface fun report(json: String, frame: String) { if (json.length < 200_000) runOnUiThread { epFrames[frame] = json } }
        }, "KinoEpBridge")
        web.setOnTouchListener { _, _ -> lastTouch = System.currentTimeMillis(); false }
        installStreamHook()

        web.webViewClient = object : com.kino.app.player.SafeWebClient({
            if (!isFinishing && !isDestroyed) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - goneAt > 60_000) {   // первый раз — открываем ту же страницу заново, а не выбрасываем на главную
                    web.url?.takeIf { it.startsWith("http") }?.let { intent.putExtra("url", it) }
                    recreate()
                } else { Toast.makeText(this, "Страница закрылась: устройству не хватило памяти", Toast.LENGTH_LONG).show(); finish() }
                goneAt = now
            }
        }) {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                val s = target.toString()
                if (target.scheme != "http" && target.scheme != "https") return true // intent://, market:// …
                if (request.isForMainFrame) {
                    val nh = baseHost(target.host)
                    val d = prefs().getBoolean("desk:$nh", prefs().getBoolean("webDesktop", false))
                    if (d != desktop) { desktop = d; applyUa(); updateDeskIcon() }
                }
                if (block && AdBlock.isAd(target, host())) { AdBlock.record(s); blocked(); return true }
                // ссылка на файл — сразу в плеер
                if (Formats.isVideo(target.path ?: "") || Formats.isAudio(target.path ?: "") || s.contains(".m3u8")) {
                    PlayerActivity.open(this@WebPlayerActivity, listOf(s), listOf(nameOf(s)), 0, referer = view.url.orEmpty())
                    return true
                }
                if (block && AdBlock.layer(AdBlock.L_REDIRECT) && request.isForMainFrame &&
                    baseHost(target.host) != host() && s != allowOnce) {
                    allowOnce = s
                    Toast.makeText(this@WebPlayerActivity, "Переход на другой сайт заблокирован. Нажмите ещё раз, чтобы открыть.", Toast.LENGTH_SHORT).show()
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                // шрифты с чужих сайтов (Google Fonts и т. п.) только тормозят первую отрисовку — свои шрифты сайта не трогаем
                if (block && !request.isForMainFrame && u.host?.let { h -> h.endsWith("fonts.googleapis.com") || h.endsWith("fonts.gstatic.com") || h.endsWith("use.typekit.net") } == true)
                    return WebResourceResponse("text/css", "utf-8", ByteArrayInputStream(ByteArray(0)))
                if (block && !request.isForMainFrame && AdBlock.isAd(u, pageHost)) {
                    AdBlock.record(u.toString())
                    runOnUiThread { blocked() }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                // настоящий «откуда» запроса (адрес плеера сайта) — без него сервер не отдаёт видео нашему плееру
                val us = u.toString().lowercase()
                if (us.contains(".m3u8") || us.contains(".mpd") || us.contains(".mp4"))
                    com.kino.app.player.StreamHeaders.note(u.toString(),
                        request.requestHeaders["Referer"] ?: request.requestHeaders["referer"]
                            ?: (request.requestHeaders["Origin"] ?: request.requestHeaders["origin"])?.let { "$it/" })
                // ВК Видео: поток идёт с okcdn/vkuser без расширения в адресе — распознаём сами
                val h = u.host.orEmpty()
                if (pageHost.contains("vk") && (h.endsWith("okcdn.ru") || h.contains("vkuser") || h.endsWith("mycdn.me"))) {
                    android.util.Log.i("KinoVK", "req $h${u.path} ? " + u.queryParameterNames.joinToString(","))
                    // целый файл (type=…, без диапазона байт) — VLC сыграет его напрямую
                    if (u.getQueryParameter("type") != null && u.getQueryParameter("bytes") == null && !us.contains("range=")) {
                        com.kino.app.player.StreamHeaders.note(u.toString(), "https://vkvideo.ru/")
                        sniff(u.toString(), force = true); return null
                    }
                }
                sniff(u.toString())
                // старый WebView (проекторы): скрипт в окно плеера сайта вставляем сами — иначе не узнать, где остановились
                // (и потоки без «.m3u8» в адресе на них иначе не найти; окна входа и проверки «не робот» не трогаем)
                if (!docStart && !request.isForMainFrame && request.method == "GET" && (request.requestHeaders["Accept"] ?: "").contains("text/html") &&
                    !isSearchEngine(pageHost) && !NO_INJECT.containsMatchIn(u.host.orEmpty()))
                    return runCatching { EpisodeDriver.injectFrame(request, hookJs) }.getOrNull()
                return null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!fullMode && !nextBoot) progress.visibility = View.VISIBLE
                found.clear(); handed.clear(); pageQualities.clear(); siteTime = 0.0; siteStream = null
                siteQualities = emptyList(); siteQualityNow = ""
                if (siteFull) setSiteFull(false)
                sitePlaying = false; siteEverPlayed = false; pagePlayer = false; pageTouch = lastTouch
                com.kino.app.Trail.add("web", "страница " + com.kino.app.Trail.link(url))
                web.removeCallbacks(handoff); web.removeCallbacks(askHandoff); updatePlayButton()
                val h = baseHost(Uri.parse(url ?: "").host)
                if (h.isNotEmpty()) { pageHost = h; loadSiteSettings(h); applyUa(); updateDeskIcon() }
                updateHeader()
            }

            override fun onPageCommitVisible(view: WebView, url: String?) = inject()

            // YouTube — одностраничный сайт: переход к ролику меняет адрес без загрузки страницы
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url != null && siteStream != null && url.substringBefore('#') != sitePage) siteStream = null   // другая серия без перезагрузки страницы
                if (url != null) { youtubeHandoff(url); vkHandoff(url) }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                progress.visibility = View.GONE
                inject(); updateHeader(); web.evaluateJavascript(MEDIA_JS, null)
                searchStep(url.orEmpty())
                capturePageImage(url.orEmpty())
                if (tv) { web.removeCallbacks(findPlayer); findTries = 0; web.postDelayed(findPlayer, 1200) }
                injectFocusRing()
                if (picking) web.evaluateJavascript("window.__kinoPick&&__kinoPick(true)", null)
            }
        }

        chrome = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) { progress.progress = p }
            override fun onReceivedTitle(view: WebView, title: String?) = updateHeader()

            // всплывающие окна (поп-андеры): не открываем; если это обычная ссылка — грузим в текущем окне
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (block && AdBlock.layer(AdBlock.L_POPUPS)) { AdBlock.record("popup"); blocked(); return false }
                val href = view.hitTestResult.extra
                if (href != null && href.startsWith("http")) view.loadUrl(href)
                return false
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { onHideCustomView(); return }
                customView = view; customCallback = callback
                full.addView(view, FrameLayout.LayoutParams(-1, -1))
                full.visibility = View.VISIBLE
                findViewById<View>(R.id.toolbar).visibility = View.GONE
                findViewById<View>(R.id.webProgress).visibility = View.GONE
                hideSystemUi(true)
            }

            override fun onHideCustomView() {
                full.removeAllViews(); full.visibility = View.GONE
                customCallback?.onCustomViewHidden()
                customView = null; customCallback = null
                setFull(fullMode)
            }
        }
        web.webChromeClient = chrome

        findViewById<ImageButton>(R.id.wBack).setOnClickListener { goBack() }
        findViewById<ImageButton>(R.id.wHome).setOnClickListener { goHome() }
        findViewById<ImageButton>(R.id.wShield).setOnClickListener { toggleBlock() }
        findViewById<ImageButton>(R.id.wDesk).setOnClickListener { toggleDesktop() }
        findViewById<ImageButton>(R.id.wFull).setOnClickListener { setFull(true) }
        findViewById<ImageButton>(R.id.wExitFull).apply {
            setOnClickListener { setFull(false) }
            setOnFocusChangeListener { v, f -> if (f) v.alpha = 1f else fadeExit() }
        }
        // панель прячется при прокрутке вниз и появляется при прокрутке вверх
        if (Build.VERSION.SDK_INT >= 23) web.setOnScrollChangeListener { _, _, y, _, oldY ->
            if (fullMode || siteFull || customView != null || !prefs().getBoolean("webAutoHide", true)) return@setOnScrollChangeListener
            val now = System.currentTimeMillis()
            if (now - lastBarToggle < 350) return@setOnScrollChangeListener
            val bar = findViewById<View>(R.id.toolbar)
            if (y - oldY > 14 && y > 120 && bar.visibility == View.VISIBLE) { bar.visibility = View.GONE; lastBarToggle = now }
            else if ((oldY - y > 14 || y < 40) && bar.visibility != View.VISIBLE) { bar.visibility = View.VISIBLE; lastBarToggle = now }
        }
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        applyUa()
        updateDeskIcon()
        if (prefs().getBoolean("webFull", false)) web.post { setFull(true) }
        findViewById<ImageButton>(R.id.wMore).setOnClickListener { moreMenu(it) }
        findViewById<ImageButton>(R.id.wStar).setOnClickListener { starPage() }
        // на узком экране место звезде уступает «Версия для компьютера»: она есть и в меню ⋮ («Вид страницы»)
        if (resources.configuration.screenWidthDp < 480) findViewById<View>(R.id.wDesk).visibility = View.GONE
        findViewById<TextView>(R.id.wPlay).setOnClickListener { playFound() }
        findViewById<TextView>(R.id.pickBar).setOnClickListener { setPicking(false) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        updateShield()
        val headers = if (referer.isNotBlank()) mapOf("Referer" to referer) else emptyMap()
        searchQuery = intent.getStringExtra("search")?.takeIf { it.isNotBlank() }
        var start = url
        searchQuery?.let { q ->
            val (u, known) = com.kino.app.data.SiteSearch.startUrl(this, url, q)
            start = u; searchDone = known
            Toast.makeText(this, if (known) "Ищу «$q»…" else "Ищу «$q» на сайте…", Toast.LENGTH_SHORT).show()
        }
        web.loadUrl(start, headers)
    }

    // ---------------- настройки сайта ----------------

    private fun loadSiteSettings(h: String) {
        val p = prefs()
        // поисковики (Яндекс, Google…) — без блокировщика и без запрета переходов: иначе страница пустая,
        // а переход на найденный сайт блокируется
        if (isSearchEngine(h)) { block = false; mode = "orig"; desktop = p.getBoolean("desk:$h", false); return }
        block = p.getBoolean("block:$h", p.getBoolean("block", true))
        mode = p.getString("mode:$h", null)
            ?: if (VIDEO_SITES.any { h == it || h.endsWith(".$it") }) "orig" else p.getString("webMode", "app")!!
        desktop = p.getBoolean("desk:$h", p.getBoolean("webDesktop", false))
    }

    // ---------------- версия для компьютера ----------------

    private fun applyUa() {
        val ua = if (desktop) Play.UA_DESKTOP else Play.UA
        if (web.settings.userAgentString != ua) web.settings.userAgentString = ua
        Play.currentUa = ua // плеер пойдёт за видео с тем же UA — токены CDN совпадут
    }

    private fun updateDeskIcon() {
        findViewById<ImageButton>(R.id.wDesk).apply {
            setImageResource(if (desktop) R.drawable.ic_computer else R.drawable.ic_phone)
            imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this@WebPlayerActivity, if (desktop) R.color.accent else R.color.text))
            contentDescription = if (desktop) "Версия для компьютера" else "Мобильная версия"
        }
    }

    private fun toggleDesktop() {
        desktop = !desktop
        prefs().edit().putBoolean("desk:${host()}", desktop).apply()
        applyUa(); updateDeskIcon()
        Toast.makeText(this, if (desktop) "Версия для компьютера" else "Мобильная версия", Toast.LENGTH_SHORT).show()
        val u = Uri.parse(web.url ?: "")
        val h = u.host.orEmpty()
        // мобильные поддомены (m.youtube.com, en.m.wikipedia.org) → полная версия
        val nh = when {
            desktop && h.startsWith("m.") -> "www." + h.removePrefix("m.")
            desktop && h.contains(".m.") -> h.replace(".m.", ".")
            else -> h
        }
        if (nh != h) web.loadUrl(u.buildUpon().authority(nh).build().toString()) else web.reload()
    }

    /** Подогнать страницу под ширину компьютера (если сайт сам не перестроился). */
    private fun desktopJs() = if (!desktop) "" else
        "(function(){var m=document.querySelector('meta[name=viewport]');" +
            "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}" +
            "if(m.content!=='width=1280')m.content='width=1280';})();"

    // ---------------- полный экран ----------------

    private fun setFull(on: Boolean) {
        fullMode = on
        prefs().edit().putBoolean("webFull", on).apply()
        val bar = findViewById<View>(R.id.toolbar)
        val exit = findViewById<ImageButton>(R.id.wExitFull)
        if (customView != null) { bar.visibility = View.GONE; exit.visibility = View.GONE; hideSystemUi(true); return }
        bar.visibility = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.webProgress).visibility = if (on) View.GONE else findViewById<View>(R.id.webProgress).visibility
        hideSystemUi(on)
        exit.visibility = if (on) View.VISIBLE else View.GONE
        if (on) { exit.alpha = 1f; fadeExit() }
    }

    private val fadeRunnable = Runnable { findViewById<View>(R.id.wExitFull).animate().alpha(0.3f).setDuration(400).start() }

    private fun fadeExit() {
        val exit = findViewById<View>(R.id.wExitFull)
        exit.removeCallbacks(fadeRunnable)
        exit.postDelayed(fadeRunnable, 2500)
    }

    private fun hides(h: String): MutableSet<String> = prefs().getStringSet("hide:$h", emptySet())!!.toMutableSet()

    private fun cfgJs(): String {
        val hide = JSONArray().apply { hides(host()).forEach { put(it) } }
        val on = block
        val css = if (on) JSONArray(AdBlock.cssFor(Uri.parse(web.url ?: "").host ?: host())) else JSONArray()
        return "window.__kinoCfg={block:$on,mode:'$mode',hide:$hide," +
            "smart:${on && AdBlock.layer(AdBlock.L_SMART)},gamb:${on && AdBlock.layer(AdBlock.L_GAMBLING)}," +
            "pop:${on && AdBlock.layer(AdBlock.L_POPUPS)},cos:${on && AdBlock.layer(AdBlock.L_COSMETIC)},css:$css};"
    }

    private fun inject() {
        if (!docStart && hookJs.isNotEmpty() && !isSearchEngine(pageHost)) web.evaluateJavascript(hookJs, null)
        if (pageJs.isEmpty()) return
        web.evaluateJavascript(desktopJs() + cfgJs() + "if(window.__kinoApply){__kinoApply()}else{" + pageJs + "}", null)
    }

    // ---------------- реклама ----------------

    private fun blocked() {
        blockedCount++
        findViewById<ImageButton>(R.id.wShield).contentDescription = "Заблокировано: $blockedCount"
    }

    private fun toggleBlock() {
        block = !block
        prefs().edit().putBoolean("block:${host()}", block).apply()
        updateShield()
        Toast.makeText(this, if (block) "Блокировка рекламы включена для ${host()}" else "Блокировка выключена для ${host()}", Toast.LENGTH_SHORT).show()
        web.reload()
    }

    private fun updateShield() {
        findViewById<ImageButton>(R.id.wShield).imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (block) R.color.green else R.color.text2))
    }

    // ---------------- оформление ----------------

    private fun chooseMode() {
        MaterialAlertDialogBuilder(this).setTitle("Вид страницы")
            .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), modes.indexOfFirst { it.first == mode }) { d, w ->
                d.dismiss()
                val old = mode
                mode = modes[w].first
                prefs().edit().putString("mode:${host()}", mode).apply()
                if (old == "video" || mode == "orig") web.reload() else inject()
            }.show()
    }

    private fun setPicking(on: Boolean) {
        picking = on
        findViewById<View>(R.id.pickBar).visibility = if (on) View.VISIBLE else View.GONE
        web.evaluateJavascript("window.__kinoPick&&__kinoPick($on)", null)
    }

    // ---------------- видео ----------------

    private val skipExt = setOf("ts", "m4s", "aac", "key", "vtt", "jpg", "png", "webp", "js", "css")

    /** Ловим потоки и файлы, которые запрашивает плеер сайта. */
    /**
     * Плееры сайтов (Alloha, Collaps, Kodik…) живут во вложенных окнах и часто берут плейлист адресом
     * без «.m3u8» или через служебный поток (Service Worker) — такие запросы обычный перехват не видит.
     * Поэтому во ВСЕ окна страницы ставим маленький скрипт: он замечает ответ «#EXTM3U» и сообщает адрес
     * и окно, откуда его просили (это и есть нужный серверу «Referer»).
     */
    private var hookJs = ""
    /** WebView сам ставит скрипт во вложенные окна (на старых — нет, см. shouldInterceptRequest) */
    @Volatile private var docStart = false

    private fun installStreamHook() {
        hookJs = """(function(){if(window.__kinoHook)return;window.__kinoHook=1;
function rep(u,t){try{if(t&&t.indexOf('#EXTM3U')>=0&&window.KinoApp)KinoApp.stream(String(u),location.href)}catch(e){}}
try{var o=XMLHttpRequest.prototype.open,s=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){this.__ku=u;return o.apply(this,arguments)};
XMLHttpRequest.prototype.send=function(){var x=this;x.addEventListener('load',function(){try{if(!x.responseType||x.responseType==='text')rep(x.responseURL||x.__ku,String(x.responseText).slice(0,64))}catch(e){}});return s.apply(this,arguments)};}catch(e){}
try{var f=window.fetch;if(f)window.fetch=function(){return f.apply(this,arguments).then(function(r){try{var ct=(r.headers.get('content-type')||'').toLowerCase();
if(/mpegurl|text|json|octet/.test(ct)&&!/video|audio|image|mp2t/.test(ct)){r.clone().text().then(function(t){rep(r.url,t.slice(0,64))}).catch(function(){})}}catch(e){}return r})}}catch(e){}
try{var lt=0;document.addEventListener('timeupdate',function(e){try{var v=e.target,n=Date.now();if(!v||v.tagName!=='VIDEO'||!window.KinoApp||!(v.duration>=180)||n-lt<2000)return;lt=n;
var j=KinoApp.siteTime(v.currentTime,v.duration);if(j>0)v.currentTime=j}catch(x){}},true)}catch(e){}
try{['playing','pause','ended'].forEach(function(n){document.addEventListener(n,function(e){try{var v=e.target;
if(v&&v.tagName==='VIDEO'&&window.KinoApp)KinoApp.siteState(n==='playing',v.duration||0)}catch(x){}},true)});
/* PlayerJS (Юпикс и многие другие) сам берёт низкое качество: один раз при старте ставим лучшее под экран.
   Команда api() есть не везде — тогда нажимаем пункт «Качество» в его же настройках ([fid] — разделы, [f2id] — варианты) */
var qn=0,qdone=0,qh=function(t){t=String(t).toLowerCase();var m=t.match(/(\d{3,4})/);return /4k/.test(t)?2160:/2k/.test(t)?1440:m?+m[1]:0},
qt=function(e){return (e.textContent||'').replace(/\s+/g,' ').trim()},
qpick=function(l,max){var b=-1,w=-1;l.forEach(function(t,i){var h=qh(t);if(!h)return;if(h<=max&&(b<0||h>qh(l[b])))b=i;if(w<0||h<qh(l[w]))w=i});return b<0?w:b},
qsay=function(l,t){if(window.KinoApp)KinoApp.siteQuality(JSON.stringify(l.filter(qh)),t)},
qset=function(max){var n=['player','playerInstance','playerjs'],p=null;n.forEach(function(k){var o=window[k];if(!p&&o&&typeof o.api==='function')p=o});
if(p){var l=p.api('qualities');if(typeof l==='string')l=l.split(',');l=Array.prototype.map.call(l||[],String);var b=qpick(l,max);if(b<0)return false;p.api('quality',b);qsay(l,l[b]);return true}
var box=document.querySelector('[id${"$"}="_settings"]');if(!box)return false;
var head=Array.prototype.filter.call(box.querySelectorAll('[fid]'),function(e){return /quality|качеств|якість|сапа/i.test(qt(e))})[0];if(!head)return false;
var now=qh(qt(head));if(!now&&!box.querySelector('[f2id]'))return false;
head.click();setTimeout(function(){try{var it=Array.prototype.filter.call(box.querySelectorAll('[f2id]'),function(e){return qh(qt(e))>0}),l=it.map(qt),b=qpick(l,max);if(b<0)return;if(qh(l[b])!==now)it[b].click();else{var bk=box.querySelector('[f2id="0"]');if(bk&&!qh(qt(bk)))bk.click()}qsay(l,l[b])}catch(x){}},200);return true},
qstart=function(){if(qdone||!window.KinoApp)return;var ok=false;try{ok=qset(KinoApp.siteMaxH())}catch(x){}if(ok)qdone=1;else if(qn++<15)setTimeout(qstart,1000)};
document.addEventListener('playing',function(e){try{if(e.target.tagName==='VIDEO'&&e.target.duration>=180&&!qdone&&!qn)qstart()}catch(x){}},true);
/* пока открыто меню Kino, всё вокруг видео (кнопки сайта) прозрачно */
var qbare=function(v,on){if(!document.getElementById('__kinoBare')){var st=document.createElement('style');st.id='__kinoBare';st.textContent='html.kino-bare [data-kino-ui]{opacity:0!important}';document.head.appendChild(st)}
if(on)for(var c=v;c&&c.parentElement&&c!==document.body;c=c.parentElement)Array.prototype.forEach.call(c.parentElement.children,function(x){if(x!==c&&x.tagName!=='STYLE'&&x.tagName!=='SCRIPT')x.setAttribute('data-kino-ui','')});
document.documentElement.classList.toggle('kino-bare',!!on)};
window.addEventListener('message',function(e){var d=e.data;if(!d||!d.__kino)return;if(d.__kino==='quality'){try{qset(d.v)}catch(x){}}var v=null,s=-1;
Array.prototype.forEach.call(document.querySelectorAll('video'),function(q){var a=q.offsetWidth*q.offsetHeight;if((q.currentSrc||q.src)&&a>s){v=q;s=a}});
try{if(v){if(d.__kino==='play'||(d.__kino==='toggle'&&v.paused)){var p=v.play();if(p&&p.catch)p.catch(function(){})}
else if(d.__kino==='pause'||d.__kino==='toggle')v.pause();
else if(d.__kino==='rate')v.playbackRate=d.v/100;
else if(d.__kino==='bare')qbare(v,d.v);
else if(d.__kino==='seekto'&&v.duration)v.currentTime=Math.max(0,Math.min(v.duration-1,d.v));
else if(d.__kino==='seek'&&v.duration)v.currentTime=Math.max(0,Math.min(v.duration-1,v.currentTime+d.v));
if(window.KinoApp&&d.__kino!=='bare'&&d.__kino!=='rate')KinoApp.siteInfo(v.currentTime,v.duration||0,v.paused)}}catch(x){}
Array.prototype.forEach.call(document.querySelectorAll('iframe'),function(f){try{f.contentWindow.postMessage(d,'*')}catch(x){}})})}catch(e){}
})();""" + EpisodeDriver.FRAME_EP_LAZY_JS + FROZEN_JS
        runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(web, hookJs, setOf("*")).also { docStart = true }
        }
        // запросы служебного потока сайта (Service Worker) — тоже проверяем
        if (android.os.Build.VERSION.SDK_INT >= 24) runCatching {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    sniff(request.url.toString()); return null
                }
            })
        }
    }

    private fun sniff(url: String, force: Boolean = false) {
        if (EpisodeDriver.isPreview(url)) return
        val lower = url.lowercase()
        val ext = Formats.ext(Uri.parse(url).lastPathSegment ?: "")
        if (EpisodeDriver.isSubFile(url)) {  // субтитры сайта — плеер Kino покажет кнопку «Субтитры»
            runOnUiThread { EpisodeDriver.rememberSub(web.url.orEmpty(), url) }
            return
        }
        if (ext in skipExt && !force) return
        val isStream = force || lower.contains(".m3u8") || lower.contains(".mpd") || ext in Formats.video || ext in Formats.audio
        if (!isStream) return
        runOnUiThread {
            if (found.containsKey(url)) return@runOnUiThread
            com.kino.app.Trail.add("web", "поток " + com.kino.app.Trail.link(url) + " · от " +
                com.kino.app.Trail.link(com.kino.app.player.StreamHeaders.referer(url, "")))
            // сервер когда-то отдавал зашифрованное — проверяем именно этот поток, старой отметке не верим
            if (com.kino.app.player.SiteOnly.known(this, url)) { recheck(url); return@runOnUiThread }
            found[url] = nameOf(url)
            updatePlayButton()
            // видео на сайте запустилось — переносим поток в наш плеер
            val userStarted = System.currentTimeMillis() - lastTouch < 15_000
            if (autoPlayer && !stayOnSite && userStarted && url !in handed && adLike.none { lower.contains(it) }) {
                web.removeCallbacks(askHandoff)
                web.postDelayed(askHandoff, 900) // ждём master-плейлист / все варианты
            }
        }
    }

    private var lastYt = ""
    private var ytQuietUntil = 0L

    /** Открыли ролик на сайте YouTube — играем его в плеере Kino (с лентой похожих), страницу возвращаем назад. */
    private fun youtubeHandoff(url: String) {
        if (stayOnSite || !com.kino.app.player.YouTube.isYoutube(url)) return
        if (!Regex("""youtube\.com/(watch\?|shorts/|live/)|youtu\.be/""").containsMatchIn(url)) return
        if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean("yt_player", true)) return
        val key = com.kino.app.data.Repo.bare(url)
        if (key == lastYt || System.currentTimeMillis() < ytQuietUntil) return
        lastYt = key
        web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){try{v.pause()}catch(e){}})", null)
        startActivity(Intent(this, OpenLinkActivity::class.java).putExtra("url", url))
        // вернувшись из плеера — снова на списке роликов
        web.postDelayed({
            ytQuietUntil = System.currentTimeMillis() + 3000 // «назад» может попасть на прошлый ролик — его не открываем
            if (web.canGoBack()) web.goBack()
            lastYt = ""
        }, 1500)
    }

    private var lastVk = ""
    private var vkQuietUntil = 0L

    /** Открыли ролик на ВК Видео — играем его в плеере Kino, страницу возвращаем на список. */
    private fun vkHandoff(url: String): Boolean {
        if (stayOnSite || !com.kino.app.player.VkVideo.isVk(url)) return false
        if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean("vk_player", true)) return false
        val id = com.kino.app.player.VkVideo.videoId(url) ?: return false
        if (id == lastVk || System.currentTimeMillis() < vkQuietUntil) return id == lastVk
        lastVk = id
        val page = "https://vkvideo.ru/video$id"
        // ссылки на видео просим у сайта прямо со страницы (её куки и защита) — так же, как делает сам ВК
        var opened = false
        fun open(n: Int) {
            if (opened) return
            opened = true; vkReady.remove(id)
            if (n <= 0) {
                // ссылки со страницы не достались — ролик играет на сайте, а как только видео пойдёт, Kino перенесёт его в плеер
                lastTouch = System.currentTimeMillis()
                Toast.makeText(this, "ВК Видео: включаю на сайте, затем перенесу в плеер Kino", Toast.LENGTH_SHORT).show()
                return
            }
            web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){try{v.pause()}catch(e){}})", null)
            web.evaluateJavascript("""(function(){var a=document.querySelector('a[href*="video$id"][aria-label],a[href*="video$id"][title]');
                return (a&&(a.getAttribute('aria-label')||a.title))||document.title||''})()""") { raw ->
                val t = runCatching { org.json.JSONArray("[$raw]").optString(0) }.getOrDefault("")
                    .replace(Regex("""\s*[|—-]\s*(VK|ВК)\s*(Видео|Video)?\s*$""", RegexOption.IGNORE_CASE), "").trim()
                    .ifBlank { "ВК Видео" }
                PlayerActivity.open(this, listOf(page), listOf(t), 0, referer = page)
                web.postDelayed({
                    vkQuietUntil = System.currentTimeMillis() + 3000
                    if (Regex("""(video|clip)-?\d+_\d+""").containsMatchIn(web.url.orEmpty()) && web.canGoBack()) web.goBack()
                    lastVk = ""
                }, 1500)
            }
        }
        vkReady[id] = { n -> open(n) }
        web.evaluateJavascript("""(function(){try{fetch('/al_video.php?act=show',{method:'POST',credentials:'include',
            headers:{'X-Requested-With':'XMLHttpRequest','Content-Type':'application/x-www-form-urlencoded'},
            body:'act=show&al=1&video=$id'}).then(function(r){return r.text()})
            .then(function(t){KinoApp.vkData('$id',t)}).catch(function(e){KinoApp.vkData('$id','')})}catch(e){KinoApp.vkData('$id','')}})()""", null)
        web.postDelayed({ open(0) }, 3000)   // сайт не ответил — пусть играет на сайте
        return true
    }

    private val vkReady = HashMap<String, (Int) -> Unit>()

    /** не переносить видео в плеер Kino (он уже не справился с этим сайтом) */
    private var stayOnSite = false

    /**
     * Видео на сайте запустилось — спрашиваем, открыть ли в плеере Kino (не перекидываем сами:
     * на странице поиска или превью это часто не то видео).
     */
    private fun askHandOff() {
        if (isFinishing || found.isEmpty() || askDialog?.isShowing == true) return
        val page = web.url.orEmpty()
        // та же страница — спрашиваем снова, если появился НОВЫЙ поток (на сайтах с сериями на одной странице
        // адрес не меняется, и раньше после первой-второй серии предложение «в плеер» больше не появлялось)
        val fresh = found.keys.filter { it !in handed && adLike.none { a -> it.lowercase().contains(a) } }
        if (fresh.isEmpty()) return
        if (page == askedPage && fresh.all { it in askedStreams }) return
        // поток зашифрован для плеера сайта — не предлагаем то, что не сработает
        val m3u = fresh.firstOrNull { it.lowercase().contains(".m3u8") }
        if (m3u != null && m3u !in checkedStreams) {
            val ref = com.kino.app.player.StreamHeaders.referer(m3u, page)
            Thread {
                val enc = com.kino.app.player.SiteOnly.check(m3u, ref)
                runOnUiThread {
                    checkedStreams += m3u
                    if (isFinishing || web.url != page) return@runOnUiThread
                    if (enc) { com.kino.app.player.SiteOnly.mark(this, m3u); siteOnly(m3u) }
                    askHandOff()
                }
            }.start()
            return
        }
        askedStreams += found.keys
        // страница результатов поиска — там играют превью и трейлеры, не спрашиваем
        if (searchQuery != null || Regex("""(?i)[?&/](q|query|search|story|s|do=search|k)=|/search""").containsMatchIn(page)) return
        askedPage = page
        val title = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: "Видео"
        askDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Открыть в плеере Kino?")
            .setMessage(title + (if (pageQualities.size > 1) "\nКачеств: ${pageQualities.size}" else ""))
            .setPositiveButton("Открыть") { _, _ -> handOff() }
            .setNegativeButton("Смотреть на сайте") { _, _ -> handed += found.keys }
            .show()
        askDialog?.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus()
    }

    // ---------- видео, которое идёт только в плеере сайта ----------
    private val checkedStreams = HashSet<String>()
    /** поток, который сейчас играет плеер сайта (null — обычный сайт) */
    @Volatile private var siteStream: String? = null
    private var sitePage = ""
    /** куда перемотать видео сайта, мс (один раз) */
    @Volatile private var siteJump = 0L
    private var siteTold = false

    private val rechecking = HashSet<String>()

    private fun recheck(url: String) {
        if (!rechecking.add(url)) return
        val page = web.url.orEmpty()
        val ref = com.kino.app.player.StreamHeaders.referer(url, page)
        Thread {
            val enc = com.kino.app.player.SiteOnly.probe(url, ref)
            runOnUiThread {
                rechecking -= url
                if (isFinishing || web.url.orEmpty() != page) return@runOnUiThread
                com.kino.app.Trail.add("web", "проверка потока: " + when (enc) { true -> "зашифрован"; false -> "обычный"; null -> "нет ответа" })
                if (enc != false) { siteOnly(url); return@runOnUiThread }
                com.kino.app.player.SiteOnly.unmark(this, url)
                checkedStreams += url
                found[url] = nameOf(url); updatePlayButton()
                // пришли сюда смотреть (из истории или плеера) — поток обычный, сразу возвращаем в плеер Kino (один раз за 3 минуты)
                val now = System.currentTimeMillis()
                if (stayOnSite && autoPlayer && now - (backToPlayer[page] ?: 0L) > 180_000) {
                    backToPlayer[page] = now; stayOnSite = false; handOff()
                } else if (autoPlayer && !stayOnSite && now - lastTouch < 15_000) { web.removeCallbacks(askHandoff); web.postDelayed(askHandoff, 300) }
            }
        }.start()
    }

    // ---------- ТВ: плеер сайта во весь экран, управление пультом ----------
    // Плеер сайта живёт в чужом окне (iframe): стрелками до его кнопки ▶ не добраться. Поэтому растягиваем его на экран,
    // нажимаем сами, а ОК и стрелки передаём командами скрипту внутри окна (см. hookJs, «message»).

    private val tv by lazy { isTv(this) }
    private var siteFull = false
    @Volatile private var sitePlaying = false
    @Volatile private var siteEverPlayed = false
    /** на странице есть окно плеера — кнопка «▶ Смотреть» */
    private var pagePlayer = false
    private var pageTouch = 0L
    private var findTries = 0
    private var bootTries = 0
    private var siteToast: Toast? = null
    private var reloadedFor: String? = null

    private val findPlayer = object : Runnable {
        override fun run() {
            if (isFinishing || siteFull) return
            web.evaluateJavascript(PLAYER_JS.replace("__ACT__", "find")) { r ->
                if (isFinishing || siteFull) return@evaluateJavascript
                if (r?.contains("ok") == true) {
                    pagePlayer = true; updatePlayButton()
                    com.kino.app.Trail.add("web", "найдено окно плеера, stay=$stayOnSite")
                    // пришли смотреть — включаем сами; сайту нужно время: сначала он может пересоздать окно плеера
                    if (stayOnSite || nextBoot) web.postDelayed({ if ((stayOnSite || nextBoot) && pagePlayer && !siteFull && !isFinishing) startSiteFull() }, 3000)
                    else if (lastTouch == pageTouch) findViewById<View>(R.id.wPlay).let { it.requestFocus() || it.requestFocusFromTouch() }   // ничего ещё не нажимали
                } else if (++findTries < 8) web.postDelayed(this, 1500)
                else endBoot(true)
            }
        }
    }

    private fun startSiteFull() {
        bootTries = 0
        setSiteFull(true)
        web.removeCallbacks(siteBoot); web.postDelayed(siteBoot, 1200)
    }

    private fun setSiteFull(on: Boolean) {
        if (siteFull == on) return
        siteFull = on
        web.removeCallbacks(siteBoot)
        web.evaluateJavascript(PLAYER_JS.replace("__ACT__", if (on) "on" else "off"), null)
        findViewById<View>(R.id.toolbar).visibility = if (on || fullMode || nextBoot) View.GONE else View.VISIBLE
        findViewById<View>(R.id.wExitFull).visibility = if (!on && fullMode) View.VISIBLE else View.GONE
        if (on) findViewById<View>(R.id.webProgress).visibility = View.GONE
        hideSystemUi(on || fullMode || nextBoot)
        if (!on) { bar?.hide(); siteCmd("bare", 0) }
        if (on) web.requestFocus()
        com.kino.app.Trail.add("web", if (on) "плеер сайта во весь экран" else "плеер сайта: обратно на страницу")
    }

    /** Нажать ▶ в окне плеера: часто нужно дважды (сначала заставка, потом сам плеер). */
    private val siteBoot = object : Runnable {
        override fun run() {
            if (!siteFull || isFinishing || siteEverPlayed) return
            // ни потока, ни видео — окно плеера не загрузилось: один раз обновляем страницу
            if (bootTries == 4 && siteStream == null && !sitePlaying && reloadedFor != web.url) {
                reloadedFor = web.url
                com.kino.app.Trail.add("web", "плеер сайта пуст — обновляю страницу")
                nextBoot = true   // после обновления включится само
                web.reload(); return
            }
            if (bootTries++ >= 6) {
                com.kino.app.Trail.add("web", "плеер сайта не запустился после нажатий")
                endBoot(false)
                Toast.makeText(this@WebPlayerActivity, "Видео не запускается само. ОК — нажать ещё раз, «Назад» — на страницу", Toast.LENGTH_LONG).show()
                return
            }
            // сайт мог пересоздать окно плеера — тогда растягиваем новое и нажимаем уже в нём
            web.evaluateJavascript(PLAYER_JS.replace("__ACT__", "on")) { r ->
                if (siteFull && !isFinishing && !siteEverPlayed && r?.contains("ok") == true)
                    web.postDelayed({ if (siteFull && !siteEverPlayed && !sitePlaying) tapCenter() }, 300)
            }
            web.postDelayed(this, 5000)
        }
    }

    private fun tapCenter() {
        val t = android.os.SystemClock.uptimeMillis(); val x = web.width / 2f; val y = web.height / 2f
        com.kino.app.Trail.add("web", "нажатие ▶ в плеере сайта")
        for ((a, dt) in listOf(android.view.MotionEvent.ACTION_DOWN to 0L, android.view.MotionEvent.ACTION_UP to 60L)) {
            val e = android.view.MotionEvent.obtain(t, t + dt, a, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
            web.dispatchTouchEvent(e); e.recycle()
        }
    }

    private fun siteCmd(cmd: String, sec: Int = 0) =
        web.evaluateJavascript("window.postMessage({__kino:'$cmd',v:$sec},'*')", null)

    // ---------- меню поверх плеера сайта и переключение серий ----------

    private var bar: SiteBar? = null
    /** открываем страницу другой серии: как загрузится — сразу снова во весь экран */
    private var nextBoot = false
    /** «ОК» нажат и ещё не отпущен: меню открылось этим же нажатием, кнопке в нём его не отдаём */
    private var okHeld = false

    private fun siteBar() = bar ?: SiteBar(this, full.parent as FrameLayout) { cmd, x ->
        when (cmd) {
            "hidden" -> { if (webPlaying || !siteFull) siteCmd("bare", 0); if (siteFull) web.requestFocus() }   // на паузе кнопки сайта не показываем
            "close" -> { bar?.hide(); goBack() }
            "speed" -> pickSpeed()
            "prev" -> siteEpisode(-1)
            "next" -> siteEpisode(1)
            "quality" -> pickQuality()
            "page" -> { setSiteFull(false); updatePlayButton(); findViewById<View>(R.id.wPlay).takeIf { it.visibility == View.VISIBLE }?.requestFocus() }
            else -> siteCmd(cmd, x)
        }
    }.also { bar = it }

    /** качества плеера сайта и какое включено (пусто — плеер выбирать не даёт) */
    private var siteQualities = emptyList<String>()
    private var siteQualityNow = ""

    private fun siteMax(): Int {
        val picked = prefs().getInt("siteQualityH", 0)
        if (picked > 0) return picked
        val dm = resources.displayMetrics
        @Suppress("DEPRECATION") val screen = if (android.os.Build.VERSION.SDK_INT >= 23) windowManager.defaultDisplay.mode.let { minOf(it.physicalWidth, it.physicalHeight) }
            else minOf(dm.widthPixels, dm.heightPixels)
        return screen.coerceAtLeast(720)
    }

    private fun pickQuality() {
        fun h(t: String) = if (t.contains("4k", true)) 2160 else if (t.contains("2k", true)) 1440 else Regex("\\d{3,4}").find(t)?.value?.toInt() ?: 0
        val l = siteQualities.sortedByDescending { h(it) }
        if (l.isEmpty()) { Toast.makeText(this, "Этот плеер не даёт выбрать качество", Toast.LENGTH_SHORT).show(); return }
        val auto = prefs().getInt("siteQualityH", 0) == 0
        MaterialAlertDialogBuilder(this).setTitle("Качество")
            .setSingleChoiceItems((listOf("Лучшее для экрана") + l).toTypedArray(), if (auto) 0 else l.indexOf(siteQualityNow) + 1) { d, w ->
                prefs().edit().putInt("siteQualityH", if (w == 0) 0 else h(l[w - 1])).apply()
                siteCmd("quality", siteMax()); d.dismiss(); bar?.keep()
            }.show()
    }

    /** скорость в плеере сайта: держится и на следующих сериях, пока открыт этот экран */
    private var siteRate = 1f

    private fun pickSpeed() {
        val l = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        MaterialAlertDialogBuilder(this).setTitle("Скорость")
            .setSingleChoiceItems(l.map { "${it}×" }.toTypedArray(), l.indexOf(siteRate)) { d, w ->
                siteRate = l[w]; siteCmd("rate", (siteRate * 100).toInt()); bar?.speed(siteRate); d.dismiss(); bar?.keep()
            }.show()
    }

    private fun openBar() {
        siteToast?.cancel()
        siteCmd("bare", 1)   // кнопки сайта под нашими не нужны
        siteBar().run { show(siteName().replace(Regex("(?i)\\s+смотреть\\s.*$"), ""), host()); episodes(null, null, host()); quality(siteQualityNow); speed(siteRate) }
        around { p, n -> bar?.episodes(p?.label, n?.label, host()) }
    }

    /** Соседняя серия: своя страница (href) или кнопка в списке — на странице либо в окне плеера (frame). */
    private class Near(val label: String, val href: String, val frame: String = "", val index: Int = -1, val season: Int = -1)

    /** Предыдущая и следующая серии: сначала ссылки на странице («7 серия →»), иначе — список серий. */
    private fun around(cb: (Near?, Near?) -> Unit) {
        val at = web.url
        epFrames.clear()
        web.evaluateJavascript("window.postMessage({kino:'scan'},'*')", null)
        web.evaluateJavascript(NEAR_JS) { r ->
            val o = runCatching { JSONObject(org.json.JSONTokener(r).nextValue().toString()) }.getOrNull()
            fun near(k: String) = o?.optJSONObject(k)?.let { x -> Near(x.optString("t"), x.optString("h")) }?.takeIf { it.href.startsWith("http") }
            val p = near("p"); val n = near("n")
            if (isFinishing) return@evaluateJavascript
            if (p != null || n != null || o?.optBoolean("me") == true) { cb(p, n); return@evaluateJavascript }
            web.postDelayed({
                if (isFinishing || web.url != at) return@postDelayed
                web.evaluateJavascript(EpisodeDriver.FIND_JS) { t ->
                    val top = runCatching { org.json.JSONTokener(t).nextValue().toString() }.getOrNull()
                    val l = (listOf("" to top) + epFrames.map { it.key to it.value }).firstNotNullOfOrNull { (f, j) -> fromList(f, j) }
                    cb(l?.first, l?.second)
                }
            }, 450)
        }
    }

    private fun fromList(frame: String, json: String?): Pair<Near?, Near?>? = runCatching {
        val es = JSONObject(json!!).getJSONArray("eps")
        val all = (0 until es.length()).map { es.getJSONObject(it) }
        val i = all.indexOfFirst { it.optBoolean("a") }
        if (all.size < 2 || i < 0) return null
        fun at(k: Int) = all.getOrNull(k)?.let { Near(it.optString("t"), it.optString("h"), frame, it.optInt("i"), it.optInt("s", -1)) }
        at(i - 1) to at(i + 1)
    }.getOrNull()

    /** Включить соседнюю серию (меню, гарнитура). */
    private fun siteEpisode(dir: Int, none: (() -> Unit)? = null) {
        if (nextBoot) return   // уже открываем
        around { p, n ->
            val e = if (dir > 0) n else p
            com.kino.app.Trail.add("серии", "на сайте ${if (dir > 0) "следующая" else "предыдущая"}: ${e?.label ?: "нет"}")
            android.util.Log.i("KinoEp", "site ${if (dir > 0) "next" else "prev"}: ${e?.label} ${e?.href}")
            when {
                e == null -> none?.invoke() ?: Toast.makeText(this, if (dir > 0) "Следующей серии на сайте нет" else "Предыдущей серии на сайте нет", Toast.LENGTH_SHORT).show()
                e.href.isNotBlank() -> {
                    if (siteFull) {
                        nextBoot = true
                        siteCmd("pause"); bar?.hide(); siteBar().cover("Открываю: ${e.label}…")
                        web.removeCallbacks(bootLimit); web.postDelayed(bootLimit, 45_000)
                    }
                    web.loadUrl(e.href)
                }
                else -> {
                    bar?.hide()
                    val f = JSONObject.quote(e.frame)
                    fun click(kind: String, i: Int) = web.evaluateJavascript(if (e.frame.isEmpty())
                        "(function(){var x=document.querySelector('[data-kino-$kind=\"$i\"]');if(x)x.click()})()"
                        else "(function(){var d={kino:'$kind',i:$i,frame:$f};document.querySelectorAll('iframe').forEach(function(x){try{x.contentWindow.postMessage(d,'*')}catch(e){}})})()", null)
                    Toast.makeText(this, e.label, Toast.LENGTH_SHORT).show()
                    if (siteFull) { siteEverPlayed = false; siteStream = null; bootTries = 0; web.removeCallbacks(siteBoot); web.postDelayed(siteBoot, 4000) }
                    click("ep", e.index)
                }
            }
        }
    }

    private val bootLimit = Runnable { endBoot(false) }

    /** Страница серии открылась (или не вышло): убрать чёрный экран с надписью. */
    private fun endBoot(failed: Boolean) {
        if (!nextBoot) return
        nextBoot = false
        web.removeCallbacks(bootLimit)
        bar?.cover(null)
        if (!siteFull) { hideSystemUi(fullMode); findViewById<View>(R.id.toolbar).visibility = if (fullMode) View.GONE else View.VISIBLE }
        if (failed) Toast.makeText(this, "На странице серии не нашёлся плеер", Toast.LENGTH_LONG).show()
    }

    /** Пульт, пока плеер сайта во весь экран. Выход — только «Назад» и «Домой». */
    private fun siteKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || e.keyCode == KeyEvent.KEYCODE_SPACE
        if (ok && okHeld) { if (!down) okHeld = false; return true }
        bar?.takeIf { it.shown }?.let { return it.key(e) }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE ->
                if (down && e.repeatCount == 0) {
                    okHeld = true
                    if (siteEverPlayed || sitePlaying) { openBar(); siteCmd("pause") } else tapCenter()
                }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) siteCmd("seek", if (e.repeatCount > 0) -30 else -10)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) siteCmd("seek", if (e.repeatCount > 0) 30 else 10)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (!down) openBar()   // меню без паузы
            else -> return false
        }
        return true
    }

    private fun siteOnly(url: String) {
        found.remove(url); updatePlayButton()
        if (siteStream == url) return
        val page = web.url.orEmpty()
        if (!page.startsWith("http")) return
        val name = siteName()
        val first = siteStream == null
        sitePage = page.substringBefore('#')
        if (first) {
            val at = intent.getLongExtra("startAt", -1L); intent.removeExtra("startAt")   // только для первой серии
            siteJump = if (at >= 0) at else Repo.savedPosition(url, name, page)?.takeIf { !it.watched && it.position > 5000 }?.position ?: 0L
        }
        siteStream = url
        Repo.touchRecent(url, name, page)
        if (!siteTold && !stayOnSite) Toast.makeText(this, "Это видео идёт только в плеере сайта — смотрите здесь", Toast.LENGTH_LONG).show()
        com.kino.app.Trail.add("web", "поток только для плеера сайта: " + com.kino.app.Trail.link(url))
        if (tv && pagePlayer && !siteFull) startSiteFull()
        siteTold = true
    }

    private fun siteName() = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: host()

    private fun saveSitePos(url: String, sec: Double, dur: Double) {
        if (siteStream != url || sec < 5) return
        val pos = (sec * 1000).toLong(); val len = (dur * 1000).toLong(); val now = System.currentTimeMillis()
        Repo.progressKeys(url, siteName(), sitePage).forEach { k ->
            Repo.progress.getOrPut(k) { Progress() }.apply { position = pos; duration = len; time = now; watched = Repo.seen(pos, len) }
        }
        if (now - siteSavedAt > 10_000) { siteSavedAt = now; Repo.saveProgress() }
    }
    private var siteSavedAt = 0L

    private val epFrames = LinkedHashMap<String, String>()

    /**
     * Какая серия выбрана на странице прямо сейчас — в название видео: «Сериал · 1 сезон, 25 серия».
     * Потом страницу открывает уже плеер, и сайт может отметить на ней другую серию.
     */
    private fun withEpisode(title: String, go: (String) -> Unit) {
        epFrames.clear()
        web.evaluateJavascript("window.postMessage({kino:'scan'},'*')", null)
        web.postDelayed({
            if (isFinishing) return@postDelayed
            web.evaluateJavascript(EpisodeDriver.FIND_JS) { r ->
                val top = runCatching { org.json.JSONTokener(r).nextValue().toString() }.getOrNull()
                val e = EpisodeDriver.activeOn(top) ?: epFrames.values.firstNotNullOfOrNull { EpisodeDriver.activeOn(it) }
                // у серии своя страница — её заголовок точнее отметки в списке
                val own = com.kino.app.data.Repo.epTag(title) != null && e?.third != true
                val name = if (e == null || own) title else EpisodeDriver.fullName(title, e.first, e.second)
                com.kino.app.Trail.add("серии", "на странице выбрана «${e?.first} ${e?.second}», название «$name»")
                android.util.Log.i("KinoEp", "handoff name «$name»")
                go(name)
            }
        }, 450)
    }

    private fun handOff() {
        val fresh = found.keys.filter { it !in handed && adLike.none { a -> it.lowercase().contains(a) } }
        if (fresh.isEmpty() || isFinishing) return
        val url = fresh.firstOrNull { it.lowercase().contains(".m3u8") }
            ?: fresh.firstOrNull { it.lowercase().contains(".mpd") } ?: fresh.first()
        handed += found.keys
        // остановить плеер сайта
        web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(v){try{v.pause()}catch(e){}})", null)
        val title = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: nameOf(url)
        val key = playKey(url)
        rememberSitePosition(key)
        lastHandoff = Triple(key, url, web.url.orEmpty())
        Toast.makeText(this, if (key != url) "Открываю в плеере Kino · качеств: ${pageQualities.size}" else "Открываю в плеере Kino", Toast.LENGTH_SHORT).show()
        val page = web.url.orEmpty()
        withEpisode(title) { PlayerActivity.open(this, listOf(key), listOf(it), 0, referer = page) }
    }

    /** Если сайт отдал список качеств — играем его («[1080p]…,[720p]…»), иначе — сам поток. */
    private fun playKey(url: String): String {
        if (pageQualities.size < 2) return url
        return pageQualities.entries.joinToString(",") { "[${it.key}]${it.value}" }
    }

    /** Сайт уже помнил позицию (досмотреть) — плеер Kino начнёт с неё. */
    private fun rememberSitePosition(key: String) {
        val ms = (siteTime * 1000).toLong()
        if (ms < 5000) return
        val p = Repo.progress.getOrPut(key) { Progress() }
        if (!p.watched && p.position < ms) { p.position = ms; Repo.saveProgress() }
    }

    /** Вернулись из плеера — отдаём позицию видео сайта, чтобы его история тоже обновилась. */
    private fun syncBackToSite() {
        val (key, url, page) = lastHandoff ?: return
        if (web.url != page) return
        val p = Repo.progress[key] ?: return
        val sec = if (p.watched && p.duration > 0) p.duration / 1000.0 - 1 else p.position / 1000.0
        if (sec <= 1) return
        web.evaluateJavascript("window.__kinoSync&&__kinoSync(${JSONObject.quote(url)},$sec)", null)
    }

    /** Скачать видео со страницы: выбор качества, если сайт их отдал. */
    private fun downloadFromPage() {
        val title = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: host()
        val page = web.url.orEmpty()
        val opts: List<Pair<String, String>> = when {
            pageQualities.isNotEmpty() -> pageQualities.entries.map { it.key to it.value }
            else -> found.entries.filter { e -> adLike.none { e.key.lowercase().contains(it) } }.map { it.value to it.key }
        }
        if (opts.isEmpty()) {
            Toast.makeText(this, "Видео не найдено — запустите его на странице и попробуйте снова", Toast.LENGTH_LONG).show(); return
        }
        if (opts.size == 1) { com.kino.app.player.DownloadService.start(this, opts[0].second, title, page); return }
        MaterialAlertDialogBuilder(this).setTitle("Что скачать")
            .setItems(opts.map { it.first + "\n" + (Uri.parse(it.second).host ?: "") }.toTypedArray()) { _, w ->
                val label = opts[w].first
                com.kino.app.player.DownloadService.start(this, opts[w].second,
                    if (pageQualities.isNotEmpty()) "$title [$label]" else title, page)
            }.show()
    }

    private fun updatePlayButton() {
        val b = findViewById<TextView>(R.id.wPlay)
        val site = found.isEmpty() && pagePlayer   // поток ещё не найден, но плеер на странице есть (ТВ)
        b.visibility = if (found.isEmpty() && !site) View.GONE else View.VISIBLE
        b.text = if (site) "▶ Смотреть" else if (found.size > 1) "▶ В плеер (${found.size})" else "▶ В плеер"
    }

    private fun playFound() {
        val list = found.entries.toList()
        if (list.isEmpty()) { if (pagePlayer) startSiteFull(); return }
        val page = web.url.orEmpty()
        val title = web.title.orEmpty()
        if (list.size == 1 || pageQualities.size > 1) {
            val key = playKey(list[0].key)
            rememberSitePosition(key)
            lastHandoff = Triple(key, list[0].key, page)
            withEpisode(title.ifBlank { list[0].value }) { PlayerActivity.open(this, listOf(key), listOf(it), 0, referer = page) }; return
        }
        // master-плейлист обычно первый .m3u8; показываем всё
        MaterialAlertDialogBuilder(this).setTitle("Найдено видео")
            .setItems(list.map { it.value + "\n" + Uri.parse(it.key).host }.toTypedArray()) { _, w ->
                PlayerActivity.open(this, list.map { it.key }, list.map { it.value }, w, referer = page)
            }.show()
    }

    /** Закрепить текущую страницу плиткой на главной Kino (закладки, «досмотреть», раздел сайта…). */
    private fun pinPage() {
        val url = web.url ?: return
        val existing = com.kino.app.data.Sites.all(this).firstOrNull { it.url == url }
        val d = resources.displayMetrics.density
        val name = android.widget.EditText(this).apply {
            setSingleLine(); hint = "Название плитки"
            setText(existing?.name ?: web.title?.substringBefore(" — ")?.substringBefore(" | ")?.take(40).orEmpty())
        }
        val box = android.widget.FrameLayout(this).apply { setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0); addView(name) }
        val b = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Закрепить на главной" else "Плитка на главной")
            .setMessage(Uri.parse(url).host.orEmpty() + Uri.parse(url).path.orEmpty())
            .setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val n = name.text.toString().trim().ifBlank { Uri.parse(url).host.orEmpty() }
                com.kino.app.data.Sites.put(this, com.kino.app.data.Sites.Site(n, url, true), existing?.url)
                Toast.makeText(this, "Плитка «$n» — на главной Kino в ряду «Сайты»", Toast.LENGTH_SHORT).show()
            }
        if (existing != null) b.setNeutralButton("Открепить") { _, _ ->
            com.kino.app.data.Sites.remove(this, url)
            Toast.makeText(this, "Откреплено", Toast.LENGTH_SHORT).show()
        }
        b.show()
    }

    /** Рамка вокруг выбранного пультом элемента на сайте (цвет — в настройках, по умолчанию красный). */
    private fun injectFocusRing() {
        val c = getSharedPreferences("settings", MODE_PRIVATE).getString("focus_color", "#FF1744") ?: "#FF1744"
        val css = if (c == "off") "" else
            "a:focus,button:focus,input:focus,select:focus,textarea:focus,[tabindex]:focus,[role=button]:focus,:focus-visible{" +
            "outline:3px solid $c !important;outline-offset:2px !important;" +
            "box-shadow:0 0 0 2px rgba(0,0,0,.55),0 0 16px 4px $c !important;transition:box-shadow .12s;}"
        web.evaluateJavascript("""(function(){var s=document.getElementById('kino-focus');
            if(!s){s=document.createElement('style');s.id='kino-focus';(document.head||document.documentElement).appendChild(s);}
            s.textContent=${org.json.JSONObject.quote(css)};})()""", null)
    }

    /** Запомнить картинку страницы (og:image / постер видео) — для обложек в истории. */
    private fun capturePageImage(url: String) {
        if (!url.startsWith("http")) return
        web.evaluateJavascript("""(function(){var m=document.querySelector('meta[property="og:image"],meta[name="og:image"],meta[name="twitter:image"],meta[itemprop="image"]');
            var u=m&&m.content; if(!u){var v=document.querySelector('video[poster]'); u=v&&v.poster;}
            if(!u){var l=document.querySelector('link[rel="image_src"]'); u=l&&l.href;}
            try{ if(u) u=new URL(u, location.href).href; }catch(e){}
            return u||'';})()""") { r ->
            val img = r?.trim('"')?.replace("\\/", "/").orEmpty()
            if (img.startsWith("http")) com.kino.app.ui.home.Covers.rememberPage(url, img)
        }
    }

    // ---------------- поиск названия на сайте ----------------

    private fun searchStep(url: String) {
        val q = searchQuery ?: return
        if (searchDone) {
            // страница результатов: запомнить её адрес, чтобы в следующий раз искать сразу
            com.kino.app.data.SiteSearch.learn(this, url, q)
            searchQuery = null // дальше обычный просмотр — шаблон не перезаписываем
            return
        }
        web.postDelayed({
            if (isFinishing) return@postDelayed
            web.evaluateJavascript(com.kino.app.data.SiteSearch.js(q)) { r ->
                when {
                    r?.contains("ok") == true -> searchDone = true
                    r?.contains("retry") == true && searchTries++ < 3 -> searchStep(url)
                    r?.contains("none") == true && searchTries++ < 2 -> searchStep(url) // сайт ещё дорисовывается
                    r?.contains("none") == true -> {
                        searchQuery = null
                        Toast.makeText(this, "На этом сайте не нашёл поиск — введите название сами", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, if (searchTries == 0) 500L else 900L)
    }

    // ---------------- кнопки наушников/колонки для видео на сайте ----------------

    private var session: android.support.v4.media.session.MediaSessionCompat? = null
    private var webPlaying = false

    private val webKeys = com.kino.app.player.MediaKeys(
        toggle = { webCmd("toggle", KeyEvent.KEYCODE_SPACE) },
        play = { webCmd("play", KeyEvent.KEYCODE_SPACE) },
        pause = { webCmd("pause", KeyEvent.KEYCODE_SPACE) },
        next = { webCmd("next", KeyEvent.KEYCODE_DPAD_RIGHT) },
        prev = { webCmd("prev", KeyEvent.KEYCODE_DPAD_LEFT) },
        seek = { ms -> webCmd(if (ms > 0) "fwd" else "back", if (ms > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT) }
    )

    /**
     * Команда видео на странице. Если видео во вложенном плеере (iframe) и до него не достать —
     * имитируем клавишу (пробел/стрелка): большинство плееров её понимают.
     */
    private fun webCmd(cmd: String, fallbackKey: Int) {
        if (!::web.isInitialized) return
        if (nextBoot) return   // открывается другая серия
        // гарнитура считает, что видео всегда играет (так её кнопки приходят сюда), и шлёт одну «паузу»: на паузе она значит «дальше»
        val cmd = if (cmd == "pause" && !webPlaying) "play" else cmd
        if (siteFull) { when (cmd) { "fwd" -> siteCmd("seek", 10); "back" -> siteCmd("seek", -10); "next" -> siteEpisode(1); "prev" -> siteEpisode(-1); else -> siteCmd(cmd) }; return }
        if (cmd == "next") siteEpisode(1) { pageCmd(cmd, fallbackKey) } else if (cmd == "prev") siteEpisode(-1) { pageCmd(cmd, fallbackKey) } else pageCmd(cmd, fallbackKey)
    }

    private fun pageCmd(cmd: String, fallbackKey: Int) {
        web.evaluateJavascript("window.__kinoMedia?__kinoMedia('$cmd'):'none'") { r ->
            if (r == null || r.contains("none")) {
                web.requestFocus()
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, fallbackKey))
                web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, fallbackKey))
                if (cmd == "toggle" || cmd == "play" || cmd == "pause") setWebPlaying(if (cmd == "toggle") !webPlaying else cmd == "play")
            }
        }
    }

    private fun setupSession() {
        if (session != null) return
        session = android.support.v4.media.session.MediaSessionCompat(this, "KinoWeb").apply {
            setCallback(object : android.support.v4.media.session.MediaSessionCompat.Callback() {
                override fun onPlay() { webCmd("play", KeyEvent.KEYCODE_SPACE) }
                override fun onPause() { webCmd("pause", KeyEvent.KEYCODE_SPACE) }
                override fun onSkipToNext() { webCmd("next", KeyEvent.KEYCODE_DPAD_RIGHT) }
                override fun onSkipToPrevious() { webCmd("prev", KeyEvent.KEYCODE_DPAD_LEFT) }
                override fun onFastForward() { webCmd("fwd", KeyEvent.KEYCODE_DPAD_RIGHT) }
                override fun onRewind() { webCmd("back", KeyEvent.KEYCODE_DPAD_LEFT) }
                override fun onMediaButtonEvent(i: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val e = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return super.onMediaButtonEvent(i)
                    return webKeys.handle(e) || super.onMediaButtonEvent(i)
                }
            })
        }
        setWebPlaying(webPlaying)
    }

    private fun setWebPlaying(p: Boolean) {
        webPlaying = p
        session?.setPlaybackState(android.support.v4.media.session.PlaybackStateCompat.Builder()
            .setActions(android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_PAUSE or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY_PAUSE or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_FAST_FORWARD or
                android.support.v4.media.session.PlaybackStateCompat.ACTION_REWIND)
            // пока страница открыта, держим сессию «играющей» — так кнопки наушников приходят сюда
            .setState(if (p || !isFinishing) android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING
                else android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED, 0, 1f)
            .build())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (siteFull && customView == null && siteKey(event)) return true
        if (nextBoot && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER) return true   // чёрный экран «Открываю…»
        // «ОК» на пульте — тоже действие пользователя (как касание): видео, запущенное им, можно переносить в плеер
        if (event.action == KeyEvent.ACTION_UP && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER))
            lastTouch = System.currentTimeMillis()
        // на экране: кнопки наушников управляют видео на сайте
        if (com.kino.app.player.MediaKeys.isMedia(event.keyCode) && webKeys.handle(event)) return true
        return super.dispatchKeyEvent(event)
    }

    inner class Bridge {
        /** Ответ ВК Видео, полученный самой страницей (см. vkHandoff). */
        @JavascriptInterface fun vkData(id: String, body: String) {
            val n = com.kino.app.player.VkVideo.putFromPage(id, body)
            // для «Сообщить об ошибке»: как выглядит ответ сайта (ссылки вырезаны — в них адрес устройства)
            android.util.Log.i("KinoVK", "page data $id: ${body.length} bytes, qualities=$n, start=" +
                body.take(400).replace(Regex("""https?:[^"\\s]+"""), "<url>"))
            runOnUiThread { vkReady[id]?.invoke(n) }
        }

        /** Скрипт во вложенном окне нашёл плейлист: адрес и окно-плеер, откуда его просили. */
        @JavascriptInterface fun stream(url: String, frame: String) {
            if (!url.startsWith("http")) return
            com.kino.app.player.StreamHeaders.note(url, frame)
            sniff(url, force = true)
        }

        /** Плеер сайта играет: запоминаем место. @return секунда, куда перемотать (0 — никуда). */
        @JavascriptInterface fun siteTime(sec: Double, dur: Double): Double {
            val url = siteStream ?: return 0.0
            val j = siteJump
            if (j > 0) {
                siteJump = 0
                if (j < dur * 1000 - 10_000 && sec * 1000 < j - 5000) return j / 1000.0
            }
            runOnUiThread { saveSitePos(url, sec, dur) }
            return 0.0
        }

        /** Плеер сайта (в любом окне страницы) заиграл или встал. Ролики короче 3 минут — реклама, её не считаем. */
        @JavascriptInterface fun siteState(playing: Boolean, dur: Double) {
            if (playing == sitePlaying && siteEverPlayed) return
            sitePlaying = playing
            if (playing && (dur >= 180 || dur.isInfinite())) siteEverPlayed = true
            com.kino.app.Trail.add("web", "видео на странице: " + (if (playing) "играет" else "пауза") + ", длина ${dur.toLong()} с")
            runOnUiThread {
                setWebPlaying(playing)
                if (playing && siteFull) endBoot(false)
                if (playing && siteFull && bar?.shown != true) siteCmd("bare", 0)
                if (playing && siteRate != 1f) siteCmd("rate", (siteRate * 100).toInt())
            }
        }

        /** Ответ на команду пульта: показать место. */
        @JavascriptInterface fun siteInfo(sec: Double, dur: Double, paused: Boolean) = runOnUiThread {
            if (!siteFull || isFinishing) return@runOnUiThread
            setWebPlaying(!paused)
            bar?.takeIf { it.shown }?.let { it.state(sec, dur, paused); return@runOnUiThread }
            siteToast?.cancel()
            siteToast = Toast.makeText(this@WebPlayerActivity, (if (paused) "❚❚  " else "▶  ") + PlayerActivity.fmt((sec * 1000).toLong()) +
                (if (dur > 0 && !dur.isInfinite()) " / " + PlayerActivity.fmt((dur * 1000).toLong()) else ""), Toast.LENGTH_SHORT).also { it.show() }
        }

        /** Не выше какого качества брать в плеере сайта: выбранное в меню, иначе — под экран. */
        @JavascriptInterface fun siteMaxH(): Int = siteMax()

        /** Плеер сайта переключён на [now]; [json] — какие качества у него есть. */
        @JavascriptInterface fun siteQuality(json: String, now: String) {
            com.kino.app.Trail.add("web", "качество в плеере сайта: $now из $json")
            android.util.Log.i("KinoWeb", "site quality $now of $json")
            runOnUiThread {
                siteQualities = runCatching { JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
                siteQualityNow = now; bar?.quality(now)
            }
        }

        /** Видео на странице начало/перестало играть. */
        @JavascriptInterface fun mstate(playing: Boolean) = runOnUiThread { setWebPlaying(playing) }

        /** kino.js присылает новые классы/id страницы — отвечаем, какие из них рекламные. */
        @JavascriptInterface fun cosmetic(json: String): String = runCatching {
            val arr = JSONArray(json)
            val list = (0 until arr.length()).map { arr.optString(it) }
            JSONArray(AdBlock.matchTokens(list)).toString()
        }.getOrDefault("[]")

        /** Счётчик для эвристик kino.js (баннеры, казино). */
        @JavascriptInterface fun hidden(what: String) {
            AdBlock.record("скрыто: $what")
            runOnUiThread { blocked() }
        }

        @JavascriptInterface fun media(json: String) {
            runCatching {
                val arr = JSONArray(json)
                runOnUiThread {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val u = o.optString("url")
                        if (u.isNotBlank() && !found.containsKey(u)) found[u] = o.optString("name").ifBlank { nameOf(u) }
                    }
                    updatePlayButton()
                }
            }
        }

        @JavascriptInterface fun qualities(json: String) {
            runCatching {
                val arr = JSONArray(json)
                runOnUiThread {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val l = o.optString("label"); val u = o.optString("url")
                        if (l.isNotBlank() && u.startsWith("http") && adLike.none { a -> u.lowercase().contains(a) }) pageQualities[l] = u
                    }
                }
            }
        }

        @JavascriptInterface fun playingAt(url: String, name: String, sec: Double) {
            siteTime = sec
            playing(url, name)
        }

        /** видео сайта (через MediaSource/blob) начало играть — сам поток ловим по сети */
        @JavascriptInterface fun playingBlob(name: String, sec: Double) { siteTime = sec }

        /** <video> на странице начал играть (прямой файл) */
        @JavascriptInterface fun playing(url: String, name: String) = runOnUiThread {
            if (!autoPlayer || url in handed) return@runOnUiThread
            if (!found.containsKey(url)) found[url] = name.ifBlank { nameOf(url) }
            lastTouch = System.currentTimeMillis()
            web.removeCallbacks(handoff); web.postDelayed(handoff, 300)
        }

        @JavascriptInterface fun play(url: String, name: String) = runOnUiThread {
            val list = found.keys.toList().ifEmpty { listOf(url) }
            val i = list.indexOf(url).coerceAtLeast(0)
            PlayerActivity.open(this@WebPlayerActivity, list, list.map { found[it] ?: nameOf(it) }, i, referer = web.url.orEmpty())
        }

        @JavascriptInterface fun picked(selector: String) = runOnUiThread {
            val h = host()
            val set = hides(h).apply { add(selector) }
            prefs().edit().putStringSet("hide:$h", set).apply()
            Toast.makeText(this@WebPlayerActivity, "Скрыто (${set.size})", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------- меню ----------------

    private fun moreMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            val pinned = com.kino.app.data.Sites.all(this@WebPlayerActivity).any { s -> s.url == web.url }
            menu.add(0, 17, 0, if (web.url?.let { Favs.hasPage(it) } == true) "★ Убрать из избранного" else "☆ В избранное")
            menu.add(0, 14, 0, if (pinned) "📌 Изменить плитку на главной" else "📌 Закрепить на главной Kino")
            if (pinned) menu.add(0, 15, 0, "🗑 Убрать с главной Kino")
            menu.add(0, 10, 0, "Вид страницы: ${modes.firstOrNull { it.first == mode }?.second ?: ""}")
            menu.add(0, 11, 0, "Полный экран")
            menu.add(0, 13, 0, "Скачать видео")
            menu.add(0, 12, 0, if (prefs().getBoolean("webAutoHide", true)) "Прятать панель при прокрутке: вкл" else "Прятать панель при прокрутке: выкл")
            menu.add(0, 8, 0, if (autoPlayer) "Открывать видео в плеере Kino: вкл" else "Открывать видео в плеере Kino: выкл")
            menu.add(0, 1, 0, "Скрыть элементы касанием")
            menu.add(0, 2, 1, "Показать скрытые (${hides(host()).size})")
            menu.add(0, 3, 2, "Обновить страницу")
            menu.add(0, 4, 3, "На главную сайта")
            menu.add(0, 5, 4, "Копировать ссылку")
            menu.add(0, 6, 5, "Открыть во внешнем браузере")
            if (com.kino.app.Trail.allowed(this@WebPlayerActivity)) menu.add(0, 16, 5, "🛠 Отчёт за ${com.kino.app.Trail.KEEP_MIN} минут")
            menu.add(0, 7, 6, "Заблокировано запросов: $blockedCount").setEnabled(false)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    17 -> starPage()
                    14 -> pinPage()
                    15 -> { web.url?.let { u -> com.kino.app.data.Sites.remove(this@WebPlayerActivity, u) }; Toast.makeText(this@WebPlayerActivity, "Убрано с главной", Toast.LENGTH_SHORT).show() }
                    16 -> com.kino.app.Trail.open(this@WebPlayerActivity)
                    10 -> chooseMode()
                    11 -> setFull(true)
                    13 -> downloadFromPage()
                    12 -> {
                        val v = !prefs().getBoolean("webAutoHide", true)
                        prefs().edit().putBoolean("webAutoHide", v).apply()
                        if (!v) findViewById<View>(R.id.toolbar).visibility = View.VISIBLE
                    }
                    8 -> {
                        autoPlayer = !autoPlayer
                        prefs().edit().putBoolean("autoPlayer", autoPlayer).apply()
                        Toast.makeText(this@WebPlayerActivity,
                            if (autoPlayer) "Видео будут открываться в плеере Kino" else "Видео будут играть на сайте", Toast.LENGTH_SHORT).show()
                    }
                    1 -> setPicking(true)
                    2 -> { prefs().edit().remove("hide:${host()}").apply(); web.reload() }
                    3 -> web.reload()
                    4 -> Uri.parse(web.url ?: "").let { u -> web.loadUrl("${u.scheme}://${u.host}/") }
                    5 -> {
                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", web.url))
                        Toast.makeText(this@WebPlayerActivity, "Скопировано", Toast.LENGTH_SHORT).show()
                    }
                    6 -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.url))) }
                }
                true
            }
        }.show()
    }

    // ---------------- прочее ----------------

    private fun updateHeader() {
        findViewById<TextView>(R.id.wTitle).text = web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: host()
        findViewById<TextView>(R.id.wHost).text = Uri.decode(web.url ?: "")
        paintStar()
    }

    private fun paintStar() {
        val on = web.url?.let { Favs.hasPage(it) } == true
        findViewById<ImageButton>(R.id.wStar).apply {
            setColorFilter(androidx.core.content.ContextCompat.getColor(context, if (on) R.color.gold else R.color.text2))
            contentDescription = if (on) "Убрать из избранного" else "В избранное"
        }
    }

    /** ☆ в панели: открытая страница — в избранное Kino (или обратно). */
    private fun starPage() {
        val url = web.url?.takeIf { it.startsWith("http") } ?: return
        capturePageImage(url)
        Favs.say(this, Favs.togglePage(url, siteName()))
        paintStar()
    }

    private fun goBack() {
        when {
            customView != null -> chrome?.onHideCustomView()
            nextBoot -> { endBoot(false); setSiteFull(false); updatePlayButton(); if (stayOnSite) finish() }
            siteFull && bar?.shown == true -> bar?.hide()
            siteFull -> { setSiteFull(false); updatePlayButton(); if (stayOnSite) finish() }
            picking -> setPicking(false)
            web.canGoBack() -> web.goBack()
            else -> finish()
        }
    }

    private fun nameOf(u: String) = Uri.decode(u.substringBefore('?').trimEnd('/').substringAfterLast('/')).ifBlank { u }

    /** example.com из sub.cdn.example.com */
    private fun baseHost(h: String?): String = h.orEmpty().split(".").takeLast(2).joinToString(".")

    private fun isSearchEngine(h: String) =
        Regex("""^(yandex\.[a-z]+|ya\.ru|google\.[a-z]+|bing\.com|duckduckgo\.com)$""").matches(h)

    private fun hideSystemUi(hide: Boolean) {
        WindowCompat.setDecorFitsSystemWindows(window, !hide)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            if (hide) {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** видео на странице идёт или грузится (не на паузе) — лаунчеру: заставку не включать */
    private val awake = object : Runnable {
        override fun run() {
            if (!::web.isInitialized) return
            web.evaluateJavascript("(function(){function f(d){var v=d.querySelectorAll('video');for(var i=0;i<v.length;i++)if(!v[i].paused&&!v[i].ended)return 1;" +
                "var fr=d.querySelectorAll('iframe');for(var j=0;j<fr.length;j++){try{if(f(fr[j].contentDocument))return 1}catch(e){}}return 0}return f(document)})()") { r ->
                if (r == "1") com.kino.app.player.Awake.ping(this@WebPlayerActivity)
            }
            web.postDelayed(this, 15_000)
        }
    }

    override fun onPause() {
        if (::web.isInitialized) web.removeCallbacks(awake)
        super.onPause(); AdBlock.flushStats(); if (siteStream != null) Repo.saveProgress(); if (::web.isInitialized) web.onPause()
        session?.isActive = false
    }
    override fun onResume() {
        super.onResume()
        setupSession(); session?.isActive = true
        if (::web.isInitialized) { web.onResume(); web.postDelayed({ syncBackToSite() }, 600) }
        if (::web.isInitialized) { web.removeCallbacks(awake); web.postDelayed(awake, 5_000) }
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && (fullMode || siteFull || customView != null)) hideSystemUi(true)
    }

    override fun onDestroy() {
        Play.currentUa = Play.UA
        session?.release(); session = null
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    /** Откуда зашли в браузер: на какой «главный» вести кнопкой 🏠 (запомнено при открытии). */
    private val from: String = prevScreen
    private val fromVk: Boolean = prevVk

    /** 🏠 — на главный экран раздела, из которого пришли: YouTube (ТВ/телефон), VK Видео или основная Kino. */
    private fun goHome() {
        val cls = when {
            from.endsWith(".YtTvActivity") -> YtTvActivity::class.java
            from.contains(".Yt") || from.endsWith(".YouTubeActivity") || from.endsWith(".ShortsActivity") -> YouTubeActivity::class.java
            else -> MainActivity::class.java
        }
        startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("goHome", true).apply { if (fromVk && cls == YouTubeActivity::class.java) putExtra("vk", true) })
        finish()
    }

    companion object {
        /** Картинка на сайте застыла, а звук идёт (после заставки декодер не вернулся): 4 с без новых кадров — встаём на то же место заново. */
        private const val FROZEN_JS = """
(function(){if(window.__kinoFrz)return;window.__kinoFrz=1;
function n(v){try{return v.getVideoPlaybackQuality?v.getVideoPlaybackQuality().totalVideoFrames:v.webkitDecodedFrameCount}catch(e){return -1}}
setInterval(function(){if(document.visibilityState!=='visible')return;
Array.prototype.forEach.call(document.querySelectorAll('video'),function(v){
var c=n(v),t=v.currentTime,o=v.__kf;
if(v.paused||v.ended||v.seeking||v.readyState<3||!v.videoWidth||!(c>0)||!v.offsetWidth){v.__kf=null;return}
if(!o||o.c!==c||t<o.t){v.__kf={c:c,t:t,m:(v.__kfm=(v.__kfm||0)+(o&&o.c!==c?1:0))};return}
if(t-o.t<4||v.__kfm<2||(v.__kfx||0)>=4)return;
v.__kfx=(v.__kfx||0)+1;v.__kf=null;
if(v.__kfx%2===0){var d=v.style.display;v.style.display='none';void v.offsetHeight;v.style.display=d}
try{v.currentTime=Math.max(0,o.t)}catch(e){}
})},1000)})();
"""

        /** когда процесс страницы закрылся в прошлый раз */
        private var goneAt = -60_000L

        /** Последний открытый экран Kino (не браузер) — ставит KinoApp. */
        @Volatile var prevScreen: String = ""
        @Volatile var prevVk: Boolean = false

        /** страница → когда из неё сами вернулись в плеер (чтобы не ходить по кругу) */
        private val backToPlayer = HashMap<String, Long>()

        /** Окна, в которые скрипт сами не вставляем: вход, «я не робот», оплата, YouTube. */
        private val NO_INJECT = Regex("""(?i)(google|gstatic|recaptcha|hcaptcha|cloudflare|youtube|accounts|oauth|login|pay|vk\.com|vk\.ru)""")

        /**
         * Окно плеера на странице: find — есть ли оно, on — растянуть на весь экран, off — вернуть как было.
         * Берём самое большое видимое окно, похожее на плеер.
         */
        private const val PLAYER_JS = """
(function(act){
 var K='__kinoFull';
 function back(){(window[K]||[]).forEach(function(x){if(x[1]===null)x[0].removeAttribute('style');else x[0].setAttribute('style',x[1])});window[K]=null}
 if(act==='off'){back();return 'ok'}
 var had=window[K]; if(act==='on'&&had&&had.length&&had[had.length-1][0].isConnected)return 'ok';
 var best=null,area=0;
 Array.prototype.forEach.call(document.querySelectorAll('iframe,video'),function(p){
  var r=p.getBoundingClientRect(),a=r.width*r.height,s=(p.src||p.getAttribute('data-src')||'')+' '+(p.allowFullscreen?'fs':'')+' '+(p.getAttribute('allow')||'');
  if(p.tagName==='IFRAME'&&!/player|embed|video|stream|kodik|alloha|cdn|fs|fullscreen/i.test(s))return;
  if(r.width<240||r.height<130||a<=area)return; best=p;area=a});
 if(!best)return 'none';
 if(act==='find')return 'ok';
 back(); var saved=[]; function keep(e){saved.push([e,e.getAttribute('style')])}
 function set(e,o){for(var k in o)e.style.setProperty(k,o[k],'important')}
 for(var e=best.parentElement;e;e=e.parentElement){keep(e);
  set(e,{transform:'none',filter:'none',perspective:'none',contain:'none','will-change':'auto','backdrop-filter':'none',overflow:'visible',opacity:'1','z-index':'2147483647'});
  if(e===document.documentElement)set(e,{overflow:'hidden'})}
 keep(best);
 set(best,{position:'fixed',left:'0',top:'0',right:'auto',bottom:'auto',width:'100vw',height:'100vh','max-width':'none','max-height':'none','min-height':'0',margin:'0',padding:'0',border:'0','border-radius':'0','z-index':'2147483647',background:'#000',transform:'none'});
 window[K]=saved; return 'ok'
})('__ACT__')"""

        /**
         * Соседние серии по ссылкам страницы: адреса вида «…/7-sezon/6-seriya» (Юпикс: «← 5 серия», «7 серия →»)
         * или ссылка «Следующая серия». me — номер текущей серии понятен из адреса.
         */
        const val NEAR_JS = """
(function(){
 var re=/^(.*?)\/(\d{1,2})-(?:sezon|season)\/(\d{1,3})-(?:seriya|seria|serija|episode)\/?$/i;
 function path(u){try{var x=new URL(u,location.href);return x.host===location.host?decodeURIComponent(x.pathname):''}catch(e){return ''}}
 var me=path(location.href).match(re),p=null,n=null,as=Array.prototype.slice.call(document.querySelectorAll('a[href]'));
 if(me){var S=+me[2],E=+me[3];
  as.forEach(function(a){var m=path(a.href).match(re);if(!m||m[1]!==me[1])return;var s=+m[2],e=+m[3],t=(s===S?'':s+' сезон, ')+e+' серия';
   if(!n&&((s===S&&e===E+1)||(s===S+1&&e===1)))n={h:a.href,t:t};
   if(s===S&&e===E-1)p={h:a.href,t:t}; else if(s===S-1&&E===1&&(!p||e>p.e))p={h:a.href,t:t,e:e};});}
 else as.forEach(function(a){var t=((a.innerText||'')+' '+(a.title||'')+' '+(a.getAttribute('aria-label')||'')).replace(/\s+/g,' ').toLowerCase();
  if(!n&&/след[а-я]*\s*(сери|эпизод)|next\s*(episode|ep)/.test(t))n={h:a.href,t:'Следующая серия'};
  if(!p&&/пред[а-я]*\s*(сери|эпизод)|prev[a-z]*\s*(episode|ep)/.test(t))p={h:a.href,t:'Предыдущая серия'};});
 return JSON.stringify({me:!!me,p:p,n:n});
})()"""

        /** Управление видео на странице для кнопок наушников. 'none' — видео не найдено (оно в чужом iframe). */
        const val MEDIA_JS = """
(function(){
 if (window.__kinoMedia) return;
 function vids(){ return Array.prototype.slice.call(document.querySelectorAll('video')).filter(function(v){ return v.readyState>0 || v.src || v.currentSrc; }); }
 function cur(){ var vs=vids(); if(!vs.length) return null;
   var p=vs.filter(function(v){return !v.paused;}); if(p.length) return p[0];
   vs.sort(function(a,b){ return b.clientWidth*b.clientHeight - a.clientWidth*a.clientHeight; }); return vs[0]; }
 function nextBtn(){
   var els=document.querySelectorAll('button,a,[role=button],[class*=next],[class*=Next]');
   for (var i=0;i<els.length;i++){ var e=els[i], t=((e.innerText||'')+' '+(e.title||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.className||'')).toLowerCase();
     if (/след[уюа]|next.?ep|next/.test(t) && e.offsetParent!==null) return e; }
   return null; }
 window.__kinoMedia=function(c){
   var v=cur();
   if (c==='next'){ var b=nextBtn(); if(b){ b.click(); return 'ok'; } }
   if(!v) return 'none';
   if (c==='toggle'){ if(v.paused) v.play(); else v.pause(); }
   else if (c==='play') v.play();
   else if (c==='pause') v.pause();
   else if (c==='next' || c==='fwd') v.currentTime=Math.min((v.duration||1e9)-1, v.currentTime+30);
   else if (c==='prev' || c==='back') v.currentTime=Math.max(0, v.currentTime-10);
   return 'ok';
 };
 document.addEventListener('play', function(e){ if(e.target.tagName==='VIDEO') try{KinoApp.mstate(true)}catch(x){} }, true);
 document.addEventListener('pause', function(e){ if(e.target.tagName==='VIDEO') try{KinoApp.mstate(false)}catch(x){} }, true);
})();
"""

        /** Видеоплатформы: по умолчанию показываем как есть (тема «Как в Kino» ломает их вёрстку). */
        val VIDEO_SITES = listOf(
            "youtube.com", "youtu.be", "vk.com", "vkvideo.ru", "rutube.ru", "twitch.tv", "dzen.ru", "ok.ru",
            "tiktok.com", "instagram.com", "kinopoisk.ru", "ivi.ru", "okko.tv", "wink.ru", "start.ru", "premier.one"
        )
    }
}
