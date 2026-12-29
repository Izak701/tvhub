package com.kino.app.ui.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.data.Sites
import com.kino.app.data.Title
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.Play
import com.kino.app.ui.PlayerActivity
import com.kino.app.ui.SiteActivity
import com.kino.app.ui.WebPlayerActivity
import com.kino.app.ui.openTitle

// =====================================================================
//  Данные главного экрана (общие для телефона и ТВ)
// =====================================================================

sealed class HomeItem {
    data class TitleCard(val t: Title, val cont: Boolean = false) : HomeItem()
    data class Video(val r: Repo.Recent) : HomeItem()
    data class Site(val s: Sites.Site) : HomeItem()
    data class Action(val id: String, val label: String, val icon: Int, val sub: String = "") : HomeItem()
    data class News(val n: com.kino.app.data.News.Item) : HomeItem()
}

enum class CardKind { POSTER, WIDE, TILE }

data class HomeRow(val title: String, val kind: CardKind, val items: List<HomeItem>)

object HomeData {
    /**
     * Плитки «Сайты и закреплённое»: встроенный YouTube, сайты (в т.ч. встроенная ссылка HDrezka) и установленные приложения
     * (Anixart и т.п.). Любую можно сдвинуть или убрать; порядок и скрытые — в [Tiles].
     */
    fun tiles(ctx: Context, kids: Boolean = com.kino.app.data.Profiles.kids()): List<HomeItem> {
        val all = (if (kids) emptyList() else listOf(HomeItem.Action("youtube", "YouTube", R.drawable.ic_youtube, "Подписки, поиск, каналы — в плеере Kino"))) +
            // главная страница YouTube как «сайт» не нужна — есть встроенный YouTube (плитка выше)
            Sites.all(ctx).filter { (!kids || com.kino.app.data.Profiles.kidsAllowed(it.url)) && !isYoutubeHome(it.url) }.map { HomeItem.Site(it) } +
            // установленные приложения (Anixart…) — плитками рядом с сайтами. HDrezka — не приложением, а встроенной ссылкой на сайт
            (if (kids) emptyList() else com.kino.app.ui.ExtApps.installed(ctx)
                .filter { a -> listOf("rezka", "резка").none { w -> a.pkg.lowercase().contains(w) || a.label.lowercase().contains(w) } }
                .map { HomeItem.Action("ext:" + it.pkg, it.label, R.drawable.ic_play, "Открыть приложение") })
        return Tiles.arrange(ctx, all)
    }

