package com.example.tvlauncher

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Общий код семейства: common/Updater.kt.tpl → tools/sync-common.sh (не править копии в приложениях).
 *
 * Обновление по интернету. В updates.json лежит список приложений:
 * {"apps":[{"pkg":"com.example.pult","code":12,"name":"1.10","url":"https://.../Pult.apk","notes":"что нового"}]}
 * Файл и APK можно держать где угодно (GitHub Releases, свой сервер). Адрес файла задаётся в настройках.
 */
object Updater {
    const val DEFAULT_URL = "https://raw.githubusercontent.com/Izak701/tvhub/main/updates.json"
    private val ui = Handler(Looper.getMainLooper())

    class Upd(val pkg: String, val code: Long, val name: String, val url: String, val notes: String, val label: String, val have: String, val sha256: String = "")

    private fun prefs(c: Context) = c.getSharedPreferences("updater", Context.MODE_PRIVATE)
    fun url(c: Context): String = prefs(c).getString("url", "")!!.ifBlank { DEFAULT_URL }

    private val names = mapOf(
        "com.example.tvlauncher" to L.t("Лаунчер"),
        "com.example.pult" to L.t("Пульт"),
        "com.example.peredacha" to L.t("Передача"),
        "com.kino.app" to "Kino",
        "com.example.spectrum" to L.t("Спектр")
    )

