package com.kino.app.data

import com.kino.app.FastDownload
import com.kino.app.R
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновления с GitHub — так же, как у Лаунчера, Пульта и Передачи (репозиторий Izak701/tvhub).
 * 1) Общий файл tvhub/updates.json, запись с pkg = com.kino.app:
 *      {"apps":[{"pkg":"com.kino.app","code":6,"name":"3.3","url":"https://…/Kino.apk","notes":"Что нового"}]}
 *    (понимает и отдельный файл {"versionCode":…,"versionName":…,"apk":…,"changes":…}).
 * 2) Если записи нет — релизы репозитория: берётся .apk, в имени которого есть «kino».
 * APK должен быть подписан тем же ключом, что и установленное приложение (см. README).
 */
object Updater {
    const val DEFAULT_REPO = "Izak701/tvhub"
    val DEFAULT_MANIFEST = "https://raw.githubusercontent.com/$DEFAULT_REPO/main/updates.json"

    val BETA_MANIFEST = "https://raw.githubusercontent.com/$DEFAULT_REPO/main/updates-beta.json"

    /** Канал этого устройства (не переносится синхронизацией): бета получает сборку сразу, остальные — после «Выпустить для всех». */
    fun beta(ctx: Context) = ctx.getSharedPreferences("channel", Context.MODE_PRIVATE).getBoolean("beta", false)
    fun setBeta(ctx: Context, on: Boolean) = ctx.getSharedPreferences("channel", Context.MODE_PRIVATE).edit().putBoolean("beta", on).apply()

    data class Release(val code: Long, val name: String, val apk: String, val changes: String, val sha256: String = "")

    private val main = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun manifestUrl(ctx: Context) = prefs(ctx).getString("upd_url", "")!!.trim().ifEmpty { if (beta(ctx)) BETA_MANIFEST else DEFAULT_MANIFEST }
    fun repo(ctx: Context) = prefs(ctx).getString("upd_repo", "")!!.trim().ifEmpty { DEFAULT_REPO }
    fun auto(ctx: Context) = prefs(ctx).getBoolean("upd_auto", true)
    fun lastCheck(ctx: Context) = prefs(ctx).getLong("upd_at", 0)

