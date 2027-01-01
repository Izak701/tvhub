package com.kino.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.kino.app.data.CloudStore
import com.kino.app.data.Formats
import com.kino.app.ui.PlayerActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Список загрузок: очередь, прерванные и готовые. Хранится на диске — после закрытия Kino, вылета или
 * перезагрузки загрузка продолжается с того места, где остановилась. Качает [DownloadService], показывает DownloadsFragment.
 */
object Downloads {
    /** PREP — серия с сайта, ссылки на видео ещё нет: её получит [com.kino.app.ui.SeasonPrep]. */
    /** Отправка готового файла на домашний сервер. */
    enum class Cl { NO, WAIT, SEND, DONE, ERROR }
    enum class St { PREP, QUEUED, RUNNING, PAUSED, ERROR, DONE }
    const val GO = 0; const val PAUSE = 1; const val REMOVE = 2

    class Item(val id: String, @Volatile var url: String, val name: String, val referer: String, val ua: String, val ytHeight: Int) {
        @Volatile var state = St.QUEUED
        /** записано в файл, байт; для HLS — ровно до конца части [seg] */
        @Volatile var got = 0L
        @Volatile var total = -1L
        @Volatile var seg = 0
        @Volatile var segs = 0
        /** длительность по плейлисту HLS, мс */
        @Volatile var durMs = 0L
        @Volatile var uri = ""
        @Volatile var file = ""
        @Volatile var error = ""
        @Volatile var time = System.currentTimeMillis()
        /** серия с сайта: страница, подпись, сезон (JSON) — по ним ссылку можно получить заново */
        @Volatile var ep = ""
        /** сколько было скачано, когда ссылка устарела в прошлый раз: без нового прогресса второй раз не просим */
        @Volatile var staleAt = -1L
        /** на домашний сервер: чем занято, папка, оставить ли файл здесь, что случилось */
        @Volatile var cloud = Cl.NO
        @Volatile var cloudDir = ""
        @Volatile var cloudKeep = true
        @Volatile var cloudErr = ""
        /** сервер был недоступен: попробовать при следующем открытии Kino */
        @Volatile var cloudLater = false
        /** файл только на сервере: [uri] — ссылка облака */
        val away get() = cloud == Cl.DONE && !uri.startsWith("content:") && !uri.startsWith("file:")
        // --- только пока качается, на диск не пишем
        @Volatile var cloudPct = -1
        @Volatile var cloudNote = ""
        @Volatile var pct = -1
        @Volatile var speed = 0.0
        @Volatile var left = -1L
        @Volatile var note = ""
        @Volatile var stop = GO
        @Volatile var conn: HttpURLConnection? = null

        fun percent(): Int = when {
            state == St.DONE -> 100
            pct >= 0 -> pct
            segs > 0 -> seg * 100 / segs
            total > 0 -> (got * 100 / total).toInt()
            else -> -1
        }

        private fun size() = when {
            total > 0 && got <= total -> "${mb(got)} из ${mb(total)}"
            segs > 0 && seg > 0 -> "${mb(got)} из ≈${mb(got / seg * segs)}"
            got > 0 -> mb(got)
            else -> ""
        }

        private fun net() = if (speed >= 1) "${mb(speed.toLong())}/с" else ""
        private fun eta() = if (left in 0..359_999) "ещё ${PlayerActivity.fmt(left * 1000)}" else ""