    fun rows(ctx: Context, tv: Boolean): List<HomeRow> {
        val out = mutableListOf<HomeRow>()
        val titles = Repo.titles
        val kids = com.kino.app.data.Profiles.kids()
        // детский профиль: без новинок, популярного, аккаунтов; сайты — только разрешённые
        val show = com.kino.app.data.HomeRows.get(ctx).let { if (kids) it - setOf("new", "popular", "anime", "accounts") else it }

        // Продолжить: тайтлы каталога + видео из истории с позицией
        val cont = mutableListOf<HomeItem>()
        Repo.continueList().take(15).forEach { cont += HomeItem.TitleCard(it, true) }
        // ролики YouTube — в своей истории (YouTube → Вы → История), здесь только Kino
        val kinoRecent = Repo.recent.filter { !com.kino.app.player.YouTube.isYoutube(it.uri) }
        kinoRecent.filter { r ->
            val p = Repo.progress[r.uri]
            p != null && !p.watched && p.position > 5000 && (p.duration == 0L || p.position < p.duration - 60_000)
        }.take(15).forEach { cont += HomeItem.Video(it) }
        // YouTube: несколько недосмотренных роликов из истории аккаунта (сама история — в YouTube → Вы → История)
        com.kino.app.data.YtContinue.list(ctx).forEach { y -> cont += HomeItem.Video(Repo.Recent(y.uri, y.name, 0L, "")) }
        if (cont.isNotEmpty() && "continue" in show) out += HomeRow("Продолжить просмотр", CardKind.WIDE, cont)

        // Избранное: то, что отметили ⭐ (видео с сайтов, файлы, ссылки — с места / последняя серия) и избранные фильмы каталога
        val favs = Repo.favList().filter { kids.not() || com.kino.app.data.Profiles.kidsAllowed(it.page.ifBlank { it.uri }) }.map { HomeItem.Video(it) as HomeItem } +
            titles.filter { it.favorite }.sortedByDescending { it.addedAt }.map { HomeItem.TitleCard(it) }
        if (favs.isNotEmpty() && "favs" in show) out += HomeRow("Избранное", CardKind.WIDE, favs.take(40))

        // мои списки из аккаунтов TMDB / Trakt
        if ("accounts" in show) com.kino.app.data.Accounts.shelves(ctx).forEach { sh ->
            if (sh.items.isNotEmpty()) out += HomeRow(sh.title, CardKind.POSTER, sh.items.map { HomeItem.News(it) })
        }

        // новинки (TMDB или бесплатные источники)
        com.kino.app.data.News.shelves(ctx).forEach { sh ->
            if (sh.items.isNotEmpty() && sh.cat in show) out += HomeRow(sh.title, CardKind.POSTER, sh.items.map { HomeItem.News(it) })
        }

        val sites = tiles(ctx, kids) + HomeItem.Action("add_site", "Добавить сайт", R.drawable.ic_add, "Ссылка на сайт или папку")
        if ("sites" in show) out += HomeRow("Сайты и закреплённое", CardKind.TILE, sites)

        val quick = mutableListOf<HomeItem>(
            HomeItem.Action("clip", "Открыть скопированное", R.drawable.ic_file_open, if (tv) "Скопируйте на телефоне → Пульт «📋»" else "Ссылка из буфера обмена"),
            HomeItem.Action("url", "Открыть ссылку", R.drawable.ic_link, "http, m3u8, rtsp, smb…"),
            HomeItem.Action("files", "Файлы", R.drawable.ic_folder, "Видео на устройстве и флешке"),
            HomeItem.Action("downloads", "Загрузки", R.drawable.ic_download, "Очередь и скачанное"),
        )
        quick.add(0, HomeItem.Action("search", "Поиск", R.drawable.ic_search, "На ваших сайтах и в Яндексе"))
        quick += HomeItem.Action("add", "Добавить фильм", R.drawable.ic_movie, "В свой каталог")
        if ("quick" in show || (tv && cont.isEmpty() && kinoRecent.isEmpty() && "sites" !in show))
            out += HomeRow("Быстрый доступ", CardKind.TILE, quick)

        val hist = kinoRecent.take(30).map { HomeItem.Video(it) }
        if (hist.isNotEmpty() && "history" in show) out += HomeRow("История", CardKind.WIDE, hist)

        fun poster(name: String, list: List<Title>) {
            if (list.isNotEmpty() && "catalog" in show) out += HomeRow(name, CardKind.POSTER, list.take(40).map { HomeItem.TitleCard(it) })
        }
        // избранные фильмы каталога — в ряду «Избранное» выше; если его выключили — как раньше, постерами
        if ("favs" !in show) poster("Избранное", titles.filter { it.favorite }.sortedByDescending { it.addedAt })
        poster("Новое в каталоге", titles.sortedByDescending { it.addedAt })
        poster("Сериалы", titles.filter { !it.isMovie }.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 })
        poster("Фильмы", titles.filter { it.isMovie }.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 })
        Repo.allGenres().take(8).forEach { g ->
            poster(g, titles.filter { g in it.genreList }.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 })
        }
        return com.kino.app.data.HomeRows.sort(ctx, out) { it.title }
    }

    /** Что показать в шапке для элемента. */
    data class Info(val title: String, val meta: String, val text: String, val image: String?, val videoUri: String?, val videoPage: String)

    fun info(item: HomeItem): Info = when (item) {
        is HomeItem.TitleCard -> {
            val t = item.t
            val meta = listOf(if (t.isMovie) "Фильм" else "Сериал", t.year, t.genres.split(',').take(2).joinToString(",").trim(),
                if (t.rating.isNotBlank()) "★ ${t.rating}" else "").filter { it.isNotBlank() }.joinToString("  ·  ")
            Info(t.name, if (item.cont) continueText(t) + "  ·  " + meta else meta, t.description,
                t.backdrop.ifBlank { t.poster }.ifBlank { null }, null, "")
        }
        is HomeItem.Video -> {
            val r = item.r
            Info(Covers.cleanTitle(r.name), videoMeta(r), "", null, r.uri, r.page)
        }
        is HomeItem.Site -> Info(item.s.name, host(item.s.url) + android.net.Uri.parse(item.s.url).path.orEmpty().trimEnd('/'), if (item.s.web) "Сайт: смотреть в браузере с блокировкой рекламы" else "Папки с видео", null, null, "")
        is HomeItem.Action -> Info(item.label, item.sub, "", null, null, "")
        is HomeItem.News -> {
            val n = item.n
            Info(n.title, listOf(if (n.isMovie) "Фильм" else "Сериал", n.year, if (n.rating.isNotBlank()) "★ ${n.rating}" else "")
                .filter { it.isNotBlank() }.joinToString("  ·  "), n.overview, n.backdrop.ifBlank { n.poster }.ifBlank { null }, null, "")
        }
    }

    fun host(u: String) = runCatching { android.net.Uri.parse(u).host?.removePrefix("www.") }.getOrNull() ?: u

    fun videoMeta(r: Repo.Recent): String {
        val p = Repo.progress[r.uri]
        val pos = if (p != null && p.duration > 0 && !p.watched) "${PlayerActivity.fmt(p.position)} из ${PlayerActivity.fmt(p.duration)}"
        else if (p?.watched == true) "Просмотрено" else ""
        if (com.kino.app.player.YouTube.isYoutube(r.uri)) return listOf("YouTube", pos).filter { it.isNotBlank() }.joinToString("  ·  ")
        val src = if (r.page.startsWith("http")) host(r.page) else if (r.uri.startsWith("/") || r.uri.startsWith("content:")) "Файл" else host(r.uri)
        return listOf(src, r.ep, r.voice, pos, com.kino.app.ui.Ago.ru(r.time)).filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    fun continueText(t: Title): String {
        val src = t.sources.firstOrNull { s -> s.episodes.any { it.url == t.lastEpisodeUrl } }
        val ep = src?.episodes?.firstOrNull { it.url == t.lastEpisodeUrl }
        val p = Repo.progress[t.lastEpisodeUrl]
        val pos = if (p != null && p.duration > 0 && !p.watched) PlayerActivity.fmt(p.position) else ""
        return listOfNotNull(if (t.isMovie) null else ep?.name, pos.ifBlank { null }).joinToString(" · ").ifBlank { "Продолжить" }
    }

    fun progressOf(item: HomeItem): Float? {
        val uri = when (item) {
            is HomeItem.TitleCard -> if (item.cont) item.t.lastEpisodeUrl else return null
            is HomeItem.Video -> item.r.uri
            else -> return null
        }
        val p = Repo.progress[uri] ?: return null
        if (p.watched) return 1f
        if (p.duration <= 0 || p.position <= 0) return null
        return (p.position.toFloat() / p.duration).coerceIn(0f, 1f)
    }
}

// =====================================================================
//  Действия
// =====================================================================

object HomeActions {
    fun click(a: Activity, item: HomeItem, refresh: () -> Unit) {
        when (item) {
            is HomeItem.TitleCard -> if (!(item.cont && Play.resume(a, item.t))) openTitle(a, item.t)
            is HomeItem.Video -> openRecent(a, item.r)
            is HomeItem.Site -> openSite(a, item.s)
            is HomeItem.Action -> action(a, item.id, refresh)
            is HomeItem.News -> newsDialog(a, item.n, refresh)
        }
    }

    /** Голосовой ввод (Google/Яндекс-ассистент устройства или пульт с микрофоном). */
    fun voice(a: Activity, done: (String) -> Unit) = com.kino.app.ui.Voice.listen(a, "Скажите название", done)

