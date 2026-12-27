package com.kino.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.kino.app.R
import com.kino.app.data.SiteSearch
import org.json.JSONArray
import java.net.URLEncoder

/**
 * Общий поиск: запрос сразу ищется на всех сайтах, где вы смотрели (и закреплённых), — строками по сайтам:
 * название сайта, под ним обложки с названиями. Где ничего не нашлось — сайта нет. Внизу — Яндекс.
 * Сайты открываются в невидимых браузерах по очереди (по два), найденное вытаскивается со страницы результатов.
 */
class MultiSearchActivity : AppCompatActivity() {

    companion object {
        fun open(a: Context, q: String) = a.startActivity(Intent(a, MultiSearchActivity::class.java).putExtra("q", q))
        /** Сколько сайтов открывать сразу: мощному телефону — 4, слабому ТВ/проектору — 2. */
        private fun parallel(ctx: Context) = if (com.kino.app.data.DeviceTier.strong(ctx)) 4 else 2
        private const val TIMEOUT = 25_000L
    }

    private class Item(val url: String, val title: String, val img: String)
    private class Src(val name: String, val home: String, val host: String, val yandex: Boolean = false)

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var hidden: FrameLayout
    private val tv by lazy { isTv(this) }
    private var gen = 0
    private val queue = ArrayDeque<Src>()
    private var running = 0
    private var left = 0
    private var found = 0
    private val sections = HashMap<String, LinearLayout>()
    private lateinit var input: EditText
    private lateinit var scroll: ScrollView
    /** запрос правят прямо сейчас — выделение у поля не забираем */
    private var editing = false
    private val old by lazy { java.io.File(filesDir, "old").exists() }

    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF0F0F0F.toInt()) }
        // невидимые браузеры для сайтов — под содержимым, полного размера (иначе часть сайтов не строит выдачу)
        hidden = FrameLayout(this).apply { alpha = 0f; isClickable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            // иначе невидимый сайт забирает выделение, и пульт «не работает», пока он не закроется
            descendantFocusability = if (old) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS }
        root.addView(hidden, FrameLayout.LayoutParams(-1, -1))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0F0F0F.toInt()) }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(10f), px(12f), px(6f)) }
        bar.addView(ImageView(this).apply { setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE); contentDescription = "Назад"
            setPadding(px(10f), px(10f), px(10f), px(10f)); isFocusable = true; setOnClickListener { finish() } }, LinearLayout.LayoutParams(px(44f), px(44f)))
        val et = EditText(this).apply {
            setText(intent.getStringExtra("q").orEmpty()); setSingleLine(); textSize = 16f
            setTextColor(Color.WHITE); setHintTextColor(0x99FFFFFF.toInt()); hint = "Найти фильм или сериал"
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(px(16f), px(10f), px(16f), px(10f))
            background = GradientDrawable().apply { cornerRadius = px(22f).toFloat(); setColor(0x1FFFFFFF) }
            setOnEditorActionListener { v, _, _ -> text.toString().trim().takeIf { it.isNotBlank() }?.let { hideKb(v); start(it) }; true }
        }
        input = et
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { editing = true }
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, n: Int) {}
        })
        et.setOnClickListener { editing = true }
        if (tv && !old) et.setOnKeyListener { _, k, e -> k == KeyEvent.KEYCODE_DPAD_DOWN && e.action == KeyEvent.ACTION_DOWN && firstCard()?.requestFocus() == true }
        bar.addView(et, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(4f) })
        col.addView(bar)
        status = TextView(this).apply { textSize = 13f; setTextColor(0xFFAAAAAA.toInt()); setPadding(px(20f), px(2f), px(20f), px(6f)) }
        col.addView(status)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(24f)) }
        scroll = ScrollView(this).apply { addView(list); isFillViewport = true }
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        et.text.toString().trim().takeIf { it.isNotBlank() }?.let { start(it) }
    }

    private fun hideKb(v: View) = (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)

    override fun onDestroy() { gen++; clearWebs(); super.onDestroy() }

    private fun clearWebs() {
        for (i in 0 until hidden.childCount) (hidden.getChildAt(i) as? WebView)?.let { runCatching { it.stopLoading(); it.destroy() } }
        hidden.removeAllViews()
    }

    // ---------------- поиск ----------------

    private fun start(q: String) {
        editing = false
        gen++; clearWebs(); queue.clear(); running = 0; found = 0; sections.clear(); list.removeAllViews()
        val sites = SiteSearch.usedSites(this).map { Src(it.name, it.home, it.host) }
        android.util.Log.i("KinoSearch", "sites=${sites.size} ${sites.joinToString { it.host }}")
        val yandex = Src("Яндекс", "https://yandex.ru/video/search?text=" + URLEncoder.encode(q, "UTF-8"), "yandex.ru", yandex = true)
        // места под сайты — сразу, по порядку (часто смотрите — выше); показываются, когда что-то нашлось
        (sites + yandex).forEach { s -> sections[s.host] = section(s, q).also { it.visibility = View.GONE; list.addView(it) } }
        apps(q)
        queue.addAll(sites); queue.add(yandex)
        left = queue.size
        status.text = "Ищу «$q» на ${sites.size} ${plural(sites.size)} и в Яндексе…"
        pump(q, gen)
    }

    private fun plural(n: Int) = when { n % 10 == 1 && n % 100 != 11 -> "сайте"; else -> "сайтах" }

    private fun pump(q: String, my: Int) {
        while (running < parallel(this) && queue.isNotEmpty()) {
            val s = queue.removeFirst(); running++
            harvest(s, q, my) { items ->
                if (my != gen) return@harvest
                running--; left--
                show(s, q, items)
                status.text = if (left > 0) "Ищу… осталось ${left}" else if (found == 0) "На сайтах ничего не нашлось" else "Нашлось: $found"
                pump(q, my)
            }
        }
    }

    /**
     * Сначала быстрый путь: адрес выдачи известен — скачиваем только HTML (без картинок, скриптов, рекламы)
     * и разбираем его офлайн; это 1–2 с вместо 10–20. Не вышло (защита сайта, выдача строится скриптами) — полный путь.
     */
    private fun harvest(s: Src, q: String, my: Int, done: (List<Item>) -> Unit) {
        val (u, direct) = if (s.yandex) s.home to true else SiteSearch.startUrl(this, s.home, q)
        if (!direct || s.yandex) { harvestFull(s, q, my, done); return }
        Thread {
            val html = runCatching { fetchHtml(u) }.getOrNull()
            ui.post {
                if (my != gen) return@post
                if (html == null) { harvestFull(s, q, my, done); return@post }
                parseOffline(u, html, s, q) { items ->
                    android.util.Log.i("KinoSearch", "${s.host}: быстро ${items.size}")
                    if (items.isNotEmpty()) done(items) else harvestFull(s, q, my, done)
                }
            }
        }.start()
    }

    /** HTML выдачи с куками и тем же браузером, что у Kino (иначе защита сайта не пускает). null — не вышло. */
    private fun fetchHtml(url: String): String? {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 7000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", Play.UA)
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9")
        android.webkit.CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
        if (c.responseCode != 200) { c.disconnect(); return null }
        val enc = c.contentType?.substringAfter("charset=", "utf-8")?.trim()?.ifBlank { "utf-8" } ?: "utf-8"
        val t = c.inputStream.use { String(it.readBytes(), runCatching { charset(enc) }.getOrDefault(Charsets.UTF_8)) }
        c.disconnect()
        // защита от ботов («Just a moment…», капча) — только через настоящий браузер
        if (t.length < 1500 || Regex("cf-chl|challenge-platform|Just a moment|captcha", RegexOption.IGNORE_CASE).containsMatchIn(t.take(6000))) return null
        return t
    }

    /** Разобрать скачанную страницу без сети: скрипты вырезаны, картинки не грузятся. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun parseOffline(url: String, html: String, s: Src, q: String, done: (List<Item>) -> Unit) {
        val w = WebView(this)
        hidden.addView(w, FrameLayout.LayoutParams(-1, -1))
        w.settings.apply { javaScriptEnabled = true; blockNetworkLoads = true; blockNetworkImage = true; domStorageEnabled = false }
        var once = false
        fun end(items: List<Item>) { if (once) return; once = true; runCatching { hidden.removeView(w); w.destroy() }; done(items) }
        w.webViewClient = object : com.kino.app.player.SafeWebClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest) = true
            override fun onPageFinished(view: WebView, u: String?) {
                view.evaluateJavascript(extractJs(false)) { r -> end(parse(r, q, false)) }
            }
        }
        val clean = html.replace(Regex("<script\\b[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        w.loadDataWithBaseURL(url, clean, "text/html", "utf-8", url)
        ui.postDelayed({ end(emptyList()) }, 6000)
    }

    /** Открыть сайт в невидимом браузере, ввести запрос и забрать найденное. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun harvestFull(s: Src, q: String, my: Int, done: (List<Item>) -> Unit) {
        val w = WebView(this)
        hidden.addView(w, FrameLayout.LayoutParams(-1, -1))
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; blockNetworkImage = true   // картинки не качаем — нужны только адреса
            mediaPlaybackRequiresUserGesture = true; setSupportMultipleWindows(false); javaScriptCanOpenWindowsAutomatically = false
            userAgentString = Play.UA   // как у браузера Kino — те же куки защиты сайта подходят
        }
        var finished = false
        var typed = false
        var lastUrl = ""
        fun finish(items: List<Item>) {
            if (finished) return; finished = true
            android.util.Log.i("KinoSearch", "${s.host}: ${items.size} (typed=$typed last=${lastUrl.take(80)})")
            ui.post { runCatching { w.stopLoading(); hidden.removeView(w); w.destroy() } }
            done(items)
        }
        // забираем, как только выдача появилась и перестала расти (не ждём полной загрузки страницы)
        var polls = 0; var lastN = -1; var polling = false
        fun extract() {
            if (finished || my != gen || polling) return
            polling = true
            fun tick() {
                if (finished || my != gen) return
                w.evaluateJavascript(extractJs(s.yandex)) { r ->
                    val items = parse(r, q, s.yandex); polls++
                    when {
                        items.isNotEmpty() && items.size == lastN -> finish(items)
                        polls >= 10 -> finish(items)
                        else -> { lastN = items.size; ui.postDelayed({ tick() }, 600) }
                    }
                }
            }
            tick()
        }
        val (startUrl, direct) = if (s.yandex) s.home to true else SiteSearch.startUrl(this, s.home, q)
        w.webViewClient = object : com.kino.app.player.SafeWebClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest): Boolean {
                val sc = req.url.scheme ?: return true
                return sc != "http" && sc != "https"   // intent:// и прочее — не открываем
            }
            // реклама, счётчики, шрифты и видео не нужны — меньше качать, страница готова раньше
            override fun shouldInterceptRequest(view: WebView, req: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                if (req.isForMainFrame) return null
                val p = req.url.path.orEmpty().lowercase()
                val heavy = Regex("\\.(woff2?|ttf|otf|eot|mp4|m3u8|ts|webm|mp3|png|jpe?g|gif|webp|svg|ico)$").containsMatchIn(p)
                return if (heavy || com.kino.app.data.AdBlock.isAd(req.url, s.host))
                    android.webkit.WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0))) else null
            }
            override fun onPageCommitVisible(view: WebView, url: String?) {
                // страница уже видна: выдача часто готова — пробуем забрать, не дожидаясь рекламы и счётчиков
                if (!finished && my == gen && (direct || typed) && url != null && url != s.home) extract()
            }
            override fun onPageFinished(view: WebView, url: String?) {
                android.util.Log.i("KinoSearch", "${s.host}: page ${url?.take(80)}")
                if (finished || my != gen) return
                val u = url.orEmpty()
                if (u == lastUrl) return
                lastUrl = u
                when {
                    direct || typed -> {
                        if (typed && !direct) SiteSearch.learn(this@MultiSearchActivity, u, q)
                        extract()
                    }
                    else -> typeQuery(view, q, 0) { ok ->
                        if (!ok) finish(emptyList())
                        else { typed = true
                            // поиск без перехода (подгружается на той же странице) — забрать через 5 с
                            ui.postDelayed({ if (!finished && lastUrl == u) extract() }, 5000) }
                    }
                }
            }
        }
        w.loadUrl(startUrl)
        ui.postDelayed({ if (!finished) { if (typed || direct) extract() ; ui.postDelayed({ finish(emptyList()) }, 4000) } }, TIMEOUT)
    }

    private fun typeQuery(w: WebView, q: String, tries: Int, done: (Boolean) -> Unit) {
        w.evaluateJavascript(SiteSearch.js(q)) { r ->
            when (r?.trim('"')) {
                "ok" -> done(true)
                "retry" -> if (tries < 3) ui.postDelayed({ typeQuery(w, q, tries + 1, done) }, 1000) else done(false)
                else -> if (tries < 2) ui.postDelayed({ typeQuery(w, q, tries + 1, done) }, 1500) else done(false)
            }
        }
    }

    /** Вытащить карточки со страницы выдачи: ссылка + обложка + название. */
    private fun extractJs(any: Boolean) = """
(function(anyHost){
 function abs(u){ try{ return new URL(u, location.href).href; }catch(e){ return ''; } }
 function pick(im){ if(!im) return ''; var s=im.getAttribute('data-src')||im.getAttribute('data-original')||im.getAttribute('data-lazy-src')||im.getAttribute('data-lazy')||im.getAttribute('src')||'';
   var ss=im.getAttribute('data-srcset')||im.getAttribute('srcset');
   if((!s||s.indexOf('data:')==0) && ss) s=ss.split(',')[0].trim().split(' ')[0];
   return s && s.indexOf('data:')!=0 ? s : ''; }
 function bg(el){ if(!el) return ''; var st=(el.getAttribute('style')||'')+' '+(el.getAttribute('data-bg')||''); var m=st.match(/url\(['"]?([^'")]+)/); if(m) return m[1];
   var d=el.getAttribute('data-bg'); return d||''; }
 function imgOf(a){ var s=pick(a.querySelector('img')); if(!s) s=bg(a)||bg(a.querySelector('[style*=url],[data-bg]'));
   if(!s){ var c=a.closest('article,li,[class*=item],[class*=card],[class*=short],[class*=movie],[class*=film],[class*=poster]'); if(c && c.querySelectorAll('a[href]').length<6) s=pick(c.querySelector('img'))||bg(c.querySelector('[style*=url],[data-bg]')); }
   return s ? abs(s) : ''; }
 function clean(t){ return (t||'').replace(/\s+/g,' ').trim(); }
 function titleOf(a){ var t=clean(a.getAttribute('title'));
   var c=a.closest('article,li,[class*=item],[class*=card],[class*=short],[class*=movie],[class*=film],[class*=poster]');
   if(!t && c && c.querySelectorAll('a[href]').length<6){ var n=c.querySelector('[class*=title],[class*=name],h2,h3,h4'); if(n) t=clean(n.textContent); }
   if(!t){ var im=a.querySelector('img'); if(im) t=clean(im.getAttribute('alt')); }
   if(!t) t=clean(a.textContent);
   return t.slice(0,140); }
 var host=location.hostname.replace(/^www\./,'');
 var out=[], seen={};
 var as=document.querySelectorAll('a[href]');
 for(var i=0;i<as.length && out.length<60;i++){ var a=as[i];
   if(a.closest('header,nav,footer')) continue;
   var h=abs(a.getAttribute('href')); if(!h || h.indexOf('javascript:')==0) continue;
   if(h.split('#')[0]==location.href.split('#')[0]) continue;
   var hh=''; try{ hh=new URL(h).hostname.replace(/^www\./,''); }catch(e){ continue; }
   if(!anyHost && hh!=host && !hh.endsWith('.'+host)) continue;
   if(anyHost && /(^|\.)yandex\.|ya\.ru/.test(hh) && h.indexOf('/video/preview')<0) continue;
   if(seen[h]) continue;
   var img=imgOf(a); if(!img) continue;
   var t=titleOf(a); if(t.length<2) continue;
   seen[h]=1; out.push({u:h,t:t,i:img});
 }
 return JSON.stringify(out);
})($any)
"""

    private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Ответ JS → карточки, похожие на запрос (боковые «популярное» отсеиваются). */
    private fun parse(r: String?, q: String, any: Boolean): List<Item> {
        val txt = runCatching { org.json.JSONTokener(r ?: return emptyList()).nextValue() as? String }.getOrNull() ?: return emptyList()
        val a = runCatching { JSONArray(txt) }.getOrNull() ?: return emptyList()
        // «фильм», «сериал», «смотреть»… есть почти в любом названии — по ним не судим
        val stop = setOf("фильм", "сериал", "смотреть", "онлайн", "бесплатно", "сезон", "серия", "в", "на", "и", "the", "hd")
        val words = norm(q).split(' ').filter { it.length >= 2 && it !in stop }.ifEmpty { norm(q).split(' ').filter { it.length >= 2 } }
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Item(it.optString("u"), it.optString("t"), it.optString("i")) }
        // одно-два слова — нужны все; длинный запрос — хотя бы 60 %
        val need = if (words.size <= 2) words.size else (words.size * 0.6).toInt().coerceAtLeast(2)
        val hits = all.filter { it -> val t = norm(it.title); words.isEmpty() || words.count { w -> t.contains(w) } >= need }
        return hits.distinctBy { norm(it.title) + it.img }.take(if (any) 10 else 12)
    }

    // ---------------- экран ----------------

    private fun section(s: Src, q: String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10f), 0, px(6f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(16f), px(8f)) }
        head.addView(ImageView(this).apply { if (!s.yandex) com.kino.app.ui.home.Covers.site(this, s.home) else { setImageResource(R.drawable.ic_search); setColorFilter(Color.WHITE) } },
            LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginEnd = px(10f) })
        head.addView(TextView(this).apply { text = s.name; textSize = 18f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply {
            text = "Все ›"; textSize = 14f; setTextColor(0xFF3EA6FF.toInt()); isFocusable = true; setPadding(px(8f), px(4f), px(4f), px(4f))
            setOnClickListener { openSearchPage(s, q) }
        })
        box.addView(head)
        val row = LinearLayout(this).apply { setPadding(px(12f), 0, px(12f), 0); tag = "row" }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        return box
    }

    private fun show(s: Src, q: String, items: List<Item>) {
        val box = sections[s.host] ?: return
        val focused = if (tv) currentFocus?.takeIf { inList(it) } else null
        val wasY = focused?.let { top(it) } ?: 0
        val row = box.findViewWithTag<LinearLayout>("row") ?: return
        if (items.isEmpty() && !s.yandex) return
        if (items.isEmpty()) row.addView(card(Item("", "Искать «$q» в Яндексе", ""), s, q))   // Яндекс — всегда внизу
        items.forEach { row.addView(card(it, s, q)) }
        found += items.size
        box.visibility = View.VISIBLE
        if (!tv || old) return
        // сайт встал выше выбранной карточки — сдвигаем список, чтобы она не уехала из-под пульта
        if (focused != null) androidx.core.view.OneShotPreDrawListener.add(list) { if (focused.isAttachedToWindow) scroll.scrollBy(0, top(focused) - wasY) }
        // первый найденный фильм сразу под пультом — остальные сайты догружаются
        else if (!editing && items.isNotEmpty()) row.getChildAt(0)?.let { it.requestFocus() || it.requestFocusFromTouch() }
    }

    private fun inList(v: View): Boolean { var p = v.parent; while (p is View) { if (p === list) return true; p = p.parent }; return false }
    private fun top(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[1]

    /** Верхняя найденная карточка. */
    private fun firstCard(): View? = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        .firstNotNullOfOrNull { it.findViewWithTag<LinearLayout>("row")?.getChildAt(0) }

    private fun card(it: Item, s: Src, q: String): View {
        val w = px(if (tv) 150f else 116f); val h = (w * 1.45f).toInt()
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; setPadding(px(4f), px(4f), px(4f), px(4f))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = px(12f).toFloat(); setStroke(px(3f), 0xFFE53935.toInt()) })
            }
            setOnClickListener { _ -> if (it.url.isBlank()) openSearchPage(s, q) else openUrl(s, it.url) }
            setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(120).start() }
        }
        val img = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = px(10f).toFloat(); setColor(0xFF262626.toInt()) }
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(10f).toFloat()) } }
            if (it.img.isNotBlank()) ImageLoader.load(this, it.img) else { setImageResource(R.drawable.ic_search); scaleType = ImageView.ScaleType.CENTER_INSIDE; setColorFilter(0x99FFFFFF.toInt()) }
        }
        c.addView(img, LinearLayout.LayoutParams(w, h))
        c.addView(TextView(this).apply { text = it.title; textSize = 13f; setTextColor(Color.WHITE); maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(px(2f), px(6f), px(2f), 0) }, LinearLayout.LayoutParams(w, -2))
        return c.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(6f) } }
    }

    /** Anixart / HDrezka, если установлены, — отдельной строкой «Приложения». */
    private fun apps(q: String) {
        val apps = ExtApps.installed(this)
        if (apps.isEmpty()) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(10f), px(16f), px(4f)) }
        box.addView(TextView(this).apply { text = "Приложения"; textSize = 18f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, 0, px(8f)) })
        val row = LinearLayout(this)
        apps.forEach { app ->
            row.addView(TextView(this).apply {
                text = "📱  Искать в ${app.label}"; textSize = 14f; setTextColor(Color.WHITE); isFocusable = true
                setPadding(px(14f), px(10f), px(14f), px(10f))
                background = GradientDrawable().apply { cornerRadius = px(18f).toFloat(); setColor(0x1FFFFFFF) }
                setOnClickListener { ExtApps.open(this@MultiSearchActivity, app, q) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8f) })
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        list.addView(box)
    }

    private fun openUrl(s: Src, url: String) {
        if (!s.yandex) SiteSearch.remember(this, s.host)
        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", url))
    }

    private fun openSearchPage(s: Src, q: String) {
        if (s.yandex) { startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", s.home)); return }
        SiteSearch.remember(this, s.host)
        val (u, direct) = SiteSearch.startUrl(this, s.home, q)
        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", u).apply { if (!direct) putExtra("search", q) })
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = super.onKeyDown(keyCode, event)
}