        /** «45 % · ещё 12:40 · 3,4 МБ/с · 120 из 260 МБ» */
        fun line(): String = when (state) {
            St.PREP -> if (note.isEmpty()) listOf("В очереди", percent().takeIf { it > 0 }?.let { "$it %" }.orEmpty()) else listOf(note.replaceFirstChar { it.uppercase() })
            St.QUEUED -> listOf("В очереди", percent().takeIf { it > 0 }?.let { "$it %" }.orEmpty(), if (got > 0) size() else "")
            St.RUNNING -> if (stop != GO) listOf("Останавливаю…") else listOf(percent().takeIf { it >= 0 }?.let { "$it %" }.orEmpty(), note, eta(), net(), size())
            St.PAUSED -> listOf("Пауза", percent().takeIf { it >= 0 }?.let { "$it %" }.orEmpty(), size())
            St.ERROR -> listOf("Прервано", percent().takeIf { it > 0 }?.let { "$it %" }.orEmpty(), error)
            St.DONE -> listOf(if (away) "На домашнем сервере" else "Скачано", if (got > 0) mb(got) else "", when (cloud) {
                Cl.NO -> ""
                Cl.WAIT -> "ждёт отправки на сервер"
                Cl.SEND -> cloudNote.ifEmpty { "на домашний сервер" } + (if (cloudPct >= 0) " $cloudPct %" else "")
                Cl.DONE -> if (away) "проверено" else "есть и на сервере, проверено"
                Cl.ERROR -> "на сервер не отправлено: $cloudErr"
            })
        }.plus(if (state != St.DONE && cloud == Cl.WAIT) "потом на сервер" else "").filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Начинаю…" }

        /** для шторки: заголовок с процентами и временем виден даже в свёрнутом уведомлении */
        fun head() = listOf(percent().takeIf { it >= 0 }?.let { "$it %" }.orEmpty(), eta(), name).filter { it.isNotEmpty() }.joinToString(" · ")
        fun tail() = listOf(note, net(), size()).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Начинаю…" }
    }

