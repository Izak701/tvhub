package com.example.spectrum

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновления как у Лаунчера, Пульта, Передачи и Kino: общий updates.json в Izak701/tvhub,
 * запись {"pkg":"com.example.spectrum","code":…,"name":…,"url":…,"notes":…}.
 */
object Updater {
    const val MANIFEST = "https://raw.githubusercontent.com/Izak701/tvhub/main/updates.json"
    private val main = Handler(Looper.getMainLooper())

    data class Release(val code: Long, val name: String, val url: String, val notes: String, val sha256: String = "")

    fun versionCode(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    fun versionName(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("upd", Context.MODE_PRIVATE)

    private fun connect(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(7) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Spectrum-Updater")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); error("HTTP $code") }
            return c
        }
        error("слишком много перенаправлений")
    }

    private fun fetch(ctx: Context): Release? {
        val c = connect(MANIFEST + "?t=" + System.currentTimeMillis() / 1000) // без кэша GitHub
        val text = c.inputStream.use { it.readBytes().decodeToString() }
        c.disconnect()
        val apps = JSONObject(text).optJSONArray("apps") ?: return null
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (a.optString("pkg") == ctx.packageName)
                return Release(a.optLong("code"), a.optString("name"), a.optString("url"), a.optString("notes"), a.optString("sha256"))
        }
        return null
    }

    private fun dialog(act: Activity) = AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    /** При запуске — не чаще раза в 12 часов и молча, если нового нет. */
    fun autoCheck(act: Activity) {
        val p = prefs(act)
        if (System.currentTimeMillis() - p.getLong("at", 0) < 12 * 3600_000L) return
        check(act, manual = false)
    }

    fun check(act: Activity, manual: Boolean) {
        if (manual) Toast.makeText(act, "Проверяю обновления…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { fetch(act) }
            main.post {
                prefs(act).edit().putLong("at", System.currentTimeMillis()).apply()
                if (act.isFinishing) return@post
                val rel = r.getOrNull()
                when {
                    r.isFailure -> if (manual) Toast.makeText(act, "Не удалось проверить: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    rel == null || rel.code <= versionCode(act) ->
                        if (manual) Toast.makeText(act, "У вас последняя версия ${versionName(act)}", Toast.LENGTH_SHORT).show()
                    !manual && prefs(act).getLong("skip", 0) == rel.code -> {}
                    else -> dialog(act).setTitle("Доступна версия ${rel.name}")
                        .setMessage("Сейчас: ${versionName(act)}" + if (rel.notes.isNotBlank()) "\n\n${rel.notes}" else "")
                        .setPositiveButton("Обновить") { _, _ -> download(act, rel) }
                        .setNegativeButton("Позже", null)
                        .setNeutralButton("Пропустить") { _, _ -> prefs(act).edit().putLong("skip", rel.code).apply() }
                        .show()
                }
            }
        }.start()
    }

    private fun download(act: Activity, r: Release) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "Разрешите установку приложений и нажмите «Обновить» ещё раз", Toast.LENGTH_LONG).show()
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            prefs(act).edit().remove("at").apply()
            return
        }
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = true }
        val txt = TextView(act).apply { text = "Загрузка…"; setPadding(0, 12, 0, 0) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            val p = (22 * act.resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0); addView(bar); addView(txt)
        }
        var cancelled = false
        val dlg = dialog(act).setTitle("Обновление ${r.name}").setView(box).setCancelable(false)
            .setNegativeButton("Отмена") { _, _ -> cancelled = true }.show()
        Thread {
            val res = runCatching {
                val f = ApkProvider.file(act).apply { parentFile?.mkdirs(); delete() }
                val c = connect(r.url)
                val total = c.contentLength.toLong()
                var got = 0L
                c.inputStream.use { inp ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled) error("отменено")
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); got += n
                            val pct = if (total > 0) (got * 100 / total).toInt() else -1
                            main.post {
                                bar.isIndeterminate = pct < 0; if (pct >= 0) bar.progress = pct
                                txt.text = "%.1f МБ".format(got / 1048576.0)
                            }
                        }
                    }
                }
                c.disconnect()
                if (r.sha256.isNotBlank()) {
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
                    if (!md.digest().joinToString("") { "%02x".format(it) }.equals(r.sha256.trim(), true)) { f.delete(); error("файл повреждён или подменён (контрольная сумма не совпала)") }
                }
                f
            }
            main.post {
                runCatching { dlg.dismiss() }
                res.onSuccess {
                    val i = Intent(Intent.ACTION_VIEW).setDataAndType(ApkProvider.uri(act), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { act.startActivity(i) }.onFailure { e -> Toast.makeText(act, "Установщик: ${e.message}", Toast.LENGTH_LONG).show() }
                }.onFailure { if (!cancelled) Toast.makeText(act, "Не удалось скачать: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
}

/** Отдаёт скачанный APK системному установщику (вместо FileProvider). */
class ApkProvider : ContentProvider() {
    companion object {
        fun file(ctx: Context) = File(File(ctx.cacheDir, "updates"), "update.apk")
        fun uri(ctx: Context): Uri = Uri.parse("content://${ctx.packageName}.apk/update.apk")
    }

    override fun onCreate() = true

    override fun getType(uri: Uri) = "application/vnd.android.package-archive"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(context!!), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = file(context!!)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>("update.apk", f.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