    /** Поле ввода → поиск на сайтах, где смотрели, или в Яндексе. */
    fun searchDialog(a: Activity) {
        val d = a.resources.displayMetrics.density
        val et = android.widget.EditText(a).apply {
            hint = "Название фильма или сериала"; setSingleLine()
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val box = FrameLayout(a).apply { setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0); addView(et) }
        val dlg = MaterialAlertDialogBuilder(a).setTitle("Поиск").setView(box)
            .setNegativeButton("Отмена", null)
            .setNeutralButton("🎤 Голосом") { _, _ -> voice(a) { q -> searchOnSites(a, q) } }
            .setPositiveButton("Найти") { _, _ -> et.text.toString().trim().takeIf { it.isNotBlank() }?.let { searchOnSites(a, it) } }
            .show()
        et.setOnEditorActionListener { _, _, _ ->
            et.text.toString().trim().takeIf { it.isNotBlank() }?.let { dlg.dismiss(); searchOnSites(a, it) }; true
        }
        et.requestFocus()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** Искать название на сайтах, где уже смотрели (Kino сам вписывает его в поиск сайта). */
    fun searchOnSites(a: Activity, title: String) {
        // общий поиск: сразу на всех сайтах строками + Яндекс внизу
        com.kino.app.ui.MultiSearchActivity.open(a, title)
    }

    /** Прежний выбор «где искать» (список сайтов). */
    fun searchOnSitesList(a: Activity, title: String) {
        val sites = com.kino.app.data.SiteSearch.usedSites(a)
        val apps = com.kino.app.ui.ExtApps.installed(a)
        val yandex = { a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", com.kino.app.data.News.searchUrl(null, title))) }
        if (sites.isEmpty() && apps.isEmpty()) { yandex(); return }
        val names = sites.map { s -> "🌐  " + s.name + if (s.uses > 0) "  ·  смотрели ${s.uses}" else "" } +
            apps.map { "📱  Искать в ${it.label}" } + "🔎  Искать в Яндексе"
        MaterialAlertDialogBuilder(a).setTitle("Где искать «$title»")
            .setItems(names.toTypedArray()) { _, w ->
                if (w >= sites.size && w < sites.size + apps.size) { com.kino.app.ui.ExtApps.open(a, apps[w - sites.size], title); return@setItems }
                val s = sites.getOrNull(w) ?: return@setItems yandex()
                com.kino.app.data.SiteSearch.remember(a, s.host)
                a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", s.home).putExtra("search", title))
            }.show()
    }

    /** Новинка: описание и где искать — на своих сайтах или в Яндексе; можно добавить в каталог. */
    fun newsDialog(a: Activity, n: com.kino.app.data.News.Item, refresh: () -> Unit) {
        val head = n.title + if (n.year.isNotBlank()) " (${n.year})" else ""
        MaterialAlertDialogBuilder(a).setTitle(head)
            .setMessage(n.overview.ifBlank { if (n.isMovie) "Фильм" else "Сериал" })
            .setPositiveButton("Найти и смотреть") { _, _ -> searchOnSites(a, n.title) }
            .setNeutralButton("Ещё…") { _, _ -> moreForNews(a, n, refresh) }
            .setNegativeButton("Закрыть", null).show()
    }

    /** В каталог / в «Буду смотреть» TMDB / Trakt / в избранное TMDB. */
    fun moreForNews(a: Activity, n: com.kino.app.data.News.Item, refresh: () -> Unit) {
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        acts += "Добавить в мой каталог" to { addNewsToCatalog(a, n, refresh) }
        fun net(label: String, job: () -> Unit) = Thread {
            val r = runCatching(job)
            a.runOnUiThread {
                android.widget.Toast.makeText(a, r.fold({ "$label ✓" }, { "Не получилось: ${it.message}" }), android.widget.Toast.LENGTH_SHORT).show()
                com.kino.app.data.Accounts.load(a, force = true) { refresh() }
            }
        }.start()
        if (n.tmdbId > 0 && com.kino.app.data.TmdbAccount.signedIn(a)) {
            acts += "В «Буду смотреть» (TMDB)" to { net("Добавлено в «Буду смотреть»") { com.kino.app.data.TmdbAccount.mark(a, "watchlist", n.tmdbId, n.isMovie) } }
            acts += "В избранное (TMDB)" to { net("Добавлено в избранное") { com.kino.app.data.TmdbAccount.mark(a, "favorite", n.tmdbId, n.isMovie) } }
            acts += "Убрать из «Буду смотреть» (TMDB)" to { net("Убрано") { com.kino.app.data.TmdbAccount.mark(a, "watchlist", n.tmdbId, n.isMovie, false) } }
        }
        if (n.tmdbId > 0 && com.kino.app.data.Trakt.signedIn(a))
            acts += "В «Буду смотреть» (Trakt)" to { net("Добавлено в Trakt") { com.kino.app.data.Trakt.addToWatchlist(a, n.tmdbId, n.isMovie) } }
        MaterialAlertDialogBuilder(a).setTitle(n.title).setItems(acts.map { it.first }.toTypedArray()) { _, w -> acts[w].second() }.show()
    }

    private fun addNewsToCatalog(a: Activity, n: com.kino.app.data.News.Item, refresh: () -> Unit) {
        val exists = Repo.titles.firstOrNull { it.name.equals(n.title, true) && (n.year.isBlank() || it.year == n.year) }
        val t = exists ?: Title(name = n.title, year = n.year, poster = n.poster, backdrop = n.backdrop,
            description = n.overview, isMovie = n.isMovie, tmdbId = n.tmdbId, rating = n.rating).also {
            Repo.titles.add(0, it); Repo.save()
        }
        refresh()
        openTitle(a, t)
    }

    fun action(a: Activity, id: String, refresh: () -> Unit) {
        val tv = com.kino.app.ui.isTv(a)
        when (id) {
            "url" -> com.kino.app.ui.openUrlDialog(a)
            "clip" -> com.kino.app.ui.openClipboard(a)
            "add_site" -> pinOrAdd(a, refresh)
            "add" -> a.startActivity(Intent(a, com.kino.app.ui.EditTitleActivity::class.java))
            "search" -> searchDialog(a)
            "youtube" -> a.startActivity(Intent(a, com.kino.app.ui.YouTubeActivity::class.java))
            "catalog" -> a.startActivity(if (tv) Intent(a, com.kino.app.ui.tv.TvGridActivity::class.java) else Intent(a, com.kino.app.ui.MainActivity::class.java).putExtra("tab", "home"))
            else -> if (id.startsWith("ext:")) com.kino.app.ui.ExtApps.installed(a).firstOrNull { it.pkg == id.removePrefix("ext:") }?.let { com.kino.app.ui.ExtApps.open(a, it, "") }
                else a.startActivity(Intent(a, com.kino.app.ui.MainActivity::class.java).putExtra("tab", id))
        }
    }

    /** Общие пункты для любой плитки «Сайты и закреплённое»: сдвинуть, убрать, вернуть как было. */
    private fun tileOpts(a: Activity, item: HomeItem, refresh: () -> Unit): List<Pair<String, () -> Unit>> {
        val key = Tiles.key(item) ?: return emptyList()
        val keys = HomeData.tiles(a).mapNotNull { Tiles.key(it) }
        val i = keys.indexOf(key)
        val out = mutableListOf<Pair<String, () -> Unit>>()
        if (i > 0) out += "◀  Сдвинуть левее" to { Tiles.move(a, keys, key, -1); refresh() }
        if (i in 0 until keys.lastIndex) out += "▶  Сдвинуть правее" to { Tiles.move(a, keys, key, 1); refresh() }
        return out
    }

    private fun resetTilesOpt(a: Activity, refresh: () -> Unit): Pair<String, () -> Unit> = "↺  Вернуть плитки как было" to {
        MaterialAlertDialogBuilder(a).setTitle("Вернуть плитки как было?")
            .setMessage("Вернутся YouTube, HDrezka и приложения, которые вы убирали, и исходный порядок. Добавленные вами сайты останутся.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Вернуть") { _, _ -> Tiles.reset(a); refresh() }.show()
        Unit
    }

    fun long(a: Activity, item: HomeItem, move: (() -> Unit)? = null, refresh: () -> Unit) {
        // встроенный YouTube и приложения (Anixart…): сдвинуть, убрать, открыть
        if (item is HomeItem.Action && (item.id == "youtube" || item.id.startsWith("ext:"))) {
            val opts = mutableListOf<Pair<String, () -> Unit>>("▶  Открыть" to { click(a, item, refresh) })
            opts += tileOpts(a, item, refresh)
            opts += "🗑  Убрать с главной" to {
                MaterialAlertDialogBuilder(a).setTitle("Убрать «${item.label}»?")
                    .setMessage("Плитка исчезнет с главной Kino. Вернуть — долгое нажатие на любую плитку → «Вернуть плитки как было».")
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Убрать") { _, _ -> Tiles.hide(a, Tiles.key(item)!!); refresh() }.show()
                Unit
            }
            opts += resetTilesOpt(a, refresh)
            if (move != null) opts += "↕  Переместить ряд" to move
            MaterialAlertDialogBuilder(a).setTitle(item.label).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
            return
        }
        when (item) {
            is HomeItem.Video -> recentMenu(a, item.r, refresh)
            is HomeItem.Site -> {
                val s = item.s
                val opts = mutableListOf<Pair<String, () -> Unit>>(
                    "🗑  Удалить с главной" to {
                        MaterialAlertDialogBuilder(a).setTitle("Удалить «${s.name}»?")
                            .setMessage("Плитка исчезнет с главной Kino. Сам сайт и история просмотра не пострадают.")
                            .setNegativeButton("Отмена", null)
                            .setPositiveButton("Удалить") { _, _ -> Sites.remove(a, s.url); refresh() }.show()
                        Unit
                    },
                    "✎  Изменить" to { siteDialog(a, s, refresh) },
                    "🌐  Открыть в браузере" to { a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", s.url)) },
                    "📁  Открыть как папку" to { a.startActivity(Intent(a, SiteActivity::class.java).putExtra("url", s.url).putExtra("name", s.name)) })
                opts.addAll(0, tileOpts(a, item, refresh))
                opts += resetTilesOpt(a, refresh)
                if (move != null) opts += "↕  Переместить ряд" to move
                MaterialAlertDialogBuilder(a).setTitle(s.name).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
            }
            is HomeItem.TitleCard -> openTitle(a, item.t)
            is HomeItem.News -> newsDialog(a, item.n, refresh)
            else -> click(a, item, refresh)
        }
    }

    /**
     * Видео из истории: спросить, продолжить с сохранённого места или сначала;
     * у видео с сайта — ещё «Перейти к источнику» (страница, где смотрели).
     */
    fun openRecent(a: Activity, r: Repo.Recent) {
        val p = Repo.savedPosition(r.uri, r.name, r.page)
        val canResume = p != null && !p.watched && p.position > 5000 && (p.duration <= 0 || p.position < p.duration - 10_000)
        // в избранном лежит сама страница сайта, ещё ничего с неё не смотрели — туда и идём
        if (com.kino.app.ui.Favs.isPage(r)) { a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", r.page)); return }
        val site = r.page.startsWith("http")
        fun play(at: Long) = PlayerActivity.open(a, listOf(r.uri), listOf(r.name), 0, referer = r.page, startAt = at)
        fun source() = a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", r.page))
        if (!canResume && !site) { play(0); return }
        val opts = mutableListOf<Pair<String, () -> Unit>>()
        if (canResume && p != null) {
            val at = p.position
            opts += "▶  Продолжить с ${PlayerActivity.fmt(at)}" to { play(at) }
            opts += "⟲  Смотреть сначала" to { play(0) }
        } else opts += "▶  Смотреть" to { play(0) }
        if (site) opts += "🌐  Перейти к источнику (${HomeData.host(r.page)})" to { source() }
        if (site) opts += com.kino.app.ui.ExtApps.menuItems(a, Covers.cleanTitle(r.name))
        MaterialAlertDialogBuilder(a).setTitle(Covers.cleanTitle(r.name))
            .setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }
            .show()
    }

    fun recentMenu(a: Activity, r: Repo.Recent, refresh: () -> Unit) {
        val fav = Repo.isFav(r.uri, r.page)
        val items = mutableListOf(if (fav) "★ Убрать из избранного" else "☆ В избранное")
        if (r.page.startsWith("http")) items += "Открыть на сайте"
        if (Repo.recent.any { it.uri == r.uri }) items += listOf("Удалить из истории", "Сбросить позицию")
        if (!com.kino.app.ui.Favs.isPage(r)) items += "Скачать"
        MaterialAlertDialogBuilder(a).setTitle(r.name).setItems(items.toTypedArray()) { _, w ->
            when (items[w]) {
                "☆ В избранное", "★ Убрать из избранного" -> {
                    val on = Repo.toggleFav(r.uri, r.name, r.page)
                    android.widget.Toast.makeText(a, if (on) "★ В избранном Kino" else "Убрано из избранного", android.widget.Toast.LENGTH_SHORT).show()
                }
                "Открыть на сайте" -> a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", r.page))
                "Удалить из истории" -> Repo.removeRecent(r.uri)
                "Сбросить позицию" -> { Repo.progressKeys(r.uri, r.name, r.page).forEach { Repo.progress.remove(it) }; Repo.saveProgress() }
                "Скачать" -> com.kino.app.player.DownloadService.start(a, r.uri, r.name, r.page)
            }
            refresh()
        }.show()
    }

    fun openSite(a: Context, s: Sites.Site) {
        if (isYoutubeHome(s.url)) { a.startActivity(Intent(a, com.kino.app.ui.YouTubeActivity::class.java)); return }
        if (isVkVideoHome(s.url)) { a.startActivity(Intent(a, com.kino.app.ui.YouTubeActivity::class.java).putExtra("vk", true)); return }
        if (s.web) a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", s.url))
        else a.startActivity(Intent(a, SiteActivity::class.java).putExtra("url", s.url).putExtra("name", s.name))
    }

    /** «Добавить сайт»: сначала — сайты, где вы уже смотрели, но не закрепили (одним касанием на главную и ТВ). */
    private fun pinOrAdd(a: Activity, refresh: () -> Unit) {
        val pinned = Sites.all(a).map { HomeData.host(it.url) }.toSet()
        val used = com.kino.app.data.SiteSearch.usedSites(a).filter { it.uses > 0 && it.host !in pinned }.take(8)
        if (used.isEmpty()) { siteDialog(a, null, refresh); return }
        val names = used.map { "📌  ${it.name}  ·  смотрели ${it.uses}" } + "＋  Другой адрес…"
        MaterialAlertDialogBuilder(a).setTitle("Закрепить сайт")
            .setItems(names.toTypedArray()) { _, w ->
                val s = used.getOrNull(w) ?: return@setItems siteDialog(a, null, refresh)
                val nice = s.host.substringBeforeLast('.').substringAfterLast('.').replaceFirstChar { it.uppercase() }
                Sites.put(a, Sites.Site(if (s.name == s.host) nice else s.name, s.home, web = true))
                android.widget.Toast.makeText(a, "«${if (s.name == s.host) nice else s.name}» — на главной", android.widget.Toast.LENGTH_SHORT).show()
                refresh()
            }.show()
    }

    fun siteDialog(a: Activity, old: Sites.Site?, refresh: () -> Unit) {
        val d = a.resources.displayMetrics.density
        val name = android.widget.EditText(a).apply { hint = "Название"; setSingleLine(); setText(old?.name.orEmpty()) }
        val url = android.widget.EditText(a).apply {
            hint = "https://…"; setSingleLine(); inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI; setText(old?.url.orEmpty())
        }
        val web = android.widget.CheckBox(a).apply { text = "Смотреть в браузере (обычный сайт)"; isChecked = old?.web ?: true }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
            addView(name); addView(url); addView(web)
        }
        MaterialAlertDialogBuilder(a).setTitle(if (old == null) "Добавить сайт" else "Изменить сайт").setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                var u = url.text.toString().trim()
                if (u.isBlank()) return@setPositiveButton
                if (!u.contains("://")) u = "https://$u"
                val n = name.text.toString().trim().ifBlank { HomeData.host(u) }
                Sites.put(a, Sites.Site(n, u, web.isChecked), old?.url)
                refresh()
            }.show()
    }
}

// =====================================================================
//  Карточки
// =====================================================================

internal fun Context.px(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

/** Цвета для карточек без картинок — у каждого названия свой. */
object Tint {
    private val pairs = intArrayOf(
        0xFF5B2EFF.toInt(), 0xFFB721FF.toInt(),
        0xFFFF3D6E.toInt(), 0xFFFF8A3D.toInt(),
        0xFF0EA5E9.toInt(), 0xFF6366F1.toInt(),
        0xFF10B981.toInt(), 0xFF0EA5E9.toInt(),
        0xFFF59E0B.toInt(), 0xFFEF4444.toInt(),
        0xFF8B5CF6.toInt(), 0xFFEC4899.toInt(),
        0xFF14B8A6.toInt(), 0xFF22C55E.toInt(),
        0xFF3B82F6.toInt(), 0xFF06B6D4.toInt()
    )

    fun gradient(key: String, radius: Float): GradientDrawable {
        val i = (key.hashCode() and 0x7fffffff) % (pairs.size / 2)
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(pairs[i * 2], pairs[i * 2 + 1])).apply { cornerRadius = radius }
    }
}

class CardHolder(val root: FrameLayout) : RecyclerView.ViewHolder(root) {
    lateinit var image: ImageView
    lateinit var bgFill: View
    lateinit var letter: TextView
    lateinit var icon: ImageView
    lateinit var title: TextView
    lateinit var sub: TextView
    lateinit var progress: ProgressBar
    lateinit var shade: View
    lateinit var frame: FrameLayout
    lateinit var ring: View
    var item: HomeItem? = null
}

class RowAdapter(
    private val kind: CardKind, private val tv: Boolean,
    private val onClick: (HomeItem) -> Unit, private val onLong: (HomeItem) -> Unit,
    private val onFocus: (HomeItem) -> Unit
) : RecyclerView.Adapter<CardHolder>() {
    var items: List<HomeItem> = emptyList()
        set(v) {
            field = v
            // главную обновляют несколько раз подряд (история, новинки, аккаунты): ряд не изменился — карточки не перерисовываем
            val s = v.map { listOf(when (it) { is HomeItem.TitleCard -> System.identityHashCode(it.t); is HomeItem.Video -> it.r.uri; else -> it }, HomeData.info(it), HomeData.progressOf(it)) }
            if (s == shown) return
            shown = s; notifyDataSetChanged()
        }
    private var shown: List<Any?> = emptyList()

    override fun getItemCount() = items.size

    private fun size(c: Context): Pair<Int, Int> = when (kind) {
        CardKind.POSTER -> if (tv) c.px(138f) to c.px(207f) else c.px(118f) to c.px(177f)
        CardKind.WIDE -> if (tv) c.px(272f) to c.px(153f) else c.px(232f) to c.px(130f)
        CardKind.TILE -> if (tv) c.px(214f) to c.px(120f) else c.px(168f) to c.px(96f)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
        val c = parent.context
        val (w, h) = size(c)
        val r = c.px(14f).toFloat()
        val root = FrameLayout(c).apply {
            layoutParams = RecyclerView.LayoutParams(w + c.px(12f), ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(c.px(6f), c.px(8f), c.px(6f), c.px(4f))
            isFocusable = true; isFocusableInTouchMode = tv; isClickable = true
            clipChildren = false; clipToPadding = false
            val ta = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            if (!tv && android.os.Build.VERSION.SDK_INT >= 23) foreground = ta.getDrawable(0)
            ta.recycle()
        }
        val h0 = CardHolder(root)
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        root.addView(col, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))

        val frame = FrameLayout(c).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
            }
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = r; setColor(ContextCompat.getColor(c, R.color.surface2)) }
        }
        h0.frame = frame
        col.addView(frame, LinearLayout.LayoutParams(w, h))

        h0.bgFill = View(c); frame.addView(h0.bgFill, FrameLayout.LayoutParams(-1, -1))
        h0.letter = TextView(c).apply {
            setTextColor(0x33FFFFFF); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END or Gravity.BOTTOM
            textSize = if (kind == CardKind.POSTER) 96f else 84f; includeFontPadding = false
            setPadding(0, 0, c.px(8f), c.px(-6f))
        }
        frame.addView(h0.letter, FrameLayout.LayoutParams(-1, -1))
        h0.icon = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val isz = if (kind == CardKind.TILE) c.px(if (tv) 44f else 36f) else c.px(40f)
        frame.addView(h0.icon, FrameLayout.LayoutParams(isz, isz, if (kind == CardKind.TILE) Gravity.START or Gravity.TOP else Gravity.CENTER).apply {
            if (kind == CardKind.TILE) { leftMargin = c.px(14f); topMargin = c.px(14f) }
        })
        h0.image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(h0.image, FrameLayout.LayoutParams(-1, -1))
        h0.shade = View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0x00000000, 0xCC000000.toInt()))
        }
        frame.addView(h0.shade, FrameLayout.LayoutParams(-1, -1))

        // подпись поверх картинки (широкие и плитки) или под постером
        h0.title = TextView(c).apply {
            setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            textSize = if (tv) 15f else 14f
            setShadowLayer(6f, 0f, 1f, 0x99000000.toInt())
        }
        h0.sub = TextView(c).apply {
            setTextColor(0xCCFFFFFF.toInt()); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            textSize = if (tv) 12.5f else 12f
        }
        if (kind == CardKind.POSTER) {
            h0.title.maxLines = 1; h0.title.setShadowLayer(0f, 0f, 0f, 0)
            h0.sub.setTextColor(ContextCompat.getColor(c, R.color.text2))
            col.addView(h0.title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.px(8f) })
            col.addView(h0.sub)
        } else {
            val txt = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(c.px(12f), 0, c.px(12f), c.px(12f)) }
            txt.addView(h0.title); txt.addView(h0.sub)
            frame.addView(txt, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        h0.progress = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressDrawable = barDrawable(c)
        }
        frame.addView(h0.progress, FrameLayout.LayoutParams(-1, c.px(4f), Gravity.BOTTOM))

        // рамка фокуса
        h0.ring = View(c).apply {
            background = GradientDrawable().apply { cornerRadius = r + c.px(3f); setStroke(c.px(3f), Color.WHITE) }
            visibility = View.INVISIBLE
        }
        root.addView(h0.ring, FrameLayout.LayoutParams(w + c.px(8f), h + c.px(8f)).apply {
            leftMargin = -c.px(4f); topMargin = -c.px(4f)
        })

        root.setOnClickListener { h0.item?.let(onClick) }
        root.setOnLongClickListener { h0.item?.let(onLong); true }
        root.setOnFocusChangeListener { v, f ->
            v.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).translationZ(if (f) c.px(10f).toFloat() else 0f)
                .setDuration(160).start()
            h0.ring.visibility = if (f) View.VISIBLE else View.INVISIBLE
            if (f) h0.item?.let(onFocus)
        }
        return h0
    }

    private fun barDrawable(c: Context): android.graphics.drawable.Drawable {
        val bg = GradientDrawable().apply { setColor(0x55FFFFFF) }
        val fg = android.graphics.drawable.ClipDrawable(GradientDrawable().apply { setColor(ContextCompat.getColor(c, R.color.accent)) },
            Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)
        return android.graphics.drawable.LayerDrawable(arrayOf(bg, fg)).apply {
            setId(0, android.R.id.background); setId(1, android.R.id.progress)
        }
    }

    override fun onBindViewHolder(h: CardHolder, pos: Int) {
        val item = items[pos]
        h.item = item
        val c = h.root.context
        val r = c.px(14f).toFloat()
        val info = HomeData.info(item)
        h.title.text = info.title
        h.image.setImageDrawable(null)
        h.image.tag = null
        h.icon.tag = null
        h.icon.clearColorFilter()
        h.icon.visibility = View.GONE
        h.letter.text = info.title.trim().take(1).uppercase()
        h.bgFill.background = Tint.gradient(info.title, r)
        h.shade.visibility = if (kind == CardKind.POSTER) View.GONE else View.VISIBLE

        val p = HomeData.progressOf(item)
        h.progress.visibility = if (p != null && kind == CardKind.WIDE) View.VISIBLE else View.GONE
        h.progress.progress = ((p ?: 0f) * 1000).toInt()

        when (item) {
            is HomeItem.TitleCard -> {
                val t = item.t
                h.sub.text = if (kind == CardKind.POSTER) listOf(t.year, if (t.rating.isNotBlank()) "★ ${t.rating}" else "")
                    .filter { it.isNotBlank() }.joinToString("  ·  ") else HomeData.continueText(t)
                val url = if (kind == CardKind.WIDE) t.backdrop.ifBlank { t.poster } else t.poster.ifBlank { t.backdrop }
                if (url.isNotBlank()) {
                    h.image.tag = url
                    ImageLoader.loadBitmap(url) { b -> if (b != null && h.image.tag == url) h.image.setImageBitmap(b) }
                }
            }
            is HomeItem.Video -> {
                h.sub.text = HomeData.videoMeta(item.r).substringBefore("  ·  " + com.kino.app.ui.Ago.ru(item.r.time))
                h.icon.visibility = View.VISIBLE
                h.icon.setImageResource(R.drawable.ic_play)
                h.icon.setColorFilter(0x66FFFFFF)
                Covers.video(h.image, item.r.uri, item.r.page, item.r.name)
            }
            is HomeItem.Site -> {
                h.sub.text = HomeData.host(item.s.url) + android.net.Uri.parse(item.s.url).path.orEmpty().trimEnd('/')
                h.letter.text = ""
                h.icon.visibility = View.VISIBLE
                h.icon.setImageResource(if (item.s.web) R.drawable.ic_globe else R.drawable.ic_folder)
                h.icon.setColorFilter(Color.WHITE)
                h.icon.background = GradientDrawable().apply { cornerRadius = c.px(10f).toFloat(); setColor(0x33FFFFFF) }
                h.icon.setPadding(c.px(6f), c.px(6f), c.px(6f), c.px(6f))
                Covers.site(h.icon, item.s.url) // иконка сайта заменит значок, когда загрузится
                h.shade.visibility = View.VISIBLE
            }
            is HomeItem.News -> {
                val n = item.n
                h.sub.text = listOf(n.year, if (n.rating.isNotBlank()) "★ ${n.rating}" else "").filter { it.isNotBlank() }.joinToString("  ·  ")
                if (n.poster.isNotBlank()) {
                    h.image.tag = n.poster
                    ImageLoader.loadBitmap(n.poster) { b -> if (b != null && h.image.tag == n.poster) h.image.setImageBitmap(b) }
                }
            }
            is HomeItem.Action -> {
                h.sub.text = item.sub
                h.letter.text = ""
                h.icon.visibility = View.VISIBLE
                h.icon.background = GradientDrawable().apply { cornerRadius = c.px(10f).toFloat(); setColor(0x33FFFFFF) }
                h.icon.setPadding(c.px(6f), c.px(6f), c.px(6f), c.px(6f))
                h.icon.setImageResource(item.icon)
                h.icon.setColorFilter(Color.WHITE)
                if (item.id == "youtube") h.icon.clearColorFilter() // свой цветной значок
                h.bgFill.background = Tint.gradient(item.id + "x", r)
            }
        }
        if (item !is HomeItem.Site && item !is HomeItem.Action) { h.icon.background = null; h.icon.setPadding(0, 0, 0, 0) }
    }
}

