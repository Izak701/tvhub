package com.kino.app.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Collections

/**
 * Блокировщик рекламы — несколько слоёв:
 *  1. Сеть: домены из списков (hosts, AdBlock ||domain^) — хранятся как отсортированные 64-битные хеши (мало памяти).
 *  2. Адреса: правила ||host/path и встроенные шаблоны путей (VAST, prebid, баннеры…).
 *  3. Косметика: CSS-правила ##селектор из EasyList / RU AdList / AdGuard (общие и для конкретных сайтов).
 *  4. Умная защита (в kino.js): липкие баннеры, оверлеи-ловушки, прозрачные ссылки на весь экран.
 *  5. Казино/ставки (в kino.js): баннеры букмекеров и казино по тексту и ссылкам.
 *  6. Всплывающие окна и переходы на чужие сайты.
 * Страница сайта и запросы к самому сайту по спискам доменов не блокируются — так плеер не ломается.
 */
object AdBlock {

    data class FilterList(val id: String, val name: String, val url: String, val desc: String, val level: Int)

    /** Каталог списков. level: 1 — базовый, 2 — усиленный, 3 — максимальный. */
    val CATALOG = listOf(
        FilterList("stevenblack", "StevenBlack hosts", "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts", "Реклама и трекеры, домены", 1),
        FilterList("adaway", "AdAway", "https://adaway.org/hosts.txt", "Мобильная реклама, домены", 1),
        FilterList("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", "Главный мировой список + скрытие баннеров", 2),
        FilterList("ruadlist", "RU AdList", "https://easylist-downloads.adblockplus.org/advblock.txt", "Реклама на русских сайтах", 2),
        FilterList("adguard_ru", "AdGuard Русский", "https://filters.adtidy.org/extension/chromium/filters/1.txt", "Рунет: тизеры, баннеры, видеореклама", 2),
        FilterList("adguard_mobile", "AdGuard Мобильный", "https://filters.adtidy.org/extension/chromium/filters/11.txt", "Реклама в мобильных версиях сайтов", 2),
        FilterList("gambling", "Казино и ставки", "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/gambling.txt", "Домены казино и букмекеров (HaGeZi)", 2),
        FilterList("peterlowe", "Peter Lowe", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext", "Рекламные серверы", 2),
        FilterList("ublock", "uBlock filters", "https://ublockorigin.github.io/uAssets/filters/filters.txt", "Правила uBlock Origin", 3),
        FilterList("adguard_base", "AdGuard Base", "https://filters.adtidy.org/extension/chromium/filters/2.txt", "Большой базовый фильтр AdGuard", 3),
        FilterList("hagezi_pro", "HaGeZi Pro", "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.txt", "Агрессивный список доменов", 3),
        FilterList("easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt", "Трекеры и счётчики", 3),
        FilterList("annoyances", "AdGuard Раздражители", "https://filters.adtidy.org/extension/chromium/filters/14.txt", "Всплывашки, баннеры cookie, «подпишитесь»", 3)
    )

    val LEVELS = listOf("Базовый", "Усиленный", "Максимальный")

    /** Слои — ключи настроек. */
    const val L_NET = "ab_net"
    const val L_PATHS = "ab_paths"
    const val L_COSMETIC = "ab_cosmetic"
    const val L_SMART = "ab_smart"
    const val L_GAMBLING = "ab_gambling"
    const val L_POPUPS = "ab_popups"
    const val L_REDIRECT = "ab_redirect"

    private val BUILTIN = listOf(
        // Google / международные
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "adservice.google.com", "imasdk.googleapis.com",
        "amazon-adsystem.com", "adnxs.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com", "rubiconproject.com",
        "pubmatic.com", "openx.net", "smartadserver.com", "adform.net", "casalemedia.com", "teads.tv", "moatads.com",
        "scorecardresearch.com", "quantserve.com", "zedo.com", "media.net", "yieldmo.com", "sharethrough.com",
        "propellerads.com", "propellerclick.com", "popads.net", "popcash.net", "exoclick.com", "exosrv.com", "juicyads.com",
        "trafficjunky.net", "trafficstars.com", "tsyndicate.com", "adsterra.com", "adsterratech.com", "hilltopads.net",
        "clickadu.com", "a-ads.com", "coinzilla.com", "monetag.com", "galaksion.com", "richpush.co", "pushwhy.com",
        "onclickads.net", "onclkds.com", "adcash.com", "adskeeper.com", "adskeeper.co.uk", "mgid.com", "revcontent.com",
        "bidvertiser.com", "admaven.com", "ad-maven.com", "highperformanceformat.com", "profitablegatecpm.com",
        "effectiveratecpm.com", "realsrv.com", "hpyrdr.com", "pemsrv.com", "onesignal.com", "pushengage.com",
        // Рунет
        "an.yandex.ru", "mc.yandex.ru", "yandexadexchange.net", "adfox.ru", "adfox.yandex.ru", "ads.adfox.ru", "adriver.ru",
        "betweendigital.com", "ad.mail.ru", "top-fwz1.mail.ru", "r.mail.ru", "ads.vk.com", "ad.vk.com", "target.my.com",
        "marketgid.com", "directadvert.ru", "relap.io", "sape.ru", "admitad.com", "rtbhouse.com",
        "buzzoola.com", "otm-r.com", "hybrid.ai", "begun.ru", "luxup.ru", "kadam.net", "tizer.net", "medialand.ru",
        "smi2.ru", "smi2.net", "24smi.org", "lentainform.com", "adlabs.ru", "dsp-rambler.ru", "ssp.rambler.ru",
        "gravitec.net", "sendpulse.com", "pushwoosh.com", "pushnotifications.ru", "adhigh.net",
        "advmusic.com", "videonow.ru", "adwile.com", "mobidriven.com", "rotaban.ru", "astralab.ru", "adsniper.ru"
    )

    private val PATHS = listOf(
        "/ads/", "/adserver", "/advert", "/adv/", "/banners/", "/popunder", "/pop.js", "/prebid",
        "pagead", "/vast/", "vast.xml", "/vpaid", "adsbygoogle", "/rtb/", "/adframe", "/adfox", "/adriver", "/preroll",
        "/promo/popup", "/clickunder", "/vastroll", "/getvast", "vast.php", "/vast?"
    )

    // ---------------- данные ----------------

    @Volatile private var hostHashes = LongArray(0)          // отсортированные хеши доменов
    @Volatile private var builtinHashes = LongArray(0)
    @Volatile private var allow: Set<String> = emptySet()     // @@||domain^
    @Volatile private var urlRules: Map<String, List<String>> = emptyMap() // host → префиксы путей
    @Volatile private var genericSimple: Set<String> = emptySet()           // ".cls" / "#id"
    @Volatile private var genericComplex: List<String> = emptyList()
    @Volatile private var siteCss: Map<String, List<String>> = emptyMap()   // domain → селекторы

    private lateinit var dir: File
    private lateinit var appCtx: Context

    /** Журнал последних блокировок (для режима разработчика). */
    val log: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var sessionBlocked = 0; private set

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        dir = File(ctx.filesDir, "adblock").apply { mkdirs() }
        builtinHashes = BUILTIN.map { hash(it) }.toLongArray().also { it.sort() }
        Thread { runCatching { load() } }.start()
        File(ctx.filesDir, "adblock_hosts.txt").delete() // старый формат
        // перенос старых «своих» списков
        prefs().getString("adLists", null)?.let { old ->
            val known = CATALOG.map { it.url }.toSet()
            setCustomLists(old.lines().map { it.trim() }.filter { it.startsWith("http") && it !in known }.joinToString("\n"))
            prefs().edit().remove("adLists").remove("adListsAt").apply()
        }
    }

