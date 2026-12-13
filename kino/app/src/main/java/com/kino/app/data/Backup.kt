package com.kino.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Резервная копия Kino в файл: всё, что синхронизируется (история, прогресс, каталог, избранное, сайты, настройки),
 * сжатое gzip. Входы в аккаунты (Trakt, TMDB, YouTube) и ключи API в файл НЕ попадают — файл лежит в «Загрузках».
 * Авто-копия раз в сутки в «Загрузки/Kino», хранятся 5 последних.
 */
object Backup {
    const val DIR = "Kino"
    private const val AUTO = "kino-auto-"
    private const val KEEP = 5
    private val SECRET_GROUPS = listOf("tmdb_account", "trakt")
    private val SECRET_KEYS = listOf("tmdb_key", "tmdb_api")

    private fun stamp() = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
    fun fileName(auto: Boolean = false) = (if (auto) AUTO else "kino-backup-") + stamp() + ".json.gz"

    /** Сжатая копия (вызывать не из главного потока или из него — данные берутся на главном). */
    fun build(): ByteArray {
        val b = Sync.onMain { Sync.fullBundle() }
        b.optJSONObject("prefs")?.let { p ->
            SECRET_GROUPS.forEach { p.remove(it) }
            p.optJSONObject("settings")?.let { s -> SECRET_KEYS.forEach { s.remove(it) } }
        }
        val o = JSONObject().put("app", "Kino").put("version", 2).put("at", System.currentTimeMillis())
            .put("from", Sync.name()).put("bundle", b)
        return ByteArrayOutputStream().also { bo -> GZIPOutputStream(bo).use { it.write(o.toString().toByteArray()) } }.toByteArray()
    }

    /** Текст копии: новый формат сжат, старый — обычный JSON. */
    fun text(bytes: ByteArray): String =
        if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
            GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().decodeToString() }
        else bytes.decodeToString()

    /** Новый формат (вся история и настройки)? */
    fun isFull(text: String) = runCatching { JSONObject(text.trim()).optInt("version") >= 2 }.getOrDefault(false)

    /** Восстановить новый формат: сливается с текущим (ничего не удаляет). @return число тайтлов */
    fun restoreFull(text: String): Int {
        val b = JSONObject(text.trim()).getJSONObject("bundle")
        Sync.onMain { Sync.applyFull(b); Sync.onChanged?.invoke() }
        return b.optJSONArray("catalog")?.length() ?: 0
    }

    /** Сохранить в «Загрузки/Kino». @return путь для показа */
    fun saveToDownloads(ctx: Context, data: ByteArray, name: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/gzip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DIR)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("Нет доступа к «Загрузкам»")
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
            return "Загрузки/$DIR/$name"
        }
        val dir = File(ctx.getExternalFilesDir(null), "backup").apply { mkdirs() }
        File(dir, name).writeBytes(data)
        return File(dir, name).path
    }

    class Found(val name: String, val at: Long, val read: () -> ByteArray, val delete: () -> Unit)

    /** Копии Kino в «Загрузки/Kino», новые первыми. */
    fun list(ctx: Context): List<Found> {
        val out = ArrayList<Found>()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val col = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                ctx.contentResolver.query(col, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.DATE_ADDED),
                    "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("kino-%"), "${MediaStore.Downloads.DATE_ADDED} DESC")?.use { c ->
                    while (c.moveToNext()) {
                        val uri = ContentUris.withAppendedId(col, c.getLong(0))
                        out += Found(c.getString(1), c.getLong(2) * 1000, { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } },
                            { runCatching { ctx.contentResolver.delete(uri, null, null) } })
                    }
                }
            } else File(ctx.getExternalFilesDir(null), "backup").listFiles()?.sortedByDescending { it.lastModified() }?.forEach { f ->
                out += Found(f.name, f.lastModified(), { f.readBytes() }, { f.delete() })
            }
        }
        return out
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("backup", Context.MODE_PRIVATE)
    fun lastAuto(ctx: Context) = prefs(ctx).getLong("auto_at", 0L)

    /** Авто-копия, если с прошлой прошли сутки (или [force]). Не из главного потока. */
    fun autoIfDue(ctx: Context, force: Boolean = false): String? {
        if (!force && System.currentTimeMillis() - lastAuto(ctx) < 22 * 3600_000L) return null
        if (Repo.titles.isEmpty() && Repo.progress.isEmpty() && Repo.recent.isEmpty()) return null   // нечего сохранять (и не затирать старые пустой)
        val where = runCatching { saveToDownloads(ctx, build(), fileName(auto = true)) }.getOrNull() ?: return null
        prefs(ctx).edit().putLong("auto_at", System.currentTimeMillis()).apply()
        list(ctx).filter { it.name.startsWith(AUTO) }.drop(KEEP).forEach { it.delete() }
        return where
    }
}
