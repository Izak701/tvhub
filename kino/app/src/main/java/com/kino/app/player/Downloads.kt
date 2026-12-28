package com.kino.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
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
    enum class St { QUEUED, RUNNING, PAUSED, ERROR, DONE }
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
        // --- только пока качается, на диск не пишем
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
            St.QUEUED -> listOf("В очереди", percent().takeIf { it > 0 }?.let { "$it %" }.orEmpty(), if (got > 0) size() else "")
            St.RUNNING -> if (stop != GO) listOf("Останавливаю…") else listOf(percent().takeIf { it >= 0 }?.let { "$it %" }.orEmpty(), note, eta(), net(), size())
            St.PAUSED -> listOf("Пауза", percent().takeIf { it >= 0 }?.let { "$it %" }.orEmpty(), size())
            St.ERROR -> listOf("Прервано", percent().takeIf { it > 0 }?.let { "$it %" }.orEmpty(), error)
            St.DONE -> listOf("Скачано", if (got > 0) mb(got) else "")
        }.filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "Начинаю…" }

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
                    uri = o.optString("uri"); file = o.optString("file"); error = o.optString("err"); time = o.optLong("t")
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
                        .put("uri", i.uri).put("file", i.file).put("err", i.error).put("t", i.time))
                }
            }
            val tmp = File(app.filesDir, "downloads.json.new"); tmp.writeText(a.toString())
            if (!tmp.renameTo(store())) { store().writeText(a.toString()); tmp.delete() }
        }
    }

    fun changed() { save(); ui.post { onChange?.invoke() } }

    fun active() = items.count { it.state == St.QUEUED || it.state == St.RUNNING }

    /** Продолжить очередь, если есть что качать. Из фона Android службу запустить не даст — тогда продолжим при открытии Kino. */
    fun kick() {
        if (items.none { it.state == St.QUEUED }) return
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
            .onFailure { android.util.Log.w("KinoDL", "очередь подождёт открытия Kino: ${it.message}") }
    }

    /** @return false — это видео уже качается или стоит в очереди */
    fun add(url: String, name: String, referer: String, ua: String, ytHeight: Int): Boolean {
        val old = items.firstOrNull { it.state != St.DONE && it.ytHeight == ytHeight && (it.url == url || (referer.isNotBlank() && it.referer == referer && it.name == name)) }
        if (old != null) {
            old.url = url   // ссылки сайтов устаревают: прерванная загрузка продолжится уже по свежей
            if (old.state == St.QUEUED || old.state == St.RUNNING) return false
            resume(old); return true
        }
        items.add(0, Item(java.util.UUID.randomUUID().toString().take(12), url, name, referer, ua, ytHeight))
        changed(); kick()
        return true
    }

    fun pause(i: Item) {
        if (i.state == St.QUEUED) i.state = St.PAUSED
        else if (i.state == St.RUNNING) { i.stop = PAUSE; hangUp(i) }
        changed()
    }

    fun resume(i: Item) {
        if (i.state == St.RUNNING) i.stop = GO
        else if (i.state != St.DONE) { i.error = ""; i.stop = GO; i.state = St.QUEUED }
        changed(); kick()
    }

    fun pauseAll() = items.forEach { if (it.state == St.QUEUED || it.state == St.RUNNING) pause(it) }
    fun resumeAll() = items.reversed().forEach { if (it.state == St.PAUSED || it.state == St.ERROR) resume(it) }

    /** Качать следующим. */
    fun first(i: Item) { i.time = (items.filter { it.state == St.QUEUED }.minOfOrNull { it.time } ?: i.time) - 1; resume(i) }

    /** Убрать из списка; [file] — вместе с файлом (недокачанный удаляется всегда). */
    fun remove(i: Item, file: Boolean) {
        if (i.state == St.RUNNING) { i.stop = REMOVE; hangUp(i); changed(); return }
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

    fun wipeUri(uri: String) {
        if (uri.isEmpty()) return
        val u = Uri.parse(uri)
        runCatching { if (u.scheme == "file") File(u.path!!).delete() else app.contentResolver.delete(u, null, null) }
    }
}