    private fun installed(c: Context, pkg: String): Pair<Long, String>? = try {
        val i = c.packageManager.getPackageInfo(pkg, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else @Suppress("DEPRECATION") i.versionCode.toLong()
        code to (i.versionName ?: "")
    } catch (e: Throwable) {
        null
    }

    private fun fetch(c: Context, only: String?): List<Upd> {
        // метка времени: иначе GitHub до 5 минут отдаёт старый updates.json из кэша
        val u0 = url(c)
        val fresh = u0 + (if ('?' in u0) "&" else "?") + "t=" + System.currentTimeMillis() / 1000
        val cn = (URL(fresh).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            useCaches = false
        }
        val txt = cn.inputStream.bufferedReader().readText()
        val arr = JSONObject(txt).getJSONArray("apps")
        val out = ArrayList<Upd>()
        for (k in 0 until arr.length()) {
            val o = arr.getJSONObject(k)
            val p = o.getString("pkg")
            if (only != null && p != only) continue
            val have = installed(c, p) ?: continue
            val code = o.getLong("code")
            if (code > have.first) { val (u, sha) = pick(o); out.add(Upd(p, code, o.optString("name"), u, o.optString("notes"), names[p] ?: p, have.second, sha)) }
        }
        return out
    }

    /** APK под процессор этого устройства (если в updates.json есть «abi»), иначе общий. */
    private fun pick(o: JSONObject): Pair<String, String> {
        val abi = o.optJSONObject("abi")
        if (abi != null) for (a in Build.SUPPORTED_ABIS) abi.optJSONObject(a)?.let { return it.getString("url") to it.optString("sha256") }
        return o.getString("url") to o.optString("sha256")
    }

    // ---------- приложения семейства: установить недостающие ----------

    /** Окно «Приложения автора»: что установлено, что нет, установка в одно касание. */
    fun family(a: Activity) {
        Toast.makeText(a, L.t("Загружаю список…"), Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching {
                val cn = (URL(url(a)).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000; useCaches = false }
                val arr = JSONObject(cn.inputStream.bufferedReader().readText()).getJSONArray("apps")
                (0 until arr.length()).map { k ->
                    val o = arr.getJSONObject(k); val p = o.getString("pkg"); val (u, sha) = pick(o)
                    Upd(p, o.getLong("code"), o.optString("name"), u, o.optString("notes"), names[p] ?: p,
                        installed(a, p)?.second ?: "", sha)
                }
            }
            ui.post {
                if (a.isFinishing) return@post
                val list = r.getOrNull()
                if (list == null) { Toast.makeText(a, L.t("Нет связи с GitHub"), Toast.LENGTH_LONG).show(); return@post }
                val labels = list.map { u ->
                    val have = installed(a, u.pkg)
                    u.label + "  —  " + when {
                        have == null -> L.t("не установлено") + " · " + u.name
                        have.first < u.code -> L.f("есть обновление {} → {}", have.second, u.name)
                        else -> L.t("установлено ✓")
                    }
                }
                val need = list.filter { (installed(a, it.pkg)?.first ?: -1) < it.code }
                val checked = BooleanArray(list.size) { list[it] in need && installed(a, list[it].pkg) == null }
                val b = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle(L.t("Приложения автора"))
                    .setMultiChoiceItems(labels.toTypedArray(), checked) { _, w, on -> checked[w] = on }
                    .setNegativeButton(L.t("Закрыть"), null)
                if (need.isNotEmpty()) b.setPositiveButton(L.t("Установить выбранные")) { _, _ ->
                    val sel = list.filterIndexed { k, u -> checked[k] && u in need }
                    if (sel.isNotEmpty()) installAll(a, sel)
                }
                b.show()
            }
        }.start()
    }

    private var familyShown = false

    /** Первый запуск: один раз предложить остальные приложения семейства. */
    fun familyOnce(a: Activity) {
        if (familyShown || prefs(a).getBoolean("family_shown", false)) return
        familyShown = true
        prefs(a).edit().putBoolean("family_shown", true).apply()
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle(L.t("Другие приложения автора"))
            .setMessage(L.t("Лаунчер, Kino, Пульт, Передача и Спектр работают вместе. Показать, каких не хватает?"))
            .setPositiveButton(L.t("Показать")) { _, _ -> family(a) }
            .setNegativeButton(L.t("Не сейчас"), null).show()
    }

    /** Проверка. only = пакет только этого приложения, null = все наши. */
    fun check(c: Context, only: String?, cb: (List<Upd>?, String) -> Unit) {
        Thread {
            var res: List<Upd>? = null
            var err = ""
            try {
                res = fetch(c, only)
            } catch (e: Throwable) {
                err = e.toString()
            }
            ui.post { cb(res, err) }
        }.start()
    }

    /** Ручная проверка с окнами. */
    fun run(a: Activity, all: Boolean) {
        Toast.makeText(a, L.t("Проверяю обновления…"), Toast.LENGTH_SHORT).show()
        check(a, if (all) null else a.packageName) { list, err ->
            if (a.isFinishing) return@check
            when {
                list == null -> AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(L.t("Не удалось проверить"))
                    .setMessage(L.f("Адрес: {}\n\n{}\n\nПроверьте интернет и адрес файла обновлений.", url(a), err))
                    .setPositiveButton(L.t("Адрес…")) { _, _ -> setUrl(a) { run(a, all) } }
                    .setNegativeButton(L.t("Закрыть"), null).show()
                list.isEmpty() -> Toast.makeText(a, L.t("Всё свежее, обновлений нет"), Toast.LENGTH_LONG).show()
                else -> offer(a, list)
            }
        }
    }

    private var asked = false

    /** При каждом запуске приложения: если есть обновление, спрашиваем «Обновить / Позже». */
    // ---------- автообновление (без вопросов) ----------

    /** Включено в настройках: вышел релиз — скачать и поставить самому, без окна «Доступны обновления». */
    fun silentOn(c: Context) = prefs(c).getBoolean("auto_silent", false)
    fun setSilent(c: Context, on: Boolean) { prefs(c).edit().putBoolean("auto_silent", on).remove("silent_at").apply() }
    /** зовётся перед установкой — приложение может подготовиться (Лаунчер: нажать «Установить» за пользователя) */
    var beforeInstall: (() -> Unit)? = null
    @Volatile private var silentBusy = false

    /** Проверка не чаще раза в 3 часа; есть новое — ставим все приложения семейства, своё — последним. */
    fun silent(a: Activity, all: Boolean) {
        if (!silentOn(a) || silentBusy) return
        if (System.currentTimeMillis() - prefs(a).getLong("silent_at", 0) < 3 * 3600_000L) return
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) return
        silentBusy = true
        prefs(a).edit().putLong("silent_at", System.currentTimeMillis()).apply()
        cleanup(a)
        check(a, if (all) null else a.packageName) { list, _ ->
            silentBusy = false
            if (a.isFinishing || list.isNullOrEmpty()) return@check
            installAll(a, list)
        }
    }