    fun currentCode(ctx: Context): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))
    }.getOrDefault(0)

    fun currentName(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    // ---------------- поиск ----------------

    /** Метка времени в адресе: иначе GitHub до 5 минут отдаёт старый файл из кэша, и новая версия «не появляется». */
    private fun fresh(u: String) = u + (if ('?' in u) "&" else "?") + "t=" + System.currentTimeMillis() / 1000

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.github+json, application/json, */*")
        c.setRequestProperty("User-Agent", "Kino-Updater")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().decodeToString() }
        } finally { c.disconnect() }
    }

    /** «3.10.1» → сравнимое число */
    private fun ver(s: String): Long {
        val p = Regex("\\d+(?:\\.\\d+)*").find(s)?.value?.split('.')?.map { it.toLongOrNull() ?: 0 } ?: return 0
        return (p + listOf(0L, 0L, 0L)).take(3).let { (a, b, c) -> a * 1_000_000 + b * 1_000 + c }
    }

    private fun fetchLatest(ctx: Context): Release? {
        runCatching {
            val o = JSONObject(get(fresh(manifestUrl(ctx))))
            // общий файл семейства приложений
            o.optJSONArray("apps")?.let { apps ->
                for (i in 0 until apps.length()) {
                    val a = apps.getJSONObject(i)
                    if (a.optString("pkg") == ctx.packageName && a.optString("url").startsWith("http")) {
                        // APK под процессор устройства: вдвое меньше общего
                        val abi = a.optJSONObject("abi")
                        val hit = abi?.let { m -> android.os.Build.SUPPORTED_ABIS.firstNotNullOfOrNull { m.optJSONObject(it) } }
                        return Release(a.optLong("code"), a.optString("name"), hit?.optString("url") ?: a.optString("url"), a.optString("notes"),
                            hit?.optString("sha256") ?: a.optString("sha256"))
                    }
                }
            }
            val apk = o.optString("apk")
            if (apk.startsWith("http")) return Release(o.optLong("versionCode"), o.optString("versionName"), apk, o.optString("changes"))
        }
        // запасной путь — релизы GitHub
        val arr = JSONArray(get("https://api.github.com/repos/${repo(ctx)}/releases?per_page=20"))
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease") && !beta(ctx)) continue
            val assets = r.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val n = a.optString("name")
                if (n.endsWith(".apk", true) && n.contains("kino", true)) {
                    val tag = r.optString("tag_name").ifBlank { n }
                    return Release(-1, Regex("\\d+(?:\\.\\d+)+").find(tag)?.value ?: Regex("\\d+(?:\\.\\d+)+").find(n)?.value ?: tag,
                        a.optString("browser_download_url"), r.optString("body"))
                }
            }
        }
        return null
    }

    /** для автообновления */
    fun latestOrNull(ctx: Context): Release? = runCatching { fetchLatest(ctx) }.getOrNull()
    fun newer(ctx: Context, r: Release) = isNewer(ctx, r)
    fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isNewer(ctx: Context, r: Release): Boolean =
        if (r.code > 0) r.code > currentCode(ctx) else ver(r.name) > ver(currentName(ctx))

    // ---------------- UI ----------------

    private fun dialog(act: Activity) = AlertDialog.Builder(act, R.style.FamilyDialog)

    /** Проверка при запуске: не чаще раза в 12 часов, молча, если обновлений нет. */
    fun autoCheck(act: Activity) {
        // установщик прошлого обновления больше не нужен — не занимаем память
        // автообновление включено — оно само скачает и поставит, без окна «Доступна версия»
        if (AutoUpdate.enabled(act)) { AutoUpdate.Job.runNow(act); return }
        if (!busy) File(act.cacheDir, "updates").listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }   // недокачанное
        if (bg || ready != null) return
        if (!auto(act) || System.currentTimeMillis() - lastCheck(act) < 12 * 3600_000L) return
        check(act, manual = false)
    }

    fun check(act: Activity, manual: Boolean, onDone: (() -> Unit)? = null) {
        if (bg) { if (manual) Toast.makeText(act, "Обновление уже скачивается в фоне: $bgText", Toast.LENGTH_LONG).show(); return }
        if (ready != null) { prompt(act); if (ready == null) return }
        if (manual) Toast.makeText(act, "Проверяю обновления…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { fetchLatest(act) }
            main.post {
                prefs(act).edit().putLong("upd_at", System.currentTimeMillis()).apply()
                onDone?.invoke()
                if (act.isFinishing) return@post
                val rel = r.getOrNull()
                when {
                    r.isFailure -> if (manual) Toast.makeText(act, "Не удалось проверить: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    rel == null || !isNewer(act, rel) -> if (manual) Toast.makeText(act, "У вас последняя версия ${currentName(act)}", Toast.LENGTH_SHORT).show()
                    !manual && prefs(act).getString("upd_skip", "") == rel.name -> {}
                    else -> offer(act, rel)
                }
            }
        }.start()
    }

    private fun offer(act: Activity, r: Release) {
        dialog(act).setTitle("Доступна версия ${r.name}")
            .setMessage(buildString {
                append("Сейчас: ${currentName(act)}\n")
                if (r.changes.isNotBlank()) append("\n${r.changes.take(1500)}")
            })
            .setPositiveButton("Обновить") { _, _ -> download(act, r) }
            .setNegativeButton("Позже", null)
            .setNeutralButton("Пропустить") { _, _ -> prefs(act).edit().putString("upd_skip", r.name).apply() }
            .show()
    }

    private fun download(act: Activity, r: Release) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "Разрешите Kino устанавливать приложения и нажмите «Обновить» ещё раз", Toast.LENGTH_LONG).show()
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            prefs(act).edit().remove("upd_at").apply() // при возврате проверим снова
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
        val app = act.applicationContext
        val dlg = dialog(act).setTitle("Обновление ${r.name}").setView(box).setCancelable(false)
            .setPositiveButton("В фоне") { _, _ ->
                bg = true; bgText = r.name; bgPct = -1
                UpdateHold.start(app)
                Toast.makeText(app, "Обновление скачивается в фоне — предложу установить, когда будет готово", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Отмена") { _, _ -> cancelled = true }.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
        Thread {
            val res = runCatching {
                fetchApk(app, r, { cancelled }) { got, total ->
                    val pct = if (total > 0) (got * 100 / total).toInt() else -1
                    main.post {
                        if (bg) { bgPct = pct; bgText = r.name + if (pct >= 0) " · $pct%" else ""; UpdateHold.update() }
                        bar.isIndeterminate = pct < 0; if (pct >= 0) bar.progress = pct
                        txt.text = "%.1f МБ".format(got / 1048576.0) + if (total > 0) " из %.1f МБ".format(total / 1048576.0) else ""
                    }
                }.also { publish(app, it) }
            }
            main.post {
                runCatching { dlg.dismiss() }
                val hidden = bg
                bg = false; UpdateHold.stop()
                res.onFailure { if (!cancelled) Toast.makeText(app, "Не удалось скачать: ${it.message}", Toast.LENGTH_LONG).show() }
                val f = res.getOrNull() ?: return@post
                if (!hidden) { install(act, f); return@post }
                ready = r to f
                val top = AutoUpdate.current
                if (top != null && home(top)) prompt(top)
                else { UpdateHold.done(app); if (top != null) Toast.makeText(app, "Kino ${r.name} скачан — предложу установить на главном экране", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    // ---------- загрузка в фоне ----------

    @Volatile var bg = false; private set
    @Volatile var bgText = ""; private set
    @Volatile var bgPct = -1; private set
    @Volatile private var busy = false
    private var ready: Pair<Release, File>? = null

    /** Проверенный APK: уже скачан раньше — берём его. Качаем в .part, чтобы оборванная загрузка не сошла за готовую. */
    @Synchronized
    fun fetchApk(c: Context, r: Release, cancelled: () -> Boolean = { false }, progress: (Long, Long) -> Unit = { _, _ -> }): File {
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        val f = File(dir, "Kino-${r.name}.apk"); val want = r.sha256.trim()
        if (want.isNotEmpty() && f.exists() && sha256(f).equals(want, true)) return f
        if (cancelled()) error("отменено")
        busy = true
        try {
            dir.listFiles()?.forEach { it.delete() }
            val part = File(dir, "Kino-${r.name}.part")
            // несколько соединений сразу — GitHub отдаёт одному соединению медленно
            FastDownload.run(r.apk, part, "Kino-Updater", cancelled, progress)
            if (want.isNotEmpty() && !sha256(part).equals(want, true)) { part.delete(); error("файл повреждён или подменён (контрольная сумма не совпала)") }
            if (!part.renameTo(f)) error("не удалось сохранить файл")
            return f
        } finally { busy = false }
    }

    /** Главный экран Kino — только там предлагаем установку, а не поверх видео. */
    private fun home(a: Activity) = a is com.kino.app.ui.MainActivity || a is com.kino.app.ui.tv.TvMainActivity

    /** Открыли экран: обновление скачано — предложить установить. */
    fun onScreen(a: Activity) {
        if (ready != null && home(a)) main.postDelayed({ if (AutoUpdate.current === a) prompt(a) }, 800)
    }

    private fun prompt(a: Activity) {
        val (r, f) = ready ?: return
        if (a.isFinishing) return
        ready = null
        UpdateHold.clear(a)
        if (!f.exists()) return
        val d = dialog(a).setTitle("Kino ${r.name} скачан").setMessage("Установить сейчас?")
            .setPositiveButton("Установить") { _, _ -> install(a, f) }
            .setNegativeButton("Позже", null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun connect(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(7) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "Kino-Updater")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); error("HTTP $code") }
            return c
        }
        error("слишком много перенаправлений")
    }

    /** Последнее скачанное обновление (в Kino). */
    fun lastApk(c: Context): File? = File(c.cacheDir, "updates").listFiles()?.filter { it.name.endsWith(".apk") }?.maxByOrNull { it.lastModified() }

    /**
     * Убрать копии обновлений Kino из «Загрузки/Kino» (резервные копии там же не трогаем).
     * [keepNewer] — оставить файлы версий новее установленной (ещё не поставленное обновление).
     */
    fun cleanupDownloads(c: Context, keepNewer: Boolean = false) = runCatching {
        val cur = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty()
        fun stale(name: String): Boolean {
            if (!name.startsWith("Kino-", true) || !name.endsWith(".apk", true)) return false
            if (!keepNewer) return true
            val v = name.removePrefix("Kino-").removeSuffix(".apk")
            return compareVersions(v, cur) <= 0
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val cr = c.contentResolver
            val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            cr.query(coll, arrayOf(android.provider.MediaStore.MediaColumns._ID, android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
                android.provider.MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf(android.os.Environment.DIRECTORY_DOWNLOADS + "/Kino%"), null)?.use { q ->
                while (q.moveToNext()) if (stale(q.getString(1).orEmpty()))
                    runCatching { cr.delete(android.content.ContentUris.withAppendedId(coll, q.getLong(0)), null, null) }
            }
        } else File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Kino")
            .listFiles()?.filter { stale(it.name) }?.forEach { it.delete() }
        // и скачанное внутри Kino, если оно уже поставлено (только при запуске: при скачивании тут лежит новое — его не трогать)
        if (keepNewer) File(c.cacheDir, "updates").listFiles()?.filter { stale(it.name) }?.forEach { it.delete() }
    }

    /** -1, 0, 1 — сравнение «4.43» и «4.44». */
    private fun compareVersions(a: String, b: String): Int {
        val x = Regex("\\d+").findAll(a).map { it.value.toInt() }.toList(); val y = Regex("\\d+").findAll(b).map { it.value.toInt() }.toList()
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d }
        return 0
    }

    /** Копия обновления в «Загрузки/Kino» — чтобы найти и поставить вручную из любого файлового менеджера. Только одна, последняя. */
    private fun publish(c: Context, f: File) = runCatching {
        cleanupDownloads(c)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val cr = c.contentResolver
            val cv = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/Kino")
            }
            cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)?.let { u ->
                cr.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } }
            }
        } else {
            val d = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Kino").apply { mkdirs() }
            f.copyTo(File(d, f.name), overwrite = true)
        }
    }

    /** «Папка с обновлением»: поставить скачанный файл вручную или открыть папку «Загрузки/Kino». */
    fun folderDialog(act: Activity) {
        val f = lastApk(act)
        val b = dialog(act).setTitle("Папка с обновлением")
            .setMessage((if (f != null) "Скачано: ${f.name} (%.1f МБ).\n\n".format(f.length() / 1048576.0) else "Обновление ещё не скачивалось.\n\n") +
                "Копия лежит в «Загрузки → Kino». Если установка не началась сама — нажмите «Установить» или откройте папку и выберите файл.")
            .setNegativeButton("Закрыть", null)
            .setNeutralButton("Открыть папку") { _, _ -> openFolder(act) }
        if (f != null) b.setPositiveButton("Установить") { _, _ -> install(act, f) }
        b.show()
    }

    private fun openFolder(act: Activity) {
        val doc = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/Kino")
        val tries = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(doc, android.provider.DocumentsContract.Document.MIME_TYPE_DIR),
            Intent(Intent.ACTION_VIEW).setDataAndType(doc, "resource/folder"),
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
        for (i in tries) if (runCatching { act.startActivity(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.isSuccess) return
        Toast.makeText(act, "Нет приложения «Файлы» — нажмите «Установить»", Toast.LENGTH_LONG).show()
    }

    private fun install(act: Activity, f: File) {
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.files", f)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { act.startActivity(i) }
            .onFailure { Toast.makeText(act, "Не удалось открыть установщик: ${it.message}", Toast.LENGTH_LONG).show() }
    }
}