    val items = CopyOnWriteArrayList<Item>()
    /** список или состояния поменялись (главный поток) */
    @Volatile var onChange: (() -> Unit)? = null
    private lateinit var app: Context
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "kino-dl-list").apply { isDaemon = true } }
    private val ui = Handler(Looper.getMainLooper())

    private fun prefs() = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var parallel: Int
        get() = prefs().getInt("dl_parallel", 1).coerceIn(1, 3)
        set(v) { prefs().edit().putInt("dl_parallel", v).apply(); kick() }

    fun mb(b: Long) = if (b >= 1L shl 30) "%.2f ГБ".format(b / 1073741824.0) else "%.1f МБ".format(b / 1048576.0)

    fun init(c: Context) {
        app = c.applicationContext
        runCatching {
            val a = JSONArray(store().takeIf { it.exists() }?.readText() ?: "[]")
            for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                items += Item(o.getString("id"), o.getString("url"), o.getString("name"), o.optString("ref"), o.optString("ua"), o.optInt("yt")).apply {
                    // Kino закрылся посреди загрузки — она снова в очереди и продолжится, когда Kino откроют
                    state = runCatching { St.valueOf(o.getString("st")) }.getOrDefault(St.PAUSED).let { if (it == St.RUNNING) St.QUEUED else it }
                    got = o.optLong("got"); total = o.optLong("total", -1); seg = o.optInt("seg"); segs = o.optInt("segs"); durMs = o.optLong("dur")
                    uri = o.optString("uri"); file = o.optString("file"); error = o.optString("err"); cloud = runCatching { Cl.valueOf(o.optString("cl")) }.getOrDefault(Cl.NO).let { if (it == Cl.SEND || (it == Cl.ERROR && o.optBoolean("cla"))) Cl.WAIT else it }
                    cloudDir = o.optString("cld"); cloudKeep = o.optBoolean("clk", true); cloudErr = o.optString("cle"); time = o.optLong("t"); ep = o.optString("ep")
                }
            }
        }.onFailure { android.util.Log.e("KinoDL", "список загрузок", it) }
        // «незаконченные» файлы Android удаляет через неделю — отсчёт начинаем заново, пока загрузка в списке
        io.execute { items.forEach { if (it.state != St.DONE) pending(it, true) } }
        if (!prefs().getBoolean("dl_imported", false)) io.execute { importOld() }
    }

    private fun store() = File(app.filesDir, "downloads.json")

    /** Скачанное прежними версиями — тоже в список (один раз). */
    private fun importOld() {
        runCatching {
            val found = ArrayList<Item>()
            fun add(u: String, n: String, size: Long, t: Long) {
                if (!(Formats.isVideo(n) || Formats.isAudio(n)) || items.any { it.uri == u }) return
                found += Item("old" + u.hashCode(), "", n.substringBeforeLast('.'), "", "", 0).apply { state = St.DONE; got = size; total = size; uri = u; file = n; time = t }
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                app.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED),
                    MediaStore.MediaColumns.RELATIVE_PATH + " = ?", arrayOf("Download/Kino/"), null)?.use { c ->
                    while (c.moveToNext()) add(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)).toString(),
                        c.getString(1).orEmpty(), c.getLong(2), c.getLong(3) * 1000)
                }
            } else {
                @Suppress("DEPRECATION")
                File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Kino").listFiles()
                    ?.forEach { f -> if (f.isFile) add(Uri.fromFile(f).toString(), f.name, f.length(), f.lastModified()) }
            }
            items.addAll(found.sortedByDescending { it.time })
            prefs().edit().putBoolean("dl_imported", true).apply()
            if (found.isNotEmpty()) changed()
        }.onFailure { android.util.Log.w("KinoDL", "старые загрузки", it) }
    }

    fun save() = io.execute {
        runCatching {
            val a = JSONArray()
            items.forEach { i ->
                synchronized(i) {
                    a.put(JSONObject().put("id", i.id).put("url", i.url).put("name", i.name).put("ref", i.referer).put("ua", i.ua).put("yt", i.ytHeight)
                        .put("st", i.state.name).put("got", i.got).put("total", i.total).put("seg", i.seg).put("segs", i.segs).put("dur", i.durMs)
                        .put("uri", i.uri).put("file", i.file).put("err", i.error).put("t", i.time).put("ep", i.ep)
                        .put("cl", i.cloud.name).put("cld", i.cloudDir).put("clk", i.cloudKeep).put("cle", i.cloudErr).put("cla", i.cloudLater))
                }
            }
            val tmp = File(app.filesDir, "downloads.json.new"); tmp.writeText(a.toString())
            if (!tmp.renameTo(store())) { store().writeText(a.toString()); tmp.delete() }
        }
    }

    fun changed() { save(); ui.post { onChange?.invoke() } }

    fun active() = items.count { it.state == St.PREP || it.state == St.QUEUED || it.state == St.RUNNING }

    /** Продолжить очередь, если есть что качать. Из фона Android службу запустить не даст — тогда продолжим при открытии Kino. */
    fun kick() {
        val prep = com.kino.app.ui.SeasonPrep.busy()
        if (items.none { it.state == St.QUEUED || it.cloud == Cl.WAIT && it.state == St.DONE } && !prep) return
        if (prep) com.kino.app.ui.SeasonPrep.kick()
        if (DownloadService.poke()) return
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
            .onFailure { android.util.Log.w("KinoDL", "очередь подождёт открытия Kino: ${it.message}") }
    }

    /** @return false — это видео уже качается или стоит в очереди */
    fun add(url: String, name: String, referer: String, ua: String, ytHeight: Int, to: CloudStore.To? = null): Boolean {
        val old = items.firstOrNull { it.state != St.DONE && it.ytHeight == ytHeight && (it.url == url || (referer.isNotBlank() && it.referer == referer && it.name == name)) }
        if (old != null) {
            aim(old, to)
            old.url = url   // ссылки сайтов устаревают: прерванная загрузка продолжится уже по свежей
            if (old.state == St.QUEUED || old.state == St.RUNNING) return false
            resume(old); return true
        }
        items.add(0, Item(java.util.UUID.randomUUID().toString().take(12), url, name, referer, ua, ytHeight).also { aim(it, to) })
        changed(); kick()
        return true
    }

    /**
     * Серии с сайта: сразу видны в списке, ссылку каждая получит, когда до неё дойдёт очередь.
     * @param eps название → описание серии (JSON). @return сколько добавлено (уже стоящие в очереди и скачанные не повторяем)
     */
    fun addSeason(eps: List<Pair<String, JSONObject>>, referer: (JSONObject) -> String, ua: String, to: CloudStore.To? = null): Int {
        val now = System.currentTimeMillis()
        var n = 0
        eps.forEachIndexed { k, (name, o) ->
            val old = items.firstOrNull { it.ep.isNotEmpty() && it.name == name && it.state != St.DONE }
            if (old != null) { if (old.state == St.PAUSED || old.state == St.ERROR) { resume(old); n++ }; return@forEachIndexed }
            items.add(0, Item(java.util.UUID.randomUUID().toString().take(12), "", name, referer(o), ua, 0).apply { ep = o.toString(); state = St.PREP; time = now + k; aim(this, to) })
            n++
        }
        changed(); kick()
        return n
    }

    /** Загрузке — место назначения: как докачается, уйдёт на сервер. */
    private fun aim(i: Item, to: CloudStore.To?) { i.cloud = if (to == null) Cl.NO else Cl.WAIT; if (to != null) { i.cloudDir = to.dir; i.cloudKeep = to.keep } }

    /** Готовое — на домашний сервер. */
    fun toCloud(l: List<Item>, to: CloudStore.To) {
        l.filter { it.state == St.DONE && it.cloud != Cl.SEND && !it.away }.forEach { aim(it, to); it.cloudErr = ""; it.cloudLater = false }
        changed(); kick()
    }

    fun stopCloud(i: Item) { i.cloud = Cl.NO; changed() }

    fun pause(i: Item) {
        if (i.state == St.QUEUED || i.state == St.PREP) i.state = St.PAUSED
        else if (i.state == St.RUNNING) { i.stop = PAUSE; hangUp(i) }
        changed()
    }

    fun resume(i: Item) {
        if (i.state == St.RUNNING) i.stop = GO
        else if (i.state != St.DONE) {
            // серия с сайта: ссылки нет или загрузка на ней оборвалась — сначала свежая ссылка, качаем с того же места
            val fresh = i.ep.isNotEmpty() && (i.url.isEmpty() || i.state == St.ERROR)
            i.error = ""; i.stop = GO; i.staleAt = -1; i.state = if (fresh) St.PREP else St.QUEUED
        }
        changed(); kick()
    }

    fun pauseAll() = items.forEach { if (it.state == St.PREP || it.state == St.QUEUED || it.state == St.RUNNING) pause(it) }
    fun resumeAll() = items.reversed().forEach { if (it.state == St.PAUSED || it.state == St.ERROR) resume(it) }

    /** Качать следующим. */
    fun first(i: Item) { i.time = (items.filter { it.state == St.QUEUED || it.state == St.PREP }.minOfOrNull { it.time } ?: i.time) - 1; resume(i) }

    /** Убрать из списка; [file] — вместе с файлом (недокачанный удаляется всегда). */
    fun remove(i: Item, file: Boolean) {
        if (i.state == St.RUNNING) { i.stop = REMOVE; hangUp(i); changed(); return }
        if (i.cloud == Cl.SEND) i.cloud = Cl.NO
        items.remove(i)
        if (file || i.state != St.DONE) io.execute { wipe(i) }
        changed()
    }

    private fun hangUp(i: Item) { Thread { runCatching { i.conn?.disconnect() } }.start() }

    fun tmpDir() = File(app.getExternalFilesDir(null) ?: app.filesDir, "dl").apply { mkdirs() }

    fun wipe(i: Item) {
        tmpDir().listFiles()?.filter { it.name.startsWith(i.id + ".") }?.forEach { it.delete() }
        wipeFile(i)
    }

    fun pending(i: Item, on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 29 || !i.uri.startsWith("content:")) return
        runCatching { app.contentResolver.update(Uri.parse(i.uri), android.content.ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, if (on) 1 else 0) }, null, null) }
            .onFailure { android.util.Log.w("KinoDL", "pending", it) }
    }

    fun wipeFile(i: Item) {
        wipeUri(i.uri)
    }

    /** Загрузка теперь — другой файл (.ts → .mp4); прежний удаляем, когда список уже записан на диск. */
    fun swap(i: Item, uri: String, file: String, size: Long) {
        val old = i.uri
        synchronized(i) { i.uri = uri; i.file = file; i.got = size }
        save(); io.execute { wipeUri(old) }
    }

    /** Удалить файл, когда список уже записан: иначе после сбоя запись указывала бы в никуда. */
    fun forget(uri: String) = io.execute { wipeUri(uri) }

    fun wipeUri(uri: String) {
        if (uri.isEmpty() || uri.startsWith("http")) return
        val u = Uri.parse(uri)
        runCatching { if (u.scheme == "file") File(u.path!!).delete() else app.contentResolver.delete(u, null, null) }
    }
}