// =====================================================================
//  Экран из рядов
// =====================================================================

/**
 * Вертикальный список рядов. Работает и с пультом (фокус, увеличение карточки), и пальцем.
 * header — вид над рядами (шапка с крупной картинкой).
 */
class HomeView(ctx: Context, private val tv: Boolean, private val act: Activity) : NestedScrollView(ctx) {
    val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    var onFocusItem: (HomeItem) -> Unit = {}
    var header: View? = null
        set(v) { field?.let { column.removeView(it) }; field = v; v?.let { column.addView(it, 0) } }
    private val rowViews = LinkedHashMap<String, Pair<TextView, RecyclerView>>()

    init {
        isFillViewport = true
        clipChildren = false
        isVerticalScrollBarEnabled = false
        addView(column, LayoutParams(-1, -2))
        column.setPadding(0, 0, 0, ctx.px(if (tv) 40f else 24f))
    }

    private var refreshedAt = 0L
    private val again = Runnable { refreshedAt = android.os.SystemClock.uptimeMillis(); setRows(HomeData.rows(context, tv))
        // новинки загрузились и встали выше: пока ничего не нажимали — остаёмся наверху, а не там, куда уехал первый ряд
        if (tv && !touched && hasFocus()) { focusFirst(); post { scrollTo(0, 0) } }
    }
    /** зритель уже нажимал кнопки на главной */
    private var touched = false

