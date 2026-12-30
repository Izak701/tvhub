package com.kino.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.kino.app.data.AdBlock
import com.kino.app.data.Formats
import org.json.JSONArray
import org.json.JSONObject

/**
 * Серии со страницы сайта прямо в плеере Kino.
 * Невидимо открывает страницу (с вашим входом на сайт) и читает ссылки на ней:
 *  • список серий — кнопки на той же странице или ссылки на страницы серий;
 *  • отдельную кнопку «Следующая серия».
 * По выбору включает серию: нажимает кнопку или открывает страницу серии и «нажимает» её плеер,
 * ловит ссылку на поток и отдаёт её плееру Kino. Следующая серия готовится заранее, под конец текущей.
 */
@SuppressLint("SetJavaScriptEnabled")
class EpisodeDriver(private val a: android.content.Context, startPage: String, private val room: () -> ViewGroup) {
    /** Обычный случай: браузер лежит под окном экрана (плеера). */
    constructor(act: Activity, startPage: String) : this(act, startPage, { act.window.decorView as ViewGroup })

    /** href — ссылка на страницу серии (пусто, если серия переключается кнопкой на той же странице). */
    /** frame — адрес встроенного плеера (iframe), если серии внутри него, а не на самой странице. */
    data class Ep(val index: Int, val label: String, val active: Boolean, val href: String = "", val season: Int = -1, val frame: String = "")
    data class Season(val index: Int, val label: String, val active: Boolean)
    /** Озвучка (перевод), которую можно выбрать на странице сайта. */
    data class Voice(val index: Int, val label: String, val active: Boolean)

    /** Субтитры, найденные на сайте: ссылка → название. */
    val subs = LinkedHashMap<String, String>()
    var voices: List<Voice> = emptyList(); private set
    /** Нашлись новые субтитры или озвучки — плеер показывает кнопки. */
    var onExtras: (() -> Unit)? = null

    private val h = Handler(Looper.getMainLooper())

    init {
        // субтитры, которые сайт уже запрашивал во встроенном браузере
        known(startPage)?.let { subs.putAll(it) }
    }
    private var web: WebView? = null
    /** что прислали встроенные плееры: адрес кадра → найденные серии (JSON как у FIND_JS) */
    private val frameReports = LinkedHashMap<String, String>()
    private var loaded = ""          // какая страница загружена в невидимом браузере
    var page = startPage; private set // страница текущей серии
    private var pageReady: (() -> Unit)? = null
    private var waiting: ((String) -> Unit)? = null
    private val seen = HashSet<String>()
    private var lastGiven = ""
    /** что играет сейчас (серия и её поток) и что просим включить — чтобы не принять одно за другое */
    private var playingUrl = ""
    private var playingKey = ""
    private var jobKey = ""
    private var jobStart = 0L
    var episodes: List<Ep> = emptyList(); private set
    var seasons: List<Season> = emptyList(); private set

    /** Что сейчас на сайте: «2 сезон · 5 серия» и озвучка (пусто — не нашлось). */
    fun nowLabels(): Pair<String, String> {
        fun num(l: String, w: String) = l.trim().let { if (it.matches(Regex("\\d+"))) "$it $w" else it }
        val s = seasons.firstOrNull { it.active }?.takeIf { seasons.size > 1 }?.let { num(it.label, "сезон") }
        val e = episodes.firstOrNull { it.active }?.let { num(it.label, "серия") }
        return listOfNotNull(s, e).joinToString(" · ") to voices.firstOrNull { it.active }?.label.orEmpty()
    }
    private var nextHref = ""         // отдельная кнопка «Следующая серия», если списка нет
    /** Ссылка следующей серии получена заранее. */
    var onPrefetched: ((Ep, String) -> Unit)? = null
    private var prefetched: Pair<String, String>? = null // серия → ссылка на поток
    @Volatile var busy = false; private set

    private val adLike = listOf("vast", "vpaid", "preroll", "midroll", "/ads", "advert", "banner", "promo", "reklama", "/ad/")
    private val skipExt = setOf("ts", "m4s", "aac", "key", "vtt", "jpg", "png", "webp", "js", "css")

