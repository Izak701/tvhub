package com.kino.app.data

import android.app.Activity
import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.player.Downloads
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Скачанное — на диск домашнего сервера. Передаёт «Домашнее облако»: мы отдаём ему открытый файл и контрольную сумму. */
object CloudStore {
    private const val PKG = "com.homecloud.app"
    /** Куда: папка на диске и оставить ли файл на этом устройстве. */
    class To(val dir: String, val keep: Boolean)
    class Fail(m: String, val later: Boolean = false) : Exception(m)

    fun installed(c: Context) = runCatching { c.packageManager.getPackageInfo(PKG, 0) }.isSuccess
    /** Принимать файлы облако умеет с версии 3.1 (код 7). */
    private const val OLD = "на этом устройстве старое «Домашнее облако», нужна версия 3.1. Откройте его → Ещё → Обновления → «Обновить всё»"
    private fun old(c: Context) = runCatching { @Suppress("DEPRECATION") c.packageManager.getPackageInfo(PKG, 0).versionCode < 7 }.getOrDefault(false)
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun dirNow(c: Context) = prefs(c).getString("cloud_dir", "")!!
    fun title(dir: String) = if (dir == HIDDEN) "Скрытая папка" else dir.substringAfterLast('/').ifEmpty { "Мой диск" }
    /** Скрытая папка облака: положить в неё можно без пароля, открыть — только в самом облаке с паролем. Облако умеет её с версии 4.0 (код 8). */
    const val HIDDEN = ".hchidden"
    private fun noHidden(c: Context) = runCatching { @Suppress("DEPRECATION") c.packageManager.getPackageInfo(PKG, 0).versionCode < 8 }.getOrDefault(true)
    private fun hidden(a: Activity, go: () -> Unit) {
        if (!noHidden(a)) return go()
        MaterialAlertDialogBuilder(a).setTitle("Обновите «Домашнее облако»").setMessage("Скрытая папка появилась в версии 4.0: она нужна и на этом устройстве, и на сервере.\n\nВ облаке: Ещё → Обновления → «Обновить всё».")
            .setPositiveButton("Открыть облако") { _, _ -> runCatching { a.startActivity(a.packageManager.getLaunchIntentForPackage(PKG)!!) } }.setNegativeButton("Закрыть", null).show()
    }
    /** 0 — спрашивать, 1 — на устройство, 2 — на сервер и здесь удалить, 3 — на сервер и здесь оставить. */
    fun mode(c: Context) = if (installed(c)) prefs(c).getInt("cloud_mode", 0) else 1

    private fun client(c: Context) = c.applicationContext.contentResolver.acquireUnstableContentProviderClient(Uri.parse("content://com.homecloud.app.link"))
        ?: throw Fail("«Домашнее облако» не открывается")
    private fun close(k: ContentProviderClient) { runCatching { if (Build.VERSION.SDK_INT >= 24) k.close() else @Suppress("DEPRECATION") k.release() } }

    private fun ContentProviderClient.ask(method: String, arg: String = "", x: Bundle? = null): Bundle {
        val b = call(method, arg, x) ?: Bundle()
        if (!b.containsKey("ok")) throw Fail(OLD, true)
        if (!b.getBoolean("ok")) throw Fail(b.getString("error") ?: "«Домашнее облако» не ответило")
        return b
    }

    // ---------------- передача (рабочий поток) ----------------