    /** Первое обновление — сразу, следующие за 400 мс — одним разом: на проекторе каждое стоит сотни миллисекунд. */
    fun refresh() {
        removeCallbacks(again)
        val wait = refreshedAt + 400 - android.os.SystemClock.uptimeMillis()
        if (wait <= 0 || rowViews.isEmpty()) again.run() else postDelayed(again, wait)
    }

    fun setRows(rows: List<HomeRow>) {
        if (moving != null) return // не мешаем перестановке
        val keep = rows.map { it.title }.toSet()
        // убрать исчезнувшие ряды
        rowViews.keys.filter { it !in keep }.forEach { k ->
            rowViews.remove(k)?.let { (t, rv) -> column.removeView(t); column.removeView(rv) }
        }
        val start = if (header != null) 1 else 0
        var idx = start
        rows.forEachIndexed { i, row ->
            val existing = rowViews[row.title]
            val (label, rv) = existing ?: makeRow(row).also { rowViews[row.title] = it }
            if (column.indexOfChild(label) != idx) {
                column.removeView(label); column.removeView(rv)
                column.addView(label, idx); column.addView(rv, idx + 1)
            }
            (rv.adapter as RowAdapter).items = row.items
            rv.tag = i
            idx += 2
        }
    }

    private fun makeRow(row: HomeRow): Pair<TextView, RecyclerView> {
        val c = context
        val side = c.px(if (tv) 48f else 14f)
        val label = TextView(c).apply {
            text = row.title
            setTextColor(ContextCompat.getColor(c, R.color.text)); typeface = Typeface.DEFAULT_BOLD
            textSize = if (tv) 20f else 18f
            setPadding(side + c.px(6f), c.px(if (tv) 18f else 16f), side, c.px(2f))
        }
        val rv = RecyclerView(c).apply {
            layoutManager = LinearLayoutManager(c, LinearLayoutManager.HORIZONTAL, false)
            setPadding(side, c.px(6f), side, c.px(10f))
            clipToPadding = false; clipChildren = false
            overScrollMode = OVER_SCROLL_NEVER
            itemAnimator = null
            // карточек в ряду видно больше пяти (сколько хранит список сам) — лишние создавались заново при каждом обновлении
            recycledViewPool.setMaxRecycledViews(0, 16)
            isFocusable = false
            descendantFocusability = FOCUS_AFTER_DESCENDANTS
            adapter = RowAdapter(row.kind, tv,
                onClick = { HomeActions.click(act, it) { refresh() } },
                // у плиток сайтов — сразу меню (удалить, изменить…), «Переместить ряд» — там же
                onLong = { if (Tiles.key(it) != null) HomeActions.long(act, it, { startMove(row.title, it) }) { refresh() } else startMove(row.title, it) },
                onFocus = { item ->
                    onFocusItem(item)
                    // первый ряд — показать шапку целиком
                    if (tv && tag == 0) smoothScrollTo(0, 0)
                })
        }
        return label to rv
    }

