package com.kino.app.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Cloud
import com.kino.app.data.Devices
import com.kino.app.data.Sync
import com.kino.app.data.Vault

/** «Мои устройства», ожидание подтверждения на новом устройстве и запрос кода на главном. */
object DevicesUi {
    private val ui = Handler(Looper.getMainLooper())
    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    private fun roleName(r: String) = when (r) {
        "main" -> "главное"; "extra" -> "дополнительное"; "pending", "approving" -> "ждёт подтверждения"
        "removed" -> "отключается"; "rejected" -> "отклонено"; else -> r
    }

    /** Список устройств аккаунта + «Аккаунт». На главном — подтвердить / отключить. */
    fun show(a: Activity, onChanged: () -> Unit) {
        val wait = MaterialAlertDialogBuilder(a).setTitle("Мои устройства").setMessage("Загружаю…").show()
        Thread {
            val r = runCatching { if (Cloud.signedIn() && Vault.has(a)) Cloud.refreshDevices() else Devices.cached() }
            ui.post {
                wait.dismiss()
                if (a.isFinishing) return@post
                val list = r.getOrElse { Devices.cached() }
                val main = Sync.isMain() && Vault.has(a)
                val labels = ArrayList<String>()
                val acts = ArrayList<() -> Unit>()
                labels += if (Cloud.signedIn()) "👤  Аккаунт: ${Cloud.user().ifBlank { "GitHub" }}" else "👤  Аккаунт: войти"
                acts += { account(a, onChanged) }
                for (d in list.sortedByDescending { it.role == "main" }) {
                    val me = d.id == Sync.id
                    val seen = if (d.seen > 0) " · " + Ago.ru(d.seen) else ""
                    labels += (if (d.role == "main") "★  " else "📺  ") + d.name.ifBlank { d.model } + (if (me) " (это устройство)" else "") +
                        "\n      " + listOf(d.model, roleName(d.role)).filter { it.isNotBlank() }.joinToString(" · ") + seen
                    acts += {
                        if (main && !me) manage(a, d, onChanged)
                        else Toast.makeText(a, if (me) "Это устройство" else "Управлять устройствами можно на главном", Toast.LENGTH_SHORT).show()
                    }
                }
                if (list.isEmpty()) { labels += "Устройства появятся после синхронизации"; acts += {} }
                MaterialAlertDialogBuilder(a).setTitle("Мои устройства")
                    .setItems(labels.toTypedArray()) { _, w -> acts[w]() }
                    .setNegativeButton("Закрыть", null).show()
                if (r.isFailure && Cloud.signedIn()) Toast.makeText(a, "Нет связи — показан последний известный список", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun manage(a: Activity, d: Devices.Dev, onChanged: () -> Unit) {
        val name = d.name.ifBlank { d.model }
        if (d.role == "pending" || d.role == "approving") { askCode(a, d); return }
        MaterialAlertDialogBuilder(a).setTitle(name)
            .setMessage("${d.model}\nОтключить это устройство? Оно перестанет синхронизироваться и забудет вход; фильмы, история и настройки на нём останутся.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Отключить") { _, _ -> bg(a, "Устройство отключится при ближайшей синхронизации") { Cloud.setRole(d.id, "removed"); onChanged() } }
            .show()
    }

    private fun account(a: Activity, onChanged: () -> Unit) {
        if (!Cloud.signedIn()) { Toast.makeText(a, "Войдите через GitHub: «Сделать это устройство главным» или «Войти в аккаунт»", Toast.LENGTH_LONG).show(); return }
        MaterialAlertDialogBuilder(a).setTitle("Аккаунт синхронизации")
            .setMessage("GitHub: ${Cloud.user()}\nУстройство: ${Sync.name()} — ${if (Sync.isMain()) "главное" else "дополнительное"}")
            .setNegativeButton("Закрыть", null)
            .setPositiveButton("Выйти") { _, _ ->
                MaterialAlertDialogBuilder(a).setMessage("Выйти из аккаунта? Синхронизация через интернет остановится, данные останутся.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Выйти") { _, _ ->
                        Thread { if (Sync.isMain()) Cloud.leaveAsMain() else Sync.unpair(); ui.post { onChanged() } }.start()
                    }.show()
            }.show()
    }

    private fun bg(a: Activity, ok: String, f: () -> Unit) {
        Thread {
            val r = runCatching { f() }
            ui.post { Toast.makeText(a, r.fold({ ok }, { "Не получилось: ${it.message}" }), Toast.LENGTH_LONG).show() }
        }.start()
    }

    // ---------------- главное: новое устройство просит подключиться ----------------

    private val asked = HashSet<String>()

    /** Подписаться: главное устройство нашло ждущие — спросить код (один раз за запуск на устройство). */
    fun install() {
        Devices.onPending = { l ->
            ui.post {
                val a = Sync.topActivity() ?: return@post
                l.firstOrNull { it.id !in asked }?.let { asked += it.id; askCode(a, it) }
            }
        }
    }

    fun askCode(a: Activity, d: Devices.Dev) {
        val e = EditText(a).apply { hint = "Код с экрана устройства"; inputType = InputType.TYPE_CLASS_NUMBER; gravity = Gravity.CENTER; textSize = 22f }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(a, 22), dp(a, 4), dp(a, 22), 0); addView(e) }
        MaterialAlertDialogBuilder(a).setTitle("Новое устройство")
            .setMessage("«${d.name.ifBlank { d.model }}» (${d.model}) хочет подключиться к синхронизации. Введите код, который показан на его экране.")
            .setView(box)
            .setNeutralButton("Позже", null)
            .setNegativeButton("Отклонить") { _, _ -> bg(a, "Запрос отклонён") { Cloud.setRole(d.id, "rejected") } }
            .setPositiveButton("Подключить") { _, _ ->
                val code = e.text.toString().trim()
                if (code.length != 6) { Toast.makeText(a, "Код — 6 цифр", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                asked.remove(d.id)   // если код не подошёл, устройство снова попросит — спросим ещё раз
                bg(a, "Готово — «${d.name}» подключится через несколько секунд") { Cloud.approve(d.id, code) }
            }.show()
    }

    // ---------------- новое устройство: показываем код и ждём ----------------

    /** Главного нет: если задан пароль восстановления — вернуть всё по нему, иначе начать заново. */
    private fun lostMain(a: Activity, onDone: () -> Unit) {
        Thread {
            val has = Cloud.hasRecovery()
            ui.post { if (has) askRecovery(a, onDone) else takeOver(a, onDone) }
        }.start()
    }

    private fun askRecovery(a: Activity, onDone: () -> Unit) {
        val et = EditText(a).apply { hint = "Пароль восстановления"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setSingleLine() }
        val box = LinearLayout(a).apply { setPadding(dp(a, 22), dp(a, 8), dp(a, 22), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(a).setTitle("Восстановить через GitHub")
            .setMessage("Введите пароль восстановления, заданный на прежнем главном устройстве. Вернутся история, каталог и настройки, а это устройство станет главным.")
            .setView(box)
            .setNeutralButton("Забыл пароль") { _, _ -> takeOver(a, onDone) }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Восстановить") { _, _ ->
                val pass = et.text.toString()
                Toast.makeText(a, "Проверяю пароль…", Toast.LENGTH_SHORT).show()
                Thread {
                    val r = runCatching { Cloud.recover(pass) }
                    ui.post {
                        when {
                            r.isFailure -> Toast.makeText(a, "Не получилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                            r.getOrDefault(false) -> { Toast.makeText(a, "Данные восстановлены, это устройство — главное", Toast.LENGTH_LONG).show(); onDone() }
                            else -> { Toast.makeText(a, "Неверный пароль", Toast.LENGTH_LONG).show(); askRecovery(a, onDone) }
                        }
                    }
                }.start()
            }.show()
    }

    /** Старое главное сброшено или потеряно — сделать главным это устройство. */
    private fun takeOver(a: Activity, onDone: () -> Unit) {
        MaterialAlertDialogBuilder(a).setTitle("Сделать главным это устройство?")
            .setMessage("Если прежнее главное устройство сброшено или потеряно.\n\n" +
                "• Старая копия в GitHub зашифрована ключом, которого больше нет, — прочитать её нельзя. Она не удаляется, а откладывается в тот же Gist под именем «old-…».\n" +
                "• Это устройство получит новый ключ, и синхронизация начнётся заново с его данных.\n" +
                "• Другие подключённые устройства (ТВ, проектор) отключатся — подключите их заново: «Добавить устройство».")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сделать главным") { _, _ ->
                Thread {
                    val r = runCatching { Cloud.takeOverMain() }
                    ui.post {
                        Toast.makeText(a, if (r.isSuccess) "Это устройство теперь главное" else "Не получилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                        onDone()
                    }
                }.start()
            }.show()
    }

    fun showWaiting(a: Activity, onDone: () -> Unit) {
        val code = Devices.waitingCode() ?: return
        val tv = TextView(a).apply {
            text = code.chunked(3).joinToString(" "); textSize = 40f; gravity = Gravity.CENTER; letterSpacing = 0.1f
            setPadding(0, dp(a, 12), 0, dp(a, 12))
        }
        val st = TextView(a).apply { text = "Ждём подтверждения…"; gravity = Gravity.CENTER; textSize = 14f }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(a, 22), dp(a, 4), dp(a, 22), 0); addView(tv); addView(st) }
        var alive = true
        val d: AlertDialog = MaterialAlertDialogBuilder(a).setTitle("Подтвердите на главном устройстве")
            .setMessage("В этом аккаунте уже есть главное устройство. Откройте на нём Kino — появится запрос; введите там этот код.")
            .setView(box).setNegativeButton("Свернуть", null)
            .setNeutralButton("Главного больше нет") { _, _ -> lostMain(a, onDone) }.show()
        d.setOnDismissListener { alive = false }
        fun poll() {
            if (!alive) return
            Thread {
                val r = runCatching { Cloud.pendingCheck() }.getOrDefault("wait")
                ui.post {
                    if (!alive) return@post
                    when (r) {
                        "ok" -> { d.dismiss(); Toast.makeText(a, "Устройство подключено", Toast.LENGTH_LONG).show()
                            Thread { runCatching { Cloud.sync() } }.start(); onDone() }
                        "rejected" -> { d.dismiss(); Toast.makeText(a, "Запрос отклонён на главном устройстве", Toast.LENGTH_LONG).show(); onDone() }
                        "badcode" -> { st.text = "Код введён неверно — введите его на главном ещё раз"; ui.postDelayed({ poll() }, 4000) }
                        else -> ui.postDelayed({ poll() }, 4000)
                    }
                }
            }.start()
        }
        poll()
    }
}