    private fun prefs() = appCtx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun layer(key: String) = prefs().getBoolean(key, true)
    fun setLayer(key: String, on: Boolean) = prefs().edit().putBoolean(key, on).apply()

    fun count() = hostHashes.size + urlRules.values.sumOf { it.size } + genericSimple.size +
        genericComplex.size + siteCss.values.sumOf { it.size }

    fun totalBlocked() = prefs().getLong("ab_total", 0)
    fun lastUpdate() = prefs().getLong("adListsAt", 0)

    /** Учесть заблокированный запрос (статистика + журнал). */
    fun record(url: String) {
        sessionBlocked++
        if (sessionBlocked % 20 == 0) flushStats()
        synchronized(log) {
            log.add(0, url)
            if (log.size > 200) log.removeAt(log.lastIndex)
        }
    }

    private var flushed = 0
    fun flushStats() {
        val add = sessionBlocked - flushed
        if (add <= 0) return
        flushed = sessionBlocked
        prefs().edit().putLong("ab_total", totalBlocked() + add).apply()
    }

    // ---------------- проверка запросов ----------------

    /**
     * @param pageHost базовый домен открытой страницы: запросы к нему по спискам доменов не режем.
     */
    fun isAd(uri: Uri, pageHost: String = ""): Boolean {
        val host = uri.host?.lowercase() ?: return false
        val firstParty = pageHost.isNotEmpty() && (host == pageHost || host.endsWith(".$pageHost"))
        if (allowed(host)) return false
        if (!firstParty && layer(L_NET)) {
            var h = host
            while (true) {
                val x = hash(h)
                if (builtinHashes.binarySearch(x) >= 0 || hostHashes.binarySearch(x) >= 0) return true
                val i = h.indexOf('.')
                if (i < 0 || h.indexOf('.', i + 1) < 0) break
                h = h.substring(i + 1)
            }
        }
        if (layer(L_PATHS)) {
            val p = (uri.path ?: "").lowercase()
            val full = p + (uri.query?.let { "?$it" } ?: "")
            if (PATHS.any { full.contains(it) }) return true
            val rules = urlRules
            if (rules.isNotEmpty()) {
                var h = host
                while (true) {
                    rules[h]?.let { list -> if (list.any { p.startsWith(it) }) return true }
                    val i = h.indexOf('.')
                    if (i < 0 || h.indexOf('.', i + 1) < 0) break
                    h = h.substring(i + 1)
                }
            }
        }
        return false
    }