    // ---------- перестановка рядов: зажали карточку → ▲▼ → ОК ----------

    private var moving: String? = null
    private var movingItem: HomeItem? = null
    private var origOrder: List<String> = emptyList()
    private var bar: LinearLayout? = null
    /** Отпускание той же кнопки ОК, которой зажали карточку, — не «готово». */
    private var skipUp = false

    private fun order(): List<String> {
        val byLabel = rowViews.entries.associate { it.value.first to it.key }
        return (0 until column.childCount).mapNotNull { byLabel[column.getChildAt(it)] }
    }

    /** Переставить виды рядов в заданном порядке (без пересоздания карточек). */
    private fun place(titles: List<String>) {
        var idx = if (header != null) 1 else 0
        titles.forEachIndexed { i, t ->
            val (label, rv) = rowViews[t] ?: return@forEachIndexed
            if (column.indexOfChild(label) != idx) {
                column.removeView(label); column.removeView(rv)
                column.addView(label, idx); column.addView(rv, idx + 1)
            }
            rv.tag = i
            idx += 2
        }
    }

    private fun startMove(title: String, item: HomeItem) {
        if (moving != null) return
        moving = title; movingItem = item; origOrder = order(); skipUp = tv
        val (label, rv) = rowViews[title] ?: return
        label.setTextColor(ContextCompat.getColor(context, R.color.accent))
        label.text = "↕  $title"
        rv.background = GradientDrawable().apply {
            cornerRadius = context.px(16f).toFloat()
            setColor(0x22FFFFFF); setStroke(context.px(2f), ContextCompat.getColor(context, R.color.accent))
        }
        showBar()
        // пальцем: кнопки на панели; пультом: ▲▼, ОК, «Назад», ☰
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    private fun showBar() {
        val c = context
        val accent = ContextCompat.getColor(c, R.color.accent)
        fun btn(t: String, f: () -> Unit) = TextView(c).apply {
            text = t; textSize = if (tv) 15f else 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(c.px(16f), c.px(9f), c.px(16f), c.px(9f))
            background = GradientDrawable().apply { cornerRadius = c.px(20f).toFloat(); setColor(0x33FFFFFF) }
            setOnClickListener { f() }
        }
        val b = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(c.px(14f), c.px(10f), c.px(14f), c.px(10f))
            background = GradientDrawable().apply { cornerRadius = c.px(26f).toFloat(); setColor(0xEE16161C.toInt()); setStroke(c.px(1.5f), accent) }
            elevation = c.px(12f).toFloat()
            val hint = TextView(c).apply {
                text = if (tv) "▲ ▼ — переместить ряд   ·   ОК — готово   ·   Назад — отмена   ·   ☰ — действия" else "Переместите ряд"
                setTextColor(0xDDFFFFFF.toInt()); textSize = if (tv) 15f else 14f
                setPadding(c.px(6f), 0, c.px(10f), 0)
            }
            addView(hint)
            if (!tv) {
                fun add(v: View) = addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginStart = c.px(6f) })
                add(btn("▲") { moveBy(-1) }); add(btn("▼") { moveBy(1) })
                add(btn("⋯") { actions() }); add(btn("✕") { endMove(false) })
                add(btn("✓ Готово") { endMove(true) }.apply { background = GradientDrawable().apply { cornerRadius = c.px(20f).toFloat(); setColor(accent) } })
            }
        }
        // панель поверх экрана, внизу по центру
        val root = act.window.decorView as ViewGroup
        root.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = c.px(if (tv) 28f else 90f) })
        b.alpha = 0f; b.translationY = c.px(30f).toFloat()
        b.animate().alpha(1f).translationY(0f).setDuration(180).start()
        bar = b
    }

    private fun moveBy(d: Int) {
        val t = moving ?: return
        val o = order().toMutableList()
        val i = o.indexOf(t)
        val j = (i + d).coerceIn(0, o.lastIndex)
        if (i < 0 || i == j) return
        o.removeAt(i); o.add(j, t)
        val focused = findFocus()
        place(o)
        val (label, _) = rowViews[t] ?: return
        focused?.requestFocus()
        post { smoothScrollTo(0, (label.top - context.px(if (tv) 120f else 80f)).coerceAtLeast(0)) }
    }

    private fun actions() {
        val item = movingItem ?: return
        endMove(true)
        HomeActions.long(act, item) { refresh() }
    }

    private fun endMove(save: Boolean) {
        val t = moving ?: return
        if (save) com.kino.app.data.HomeRows.setOrder(context, order()) else place(origOrder)
        rowViews[t]?.let { (label, rv) ->
            label.setTextColor(ContextCompat.getColor(context, R.color.text)); label.text = t; rv.background = null
        }
        bar?.let { b -> b.animate().alpha(0f).setDuration(150).withEndAction { (b.parent as? ViewGroup)?.removeView(b) }.start() }
        bar = null; moving = null; movingItem = null
    }

    override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean {
        touched = true
        if (moving == null) return super.dispatchKeyEvent(e)
        val down = e.action == android.view.KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_UP -> if (down) moveBy(-1)
            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (down) moveBy(1)
            android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!down) { if (skipUp) skipUp = false else endMove(true) }
            android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.KEYCODE_ESCAPE -> if (!down) endMove(false)
            android.view.KeyEvent.KEYCODE_MENU -> if (!down) actions()
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {}
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        if (moving != null) endMove(true)
        super.onDetachedFromWindow()
    }

    /** Отдать фокус первой карточке. */
    fun focusFirst() {
        val rv = order().firstOrNull()?.let { rowViews[it] }?.second ?: return
        rv.postDelayed({ rv.getChildAt(0)?.requestFocus() }, 300)
    }
}