    fun auto(a: Activity, all: Boolean, dialog: Boolean) {
        if (silentOn(a)) { silent(a, all); return }
        if (asked) return
        asked = true
        cleanup(a)
        check(a, if (all) null else a.packageName) { list, _ ->
            if (a.isFinishing || list.isNullOrEmpty()) return@check
            offer(a, list)
        }
    }

    private fun offer(a: Activity, list: List<Upd>) {
        val msg = list.joinToString("\n\n") { "${it.label}: ${it.have} → ${it.name}" + (if (it.notes.isNotBlank()) "\n${it.notes}" else "") }
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Доступны обновления"))
            .setMessage(msg)
            .setPositiveButton(L.t("Обновить")) { _, _ -> installAll(a, list) }
            .setNeutralButton(L.t("Вручную")) { _, _ -> manual(a, list) }
            .setNegativeButton(L.t("Позже"), null).show()
    }

    private fun installAll(a: Activity, list: List<Upd>) {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, L.t("Разрешите этому приложению устанавливать обновления и вернитесь"), Toast.LENGTH_LONG).show()
            try {
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            } catch (e: Throwable) {
                manual(a, list)
            }
            return
        }
        // сначала остальные, а само приложение последним: после его замены процесс перезапустится
        val sorted = list.sortedBy { if (it.pkg == a.packageName) 1 else 0 }
        step(a, sorted, 0)
    }

    /** Скачивание с ручной обработкой переадресаций (GitHub отдаёт файл с другого адреса) и понятными ошибками. */
    private fun download(a: Context, url0: String, f: File, progress: ((Long, Long) -> Unit)? = null) {
        var url = url0
        var hops = 0
        while (true) {
            val cn = URL(url).openConnection() as HttpURLConnection
            cn.instanceFollowRedirects = false
            cn.connectTimeout = 15000
            cn.readTimeout = 60000
            cn.setRequestProperty("User-Agent", "TvHub-Updater")
            cn.setRequestProperty("Accept-Encoding", "identity")
            val code = cn.responseCode
            if (code in 300..399) {
                val loc = cn.getHeaderField("Location") ?: throw java.io.IOException("HTTP $code без адреса")
                url = URL(URL(url), loc).toString()
                cn.disconnect()
                if (++hops > 6) throw java.io.IOException("слишком много переадресаций")
                continue
            }
            if (code != 200) {
                cn.disconnect()
                throw java.io.IOException(if (code == 404) "файл не найден (HTTP 404): $url0 — проверьте, что APK приложен к последнему релизу" else "HTTP $code")
            }
            val need = if (Build.VERSION.SDK_INT >= 24) cn.contentLengthLong else cn.contentLength.toLong()
            val free = f.parentFile?.usableSpace ?: Long.MAX_VALUE
            if (need > 0 && free < need + 8_000_000) throw java.io.IOException("мало места на устройстве: свободно ${free / 1048576} МБ, нужно ${need / 1048576 + 8} МБ")
            cn.inputStream.use { inp -> f.outputStream().use { o ->
                val b = ByteArray(65536); var got = 0L; var last = 0L
                while (true) {
                    val n = inp.read(b); if (n < 0) break
                    o.write(b, 0, n); got += n
                    val now = System.currentTimeMillis()
                    if (now - last > 200) { last = now; progress?.invoke(got, need) }
                }
                progress?.invoke(got, need)
            } }
            if (need > 0 && f.length() != need) throw java.io.IOException("файл скачался не полностью (${f.length()} из $need байт)")
            return
        }
    }

    private fun step(a: Activity, l: List<Upd>, i: Int) {
        if (i >= l.size) return
        val u = l[i]
        val pr = Prog.show(a, if (l.size > 1) "${u.label} ${u.name} · ${i + 1} / ${l.size}" else "${u.label} ${u.name}")
        Thread {
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs() }
                val f = File(dir, u.pkg + ".apk")
                val t0 = System.currentTimeMillis()
                download(a, u.url, f) { got, total -> ui.post { pr.set(got, total, t0) } }
                ui.post { pr.text(L.t("Проверяю и устанавливаю…")) }
                if (u.sha256.isNotBlank()) {
                    val got = java.security.MessageDigest.getInstance("SHA-256").let { md ->
                        f.inputStream().use { inp -> val b = ByteArray(65536); while (true) { val n = inp.read(b); if (n < 0) break; md.update(b, 0, n) } }
                        md.digest().joinToString("") { "%02x".format(it) }
                    }
                    if (!got.equals(u.sha256.trim(), true)) { f.delete(); throw java.io.IOException(L.t("файл повреждён или подменён (контрольная сумма не совпала)")) }
                }
                ui.post { install(a, u, f) { pr.close(); f.delete(); step(a, l, i + 1) } }
            } catch (e: Throwable) {
                ui.post { pr.close(); downloadFailed(a, u, l, i, e) }
            }
        }.start()
    }

    private fun downloadFailed(a: Activity, u: Upd?, l: List<Upd>, i: Int, e: Throwable) {
        if (a.isFinishing) return
        val why = (e.message ?: "").ifBlank { e.javaClass.simpleName }
        val msg = L.f("Не скачалось {}", u?.label ?: "") + "\n\n" + e.javaClass.simpleName + ": " + why +
            "\n\n" + L.f("Адрес: {}", u?.url ?: "") +
            "\n\n" + L.t("Проверьте: интернет на устройстве, дату и время (если они сбиты, защищённые сайты не открываются), свободное место и что файл приложен к последнему релизу на GitHub.")
        val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Не скачалось"))
            .setMessage(msg)
            .setPositiveButton(L.t("Повторить")) { _, _ -> if (u != null) step(a, l, i) else manual(a, l) }
            .setNegativeButton(L.t("Закрыть"), null)
        d.show()
    }

    private fun install(a: Activity, u: Upd, f: File, done: () -> Unit) {
        try {
            val pi = a.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(u.pkg)
            // Android 12+: обновление без окна «Установить?», если ставили мы сами (или это мы)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                f.inputStream().use { inp -> s.openWrite("app.apk", 0, f.length()).use { o -> inp.copyTo(o); s.fsync(o) } }
                val action = "${a.packageName}.UPDATE_${id}"
                val fin = booleanArrayOf(false)
                val rcv = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                            @Suppress("DEPRECATION")
                            val it = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                            try {
                                if (it != null) c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (e: Throwable) {
                                try { c.unregisterReceiver(this) } catch (e2: Throwable) {}
                                ui.post { fallback(a, u, f) }
                            }
                        } else {
                            fin[0] = true
                            try { c.unregisterReceiver(this) } catch (e: Throwable) {}
                            if (st == PackageInstaller.STATUS_SUCCESS) done()
                            else {
                                Toast.makeText(c, L.f("Установка {}: ", u.label) + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: st), Toast.LENGTH_LONG).show()
                                ui.post { fallback(a, u, f) }
                            }
                        }
                    }
                }
                a.applicationContext.registerReceiver(rcv, IntentFilter(action))
                // на некоторых ТВ (Xiaomi) системного окна установки нет, и ответа не приходит: через минуту предлагаем ручную установку
                ui.postDelayed({
                    if (!fin[0]) {
                        fin[0] = true
                        try { a.applicationContext.unregisterReceiver(rcv) } catch (e: Throwable) {}
                        fallback(a, u, f)
                    }
                }, 60000)
                val pend = PendingIntent.getBroadcast(
                    a, id, Intent(action).setPackage(a.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                )
                runCatching { beforeInstall?.invoke() }
                s.commit(pend.intentSender)
            }
        } catch (e: Throwable) {
            Toast.makeText(a, L.f("Установка {}: {}", u.label, e), Toast.LENGTH_LONG).show()
            fallback(a, u, f)
        }
    }

    /** Убираем скачанные установщики: после установки они не нужны и только занимают память. */
    fun cleanup(c: Context) {
        Thread {
            val old = System.currentTimeMillis() - 30 * 60_000L
            runCatching { File(c.cacheDir, "updates").listFiles()?.forEach { it.delete() } }  // при запуске ничего не качается
            runCatching { File(c.getExternalFilesDir(null), "updates").listFiles()?.forEach { if (it.lastModified() < old) it.delete() } }
            if (Build.VERSION.SDK_INT >= 29) runCatching {
                // свои копии в «Загрузки/TvHub» (чужие файлы система удалить не даст)
                val res = c.contentResolver
                val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                res.delete(coll, android.provider.MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " +
                    android.provider.MediaStore.MediaColumns.DATE_MODIFIED + " < ?", arrayOf("Download/TvHub%", (old / 1000).toString()))
            }
        }.start()
    }

    /** Окно со шкалой: сколько скачано, скорость, сколько осталось. */
    class Prog private constructor(private val d: AlertDialog, private val bar: android.widget.ProgressBar, private val info: android.widget.TextView) {
        fun set(got: Long, total: Long, t0: Long) {
            val mb = { v: Long -> String.format(java.util.Locale.US, "%.1f", v / 1048576.0).replace('.', ',') }
            val sec = ((System.currentTimeMillis() - t0) / 1000.0).coerceAtLeast(0.3)
            val speed = got / sec
            if (total > 0) {
                bar.isIndeterminate = false
                bar.progress = (got * 1000 / total).toInt()
                val left = ((total - got) / speed.coerceAtLeast(1.0)).toInt()
                info.text = "${got * 100 / total}%  ·  ${mb(got)} / ${mb(total)} " + L.t("МБ") + "  ·  ${mb(speed.toLong())} " + L.t("МБ/с") +
                    (if (left > 0) "  ·  " + L.f("ещё {} с", left) else "")
            } else info.text = "${mb(got)} " + L.t("МБ") + "  ·  ${mb(speed.toLong())} " + L.t("МБ/с")
        }
        fun text(t: String) { bar.isIndeterminate = true; info.text = t }
        fun close() { open.remove(this); runCatching { d.dismiss() } }

        companion object {
            private val open = ArrayList<Prog>()
            fun closeAll() { open.toList().forEach { it.close() } }
            fun show(a: Activity, title: String): Prog {
                val dn = a.resources.displayMetrics.density
                val box = android.widget.LinearLayout(a).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding((24 * dn).toInt(), (16 * dn).toInt(), (24 * dn).toInt(), (8 * dn).toInt())
                }
                val bar = android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; isIndeterminate = true }
                val info = android.widget.TextView(a).apply { text = L.t("Соединяюсь…"); textSize = 14f; setPadding(0, (8 * dn).toInt(), 0, 0) }
                box.addView(bar); box.addView(info)
                val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(L.t("Обновление: ") + title).setView(box).setCancelable(false).create()
                runCatching { if (!a.isFinishing) d.show() }
                return Prog(d, bar, info).also { open.add(it) }
            }
        }
    }

    // ---------- ручная установка: файлы лежат в «Загрузки/TvHub» ----------

    class Saved(val u: Upd, val uri: Uri?, val path: String)

    private fun fileName(pkg: String) = when (pkg) {
        "com.example.tvlauncher" -> "Launcher.apk"
        "com.example.pult" -> "Pult.apk"
        "com.kino.app" -> "Kino.apk"
        "com.example.spectrum" -> "Spectrum.apk"
        else -> "Peredacha.apk"
    }

    /** Копия APK в общую папку «Загрузки/TvHub», чтобы её видел файловый менеджер. */
    private fun publish(a: Activity, u: Upd, f: File): Saved {
        val fn = fileName(u.pkg)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val res = a.contentResolver
                val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
                try {
                    res.delete(coll, android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + android.provider.MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", arrayOf(fn, "Download/TvHub%"))
                } catch (e: Throwable) {
                }
                val cv = android.content.ContentValues()
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fn)
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/TvHub")
                val uri = res.insert(coll, cv)
                if (uri != null) {
                    res.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
                    return Saved(u, uri, "Download/TvHub/" + fn)
                }
            } else {
                val d = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "TvHub")
                d.mkdirs()
                val t = File(d, fn)
                f.copyTo(t, true)
                return Saved(u, Uri.fromFile(t), t.absolutePath)
            }
        } catch (e: Throwable) {
        }
        // запасной вариант: папка приложения на накопителе
        return try {
            val d = File(a.getExternalFilesDir(null), "updates")
            d.mkdirs()
            val t = File(d, fn)
            f.copyTo(t, true)
            Saved(u, if (Build.VERSION.SDK_INT >= 29) null else Uri.fromFile(t), t.absolutePath)
        } catch (e: Throwable) {
            Saved(u, null, f.absolutePath)
        }
    }

    private fun fallback(a: Activity, u: Upd, f: File) {
        Prog.closeAll()
        if (a.isFinishing) return
        Thread {
            val s = publish(a, u, f)
            ui.post { showManual(a, listOf(s), true) }
        }.start()
    }

    /** Скачать всё без установки и показать, где лежат файлы. */
    fun manual(a: Activity, list: List<Upd>) {
        Toast.makeText(a, L.t("Сохраняю файлы…"), Toast.LENGTH_SHORT).show()
        Thread {
            val out = ArrayList<Saved>()
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs() }
                for ((k, u) in list.withIndex()) {
                    val f = File(dir, u.pkg + ".apk")
                    val pr = java.util.concurrent.atomic.AtomicReference<Prog?>()
                    ui.post { pr.set(Prog.show(a, "${u.label} ${u.name} · ${k + 1} / ${list.size}")) }
                    val t0 = System.currentTimeMillis()
                    try { download(a, u.url, f) { got, total -> ui.post { pr.get()?.set(got, total, t0) } } }
                    finally { ui.post { pr.get()?.close() } }
                    val saved = publish(a, u, f)
                    out.add(saved)
                    // копия легла в «Загрузки» — временный файл не нужен; если копировать было некуда, он и есть единственный
                    if (saved.path != f.absolutePath) f.delete()
                }
            } catch (e: Throwable) {
                ui.post { downloadFailed(a, null, list, 0, e) }
            }
            ui.post { if (out.isNotEmpty()) showManual(a, out, false) }
        }.start()
    }

    private fun installFile(a: Activity, s: Saved) {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                try {
                    android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder().build())
                } catch (e: Throwable) {
                }
            }
            val i = Intent(Intent.ACTION_VIEW)
                .setDataAndType(s.uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            a.startActivity(i)
        } catch (e: Throwable) {
            Toast.makeText(a, L.t("Откройте папку и запустите файл вручную"), Toast.LENGTH_LONG).show()
            openFolder(a)
        }
    }

    private fun openFolder(a: Activity) {
        val tries = listOf(
            Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS),
            Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        )
        for (t in tries) {
            try {
                a.startActivity(t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Throwable) {
            }
        }
        Toast.makeText(a, L.t("Откройте любой файловый менеджер: Загрузки → TvHub"), Toast.LENGTH_LONG).show()
    }

    private fun showManual(a: Activity, items: List<Saved>, failed: Boolean) {
        if (a.isFinishing) return
        val head = if (failed) L.t("Не удалось установить автоматически") + "\n\n" else ""
        val msg = head + L.f("Файл сохранён:\n{}\n\nОткройте папку «Загрузки/TvHub» в файловом менеджере и запустите файл.\n\nЧерез ADB: adb install -r /sdcard/Download/TvHub/{}", items.joinToString("\n") { it.path }, fileName(items.first().u.pkg))
        val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Обновление вручную"))
            .setMessage(msg)
            .setPositiveButton(L.t("Открыть папку")) { _, _ -> openFolder(a) }
            .setNegativeButton(L.t("Закрыть"), null)
        val first = items.firstOrNull { it.uri != null }
        if (first != null) d.setNeutralButton(L.f("Установить: {}", first.u.label)) { _, _ -> installFile(a, first) }
        d.show()
    }

    fun setUrl(a: Activity, after: () -> Unit = {}) {
        val e = EditText(a)
        e.setText(url(a))
        e.setSingleLine()
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Адрес файла обновлений"))
            .setView(e)
            .setPositiveButton(L.t("Сохранить")) { _, _ ->
                prefs(a).edit().putString("url", e.text.toString().trim()).apply()
                after()
            }
            .setNegativeButton(L.t("Отмена"), null).show()
    }
}