    private fun allowed(host: String): Boolean {
        val a = allow
        if (a.isEmpty()) return false
        var h = host
        while (true) {
            if (h in a) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    // ---------------- косметика (для kino.js) ----------------

    /** Селекторы для конкретного сайта + сложные общие. */
    fun cssFor(host: String): List<String> {
        if (!layer(L_COSMETIC)) return emptyList()
        val out = ArrayList<String>()
        var h = host.lowercase()
        val map = siteCss
        while (true) {
            map[h]?.let { out += it }
            val i = h.indexOf('.')
            if (i < 0) break
            h = h.substring(i + 1)
        }
        out += genericComplex
        return out
    }

    /** Из классов/id, найденных на странице, вернуть те, что есть в фильтрах. */
    fun matchTokens(tokens: List<String>): List<String> {
        if (!layer(L_COSMETIC)) return emptyList()
        val g = genericSimple
        return tokens.filter { it in g }
    }

    // ---------------- списки ----------------

    fun enabledIds(): Set<String> =
        prefs().getStringSet("ab_lists_on", null) ?: CATALOG.filter { it.level <= 2 }.map { it.id }.toSet()

    fun setEnabledIds(ids: Set<String>) = prefs().edit().putStringSet("ab_lists_on", ids).apply()

    fun level(): Int = prefs().getInt("ab_level", 1)

    /** Уровень защиты: включает набор списков и слоёв. */
    fun setLevel(l: Int) {
        val e = prefs().edit().putInt("ab_level", l)
            .putStringSet("ab_lists_on", CATALOG.filter { it.level <= l + 1 }.map { it.id }.toSet())
        val strong = l >= 1
        e.putBoolean(L_COSMETIC, strong).putBoolean(L_SMART, strong).putBoolean(L_GAMBLING, strong)
            .putBoolean(L_NET, true).putBoolean(L_PATHS, true).putBoolean(L_POPUPS, true)
        e.apply()
    }

    /** Свои ссылки на списки (режим разработчика). */
    fun customLists(): List<String> =
        prefs().getString("adListsCustom", "")!!.lines().map { it.trim() }.filter { it.startsWith("http") }

    fun setCustomLists(text: String) = prefs().edit().putString("adListsCustom", text.trim()).apply()

    fun urls(): List<String> {
        val on = enabledIds()
        return (CATALOG.filter { it.id in on }.map { it.url } + customLists()).distinct()
    }

    // ---------------- разбор ----------------

    private val badCss = listOf(
        ":-abp-", ":has-text", ":contains", ":style(", ":remove(", ":upward", ":matches-", ":xpath", ":min-text",
        ":watch-attr", ":others(", ":if(", ":if-not", ":nth-ancestor", ":remove-attr", ":remove-class", "+js(", ":matches-path"
    )
    private val simpleSel = Regex("^[.#][A-Za-z_][A-Za-z0-9_-]*$")
    private val domainRe = Regex("^[a-z0-9.-]+\\.[a-z0-9-]{2,}$")

    private class Acc {
        var hashes = LongArray(1 shl 16); var n = 0
        val allow = HashSet<String>()
        val urls = HashMap<String, MutableList<String>>()
        val simple = HashSet<String>()
        val complex = LinkedHashSet<String>()
        val site = HashMap<String, MutableList<String>>()
        fun addHost(d: String) {
            if (n == hashes.size) hashes = hashes.copyOf(n * 2)
            hashes[n++] = AdBlock.hash(d)
        }
    }

    private fun parseLine(raw: String, a: Acc) {
        val l = raw.trim()
        if (l.isEmpty() || l[0] == '!' || l[0] == '[' || (l[0] == '#' && !l.startsWith("##") && !l.startsWith("###"))) return
        // косметика
        val ci = l.indexOf("##")
        if (ci >= 0) {
            if (l.contains("#@#") || l.contains("#?#") || l.contains("#$#") || l.contains("#%#")) return
            val domains = l.substring(0, ci)
            val sel = l.substring(ci + 2).trim()
            if (sel.isEmpty() || sel.startsWith("+js") || sel.startsWith("^") || badCss.any { sel.contains(it) }) return
            if (domains.isEmpty()) {
                if (simpleSel.matches(sel)) a.simple += sel
                else if (a.complex.size < 4000 && sel.length < 200) a.complex += sel
            } else {
                domains.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("~") && !it.contains('*') }
                    .forEach { d -> a.site.getOrPut(d) { ArrayList() }.add(sel) }
            }
            return
        }
        if (l.contains("#@#")) return
        // исключения
        if (l.startsWith("@@||")) {
            if (l.contains('$')) return
            val d = l.removePrefix("@@||").substringBefore('^').lowercase()
            if (domainRe.matches(d)) a.allow += d
            return
        }
        if (l.startsWith("@@")) return
        // сетевые
        if (l.startsWith("||")) {
            val opts = l.substringAfter('$', "")
            if (opts.contains("domain=") || opts.contains("badfilter") || opts.contains("redirect") ||
                opts.contains("removeparam") || opts.contains("csp") || opts.contains("replace") || opts.contains("~")) return
            val body = l.removePrefix("||").substringBefore('$')
            val end = body.indexOfFirst { it == '^' || it == '/' || it == '*' || it == ':' }
            val host = (if (end < 0) body else body.substring(0, end)).lowercase()
            if (!domainRe.matches(host)) return
            val rest = if (end < 0) "" else body.substring(end)
            when {
                rest.isEmpty() || rest == "^" || rest == "^|" -> a.addHost(host)
                rest.startsWith("/") -> {
                    val path = rest.trimEnd('^', '*', '|').lowercase()
                    if (path.length > 1 && !path.contains('*') && !path.contains('^'))
                        a.urls.getOrPut(host) { ArrayList() }.add(path)
                }
            }
            return
        }
        // hosts
        if (l.startsWith("0.0.0.0") || l.startsWith("127.0.0.1") || l.startsWith("::")) {
            val d = l.substringBefore('#').trim().split(Regex("\\s+")).getOrNull(1)?.lowercase() ?: return
            if (d != "localhost" && d != "0.0.0.0" && domainRe.matches(d)) a.addHost(d)
            return
        }
        // просто домен
        if (!l.contains(' ') && !l.contains('/') && domainRe.matches(l.lowercase())) a.addHost(l.lowercase())
    }

    /** Скачать списки и пересобрать базу. onDone — в UI-потоке. */
    fun update(ctx: Context, onDone: (String) -> Unit = {}) {
        val urls = urls()
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        Thread {
            val acc = Acc()
            val errors = mutableListOf<String>()
            var ok = 0
            urls.forEach { u ->
                runCatching {
                    Fetcher.get(u).lineSequence().forEach { parseLine(it, acc) }
                    ok++
                }.onFailure { errors += CATALOG.firstOrNull { it.url == u }?.name ?: Uri.parse(u).host.orEmpty() }
            }
            if (ok > 0) {
                runCatching { save(acc) }
                runCatching { load() }
                prefs.edit().putLong("adListsAt", System.currentTimeMillis()).apply()
            }
            val msg = "Правил: ${"%,d".format(count()).replace(',', ' ')}" +
                if (errors.isNotEmpty()) "\nНе загрузились: ${errors.joinToString()}" else ""
            Handler(Looper.getMainLooper()).post { onDone(msg) }
        }.start()
    }

    /** Раз в неделю при запуске (и сразу, если базы ещё нет). */
    fun autoUpdate(ctx: Context) {
        val at = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getLong("adListsAt", 0)
        if (System.currentTimeMillis() - at > 7 * 24 * 3600_000L || !File(dir, "hosts.bin").exists()) update(ctx)
    }

    // ---------------- хранение ----------------

    private fun save(a: Acc) {
        val arr = a.hashes.copyOf(a.n).also { it.sort() }
        // убрать дубликаты
        var m = 0
        for (i in arr.indices) if (i == 0 || arr[i] != arr[i - 1]) arr[m++] = arr[i]
        DataOutputStream(File(dir, "hosts.bin.tmp").outputStream().buffered()).use { out ->
            out.writeInt(m); for (i in 0 until m) out.writeLong(arr[i])
        }
        File(dir, "hosts.bin.tmp").renameTo(File(dir, "hosts.bin"))
        File(dir, "allow.txt").writeText(a.allow.joinToString("\n"))
        File(dir, "urls.txt").writeText(a.urls.entries.joinToString("\n") { (h, l) -> l.distinct().joinToString("\n") { "$h\t$it" } })
        File(dir, "css_simple.txt").writeText(a.simple.joinToString("\n"))
        File(dir, "css_complex.txt").writeText(a.complex.joinToString("\n"))
        File(dir, "css_site.txt").writeText(a.site.entries.joinToString("\n") { (d, l) -> l.distinct().joinToString("\n") { "$d\t$it" } })
    }

    private fun load() {
        val hb = File(dir, "hosts.bin")
        if (hb.exists()) DataInputStream(hb.inputStream().buffered()).use { inp ->
            val n = inp.readInt()
            hostHashes = LongArray(n) { inp.readLong() }
        }
        fun lines(name: String) = File(dir, name).takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() } ?: emptyList()
        allow = lines("allow.txt").toHashSet()
        urlRules = HashMap<String, MutableList<String>>().also { m ->
            lines("urls.txt").forEach { l -> m.getOrPut(l.substringBefore('\t')) { ArrayList() }.add(l.substringAfter('\t')) }
        }
        genericSimple = lines("css_simple.txt").toHashSet()
        genericComplex = lines("css_complex.txt")
        siteCss = HashMap<String, MutableList<String>>().also { m ->
            lines("css_site.txt").forEach { l -> m.getOrPut(l.substringBefore('\t')) { ArrayList() }.add(l.substringAfter('\t')) }
        }
    }

    /** FNV-1a, 64 бита. */
    internal fun hash(s: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (c in s) { h = h xor c.code.toLong(); h *= 0x100000001b3L }
        return h
    }
}