/** Главная страница YouTube (не конкретный ролик/канал) — её заменяет встроенный YouTube Kino. */
/** Плитка «ВК Видео» (главная сайта, не ролик) — открывает раздел ВК Видео. */
internal fun isVkVideoHome(url: String): Boolean {
    val u = android.net.Uri.parse(url.trim())
    val host = u.host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.")
    return (host == "vkvideo.ru" || ((host == "vk.com" || host == "vk.ru") && u.path.orEmpty().trim('/') == "video")) &&
        !com.kino.app.player.VkVideo.isVk(url)
}

internal fun isYoutubeHome(url: String): Boolean {
    val u = android.net.Uri.parse(url.trim())
    val host = u.host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.")
    return host == "youtube.com" && u.path.orEmpty().trim('/').isEmpty() && u.query.isNullOrBlank()
}

/**
 * Порядок и скрытые плитки «Сайты и закреплённое» (на этом устройстве).
 * Ключ: «youtube», «ext:пакет», «site:адрес». Новые плитки, которых нет в порядке, — в конце, как были.
 */
object Tiles {
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun key(item: HomeItem): String? = when (item) {
        is HomeItem.Site -> "site:" + item.s.url
        is HomeItem.Action -> if (item.id == "youtube" || item.id.startsWith("ext:")) item.id else null
        else -> null
    }