    fun sum(f: ParcelFileDescriptor, size: Long, tell: (Int) -> Unit): String {
        val d = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 20); var all = 0L
        ParcelFileDescriptor.AutoCloseInputStream(f).use { i -> while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n); all += n; tell((all * 100 / maxOf(size, 1)).toInt()) } }
        if (all != size) throw Fail("файл на устройстве прочитался не целиком")
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** Передать и дождаться сверки. Возвращает ссылку на файл в облаке. [go] — продолжать ли. */
    fun send(c: Context, i: Downloads.Item, open: () -> ParcelFileDescriptor, go: () -> Boolean, tell: (String, Int) -> Unit): String {
        if (i.cloudDir == HIDDEN && noHidden(c)) throw Fail("для скрытой папки нужно «Домашнее облако» 4.0. Откройте его → Ещё → Обновления → «Обновить всё»", true)
        val size = open().use { it.statSize }
        if (size <= 0) throw Fail("файла больше нет на устройстве")
        // файл, который скачался, и файл, который лежит сейчас, — одного размера?
        if (i.total > 0 && size != i.total) throw Fail("файл на устройстве не такой, каким скачался: скачайте его ещё раз")
        val sha = sum(open(), size) { if (!go()) throw Fail("остановлено"); tell("Проверяю файл", it) }
        var k = client(c)
        try {
            fun start() = open().use { fd -> k.ask("send", i.id, Bundle().apply { putParcelable("file", fd); putString("dir", i.cloudDir); putString("name", i.file); putLong("size", size); putString("sha", sha) }) }
            start()
            var lost = 0
            while (true) {
                Thread.sleep(700)
                if (!go()) { runCatching { k.ask("stop", i.id) }; throw Fail("остановлено") }
                // облако могло обновиться или закрыться: передача продолжится с того же места
                val s = try { k.ask("state", i.id).also { lost = 0 } } catch (e: Exception) {
                    if (e is Fail || ++lost > 20) throw e
                    Thread.sleep(3000); close(k); k = client(c); continue
                }
                when (s.getString("st")) {
                    "" -> start()
                    "send" -> tell(s.getString("note").orEmpty().ifEmpty { "На домашний сервер" + s.getLong("speed").let { if (it > 0) ", %.1f Мбит/с".format(it * 8 / 1e6) else "" } }, s.getInt("percent"))
                    "check" -> tell("Сервер сверяет файл", s.getInt("percent"))
                    "error" -> throw Fail(s.getString("why").orEmpty().ifEmpty { "не получилось" }, s.getBoolean("later"))
                    "done" -> {
                        // сумма, которую сервер насчитал по своему диску, должна совпасть с нашей
                        if (s.getString("sha") != sha) throw Fail("контрольная сумма на сервере не совпала")
                        runCatching { k.ask("stop", i.id) }
                        return s.getString("link").orEmpty()
                    }
                }
            }
        } finally { close(k) }
    }

    // ---------------- вопросы ----------------

    /** Куда скачать; [then] получает null, если на это устройство. Без облака не спрашиваем. */
    fun ask(c: Context, then: (To?) -> Unit) {
        when (mode(c)) {
            1 -> then(null)
            2 -> then(To(dirNow(c), false))
            3 -> then(To(dirNow(c), true))
            else -> if (c !is Activity) then(null) else choose(c, "Куда скачать?", true, then)
        }
    }

    /** Уже скачанное — на сервер. */
    fun move(a: Activity, what: String, then: (To) -> Unit) = choose(a, what, false) { it?.let(then) }

    private fun choose(a: Activity, title: String, here: Boolean, then: (To?) -> Unit) {
        if (old(a)) {   // не начинаем то, что заведомо не получится
            MaterialAlertDialogBuilder(a).setTitle("Обновите «Домашнее облако»").setMessage("Чтобы отправлять файлы на сервер, на этом устройстве нужна версия 3.1.\n\nВ облаке: Ещё → Обновления → «Обновить всё».")
                .setPositiveButton("Открыть облако") { _, _ -> runCatching { a.startActivity(a.packageManager.getLaunchIntentForPackage(PKG)!!) } }
                .setNegativeButton(if (here) "Скачать сюда" else "Закрыть") { _, _ -> if (here) then(null) }.show()
            return
        }
        val dir = dirNow(a); val n = title(dir)
        val o = ArrayList<Pair<String, () -> Unit>>()
        if (here) o += "На это устройство" to { then(null) }
        o += "На домашний сервер, «$n».\nЗдесь удалить после проверки" to { then(To(dir, false)) }
        o += "На домашний сервер, «$n».\nЗдесь тоже оставить" to { then(To(dir, true)) }
        if (dir != HIDDEN) o += "🔒 В скрытую папку на сервере.\nПароль не нужен" to { hidden(a) {
            MaterialAlertDialogBuilder(a).setTitle("🔒 В скрытую папку").setItems(arrayOf("Здесь удалить после проверки", "Здесь тоже оставить")) { _, w -> then(To(HIDDEN, w == 1)) }.show()
        } }
        o += "Другая папка на сервере…" to { pick(a, dir) { choose(a, title, here, then) } }
        MaterialAlertDialogBuilder(a).setTitle(title).setItems(o.map { it.first }.toTypedArray()) { _, w -> o[w].second() }.show()
    }

    /** Что делать с новыми загрузками, чтобы не спрашивать каждый раз. */
    fun settings(a: Activity, done: () -> Unit) {
        val n = title(dirNow(a))
        val l = arrayOf("Спрашивать каждый раз", "Всегда на это устройство", "Всегда на сервер, «$n», здесь удалять", "Всегда на сервер, «$n», здесь оставлять")
        MaterialAlertDialogBuilder(a).setTitle("Куда качать новое").setSingleChoiceItems(l, mode(a)) { d, w -> prefs(a).edit().putInt("cloud_mode", w).apply(); d.dismiss(); done() }
            .setNeutralButton("Папка на сервере") { _, _ -> pick(a, dirNow(a)) { settings(a, done) } }.setNegativeButton("Закрыть", null).show()
    }

    fun about(c: Context) = when (mode(c)) { 1 -> "Качать сюда"; 2, 3 -> "Качать на сервер"; else -> "Куда качать: спрашивать" }

    private fun <T> bg(a: Activity, work: (ContentProviderClient) -> T, ok: (T) -> Unit) {
        val wait = MaterialAlertDialogBuilder(a).setMessage("Спрашиваю сервер…").setNegativeButton("Отмена", null).show()
        Thread {
            val r = runCatching { client(a).let { k -> try { work(k) } finally { close(k) } } }
            a.runOnUiThread {
                if (a.isDestroyed || !wait.isShowing) return@runOnUiThread
                wait.dismiss()
                r.fold(ok) { Toast.makeText(a, (it as? Fail)?.message ?: "«Домашнее облако» не ответило", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun pick(a: Activity, from: String, done: () -> Unit) {
        val dir = if (from == HIDDEN) "" else from   // что внутри скрытой, без пароля не узнать
        bg(a, { k -> dir to try { k.ask("dirs", dir).getStringArrayList("dirs").orEmpty() } catch (e: Fail) { if (dir.isEmpty()) throw e; null } }) { (d, dirs) ->
            if (dirs == null) { pick(a, "", done); return@bg }   // выбранную раньше папку могли удалить
            val o = ArrayList<Pair<String, () -> Unit>>()
            o += "✓ Выбрать «${title(d)}»" to { prefs(a).edit().putString("cloud_dir", d).apply(); done() }
            if (d.isNotEmpty()) o += "↑ На уровень выше" to { pick(a, d.substringBeforeLast('/', ""), done) }
            if (d.isEmpty()) o += "🔒 Скрытая папка" to { hidden(a) { prefs(a).edit().putString("cloud_dir", HIDDEN).apply(); done() } }
            o += "+ Новая папка" to { create(a, d, done) }
            dirs.forEach { n -> o += "📁 $n" to { pick(a, if (d.isEmpty()) n else "$d/$n", done) } }
            MaterialAlertDialogBuilder(a).setTitle(if (d.isEmpty()) "Мой диск" else d).setItems(o.map { it.first }.toTypedArray()) { _, w -> o[w].second() }.show()
        }
    }

    private fun create(a: Activity, dir: String, done: () -> Unit) {
        val f = EditText(a).apply { hint = "Имя папки"; isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val box = android.widget.FrameLayout(a).apply { val p = (20 * resources.displayMetrics.density).toInt(); setPadding(p, p / 2, p, 0); addView(f) }
        MaterialAlertDialogBuilder(a).setTitle("Новая папка").setView(box).setNegativeButton("Отмена", null).setPositiveButton("Создать") { _, _ ->
            val p = f.text.toString().trim().let { if (dir.isEmpty()) it else "$dir/$it" }
            bg(a, { it.ask("mkdir", p) }) { pick(a, p, done) }
        }.show()
        f.requestFocus()
    }
}