    private fun webView(): WebView {
        web?.let { return it }
        val w = WebView(a)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.settings.userAgentString = Play.currentUa
        // слабое устройство: страница без картинок — меньше памяти и трафика (ссылке на видео они не нужны)
        if (!com.kino.app.data.DeviceTier.strong(a)) w.settings.blockNetworkImage = true
        w.isFocusable = false
        // невидимая страница не должна звучать: глушим звук во ВСЕХ кадрах (плеер сайта обычно в iframe
        // другого домена — обычный скрипт туда не достаёт), ещё до того как страница начнёт играть
        docStart = runCatching {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, MUTE_ALL_JS, setOf("*"))
                // серии внутри встроенного плеера (iframe другого сайта): ищем и там, присылают сами
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, FRAME_EP_JS, setOf("*"))
                true
            } else false
        }.getOrDefault(false)
        android.util.Log.i("KinoEp", "webview ${runCatching { androidx.webkit.WebViewCompat.getCurrentWebViewPackage(a)?.versionName }.getOrNull()} docStart=$docStart")
        w.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun report(json: String, frame: String) {
                if (json.length > 200_000 || !frame.startsWith("http")) return
                h.post { frameReports[frame] = json }
            }
        }, "KinoEpBridge")
        w.webViewClient = object : com.kino.app.player.SafeWebClient() {
            override fun shouldInterceptRequest(view: WebView, r: WebResourceRequest): WebResourceResponse? {
                val u = r.url
                if (!r.isForMainFrame && AdBlock.isAd(u, android.net.Uri.parse(loaded).host.orEmpty()))
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                sniff(u.toString())
                // старый WebView (Android TV, проекторы): скрипты «в начало каждого кадра» не поддерживаются —
                // тогда сами вставляем их в страницы встроенных плееров, иначе серии внутри плеера не найти
                if (!docStart && !r.isForMainFrame && r.method == "GET" && (r.requestHeaders["Accept"] ?: "").contains("text/html"))
                    return runCatching { injectFrame(r, MUTE_ALL_JS + ";" + FRAME_EP_JS) }.getOrNull()
                return null
            }
            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(MUTE_JS, null)
                val cb = pageReady ?: return
                pageReady = null
                h.postDelayed(cb, 1500) // даём странице дорисоваться
            }
        }
        // во весь экран, но под плеером: сайт считает страницу видимой, и её плеер можно «нажать»
        val root = room()
        root.addView(w, 0, FrameLayout.LayoutParams(-1, -1))
        w.visibility = View.VISIBLE
        web = w
        return w
    }

    private var docStart = false

    private fun open(url: String, then: () -> Unit) {
        val w = webView()
        w.onResume()  // после найденной ссылки браузер ставится на паузу — без этого второй раз «не нажимается»
        if (loaded == url) {
            val prev = pageReady
            // страница ещё грузится для другого (поиск серий) — выполним оба, а не только последнее
            if (prev != null) pageReady = { prev(); then() } else then()
            return
        }
        loaded = url
        frameReports.clear()
        pageReady = then
        w.onResume()
        w.loadUrl(url)
    }

    private fun sniff(url: String) {
        if (isPreview(url)) return
        val lower = url.lowercase()
        val ext = Formats.ext(android.net.Uri.parse(url).lastPathSegment ?: "")
        if (isSubFile(url)) {
            if (aside.isNotEmpty() && jobKey == aside) return
            h.post { if (subs.size < 30 && !subs.containsKey(url)) { subs[url] = subLabel(url); rememberSub(page, url); onExtras?.invoke() } }
            return
        }
        if (ext in skipExt) return
        val stream = lower.contains(".m3u8") || lower.contains(".mpd") || ext in Formats.video
        if (!stream || adLike.any { lower.contains(it) }) return
        h.post {
            // страница «проснулась» и дозапросила поток прошлой серии — это не ответ на нажатие
            if (url == lastGiven && SystemClock.uptimeMillis() - jobStart < 2500) return@post
            if (!seen.add(url)) return@post
            val cb = waiting ?: return@post
            // поток серии, которая уже играет, — не ответ на просьбу включить другую
            if (url == playingUrl && jobKey != playingKey) { android.util.Log.i("KinoEp", "ignore: это поток текущей серии"); return@post }
            lastGiven = url
            waiting = null
            web?.evaluateJavascript(MUTE_JS, null)
            h.postDelayed({ web?.onPause(); cb(url) }, 300) // первым обычно приходит master-плейлист
        }
    }

    // ---------------- список серий ----------------

    /** Прочитать серии на странице текущей серии. */
    /** Прочитать серии со страницы. force — искать заново, даже если уже искали (кнопка «Серии»). */
    fun load(force: Boolean = false, done: (List<Ep>) -> Unit) {
        // уже нашли (фоновый поиск при открытии) — сразу, без повторной загрузки страницы
        if (!force && ready && readyPage == page) { done(episodes); return }
        loadWaiters += done
        if (loadWaiters.size > 1) return  // поиск уже идёт — дождёмся его
        loadSeq++
        val seq = loadSeq
        h.postDelayed({ if (loadWaiters.isNotEmpty() && seq == loadSeq) flushLoad(episodes) }, 40_000) // страница так и не загрузилась
        kickLoad(seq, force)
    }
    private var loadSeq = 0
    private fun flushLoad(eps: List<Ep>) { val w = loadWaiters.toList(); loadWaiters.clear(); w.forEach { it(eps) } }
    private fun kickLoad(seq: Int, force: Boolean) {
        if (seq != loadSeq || loadWaiters.isEmpty()) return
        // идёт включение серии/свежая ссылка — не перезагружаем страницу у него из-под ног, ждём
        if (busy) { h.postDelayed({ kickLoad(seq, force) }, 1000); return }
        val pg = page
        if (force && loaded == pg) frameReports.clear()
        open(page) { scan { eps -> ready = true; readyPage = pg; if (seq == loadSeq) flushLoad(eps) } }
    }
    private val loadWaiters = mutableListOf<(List<Ep>) -> Unit>()
    /** Список серий уже прочитан с текущей страницы. */
    var ready = false; private set
    private var readyPage = ""
    /** Идёт поиск серий — страницу не трогаем. */
    val scanning get() = loadWaiters.isNotEmpty()

    private fun scan(done0: (List<Ep>) -> Unit) {
        val done: (List<Ep>) -> Unit = { eps ->
            android.util.Log.i("KinoEp", "scan: ${eps.size} серий, ${seasons.size} сезонов, кадр=${eps.firstOrNull()?.frame?.isNotEmpty()}, активная=${eps.firstOrNull { it.active }?.label}, кадров с отчётом=${frameReports.size}")
            done0(eps)
        }
        val w = web ?: return done(emptyList())
        w.evaluateJavascript(FIND_JS) { r ->
            val top = runCatching { JSONObject(org.json.JSONTokener(r).nextValue().toString()) }.getOrNull()
            val topCount = top?.optJSONArray("eps")?.length() ?: 0
            if (topCount >= 2) { parse(top!!, ""); done(episodes); extras { }; return@evaluateJavascript }
            // на странице серий нет — ждём, что найдут встроенные плееры (до ~3 с), берём самый полный список
            var tries = 0
            fun pick() {
                val best = frameReports.entries.mapNotNull { (f, j) -> runCatching { f to JSONObject(j) }.getOrNull() }
                    .maxByOrNull { it.second.optJSONArray("eps")?.length() ?: 0 }
                val n = best?.second?.optJSONArray("eps")?.length() ?: 0
                if (n >= 2 || tries++ >= 6) {
                    if (n >= 2) parse(best!!.second, best.first) else if (top != null) parse(top, "") else { episodes = emptyList(); seasons = emptyList() }
                    done(episodes); extras { }
                } else h.postDelayed({ pick() }, 500)
            }
            pick()
        }
    }

    private fun parse(o: JSONObject, frame: String) {
            runCatching {
                nextHref = if (frame.isEmpty()) o.optString("next") else nextHref
                val sa = o.optJSONArray("seasons") ?: JSONArray()
                seasons = (0 until sa.length()).map { i -> sa.getJSONObject(i).let { Season(it.getInt("i"), it.getString("t"), it.optBoolean("a")) } }
                val arr = o.optJSONArray("eps") ?: JSONArray()
                episodes = (0 until arr.length()).map { i ->
                    val e = arr.getJSONObject(i)
                    val href = e.optString("h")
                    Ep(e.getInt("i"), e.getString("t"), e.optBoolean("a") || (frame.isEmpty() && href.isNotBlank() && same(href, page)),
                        if (frame.isEmpty()) href else "", e.optInt("s", -1), frame)
                }
                // активной может оказаться серия с тем же номером в другом сезоне — оставляем только в активном сезоне
                val activeSeason = seasons.firstOrNull { it.active }?.index
                if (activeSeason != null && episodes.count { it.active } > 1)
                    episodes = episodes.map { if (it.active && it.season >= 0 && it.season != activeSeason) it.copy(active = false) else it }
                applyCurrent()
            }.onFailure { episodes = emptyList(); seasons = emptyList() }
    }

    /** Серия по подписи и сезону (в заново прочитанном списке номера могут быть другими). */
    fun find(label: String, season: String): Ep? = episodes.firstOrNull { it.label == label && (season.isEmpty() || seasonLabel(it) == season) }
        ?: if (seasons.isEmpty()) episodes.firstOrNull { it.label == label } else null

    /** Прочитать список серий заново при следующей просьбе. */
    fun forget() { ready = false }

    fun seasonLabel(e: Ep) = seasons.firstOrNull { it.index == e.season }?.label.orEmpty()

    /** Серия с таким номером («s2e4»; s0 — сезон не назван: тогда сначала ищем в активном). */
    private fun byTag(t: String): Ep? {
        fun split(x: String) = x.substringBefore('e') to x.substringAfter('e')
        val (ws, we) = split(t)
        val hits = episodes.filter { e ->
            val (s, n) = split(com.kino.app.data.Repo.epTag("${seasonLabel(e)} | ${e.label}") ?: return@filter false)
            n == we && (s == ws || s == "s0" || ws == "s0")
        }
        val act = seasons.firstOrNull { it.active }?.index
        return hits.firstOrNull { act != null && it.season == act } ?: hits.firstOrNull()
    }

    /** Серия из списка по названию видео («…Сезон 2, Серия 4»); null — списка нет или такой серии нет. */
    fun byName(name: String): Ep? = com.kino.app.data.Repo.epTag(name)?.let { byTag(it) }

    /** Включена через Kino: подпись, сезон, страница. Главнее всего, что отмечено на сайте. */
    private var chosen: Ep? = null
    private var chosenSeason = ""
    /** Открыта не через список: номер из названия видео. */
    private var nameTag: String? = null

    /**
     * Отметить в списке серию, которая действительно играет. Отметке сайта не верим: на заново открытой странице
     * он выделяет свою (первую, последнюю или ту, что готовили заранее) — отсюда были неверный номер и «следующая».
     */
    private fun applyCurrent() {
        if (episodes.isEmpty()) return
        val c = chosen
        val hit: Ep? = when {
            c != null -> episodes.firstOrNull { it.label == c.label && (chosenSeason.isEmpty() || seasons.isEmpty() || seasonLabel(it) == chosenSeason) }
                ?: byName("$chosenSeason | ${c.label}")
            nameTag != null -> byTag(nameTag!!)
            // у страницы серии своя ссылка пустая (она уже открыта), у остальных — есть
            else -> episodes.singleOrNull { it.frame.isEmpty() && (it.href.isBlank() || same(it.href, page)) }?.takeIf { episodes.size > 1 }
                ?: PAGE_EP.find(page)?.let { m -> m.groupValues.drop(1).filter { it.isNotEmpty() }.let { byTag("s${it[0].toInt()}e${it[1].toInt()}") } }
                ?: return   // узнать неоткуда — остаётся отметка сайта
        }
        android.util.Log.i("KinoEp", "играет «${hit?.label}» (${if (c != null) "выбрана" else nameTag ?: "страница"}), сайт отметил «${episodes.firstOrNull { it.active }?.label}»")
        // серии нет в списке (показан другой сезон) — лучше без отметки, чем чужая
        episodes = episodes.map { it.copy(active = it === hit) }
        if (hit != null && hit.season >= 0) seasons = seasons.map { it.copy(active = it.index == hit.season) }
    }

    /** Что сейчас играет (открыли с сайта, а не через список): поток и отмеченная серия. */
    fun nowPlaying(url: String?) {
        if (url.isNullOrBlank()) return
        playingUrl = url
        episodes.firstOrNull { it.active }?.let { playingKey = it.label + "|" + it.season }
    }

    /** Сверить «активную» серию с названием текущего видео («Сезон 2, Серия 4»): сайт мог пометить не ту. */
    fun alignActive(name: String?) {
        nameTag = name?.let { com.kino.app.data.Repo.epTag(it) }
        applyCurrent()
    }

    // ---------------- субтитры и озвучка на странице ----------------

    /** Найти на странице субтитры и выбор озвучки. */
    private fun extras(done: () -> Unit) {
        val w = web ?: return done()
        w.evaluateJavascript(EXTRAS_JS) { r ->
            runCatching {
                val o = JSONObject(org.json.JSONTokener(r).nextValue().toString())
                val sa = o.optJSONArray("subs") ?: JSONArray()
                var added = false
                for (i in 0 until sa.length()) {
                    val e = sa.getJSONObject(i)
                    val u = e.optString("u")
                    if (u.startsWith("http") && !subs.containsKey(u) && subs.size < 30) {
                        subs[u] = e.optString("t").ifBlank { subLabel(u) }; rememberSub(page, u); added = true
                    }
                }
                val va = o.optJSONArray("voices") ?: JSONArray()
                val nv = (0 until va.length()).map { i -> va.getJSONObject(i).let { Voice(it.getInt("i"), it.getString("t"), it.optBoolean("a")) } }
                if (nv.size >= 2 && nv.map { it.label } != voices.map { it.label }) { voices = nv; added = true }
                if (added) onExtras?.invoke()
            }
            done()
        }
    }

    /** Переключить озвучку на сайте и поймать новый поток. done(ссылка или null). */
    fun pickVoice(v: Voice, done: (String?) -> Unit) {
        val old = jobDone.takeIf { busy && !jobUser }
        val my = ++gen; jobDone = null; jobUser = true
        old?.let { cb -> h.post { cb(null) } }
        busy = true
        var finished = false
        val finish: (String?) -> Unit = { u -> if (!finished) { finished = true; if (my == gen) { busy = false; waiting = null }; done(u) } }
        seen.clear()
        open(page) {
            extras {
                waiting = { u -> finish(u) }
                web?.evaluateJavascript("(function(){var e=document.querySelector('[data-kino-voice=\"${v.index}\"]');if(!e)return 'no';" +
                    "if(e.tagName==='OPTION'){var s=e.parentElement;while(s&&s.tagName!=='SELECT')s=s.parentElement;" +
                    "if(s){s.value=e.value;s.dispatchEvent(new Event('input',{bubbles:true}));s.dispatchEvent(new Event('change',{bubbles:true}));}}" +
                    "else{try{e.scrollIntoView({block:'center'});}catch(x){} e.click();}return 'ok';})()", null)
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 2500)
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 7000)
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 13000)
            }
        }
        h.postDelayed({ finish(null) }, 30_000)
        voices = voices.map { it.copy(active = it.index == v.index) }
    }

    private fun same(x: String, y: String) = x.substringBefore('#').trimEnd('/') == y.substringBefore('#').trimEnd('/')

    /** Следующая серия: по списку, а без списка — по кнопке «Следующая серия» на странице. */
    fun next(): Ep? {
        val i = episodes.indexOfFirst { it.active }
        if (i >= 0) episodes.getOrNull(i + 1)?.let { return it }
        if (nextHref.isNotBlank()) return Ep(-1, "Следующая серия", false, nextHref)
        return null
    }

    fun prev(): Ep? {
        val i = episodes.indexOfFirst { it.active }
        return if (i > 0) episodes[i - 1] else null
    }

    // ---------------- включить серию ----------------

    /** Включить серию. done(ссылка на поток или null, страница серии). */
    fun play(ep: Ep, done: (String?, String) -> Unit) {
        subs.clear()  // у новой серии свои субтитры — найдём заново
        onExtras?.invoke()
        val key = ep.label + "|" + ep.href
        // заготовленная заранее ссылка — только если она для этой самой серии и не совпадает с текущей
        prefetched?.let { (k, url) -> if (k == key && url != playingUrl) { prefetched = null; playingUrl = url; mark(ep); done(url, ep.href.ifBlank { page }); return } }
        prefetched = null
        start(ep, user = true) { url -> if (url != null) { playingUrl = url; mark(ep) }; done(url, ep.href.ifBlank { page }) }
    }

    /** Заранее получить ссылку на следующую серию (под конец текущей), чтобы переключиться сразу. */
    fun prefetchNext() {
        val nx = next() ?: return
        val key = nx.label + "|" + nx.href
        if (busy || prefetched?.first == key) return
        start(nx, user = false) { url -> if (url != null) { prefetched = key to url; onPrefetched?.invoke(nx, url) } }
    }

    /** Соседняя серия нужна только послушать: её субтитры к текущей не добавляем, страницу потом останавливаем. */
    fun peek(ep: Ep, done: (String?) -> Unit) {
        aside = ep.label + "|" + ep.season
        start(ep, user = false) { url -> aside = ""; if (!busy) stopPage(); done(url) }
    }
    private var aside = ""

    private fun mark(ep: Ep) {
        playingKey = ep.label + "|" + ep.season
        chosen = ep; chosenSeason = seasonLabel(ep)
        if (ep.href.isNotBlank()) page = ep.href
        episodes = episodes.map { it.copy(active = it.index == ep.index && it.href == ep.href && it.season == ep.season) }
        if (ep.season >= 0) seasons = seasons.map { it.copy(active = it.index == ep.season) }
        // на странице новой серии список мог измениться — перечитаем тихо
        if (ep.href.isNotBlank()) h.postDelayed({ if (!busy) open(page) { scan { stopPage() } } }, 800)
    }

    /** Только получить ссылку на поток серии (для скачивания сезона), не переключая текущую. */
    fun fetch(ep: Ep, done: (String?) -> Unit) = start(ep, user = false, done = done)

    /**
     * Задания невидимого браузера идут строго по одному. Раньше фоновые (свежая ссылка, следующая серия)
     * шли одновременно с нажатой серией в том же браузере: перезагружали страницу, перехватывали её поток —
     * и после пары переключений серии «переставали включаться».
     * Нажатая пользователем серия отменяет фоновое задание; фоновое ждёт, пока браузер освободится.
     */
    private var gen = 0
    private var jobDone: ((String?) -> Unit)? = null
    private var jobUser = false

    private fun start(ep: Ep, user: Boolean, tries: Int = 0, done: (String?) -> Unit) {
        if ((busy || scanning) && !user) {
            if ((busy && jobUser) || tries >= 30) { done(null); return }  // занято нажатой серией — фоновое не нужно
            h.postDelayed({ start(ep, false, tries + 1, done) }, 1500); return
        }
        // «серия по названию» (свежая ссылка): к этому моменту список серий мог уже найтись — просим именно её,
        // а не ту, что сайт включает по умолчанию
        if (ep.index < 0) byName(ep.label)?.let { found -> return start(found, user, tries, done) }
        // список серий ещё не читали — сначала читаем, иначе сайт отдаст серию «по умолчанию» (обычно первую)
        if (ep.index < 0 && !ready && !user && com.kino.app.data.Repo.epTag(ep.label) != null) {
            load { start(ep.copy(index = -2), user, tries, done) }; return
        }
        // отменяем идущее: фоновому сообщаем «нет», нажатое пользователем просто заменяется новым
        val old = jobDone.takeIf { busy && !jobUser }
        val my = ++gen
        jobDone = done; jobUser = user
        waiting = null
        old?.let { cb -> h.post { cb(null) } }
        android.util.Log.i("KinoEp", "job#$my ${if (user) "user" else "bg"} «${ep.label}» s=${ep.season} i=${ep.index} frame=${ep.frame.isNotEmpty()}")
        val end: (String?) -> Unit = { u -> android.util.Log.i("KinoEp", "job#$my result=${u ?: "null"} current=${my == gen}"); if (my == gen) { jobDone = null; done(u) } }
        startOnce(ep, 22_000, my) { u ->
            if (my != gen) return@startOnce
            if (u != null) { end(u); return@startOnce }
            android.util.Log.i("KinoEp", "job#$my retry")
            loaded = ""; seen.clear()   // страница могла «зависнуть» или потерять отметки серий — с чистого листа
            startOnce(ep, 28_000, my, end)
        }
    }

    /**
     * Найти серию на странице заново по названию (и сезону): после перезагрузки страницы или встроенного плеера
     * старые номера/адрес кадра могли поменяться — тогда нажималась не та серия или ничего.
     */
    private fun locate(ep: Ep, cb: (Ep) -> Unit) {
        val w = web ?: return cb(ep)
        if (ep.index < 0 || (ep.href.isNotBlank() && ep.frame.isEmpty())) return cb(ep)
        val seasonLabel = seasons.firstOrNull { it.index == ep.season }?.label
        fun match(o: JSONObject, frame: String): Ep? {
            val arr = o.optJSONArray("eps") ?: return null
            val sa = o.optJSONArray("seasons")
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                if (e.optString("t") != ep.label) continue
                val s = e.optInt("s", -1)
                if (seasonLabel != null && sa != null && s in 0 until sa.length() &&
                    sa.getJSONObject(s).optString("t") != seasonLabel) continue
                return ep.copy(index = e.getInt("i"), season = s, frame = frame)
            }
            return null
        }
        var tries = 0
        fun attempt() {
            w.evaluateJavascript(FIND_JS) { r ->
                val top = runCatching { JSONObject(org.json.JSONTokener(r).nextValue().toString()) }.getOrNull()
                val hit = top?.let { runCatching { match(it, "") }.getOrNull() }
                    ?: frameReports.entries.toList().firstNotNullOfOrNull { (f, j) -> runCatching { match(JSONObject(j), f) }.getOrNull() }
                if (hit != null || tries++ >= 10) { android.util.Log.i("KinoEp", "locate «${ep.label}» -> ${hit?.let { "i=${it.index} frame=${it.frame.isNotEmpty()}" } ?: "not found"}"); cb(hit ?: ep) } else h.postDelayed({ attempt() }, 500)
            }
        }
        attempt()
    }

    private fun startOnce(ep0: Ep, timeout: Long, my: Int, done: (String?) -> Unit) {
        busy = true
        var finished = false
        val finish: (String?) -> Unit = { u ->
            if (!finished) {
                finished = true
                if (my == gen) { busy = false; waiting = null; done(u) }   // устаревшее задание — молча
            }
        }
        val target = ep0.href.ifBlank { page }
        // уже виденные ссылки забываем всегда: при возврате к прошлой серии на той же странице
        // сайт отдаёт тот же адрес — раньше он игнорировался, и серия «не включалась»
        seen.clear(); jobStart = SystemClock.uptimeMillis()
        jobKey = ep0.label + "|" + ep0.season
        open(target) { if (my != gen) return@open; locate(ep0) { ep ->
            if (finished || my != gen) return@locate
            // ответом считаем только поток, пришедший ПОСЛЕ нажатия на серию: до него плеер сайта
            // часто сам грузит серию «по умолчанию» (обычно первую) — её принимали за нужную
            val arm = { if (!finished && my == gen) waiting = { u -> finish(u) } }
            if (ep.frame.isNotEmpty()) {
                // серия во встроенном плеере: просим его скрипт нажать (сначала сезон, потом серию)
                val f = org.json.JSONObject.quote(ep.frame)
                fun post(kind: String, i: Int) = web?.evaluateJavascript("(function(){var d={kino:'$kind',i:$i,frame:$f};" +
                    "document.querySelectorAll('iframe').forEach(function(x){try{x.contentWindow.postMessage(d,'*')}catch(e){}});})()", null)
                if (ep.season >= 0) { post("season", ep.season); h.postDelayed({ arm(); post("ep", ep.index) }, 1300) }
                else { arm(); post("ep", ep.index) }
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 3000)
            } else if (ep.href.isBlank()) {
                // серия из другого сезона: сначала открыть вкладку сезона, потом нажать серию
                arm()   // нажатие ниже — ответом будет поток, пришедший с этого момента
                web?.evaluateJavascript("(function(){var e=document.querySelector('[data-kino-ep=\"${ep.index}\"]');if(!e)return 'no';" +
                    "var s=${ep.season}>=0?document.querySelector('[data-kino-season=\"${ep.season}\"]'):null;" +
                    "function go(){try{e.scrollIntoView({block:'center'});}catch(x){} e.click();}" +
                    "if(s && (e.offsetParent===null || !/active|current|selected/.test((s.className||'')+''))){try{s.click();}catch(x){} setTimeout(go,1300);return 'season';} else go();" +
                    "return 'ok';})()") { res -> if (res?.contains("season") == true) { waiting = null; h.postDelayed(arm, 1200) } }
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 2500)
            } else {
                arm()   // своя страница у серии — её поток и есть ответ
                h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 800)
            }
            // заставка или реклама перед видео — нажимаем ещё раз
            h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 6000)
            h.postDelayed({ if (!finished && my == gen) tapPlayer() }, 12000)
        } }
        h.postDelayed({ finish(null) }, timeout)
    }

    /** Нажать в центр плеера на странице (работает и для встроенного плеера другого сайта). */
    private fun tapPlayer() {
        val w = web ?: return
        w.evaluateJavascript(PLAYER_RECT_JS) { r ->
            val o = runCatching { JSONObject(org.json.JSONTokener(r).nextValue().toString()) }.getOrNull() ?: return@evaluateJavascript
            // CSS-пиксели → пиксели WebView
            val vw = o.optDouble("vw", 0.0).toFloat()
            val scale = if (vw > 0) w.width / vw else a.resources.displayMetrics.density
            val x = o.optDouble("x").toFloat() * scale
            val y = o.optDouble("y").toFloat() * scale
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
            val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0)
            w.dispatchTouchEvent(down); w.dispatchTouchEvent(up)
            down.recycle(); up.recycle()
        }
    }

    /** Ссылку получили — останавливаем страницу целиком (звук, видео, трафик), но браузер оставляем. */
    fun stopPage() {
        if (scanning || busy) { web?.evaluateJavascript(MUTE_JS, null); return } // список серий читается / идёт включение серии
        web?.let { it.stopLoading(); it.loadUrl("about:blank"); it.onPause() }
        loaded = ""; waiting = null; pageReady = null
    }

    fun release() {
        web?.let { w -> (w.parent as? ViewGroup)?.removeView(w); w.destroy() }
        web = null; loaded = ""
    }

    companion object {
        /** Немые мини-ролики, которые Яндекс крутит в результатах поиска, — это не само видео. */
        fun isPreview(url: String) = android.net.Uri.parse(url).host.orEmpty().startsWith("video-preview.")

        /** Загрузить страницу встроенного плеера сами и вставить в неё наши скрипты (для WebView без DOCUMENT_START_SCRIPT). */
        fun injectFrame(r: WebResourceRequest, script: String): WebResourceResponse? {
            val url = r.url.toString()
            val cm = android.webkit.CookieManager.getInstance()
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 15_000; c.instanceFollowRedirects = true
            r.requestHeaders.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.setRequestProperty("User-Agent", Play.currentUa)
            cm.getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
            val code = c.responseCode
            c.headerFields["Set-Cookie"]?.forEach { cm.setCookie(url, it) }
            val type = c.contentType.orEmpty()
            if (code !in 200..299 || !type.contains("html")) { c.disconnect(); return null } // не страница — пусть WebView грузит сам
            val cs = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1) ?: "utf-8"
            val html = c.inputStream.use { it.readBytes() }.toString(runCatching { java.nio.charset.Charset.forName(cs) }.getOrDefault(Charsets.UTF_8))
            val tag = "<script>" + script + "</script>"
            val m = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
            val out = if (m != null) html.substring(0, m.range.last + 1) + tag + html.substring(m.range.last + 1) else tag + html
            val headers = c.headerFields.filterKeys { k -> k != null && !k.equals("Content-Security-Policy", true) &&
                !k.equals("Content-Length", true) && !k.equals("Content-Encoding", true) && !k.equals("Transfer-Encoding", true) &&
                !k.equals("Set-Cookie", true) && !k.equals("Content-Type", true) }
                .mapValues { it.value.joinToString(", ") }
            android.util.Log.i("KinoEp", "inject frame ${url.take(80)}")
            return WebResourceResponse("text/html", "utf-8", code, c.responseMessage ?: "OK", headers,
                java.io.ByteArrayInputStream(out.toByteArray(Charsets.UTF_8)))
        }

        /** Номер серии в адресе: «#t:1-s:1-e:25», «/1-season/25-episode», «/1-sezon/25-seriya». */
        private val PAGE_EP = Regex("""s:(\d{1,2})-e:(\d{1,3})|/(\d{1,2})-(?:season|sezon)/(\d{1,3})-(?:episode|seriya|seria)""")

        /** Название сериала без «1 сезон», «25 серия», «1–26 серия». */
        fun baseName(name: String): String = com.kino.app.ui.home.Covers.cleanTitle(name).replace(BASE_CUT, "").trim()
        private val BASE_CUT = Regex("""(?i)\s*[·,–—-]?\s*((\d+\s*[-–—,]\s*)*\d+\s*(-?й\s*)?сезон|сезон\s*\d+|((\d+\s*[-–—,]\s*)*\d+\s*(-?я\s*)?)?(серия|серии|серий|эпизод|episode)).*$""")

        private val SEASON_IN_TITLE = Regex("""(?i)(?<![\d–—-])\d{1,2}\s*(?:-?й\s*)?сезон|сезон\s*\d{1,2}(?!\s*[-–—]\s*\d)""")

        /** «Сериал · 1 сезон, 25 серия». */
        fun fullName(title: String, season: String, ep: String): String {
            val base = baseName(title)
            // на странице сезоны не перечислены, но в заголовке он есть («2 сезон 1–12 серия») — не теряем
            val se = season.ifBlank { SEASON_IN_TITLE.find(title)?.value?.trim().orEmpty() }
            val l = if (se.isNotBlank() && !ep.contains("сезон", true)) "$se, $ep" else ep
            return if (base.isNotBlank() && !l.contains(base, true)) "$base · $l" else l
        }

        /** Серия, отмеченная на открытой странице (ответ FIND_JS): сезон, серия, переключается ли на той же странице. null — неясно. */
        fun activeOn(json: String?): Triple<String, String, Boolean>? = runCatching {
            val o = JSONObject(json!!)
            val ss = o.optJSONArray("seasons") ?: JSONArray(); val es = o.optJSONArray("eps") ?: return null
            if (es.length() < 2) return null
            val season = (0 until ss.length()).map { ss.getJSONObject(it) }.firstOrNull { it.optBoolean("a") }
            var act = (0 until es.length()).map { es.getJSONObject(it) }.filter { it.optBoolean("a") }
            if (act.size > 1 && season != null) act = act.filter { it.optInt("s", -1) == season.getInt("i") }
            val e = act.singleOrNull() ?: return null
            Triple(season?.optString("t").orEmpty(), e.getString("t"), e.optString("h").isBlank() && (0 until es.length()).count { es.getJSONObject(it).optString("h").isBlank() } > 1)
        }.getOrNull()

        /** То же, что FRAME_EP_JS, но ищет только по просьбе (обычный просмотр сайта не замедляем). */
        val FRAME_EP_LAZY_JS: String get() = FRAME_EP_JS.replace("if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',later);else later();", "")

        private val subExts = setOf("vtt", "srt", "ass", "ssa")
        private val known = HashMap<String, LinkedHashMap<String, String>>()
        private fun key(page: String) = page.substringBefore('#').trimEnd('/')

        /** Файл субтитров, а не кусок HLS-субтитров (их плеер берёт из потока сам). */
        fun isSubFile(url: String): Boolean {
            val u = android.net.Uri.parse(url)
            val seg = u.lastPathSegment ?: return false
            if (Formats.ext(seg) !in subExts) return false
            val nameOnly = seg.substringBeforeLast('.')
            return !Regex("(?i)(seg|segment|chunk|frag|part)[-_]?\\d+|^\\d+$").containsMatchIn(nameOnly)
        }

        /** Понятное название по имени файла: «Русские», «English» или само имя. */
        fun subLabel(url: String): String {
            val n = java.net.URLDecoder.decode(android.net.Uri.parse(url).lastPathSegment ?: "субтитры", "UTF-8").substringBeforeLast('.')
            val l = n.lowercase()
            return when {
                Regex("(^|[^a-z])(rus?|russian)([^a-z]|$)").containsMatchIn(l) || l.contains("рус") -> "Русские · $n"
                Regex("(^|[^a-z])(en|eng|english)([^a-z]|$)").containsMatchIn(l) -> "English · $n"
                Regex("(^|[^a-z])(uk|ukr|ua)([^a-z]|$)").containsMatchIn(l) -> "Українські · $n"
                else -> n.take(40)
            }
        }

        /** Запомнить субтитры страницы (из встроенного браузера), чтобы плеер их предложил. */
        @Synchronized fun rememberSub(page: String, url: String) {
            if (!page.startsWith("http")) return
            val m = known.getOrPut(key(page)) { LinkedHashMap() }
            if (m.size < 30 && !m.containsKey(url)) m[url] = subLabel(url)
            while (known.size > 20) known.remove(known.keys.first())
        }

        @Synchronized fun known(page: String): Map<String, String>? = known[key(page)]?.let { LinkedHashMap(it) }

        /** В каждом кадре с самого начала: любое видео/звук на странице — без звука и на паузе после старта. */
        const val MUTE_ALL_JS = "(function(){try{var P=HTMLMediaElement.prototype;if(P.__km)return;P.__km=1;" +
            "var op=P.play;P.play=function(){try{this.muted=true;this.volume=0;}catch(e){}return op.apply(this,arguments)};" +
            "try{Object.defineProperty(P,'muted',{get:function(){return true},set:function(){},configurable:true});}catch(e){}" +
            "try{var vd=Object.getOwnPropertyDescriptor(P,'volume');Object.defineProperty(P,'volume',{get:function(){return 0},set:function(v){vd&&vd.set&&vd.set.call(this,0)},configurable:true});}catch(e){}" +
            "document.addEventListener('playing',function(e){var t=e.target;if(t&&t.volume!==undefined){try{t.volume=0;}catch(x){}}},true);" +
            // невидимая страница не должна декодировать видео: её плеер отнимал аппаратный декодер у нашего — картинка пропадала, звук шёл
            "document.addEventListener('playing',function(e){var t=e.target;if(t&&t.tagName==='VIDEO'){setTimeout(function(){try{t.pause();}catch(x){}},400);}},true);" +
            "if(window.AudioContext){var AC=window.AudioContext;window.AudioContext=function(){var c=new AC();try{c.suspend();}catch(e){}return c};}" +
            "}catch(e){}})()"

        const val MUTE_JS = "(function(){try{var p=HTMLMediaElement.prototype;if(!p.__k){p.__k=1;var o=p.play;p.play=function(){this.muted=true;return o.apply(this,arguments)};}" +
            "document.querySelectorAll('video,audio').forEach(function(v){v.muted=true;});" +
            "if(!window.__kp){window.__kp=1;document.addEventListener('playing',function(e){var t=e.target;if(t&&t.tagName==='VIDEO')setTimeout(function(){try{t.pause();}catch(x){}},400);},true);}" +
            "document.querySelectorAll('video').forEach(function(v){if(!v.paused)setTimeout(function(){try{v.pause();}catch(x){}},400);});}catch(e){}})()"

        /** Центр самого большого плеера на странице (iframe / video / блок «player»). */
        const val PLAYER_RECT_JS = """
(function(){
 var best=null,ba=0;
 document.querySelectorAll('iframe,video,[class*=player i],[id*=player i]').forEach(function(e){
   var r=e.getBoundingClientRect(), a=r.width*r.height;
   if(r.width>160 && r.height>90 && a>ba){ba=a;best=e;}
 });
 if(!best) return '';
 try{best.scrollIntoView({block:'center'});}catch(x){}
 var r=best.getBoundingClientRect();
 return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2,vw:window.innerWidth});
})()
"""

        /**
         * Читает ссылки на странице: группа серий (кнопки или ссылки с «серия/episode», атрибуты data-episode*,
         * ссылки вида …/episode-5, …-seriya…, s01e05), а также отдельная кнопка «Следующая серия».
         */
        /**
         * Субтитры: <track>, ссылки на .vtt/.srt/.ass и списки в настройках плеера вида «[Русский]https://….vtt».
         * Озвучка: список переводов (атрибуты data-translator…/data-voice…, блоки «translat/voice/dub/озвуч»
         * или подпись «Озвучка:» рядом со списком). Пункты помечаются data-kino-voice.
         */
        const val EXTRAS_JS = """
(function(){
 function txt(e){return ((e.innerText||e.textContent||'')+'').replace(/\s+/g,' ').trim();}
 var subs=[], seenS={};
 function addSub(t,u){ try{u=new URL(u,location.href).href;}catch(x){return;} if(seenS[u]||subs.length>=30)return; seenS[u]=1; subs.push({t:(t||'').trim(),u:u}); }
 document.querySelectorAll('track[src]').forEach(function(t){ if(!t.kind||/subtitles|captions/i.test(t.kind)) addSub(t.label||t.srclang||'',t.getAttribute('src')); });
 document.querySelectorAll('a[href]').forEach(function(a){ if(/\.(vtt|srt|ass)(\?|#|$)/i.test(a.getAttribute('href')||'')) addSub(txt(a),a.getAttribute('href')); });
 var code=''; document.querySelectorAll('script:not([src])').forEach(function(s){ if(code.length<3000000) code+=s.textContent+'\n'; });
 code=code.replace(/\\\//g,'/');
 var m, re=/\[([^\]\[]{1,40})\](https?:\/\/[^,"'\s\]\[]+?\.(?:vtt|srt|ass)[^,"'\s\]\[]*)/gi;
 while((m=re.exec(code))) addSub(m[1],m[2]);
 var re2=/(https?:\/\/[^"'\s,\]\[]+?\.(?:vtt|srt|ass))(?=[?"'\s,\]])/gi;
 while((m=re2.exec(code))) addSub('',m[1]);

 var bad=/^\d{3,4}p|^\d{1,3}$|серия|сезон|episode|season|качеств|quality|^(hd|sd|4k|fullhd)$/i;
 function ok(list){ list=list.filter(function(e){var t=txt(e); return t && t.length<=40;});
   if(list.length<2||list.length>40) return [];
   var b=0; list.forEach(function(e){ if(bad.test(txt(e))) b++; }); return b*2>list.length ? [] : list; }
 function items(box){ var out=[]; box.querySelectorAll('li,a,button,option,[role=option],[role=button],[data-translator_id],[data-translator],[data-voice],[data-voice-id],[data-dub]').forEach(function(e){
   if(!e.querySelector('li,a,button,option')) out.push(e); }); return out; }
 var best=[];
 function consider(list){ list=ok(list); if(list.length>best.length) best=list; }
 var attrEls=document.querySelectorAll('[data-translator_id],[data-translator],[data-voice],[data-voice-id],[data-dub],[data-translation],[data-translation-id]');
 if(attrEls.length>=2){ var g=new Map(); attrEls.forEach(function(e){var p=e.parentElement; var a=g.get(p)||[]; a.push(e); g.set(p,a);}); g.forEach(function(v){ consider(v); }); }
 var vre=/translat|voice|dubb|ozvu|perevod|audio[-_]?track|озвуч|перевод/i;
 if(!best.length) document.querySelectorAll('ul,ol,select,div,nav').forEach(function(b){ var k=(b.id||'')+' '+((b.className||'')+'')+' '+(b.getAttribute('name')||''); if(vre.test(k)) consider(items(b)); });
 var lre=/^(озвучка|озвучки|озвучивание|перевод|переводы|в переводе|voice ?over|voices|dubbing|аудио)\s*:?$/i;
 if(!best.length) document.querySelectorAll('div,span,label,h2,h3,h4,b,strong,p,dt,th').forEach(function(e){ if(e.children.length>1)return; if(!lre.test(txt(e)))return; var box=e.nextElementSibling||e.parentElement; if(box) consider(items(box)); });
 var voices=[];
 document.querySelectorAll('[data-kino-voice]').forEach(function(e){ e.removeAttribute('data-kino-voice'); });
 best.forEach(function(e,i){ e.setAttribute('data-kino-voice',i);
   var act=/active|current|selected|checked/.test(((e.className||'')+'').toLowerCase())||e.selected===true||e.getAttribute('aria-selected')==='true';
   voices.push({i:i,t:txt(e),a:act}); });
 return JSON.stringify({subs:subs,voices:voices});
})()
"""

        val FIND_JS: String get() = "($FIND_FN)()"

        /** В каждом кадре (и во встроенных плеерах): ищет серии и присылает их; по сообщению — нажимает серию/сезон. */
        val FRAME_EP_JS: String get() = """(function(){if(window.__kinoEp)return;window.__kinoEp=1;
 var isTop=(window===window.top); var find=$FIND_FN;
 function scan(){try{var r=find(); if(!isTop&&window.KinoEpBridge){var o=JSON.parse(r); if(o.eps&&o.eps.length>=2)KinoEpBridge.report(r,location.href);}}catch(e){}}
 var n=0; function later(){if(n++<6)setTimeout(function(){scan();later();},n<3?1200:2500);}
 if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',later);else later();
 window.addEventListener('message',function(ev){var d=ev.data; if(!d||!d.kino||(d.kino!=='ep'&&d.kino!=='season'&&d.kino!=='scan'))return;
  if(d.kino==='scan')scan();
  if(d.kino!=='scan'&&d.frame===location.href){var e=document.querySelector(d.kino==='season'?'[data-kino-season="'+d.i+'"]':'[data-kino-ep="'+d.i+'"]');
   if(e){try{e.scrollIntoView({block:'center'})}catch(x){}
    if(e.tagName==='OPTION'){var s=e.parentElement;while(s&&s.tagName!=='SELECT')s=s.parentElement;if(s){s.value=e.value;s.dispatchEvent(new Event('change',{bubbles:true}));}}
    else e.click();}}
  var fs=document.querySelectorAll('iframe');for(var k=0;k<fs.length;k++){try{fs[k].contentWindow.postMessage(d,'*')}catch(x){}}
 });})();"""

        private const val FIND_FN = """
function(){
 function txt(e){return ((e.innerText||e.textContent||'')+'').replace(/\s+/g,' ').trim();}
 function href(e){var a=e.closest?e.closest('a[href]'):null; if(!a&&e.querySelector)a=e.querySelector('a[href]');
   var h=a?a.href:''; if(!h||/^javascript:/.test(h)||h.split('#')[0]===location.href.split('#')[0])return ''; return h;}
 function num(t){var m=(t||'').match(/\d+/); return m?parseInt(m[0]):-1;}
 function isAct(e){var c=((e.className||'')+'').toLowerCase(); return /active|current|selected|playing/.test(c)||!!e.getAttribute('aria-current')||e.selected===true||e.getAttribute('aria-selected')==='true';}
 function groupBy(list){var g=new Map(); list.forEach(function(e){var p=e.parentElement; if(!p)return; var a=g.get(p)||[]; a.push(e); g.set(p,a);}); return g;}
 var all=document.querySelectorAll('[data-episode_id],[data-episode],[data-episode-id],[data-ep],[data-season_id],[data-season],[data-tab_id],li,a,button,option,[role=button],[role=tab],div,span');

 // ---- сезоны ----
 var seasRe=/^(\d{1,2})\s*(сезон|season)$|^(сезон|season)\s*(\d{1,2})$|^(\d{1,2})\s*-?\s*(й|ый)?\s*сезон$/i;
 var sc=[];
 all.forEach(function(e){ var t=txt(e); if(t && t.length<25 && seasRe.test(t) && e.children.length<=2) sc.push(e); });
 var seasEls=[]; groupBy(sc).forEach(function(v){ if(v.length>seasEls.length) seasEls=v; });
 if(seasEls.length<2) seasEls=[];
 var seasons=[];
 seasEls.forEach(function(e,i){ e.setAttribute('data-kino-season',i); seasons.push({i:i,t:txt(e),a:isAct(e),n:num(txt(e)),id:e.getAttribute('data-tab_id')||e.getAttribute('data-season_id')||e.getAttribute('data-season')||''}); });

 // ---- серии ----
 var epText=/(^|\s)(\d{1,3})\s*(серия|серии|эпизод|episode|ep\.?)(\s|$)|^(серия|эпизод|episode)\s*\d{1,3}$/i;
 var epHref=/(episode|seriya|serija|seria|ep)[-_=\/]?\d{1,3}|\/\d{1,3}-(seriya|seria|episode)|s\d{1,2}e\d{1,3}/i;
 var cand=[];
 all.forEach(function(e){
   if(e.hasAttribute('data-kino-season')) return;
   var t=txt(e), cls=((e.className||'')+'').toLowerCase();
   if(!t || t.length>80) return;
   var attr=e.hasAttribute('data-episode_id')||e.hasAttribute('data-episode')||e.hasAttribute('data-episode-id')||e.hasAttribute('data-ep');
   var byText=epText.test(t), byCls=/episode|serie|seriya/.test(cls) && /^\d{1,3}$|серия|episode/i.test(t);
   var byHref=e.tagName==='A' && epHref.test(e.getAttribute('href')||'') && t.length<40;
   if(attr||byText||byCls||byHref){ if(e.children.length>4 && !attr) return; cand.push(e); }
 });
 // группы серий (обычно по одной на сезон), по порядку на странице
 var groups=[]; groupBy(cand).forEach(function(v){ if(v.length>=2) groups.push(v); });
 groups.sort(function(a,b){ return (a[0].compareDocumentPosition(b[0]) & 4) ? -1 : 1; });
 if(!seasons.length && groups.length>1){ var big=groups[0]; groups.forEach(function(v){ if(v.length>big.length) big=v; }); groups=[big]; }

 function seasonOf(e, gi){
   if(!seasons.length) return -1;
   var sid=e.getAttribute('data-season_id')||e.getAttribute('data-season')||e.getAttribute('data-season-id');
   if(!sid){ var p=e.closest?e.closest('[data-season_id],[data-season],[id*=season i],[id*=episodes-list i]'):null;
     if(p){ sid=p.getAttribute('data-season_id')||p.getAttribute('data-season')||((p.id||'').match(/\d+$/)||[''])[0]; } }
   if(sid){ for(var k=0;k<seasons.length;k++){ if(seasons[k].id==sid || seasons[k].n==parseInt(sid)) return k; } }
   if(groups.length===seasons.length) return gi;                    // k-й список — k-й сезон
   var act=-1; seasons.forEach(function(s,k){ if(s.a) act=k; }); return act; // один видимый список — активный сезон
 }
 var out=[], n=0, seen={};
 groups.forEach(function(g, gi){
   var visible=g.some(function(e){return e.offsetParent!==null;});
   // нумерация с нуля (индексы вместо номеров) — сдвигаем на 1
   var bare=g.filter(function(e){return /^\d{1,3}$/.test(txt(e));});
   var zero=bare.length===g.length && bare.some(function(e){return txt(e)==='0';}) ? 1 : 0;
   g.forEach(function(e){
     var t=txt(e); if(/^\d{1,3}$/.test(t)) t='Серия '+(parseInt(t)+zero);
     var h=href(e), s=seasonOf(e, gi), key=s+'|'+t+'|'+h; if(seen[key])return; seen[key]=1;
     e.setAttribute('data-kino-ep', n);
     out.push({i:n,t:t,a:isAct(e)&&(visible||!seasons.length),h:h,s:s}); n++;
   });
 });
 if(seasons.length && !seasons.some(function(s){return s.a;})){ var ae=null; out.forEach(function(e){ if(e.a&&!ae) ae=e; }); if(ae&&ae.s>=0) seasons[ae.s].a=true; }

 var next='';
 document.querySelectorAll('a[href]').forEach(function(a){
   if(next) return; var t=(txt(a)+' '+(a.title||'')+' '+(a.getAttribute('aria-label')||'')).toLowerCase();
   if(/след(ующ[аяий]+)?\s*(сери|эпизод)|next\s*(episode|ep)/.test(t)) next=a.href;
 });
 return JSON.stringify({seasons:seasons,eps:out,next:next});
}
"""
    }
}