    private fun order(c: Context): List<String> = prefs(c).getString("tiles_order", "").orEmpty().split('\n').filter { it.isNotBlank() }
    private fun hidden(c: Context): Set<String> = prefs(c).getStringSet("tiles_hidden", emptySet()).orEmpty()

    fun arrange(c: Context, items: List<HomeItem>): List<HomeItem> {
        val h = hidden(c); val o = order(c)
        return items.filter { key(it) !in h }.withIndex()
            .sortedBy { (i, it) -> o.indexOf(key(it)).let { k -> if (k >= 0) k else o.size + i } }.map { it.value }
    }

    fun move(c: Context, keys: List<String>, key: String, d: Int) {
        val l = keys.toMutableList(); val i = l.indexOf(key); val j = i + d
        if (i < 0 || j !in l.indices) return
        l.removeAt(i); l.add(j, key)
        prefs(c).edit().putString("tiles_order", l.joinToString("\n")).apply()
    }

    fun hide(c: Context, key: String) = prefs(c).edit().putStringSet("tiles_hidden", hidden(c) + key).apply()

    /** «Как было»: порядок по умолчанию, скрытые и встроенная ссылка HDrezka — обратно. */
    fun reset(c: Context) {
        prefs(c).edit().remove("tiles_order").remove("tiles_hidden").apply()
        Sites.restorePresets(c)
    }
}
