package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.kino.app.R
import com.kino.app.data.AdBlock
import com.kino.app.data.Catalogs
import com.kino.app.data.Formats
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Tmdb
import java.io.File

/**
 * Настройки. Обычный режим — только понятные пункты.
 * 10 нажатий на номер сборки внизу — режим разработчика с тонкими настройками.
 */
class MoreFragment : Fragment(R.layout.fragment_more), Refreshable {

    private var root: LinearLayout? = null
    private var showMore = false
    private var taps = 0
    private var lastTap = 0L
    private var toast: Toast? = null

    private val ctx get() = requireContext()
    private val prefs get() = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun dev() = prefs.getBoolean("dev_mode", false)

    // цвета иконок
    private val cRed = Color.parseColor("#FF1744")
    private val cOrange = Color.parseColor("#FF8A3D")
    private val cPurple = Color.parseColor("#8E7CFF")
    private val cBlue = Color.parseColor("#3DA5FF")
    private val cGreen = Color.parseColor("#43C065")
    private val cCyan = Color.parseColor("#26C6DA")
    private val cYellow = Color.parseColor("#FFB020")
    private val cGray = Color.parseColor("#6E6E78")
    private val cDev = Color.parseColor("#7C4DFF")

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        uri ?: return@registerForActivityResult
        Thread {
            val r = runCatching { val d = com.kino.app.data.Backup.build(); ctx.contentResolver.openOutputStream(uri)!!.use { it.write(d) } }
            activity?.runOnUiThread { if (r.isSuccess) say("Копия сохранена") else say("Ошибка: ${r.exceptionOrNull()?.message}") }
        }.start()
    }

    private val splashPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        Splash.set(requireActivity(), uri.toString(), "")
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        val text = runCatching { com.kino.app.data.Backup.text(ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }) }
            .getOrElse { say("Не удалось прочитать файл"); return@registerForActivityResult }
        restoreFrom(text)
    }

    private fun restoreFrom(text: String) {
        val B = com.kino.app.data.Backup
        if (B.isFull(text)) {
            // новый формат: вся история, прогресс, каталог, сайты, настройки — сливаются с текущими, ничего не удаляется
            MaterialAlertDialogBuilder(ctx).setTitle("Восстановить из копии?")
                .setMessage("История, прогресс, каталог, избранное, сайты и настройки добавятся к текущим. Входы в аккаунты в копии не хранятся.")
                .setNegativeButton("Отмена", null).setPositiveButton("Восстановить") { _, _ ->
                    Thread {
                        val r = runCatching { B.restoreFull(text) }
                        activity?.runOnUiThread { if (r.isSuccess) { say("Восстановлено"); if (isAdded) build() } else say("Неверный формат файла") }
                    }.start()
                }.show()
            return
        }
        MaterialAlertDialogBuilder(ctx).setTitle("Восстановить")
            .setItems(arrayOf("Добавить к текущему каталогу", "Заменить всё")) { _, w ->
                runCatching { Repo.importJson(text, merge = w == 0) }
                    .onSuccess { say("Восстановлено тайтлов: $it"); build() }
                    .onFailure { say("Неверный формат файла") }
            }.show()
    }

    /** «Синхронизировать сейчас» — окно со шкалой в процентах. */
    private fun syncWithProgress() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val bar = com.google.android.material.progressindicator.LinearProgressIndicator(ctx).apply { max = 100; isIndeterminate = false; trackCornerRadius = pad / 4 }
        val pct = android.widget.TextView(ctx).apply { textSize = 28f; text = "0%" }
        val what = android.widget.TextView(ctx).apply { textSize = 14f; text = "Подготовка…"; setPadding(0, pad / 3, 0, pad / 2) }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0); addView(pct); addView(what); addView(bar, LinearLayout.LayoutParams(-1, -2)) }
        val d = MaterialAlertDialogBuilder(ctx).setTitle("Синхронизация").setView(box).setNegativeButton("Скрыть", null).show()
        val okBtn = d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
        var shown = 0
        Thread {
            val (done, err) = com.kino.app.data.Sync.syncNow { p, t ->
                activity?.runOnUiThread {
                    val v = p.coerceIn(0, 100).coerceAtLeast(shown); shown = v   // шкала только вперёд
                    bar.setProgressCompat(v, true); pct.text = "$v%"; what.text = t
                }
            }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                bar.setProgressCompat(100, true); pct.text = "100%"
                what.text = buildString {
                    append(if (err == null) "Готово" else "Готово с ошибкой: $err")
                    if (done.isNotEmpty()) append("\nПо Wi‑Fi: " + done.distinct().joinToString(", "))
                }
                okBtn?.text = "Закрыть"
                build()
            }
        }.start()
    }

    /** Пароль восстановления: ключ шифрования ляжет в Gist под этим паролем. */
    private fun setRecoveryPass() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        fun field(h: String) = android.widget.EditText(ctx).apply { hint = h; setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val p1 = field("Пароль (не короче 8 символов)"); val p2 = field("Ещё раз")
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 3, pad, 0); addView(p1); addView(p2) }
        MaterialAlertDialogBuilder(ctx).setTitle("Пароль восстановления")
            .setMessage("Если это устройство сбросят или потеряют: на новом войдите в GitHub и введите этот пароль — вернутся история, каталог и настройки.\n\n" +
                "⚠️ Пароль нигде не хранится — забудете, восстановить не получится. Без пароля данные не прочитать даже с вашим токеном GitHub.")
            .setView(box).setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val a = p1.text.toString(); val b = p2.text.toString()
                when {
                    a.length < 8 -> say("Пароль слишком короткий — нужно не меньше 8 символов")
                    a != b -> say("Пароли не совпадают")
                    else -> Thread {
                        val r = runCatching { com.kino.app.data.Cloud.setRecovery(a) }
                        activity?.runOnUiThread { say(if (r.isSuccess) "Пароль восстановления сохранён" else "Ошибка: ${r.exceptionOrNull()?.message}"); if (isAdded) build() }
                    }.start()
                }
            }.show()
    }

    // ---------- резервная копия: на ТВ/проекторах часто нет окна выбора файла — тогда папка «Загрузки/Kino» ----------

    private fun exportBackup() {
        val name = com.kino.app.data.Backup.fileName()
        try { exportLauncher.launch(name) } catch (_: android.content.ActivityNotFoundException) { exportToDownloads(name) }
    }

    private fun importBackup() {
        try { importLauncher.launch(arrayOf("application/gzip", "application/x-gzip", "application/json", "text/plain", "application/octet-stream")) }
        catch (_: android.content.ActivityNotFoundException) { importFromDownloads() }
    }

    private fun exportToDownloads(name: String) {
        val B = com.kino.app.data.Backup
        Thread {
            val r = runCatching { val d = B.build(); B.saveToDownloads(ctx, d, name) to d }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                val (where, data) = r.getOrElse { say("Не удалось сохранить: ${it.message}"); return@runOnUiThread }
                // копия для «Отправить» (через «Передачу», Telegram и т. п.)
                val share = runCatching { File(ctx.cacheDir, "backup").apply { mkdirs(); listFiles()?.forEach { it.delete() } }.let { File(it, name).apply { writeBytes(data) } } }.getOrNull()
                val send = share?.let { f ->
                    Intent(Intent.ACTION_SEND).setType("application/gzip")
                        .putExtra(Intent.EXTRA_STREAM, androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }?.takeIf { it.resolveActivity(ctx.packageManager) != null }
                MaterialAlertDialogBuilder(ctx).setTitle("Копия сохранена").setMessage(where)
                    .setPositiveButton("ОК", null)
                    .apply { if (send != null) setNeutralButton("Отправить") { _, _ -> runCatching { startActivity(Intent.createChooser(send, "Отправить копию")) } } }
                    .show()
            }
        }.start()
    }

    private fun importFromDownloads() {
        val B = com.kino.app.data.Backup
        val found = B.list(ctx)
        if (found.isEmpty()) {
            MaterialAlertDialogBuilder(ctx).setTitle("Копий не найдено")
                .setMessage("Kino ищет копии «kino-…» в папке «Загрузки/Kino», сделанные на этом устройстве.")
                .setPositiveButton("ОК", null).show()
            return
        }
        MaterialAlertDialogBuilder(ctx).setTitle("Какую копию восстановить?")
            .setItems(found.map { it.name + "  ·  " + com.kino.app.ui.Ago.ru(it.at) }.toTypedArray()) { _, w ->
                runCatching { B.text(found[w].read()) }.onSuccess { restoreFrom(it) }.onFailure { say("Не удалось прочитать файл") }
            }.show()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        root = view.findViewById(R.id.root)
        build()
    }

    override fun refresh() { if (isAdded && root != null) build() }

    // =====================================================================
    //                              ЭКРАН
    // =====================================================================

    private fun build() {
        val r = root ?: return
        // после изменения настройки остаёмся на том же пункте (фокус и прокрутка не прыгают наверх)
        val scroll = view?.findViewById<android.widget.ScrollView>(R.id.scroll)
        val keepY = scroll?.scrollY ?: 0
        val focusables = ArrayList<View>().also { r.addFocusables(it, View.FOCUS_DOWN) }
        val keepFocus = focusables.indexOfFirst { it.isFocused || it.hasFocus() }
        r.post {
            scroll?.scrollTo(0, keepY)
            if (keepFocus >= 0) ArrayList<View>().also { r.addFocusables(it, View.FOCUS_DOWN) }.getOrNull(keepFocus)?.requestFocus()
        }
        r.removeAllViews()
        AdBlock.flushStats()

        r.addView(TextView(ctx).apply {
            text = "Настройки"; textSize = 28f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.text)); setPadding(dp(4), dp(8), 0, dp(12))
        })
        statsCard(r)

        // ---------- главная ----------
        section(r, "Главная")
        group(r).apply {
            val sel = com.kino.app.data.HomeRows.get(ctx)
            val names = com.kino.app.data.HomeRows.ALL.filter { it.first in sel }.joinToString(", ") { it.second.substringBefore(" (") }
            row(this, R.drawable.ic_home, cBlue, "Что показывать на главной", names.ifBlank { "Ничего" }).view.setOnClickListener {
                val all = com.kino.app.data.HomeRows.ALL
                val checked = all.map { it.first in com.kino.app.data.HomeRows.get(ctx) }.toBooleanArray()
                MaterialAlertDialogBuilder(ctx).setTitle("Главная")
                    .setMultiChoiceItems(all.map { it.second }.toTypedArray(), checked) { _, w, on -> checked[w] = on }
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Сохранить") { _, _ ->
                        com.kino.app.data.HomeRows.set(ctx, all.filterIndexed { i, _ -> checked[i] }.map { it.first }.toSet())
                        com.kino.app.data.News.load(ctx, force = true) {}
                        build()
                    }.show()
            }
            row(this, R.drawable.ic_home, cBlue, "Порядок рядов",
                "Зажмите любую карточку на главной → ▲▼ → ОК" + if (com.kino.app.data.HomeRows.order(ctx).isEmpty()) "" else " · нажмите, чтобы вернуть как было")
                .view.setOnClickListener {
                    if (com.kino.app.data.HomeRows.order(ctx).isEmpty()) return@setOnClickListener
                    MaterialAlertDialogBuilder(ctx).setTitle("Вернуть исходный порядок рядов?")
                        .setNegativeButton("Нет", null)
                        .setPositiveButton("Вернуть") { _, _ -> com.kino.app.data.HomeRows.setOrder(ctx, emptyList()); build() }.show()
                }
            row(this, R.drawable.ic_mic, cBlue, "Микрофон для голосового поиска", Voice.modeName(ctx)).view.setOnClickListener {
                Voice.chooseMic(requireActivity()) { if (isAdded) build() } }
            val modeNames = listOf("auto" to "Автоматически (${if (com.kino.app.ui.autoTv(ctx)) "телевизор" else "телефон"})",
                "tv" to "Телевизор / проектор", "phone" to "Телефон / планшет")
            val curMode = com.kino.app.ui.UiMode.get(ctx)
            row(this, R.drawable.ic_tv, cBlue, "Режим интерфейса", modeNames.first { it.first == curMode }.second).view.setOnClickListener {
                MaterialAlertDialogBuilder(ctx).setTitle("Режим интерфейса")
                    .setSingleChoiceItems(modeNames.map { it.second }.toTypedArray(), modeNames.indexOfFirst { it.first == curMode }) { d, w ->
                        d.dismiss()
                        com.kino.app.ui.UiMode.set(ctx, modeNames[w].first)
                        // перезапуск в выбранном виде
                        val tv = com.kino.app.ui.isTv(ctx)
                        startActivity(Intent(ctx, if (tv) com.kino.app.ui.tv.TvMainActivity::class.java else com.kino.app.ui.MainActivity::class.java)
                            .putExtra("tab", "main").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    }.show()
            }
        }

        // ---------- YouTube ----------
        section(r, "YouTube")
        group(r).apply {
            // всё про YouTube — в ⚙ Настройках самого YouTube-раздела
            row(this, R.drawable.ic_settings, cBlue, "Настройки YouTube", "Аккаунт, автовоспроизведение, качество, пропуск вставок, история").view.setOnClickListener {
                startActivity(android.content.Intent(ctx, YouTubeActivity::class.java).putExtra("settings", true))
            }
        }

        // ---------- плеер ----------
        section(r, "Плеер")
        group(r).apply {
            val qModes = listOf("best" to "Лучшее для экрана", "ask" to "Спрашивать", "remember" to "Как в прошлый раз", "data" to "Экономия трафика")
            fun qCur() = qModes.indexOfFirst { it.first == prefs.getString("quality_mode", "best") }.coerceAtLeast(0)
            val q = row(this, R.drawable.ic_layers, cYellow, "Качество видео", qModes[qCur()].second)
            q.view.setOnClickListener {
                MaterialAlertDialogBuilder(ctx).setTitle("Качество видео")
                    .setSingleChoiceItems(qModes.map { it.second }.toTypedArray(), qCur()) { d, w ->
                        prefs.edit().putString("quality_mode", qModes[w].first).apply(); q.sub.text = qModes[w].second; d.dismiss()
                    }.show()
            }
            switchRow(this, R.drawable.ic_history, cYellow, "Уведомлять о новых сериях",
                "Сериалы, которые вы смотрели, проверяются раз в 12 часов (${com.kino.app.data.NewEpisodes.followed(ctx).size})",
                prefs.getBoolean("ep_notify", true)) { prefs.edit().putBoolean("ep_notify", it).apply() }
            run {
                val modes = listOf(com.kino.app.player.Segments.ASK to "Спрашивать — кнопка «Пропустить»",
                    com.kino.app.player.Segments.AUTO to "Пропускать сразу", com.kino.app.player.Segments.OFF to "Выключено")
                val cur = com.kino.app.player.Segments.introMode(ctx)
                val rr = row(this, R.drawable.ic_speed, cYellow, "Заставки сериалов: " + (modes.firstOrNull { it.first == cur }?.second ?: ""),
                    "Кнопка «Пропустить» на заставке и титрах. «Пропускать сразу» — только когда Kino уверен")
                rr.view.setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx).setTitle("Заставки сериалов")
                        .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), modes.indexOfFirst { it.first == cur }) { d, w ->
                            prefs.edit().putString("intro_mode", modes[w].first).apply(); d.dismiss(); build()
                        }.show()
                }
            }
            run {
                val modes = listOf(com.kino.app.player.Segments.AUTO to "Пропускать сразу", com.kino.app.player.Segments.ASK to "Спрашивать — кнопка «Пропустить»",
                    com.kino.app.player.Segments.MARK to "Только отметка на шкале", com.kino.app.player.Segments.OFF to "Не искать")
                val cur = com.kino.app.player.Segments.adMode(ctx); val n = com.kino.app.player.Marks.all(ctx).size
                row(this, R.drawable.ic_speed, cYellow, "Реклама внутри видео: " + (modes.firstOrNull { it.first == cur }?.second ?: ""),
                    "Для сайтов и своих файлов. Узнаёт отмеченное вами по звуку, остальное ищет нейросеть — её догадки только предлагаются. Через Wi‑Fi слушает видео целиком" + if (n > 0) ". Отметок: $n" else "").view.setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx).setTitle("Реклама внутри видео")
                        .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), modes.indexOfFirst { it.first == cur }) { d, w ->
                            prefs.edit().putString("ad_mode", modes[w].first).apply(); d.dismiss(); build()
                        }.show()
                }
            }
            switchRow(this, R.drawable.ic_speed, cYellow, "Находить заставки самому (бета)",
                "Нейросеть на устройстве слушает начало и конец серии и сравнивает серии между собой. Звук никуда не отправляется",
                prefs.getBoolean("ai_intro", true)) { prefs.edit().putBoolean("ai_intro", it).apply() }
            switchRow(this, R.drawable.ic_speed, cYellow, "…без ограничений через мобильный интернет",
                "Для видео одним файлом: слушать начало и конец полностью, это до 100–200 МБ на серию. Выключено — только начало, до 30 МБ. Потоки (HLS) слушаются всегда в самом лёгком качестве",
                prefs.getBoolean("ai_mobile", false)) { prefs.edit().putBoolean("ai_mobile", it).apply() }
            if (!isTv(ctx)) switchRow(this, R.drawable.ic_tv, cYellow, "Картинка в картинке",
                "Вышли на главный экран во время просмотра — видео в маленьком окне", prefs.getBoolean("pip", true)) { prefs.edit().putBoolean("pip", it).apply() }
            if (!isTv(ctx)) switchRow(this, R.drawable.ic_layers, cYellow, "Мини-плеер",
                "«Назад» или смахнуть вниз в плеере — видео дальше играет в уголке Kino", prefs.getBoolean("mini", true)) { prefs.edit().putBoolean("mini", it).apply() }
            row(this, R.drawable.ic_edit, cYellow, "Субтитры: размер, цвет, фон", "Применится при следующем запуске видео").view.setOnClickListener { subtitleDialog() }
            row(this, R.drawable.ic_speed, cYellow, "Регуляторы яркости и звука",
                if (GestureCfg.on(ctx)) "Свайп у края экрана · толщина, размер и положение" else "Выключены")
                .view.setOnClickListener { gestureDialog() }
        }

        // ---------- реклама ----------
        section(r, "Сайты и реклама")
        group(r).apply {
            switchRow(this, R.drawable.ic_shield, cRed, "Блокировать рекламу",
                "Баннеры, всплывающие окна, видеореклама", prefs.getBoolean("block", true)) {
                prefs.edit().putBoolean("block", it).apply()
            }
            levelPicker(this)
            switchRow(this, R.drawable.ic_casino, cOrange, "Прятать казино и ставки",
                "Баннеры букмекеров и онлайн-казино", AdBlock.layer(AdBlock.L_GAMBLING)) { AdBlock.setLayer(AdBlock.L_GAMBLING, it) }
            switchRow(this, R.drawable.ic_block, cPurple, "Не пускать на чужие сайты",
                "Рекламные переходы с открытой страницы", AdBlock.layer(AdBlock.L_REDIRECT)) { AdBlock.setLayer(AdBlock.L_REDIRECT, it) }
        }

        // ---------- сайты ----------
        group(r).apply {
            val modes = listOf("orig" to "Оригинал", "dark" to "Тёмная тема", "app" to "Как в Kino", "video" to "Только видео")
            fun cur() = modes.indexOfFirst { it.first == prefs.getString("webMode", "app") }.coerceAtLeast(0)
            val m = row(this, R.drawable.ic_palette, cBlue, "Вид сайтов", modes[cur()].second)
            m.view.setOnClickListener {
                MaterialAlertDialogBuilder(ctx).setTitle("Вид сайтов")
                    .setSingleChoiceItems(modes.map { it.second }.toTypedArray(), cur()) { d, w ->
                        prefs.edit().putString("webMode", modes[w].first).apply(); m.sub.text = modes[w].second; d.dismiss()
                    }.show()
            }
        }

        // ---------- рамка выделения на сайтах (нужна только с пультом) ----------
        if (isTv(ctx)) group(r).apply {
            val colors = listOf("Красная" to "#FF1744", "Жёлтая" to "#FFD600", "Зелёная" to "#00E676", "Голубая" to "#00B0FF",
                "Розовая" to "#FF4081", "Белая" to "#FFFFFF", "Выключена" to "off")
            val cur = prefs.getString("focus_color", "#FF1744")
            val curName = colors.firstOrNull { it.second == cur }?.first ?: "Красная"
            row(this, R.drawable.ic_tv, cRed, "Рамка выделения на сайтах", "$curName · видно, где сейчас пульт").view.setOnClickListener {
                MaterialAlertDialogBuilder(ctx).setTitle("Цвет рамки")
                    .setSingleChoiceItems(colors.map { it.first }.toTypedArray(), colors.indexOfFirst { it.second == cur }.coerceAtLeast(0)) { d, w ->
                        prefs.edit().putString("focus_color", colors[w].second).apply(); d.dismiss(); build()
                    }.show()
            }
        }

        // ---------- профили ----------
        section(r, "Профили")
        group(r).apply {
            val P = com.kino.app.data.Profiles
            val cur = P.current()
            row(this, R.drawable.ic_people, cBlue, "Сейчас: ${cur.emoji} ${cur.name}" + if (cur.kids) " (детский)" else "",
                "Своя история и «Продолжить» у каждого · нажмите, чтобы сменить")
                .view.setOnClickListener { ProfileUi.switchDialog(requireActivity()) { build() } }
            if (!P.kids()) {
                P.all().forEach { p ->
                    row(this, R.drawable.ic_edit, cBlue, "${p.emoji}  ${p.name}", if (p.kids) "Детский" else if (p.id == "main") "Основной" else "Обычный")
                        .view.setOnClickListener {
                            val opts = if (p.id == "main") arrayOf("Переименовать") else arrayOf("Переименовать", "Удалить")
                            MaterialAlertDialogBuilder(ctx).setTitle(p.name).setItems(opts) { _, w ->
                                if (w == 0) input("Имя профиля", "", p.name) { n -> ProfileUi.pickEmoji(requireActivity()) { e -> P.rename(p.id, n.trim(), e); build() } }
                                else confirm("Удалить профиль «${p.name}» и его историю?") { P.remove(p.id); build() }
                            }.show()
                        }
                }
                row(this, R.drawable.ic_add, cGreen, "Добавить профиль", null).view.setOnClickListener { ProfileUi.addDialog(requireActivity()) { build() } }
                row(this, R.drawable.ic_shield, cRed, "PIN для выхода из детского профиля", if (P.pin().isBlank()) "Не задан" else "Задан")
                    .view.setOnClickListener { input("PIN (цифры), пусто — без PIN", "1234", "") { v -> P.setPin(v.filter { it.isDigit() }); build() } }
                row(this, R.drawable.ic_globe, cGreen, "Сайты для детского профиля",
                    "${com.kino.app.data.Sites.all(ctx).count { P.kidsAllowed(it.url) }} разрешено").view.setOnClickListener {
                    val sites = com.kino.app.data.Sites.all(ctx)
                    val checked = sites.map { P.kidsAllowed(it.url) }.toBooleanArray()
                    MaterialAlertDialogBuilder(ctx).setTitle("Разрешённые в детском профиле")
                        .setMultiChoiceItems(sites.map { it.name }.toTypedArray(), checked) { _, w, on -> P.setKidsAllowed(sites[w].url, on) }
                        .setPositiveButton("Готово") { _, _ -> build() }.show()
                }
            }
        }

        // ---------- синхронизация и резервная копия ----------
        section(r, "Синхронизация и резервная копия")
        group(r).apply {
            val S = com.kino.app.data.Sync
            val C = com.kino.app.data.Cloud
            val V = com.kino.app.data.Vault
            val CP = com.kino.app.data.CloudProvider
            val grants = CP.granted(ctx)
            if (grants.isNotEmpty()) row(this, R.drawable.ic_people, cBlue, "Доступ других приложений",
                grants.joinToString { CP.FAMILY[it] ?: it } + " · сохраняют настройки через Kino").view.setOnClickListener {
                val list = grants.toList()
                MaterialAlertDialogBuilder(ctx).setTitle("Отозвать доступ")
                    .setItems(list.map { CP.FAMILY[it] ?: it }.toTypedArray()) { _, w -> CP.revoke(ctx, list[w]); build() }
                    .setNegativeButton("Закрыть", null).show()
            }
            val main = S.isMain() && V.has(ctx)
            val extra = !S.isMain() && V.has(ctx)
            val last = C.lastSync()
            val status = C.lastError().ifBlank {
                if (last > 0) "Синхронизировано " + com.kino.app.ui.Ago.ru(last)
                else "Ещё не синхронизировано"
            }
            when {
                main -> {
                    row(this, R.drawable.ic_shield, cGreen, "Главное устройство · «${S.name()}»",
                        "Шифрование AES‑256 · ключ ${V.fingerprint(ctx)} · $status", clickable = false)
                    if (!C.signedIn()) row(this, R.drawable.ic_upload, cBlue, "Войти через GitHub",
                        "Нужно для обмена через интернет").view.setOnClickListener { cloudLogin() }
                    row(this, R.drawable.ic_tv, cBlue, "Добавить устройство (ТВ, проектор)",
                        "Выберите его — на его экране появится PIN").view.setOnClickListener { pairSend() }
                    if (C.signedIn()) row(this, R.drawable.ic_key, if (C.recoveryKnown()) cGreen else cRed, "Пароль восстановления",
                        if (C.recoveryKnown()) "Задан · после сброса данные вернутся по входу в GitHub и паролю"
                        else "Не задан — без него при сбросе этого устройства данные не вернуть").view.setOnClickListener { setRecoveryPass() }
                }
                extra -> row(this, R.drawable.ic_shield, cGreen,
                    "Подключено к «${S.mainName().ifBlank { "главному устройству" }}»",
                    "Шифрование AES‑256 · ключ ${V.fingerprint(ctx)} · $status", clickable = false)
                C.signedIn() && com.kino.app.data.Devices.waitingCode() != null -> row(this, R.drawable.ic_shield, cBlue,
                    "Ждёт подтверждения на главном устройстве", "Код ${com.kino.app.data.Devices.waitingCode()} — нажмите, чтобы показать").view.setOnClickListener {
                    DevicesUi.showWaiting(requireActivity()) { if (isAdded) build() } }
                else -> {
                    row(this, R.drawable.ic_upload, cBlue, "Войти в аккаунт синхронизации",
                        "Через GitHub. Первое устройство аккаунта — главное, следующие подключаются кодом с подтверждением на главном").view.setOnClickListener { cloudLogin() }
                    row(this, R.drawable.ic_tv, cBlue, "Подключить к главному устройству",
                        "Для ТВ и проектора: покажет PIN для телефона").view.setOnClickListener { PairUi.showPin(requireActivity()) { if (isAdded) build() } }
                }
            }
            if (main || extra || C.signedIn()) row(this, R.drawable.ic_people, cBlue, "Мои устройства",
                "Аккаунт${if (C.user().isNotBlank()) " ${C.user()}" else ""} · " + com.kino.app.data.Devices.cached().size.let { if (it > 0) "$it устр." else "список" } +
                    if (main) " · подтвердить и отключить" else "").view.setOnClickListener { DevicesUi.show(requireActivity()) { activity?.runOnUiThread { if (isAdded) build() } } }
            if (main || extra) {
                val sr = row(this, R.drawable.ic_refresh, cBlue, "Синхронизировать сейчас", "Через интернет и по Wi‑Fi")
                sr.view.setOnClickListener { syncWithProgress() }
            }
            row(this, R.drawable.ic_edit, cBlue, "Имя устройства", S.name()).view.setOnClickListener {
                input("Имя устройства", "Например: Проектор", S.name()) { v -> prefs.edit().putString("sync_name", v.trim()).apply(); build() }
            }
            switchRow(this, R.drawable.ic_tv, cBlue, "Обмен по Wi‑Fi", "Быстрее в одной сети и «Продолжить на другом устройстве»",
                S.enabled(ctx)) { S.setEnabled(it) }
            switchRow(this, R.drawable.ic_play, cBlue, "Работать в фоне",
                "Ждать видео с телефона: «Продолжить на другом устройстве» сразу включит его здесь. Запускается вместе с устройством и лаунчером",
                com.kino.app.data.Background.enabled(ctx)) { com.kino.app.data.Background.setEnabled(ctx, it) }
            row(this, R.drawable.ic_upload, cBlue, "Резервная копия в файл",
                "Вся история, прогресс, каталог, сайты, настройки · сжато · авто раз в день" +
                    com.kino.app.data.Backup.lastAuto(ctx).takeIf { it > 0 }?.let { " (последняя " + com.kino.app.ui.Ago.ru(it) + ")" }.orEmpty())
                .view.setOnClickListener { exportBackup() }
            row(this, R.drawable.ic_download, cBlue, "Восстановить из файла", null)
                .view.setOnClickListener { importBackup() }
            if (main && C.signedIn()) row(this, R.drawable.ic_delete, cRed, "Выйти из GitHub", "Обмен через интернет остановится").view.setOnClickListener {
                confirm("Выйти из GitHub?") { Thread { C.leaveAsMain(); activity?.runOnUiThread { if (isAdded) build() } }.start() }
            }
            if (extra) row(this, R.drawable.ic_delete, cRed, "Отключиться от главного устройства", "Данные на этом устройстве останутся")
                .view.setOnClickListener { confirm("Отключиться от главного устройства?") { S.unpair(); build() } }
        }

        // ---------- заставка при запуске ----------
        section(r, "Заставка")
        group(r).apply {
            val has = Splash.exists(ctx)
            switchRow(this, R.drawable.ic_tv, cGreen, "Видео при запуске Kino",
                if (has) "ОК или тап — пропустить" else "Откройте видео → ⋯ → «Сделать заставкой Kino»",
                has && Splash.enabled(ctx)) { on ->
                if (on && !Splash.exists(ctx)) {
                    android.widget.Toast.makeText(ctx, "Сначала выберите видео: откройте его → ⋯ → «Сделать заставкой Kino»", android.widget.Toast.LENGTH_LONG).show()
                    build()
                } else Splash.setEnabled(ctx, on)
            }
            row(this, R.drawable.ic_file_open, cGreen, if (has) "Заменить видео…" else "Выбрать видео…",
                "Из памяти устройства или с флешки").view.setOnClickListener {
                runCatching { splashPicker.launch(arrayOf("video/*")) }.onFailure {
                    android.widget.Toast.makeText(ctx, "Нет окна выбора файлов. Откройте видео во вкладке «Файлы» → ⋯ → «Сделать заставкой Kino»",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
            if (has) row(this, R.drawable.ic_image, cGreen, "Убрать заставку", "Удалить видео из Kino").view.setOnClickListener {
                confirm("Удалить заставку?") { Splash.remove(ctx); build() }
            }
        }

        // ---------- обновления ----------
        section(r, "Обновления")
        group(r).apply {
            val at = com.kino.app.data.Updater.lastCheck(ctx)
            val u = row(this, R.drawable.ic_refresh, cGreen, "Проверить обновления",
                "Версия ${com.kino.app.data.Updater.currentName(ctx)}" +
                    if (at > 0) " · проверено " + com.kino.app.ui.Ago.ru(at) else "")
            u.view.setOnClickListener { com.kino.app.data.Updater.check(requireActivity(), manual = true) { if (isAdded) build() } }
            row(this, R.drawable.ic_folder, cGreen, "Папка с обновлением", "Установить скачанное вручную · Загрузки → Kino")
                .view.setOnClickListener { com.kino.app.data.Updater.folderDialog(requireActivity()) }
            switchRow(this, R.drawable.ic_download, cGreen, "Проверять автоматически", "При запуске, через GitHub",
                com.kino.app.data.Updater.auto(ctx)) { prefs.edit().putBoolean("upd_auto", it).apply() }
            switchRow(this, R.drawable.ic_refresh, cGreen, "Обновлять автоматически",
                "Вышел релиз — Kino сам скачает и установит (каждые 3 ч, не во время просмотра)",
                com.kino.app.data.AutoUpdate.enabled(ctx)) { on ->
                if (on && android.os.Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
                    android.widget.Toast.makeText(ctx, "Разрешите Kino устанавливать приложения — и автообновление заработает", android.widget.Toast.LENGTH_LONG).show()
                    runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${ctx.packageName}"))) }
                }
                com.kino.app.data.AutoUpdate.setEnabled(ctx, on)
            }
            switchRow(this, R.drawable.ic_download, cGreen, "Бета-версии", "Новое раньше всех, но возможны ошибки. Только на этом устройстве",
                com.kino.app.data.Updater.beta(ctx)) { on ->
                com.kino.app.data.Updater.setBeta(ctx, on)
                if (on) com.kino.app.data.Updater.check(requireActivity(), manual = true)
            }
            if (com.kino.app.SafeMode.on) row(this, R.drawable.ic_info, cGreen, "Выйти из безопасного режима", "После ошибок тяжёлые функции выключены")
                .view.setOnClickListener { com.kino.app.SafeMode.leave(requireActivity()) }
            row(this, R.drawable.ic_info, cGreen, "Сообщить об ошибке", "Описание + журнал приложения → GitHub, Telegram или скопировать")
                .view.setOnClickListener { com.kino.app.CrashLog.report(requireActivity()) }
        }

        // ---------- справка ----------
        section(r, "Справка")
        group(r).apply {
            row(this, R.drawable.ic_info, cGray, "Как добавлять ссылки", null).view.setOnClickListener { info("Как добавлять ссылки", HELP) }
            row(this, R.drawable.ic_list, cGray, "Форматы и кодеки", null).view.setOnClickListener { info("Форматы", formats()) }
            row(this, R.drawable.ic_info, cGray, "Сообщить об ошибке", "Письмо разработчику с описанием и журналом (без паролей и cookies)")
                .view.setOnClickListener { com.kino.app.BugReport.open(requireActivity()) }
        }

        // ---------- дополнительно: редко нужное (каталог, аккаунты TMDB/Trakt, справка) ----------
        r.addView(TextView(ctx).apply {
            text = if (showMore) "▾  Дополнительно" else "▸  Дополнительно — тонкая настройка, кинотеатр, каталог, TMDB и Trakt"
            textSize = 15f; setTextColor(color(R.color.text2)); setPadding(dp(8), dp(26), dp(8), dp(10))
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_row); isFocusable = true; isClickable = true
            setOnClickListener { showMore = !showMore; build() }
        })
        if (showMore) {
            // ---------- тонкая настройка (нужна, только если что-то не работает) ----------
            section(r, "Тонкая настройка")
            group(r).apply {
                row(this, R.drawable.ic_info, cGray, "Устройство: " + com.kino.app.data.DeviceTier.label(ctx),
                    if (com.kino.app.data.DeviceTier.strong(ctx)) "Ссылки с сайтов обновляются заранее, параллельно с запуском видео"
                    else "Слабое устройство: облегчённый режим — картинки меньше и экономнее, ссылки с сайтов обновляются только при необходимости",
                    clickable = false)
                switchRow(this, R.drawable.ic_speed, cYellow, "Аппаратное декодирование",
                    "Выключите, если видео зелёное или идёт рывками", prefs.getBoolean("hw", true)) {
                    prefs.edit().putBoolean("hw", it).apply()
                }
                switchRow(this, R.drawable.ic_shield, cYellow, "Посредник для видео сайтов",
                    "Помогает, когда видео с сайта в плеере не грузится (чёрный экран): передаёт куки и снимает маскировку", prefs.getBoolean("proxy", true)) {
                    prefs.edit().putBoolean("proxy", it).apply()
                }
                val upd = row(this, R.drawable.ic_refresh, cBlue, "Обновить фильтры", filtersInfo())
                upd.view.setOnClickListener { updateFilters(upd.sub) }
            }
            // ---------- домашний кинотеатр ----------
            section(r, "Домашний кинотеатр")
            group(r).apply {
                row(this, R.drawable.ic_people, cYellow, "Смотреть вместе", "Подключиться к другому устройству с Kino в этой сети: то же видео, общая пауза")
                    .view.setOnClickListener {
                        say("Ищу…")
                        com.kino.app.player.Together.discover { hosts ->
                            if (!isAdded) return@discover
                            if (hosts.isEmpty()) {
                                MaterialAlertDialogBuilder(ctx).setTitle("Никого не нашёл")
                                    .setMessage("На другом устройстве откройте видео в Kino → ⋮ → «Смотреть вместе…» → «Пригласить». Оба устройства должны быть в одной сети Wi‑Fi.")
                                    .setPositiveButton("ОК", null).show()
                                return@discover
                            }
                            MaterialAlertDialogBuilder(ctx).setTitle("Присоединиться")
                                .setItems(hosts.map { "${it.name} · ${it.title}" }.toTypedArray()) { _, w ->
                                    startActivity(android.content.Intent(ctx, PlayerActivity::class.java)
                                        .putStringArrayListExtra("uris", arrayListOf<String>()).putStringArrayListExtra("names", arrayListOf<String>())
                                        .putExtra("wt_host", hosts[w].ip.hostAddress))
                                }.setNegativeButton("Отмена", null).show()
                        }
                    }

                val n = com.kino.app.ht.Ht.all(ctx).size
                row(this, R.drawable.ic_audiotrack, cYellow, "Домашний кинотеатр",
                    when {
                        com.kino.app.ht.HtSender.running -> "Включён · колонок на связи: ${com.kino.app.ht.HtSender.online.size}"
                        com.kino.app.ht.HtSpeaker.running -> "Это устройство — колонка"
                        n > 0 -> "Колонок: $n · калибровка и план комнаты"
                        else -> "Несколько колонок по Wi‑Fi, калибровка микрофоном, план комнаты"
                    }).view.setOnClickListener {
                        if (android.os.Build.VERSION.SDK_INT < 23) android.widget.Toast.makeText(ctx, "Домашний кинотеатр работает с Android 6", android.widget.Toast.LENGTH_LONG).show()
                        else startActivity(android.content.Intent(ctx, com.kino.app.ht.HomeTheaterActivity::class.java))
                    }
                switchRow(this, R.drawable.ic_tv, cYellow, "Подсветка за ТВ (Ambilight, ESP32)",
                    "Лента ColorMusic повторяет цвета картинки. IP ленты: ${prefs.getString("ambi_host", "").orEmpty().ifBlank { "все в сети" }}",
                    prefs.getBoolean("ambi_on", false)) { on ->
                    prefs.edit().putBoolean("ambi_on", on).apply()
                    if (on) input("IP ленты ESP32", "пусто — всем в сети", prefs.getString("ambi_host", "").orEmpty()) { v -> prefs.edit().putString("ambi_host", v.trim()).apply(); build() }
                }
            }

            // ---------- каталог ----------
            section(r, "Каталог")
            group(r).apply {
                val k = row(this, R.drawable.ic_image, cGreen, "Постеры и описания",
                    if (Tmdb.hasKey(ctx)) "TMDB подключён" else "Добавьте бесплатный ключ TMDB")
                k.view.setOnClickListener { tmdbKeyDialog() }
                switchRow(this, R.drawable.ic_movie, cGreen, "Дополнять новые тайтлы", "Постер, жанры и рейтинг подтянутся сами",
                    Tmdb.autoOnSave(ctx)) { prefs.edit().putBoolean("tmdb_auto", it).apply() }
                row(this, R.drawable.ic_download, cGreen, "Заполнить весь каталог", "Найти данные для всех тайтлов").view.setOnClickListener {
                    MaterialAlertDialogBuilder(ctx).setTitle("Заполнить из TMDB")
                        .setItems(arrayOf("Только незаполненные", "Все заново")) { _, w ->
                            TmdbUi.fillAll(requireActivity(), overwrite = w == 1) { build() }
                        }.show()
                }
                val n = Catalogs.urls(ctx).size
                row(this, R.drawable.ic_link, cCyan, "Каталоги по ссылке", if (n == 0) "Не добавлены" else "Ссылок: $n")
                    .view.setOnClickListener { catalogsDialog() }
            }

            // ---------- аккаунты ----------
            section(r, "Аккаунты")
            group(r).apply {
                val T = com.kino.app.data.TmdbAccount
                when {
                    !com.kino.app.data.Tmdb.hasKey(ctx) -> row(this, R.drawable.ic_movie, cBlue, "TMDB",
                        "Сначала добавьте ключ TMDB: «Каталог» → «Постеры и описания»", clickable = false)
                    !T.signedIn(ctx) -> row(this, R.drawable.ic_movie, cBlue, "TMDB — войти",
                        "«Буду смотреть» и избранное на главной").view.setOnClickListener { tmdbLogin() }
                    else -> row(this, R.drawable.ic_check, cGreen, "TMDB: ${T.user(ctx)}", "Нажмите, чтобы выйти").view.setOnClickListener {
                        confirm("Выйти из TMDB?") { T.signOut(ctx); build() }
                    }
                }
                val K = com.kino.app.data.Trakt
                when {
                    K.clientId(ctx).isBlank() -> row(this, R.drawable.ic_history, cBlue, "Trakt — подключить",
                        "История со всех площадок; Kino сам отмечает просмотренное").view.setOnClickListener { traktSetup() }
                    !K.signedIn(ctx) -> row(this, R.drawable.ic_history, cBlue, "Trakt — войти", "Код на экране → trakt.tv/activate").view.setOnClickListener { traktLogin() }
                    else -> {
                        row(this, R.drawable.ic_check, cGreen, "Trakt: ${K.user(ctx).ifBlank { "вход выполнен" }}", "Нажмите, чтобы выйти").view.setOnClickListener {
                            confirm("Выйти из Trakt?") { K.signOut(ctx); build() }
                        }
                        switchRow(this, R.drawable.ic_history, cBlue, "Отмечать просмотренное в Trakt", "Досмотрели больше 80 %",
                            K.scrobble(ctx)) { K.setScrobble(ctx, it) }
                    }
                }
            }


        }

        if (dev()) devSection(r)
        footer(r)
    }

    // ---------------- статистика ----------------

    private fun statsCard(r: LinearLayout) {
        val all = Repo.titles
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun tile(value: String, label: String, accent: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_group)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(TextView(ctx).apply {
                text = value; textSize = 24f; setTypeface(typeface, Typeface.BOLD); setTextColor(accent)
                maxLines = 1
            })
            addView(TextView(ctx).apply { text = label; textSize = 12f; setTextColor(color(R.color.text2)) })
        }
        val tiles = listOf(
            tile("${all.size}", "в каталоге", color(R.color.text)),
            tile("${all.sumOf { Repo.watchedCount(it) }}", "серий просмотрено", cGreen),
            tile(short(AdBlock.totalBlocked()), "реклам скрыто", cRed)
        )
        tiles.forEachIndexed { i, t ->
            box.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = dp(8)
            })
        }
        r.addView(box)
        val watching = all.count { it.status == ListStatus.WATCHING }
        val planned = all.count { it.status == ListStatus.PLANNED }
        if (watching + planned > 0) r.addView(TextView(ctx).apply {
            text = "Смотрю: $watching   ·   В планах: $planned   ·   Просмотрено: ${all.count { it.status == ListStatus.COMPLETED }}"
            textSize = 13f; setTextColor(color(R.color.text2)); setPadding(dp(6), dp(10), 0, 0)
        })
    }

    private fun short(n: Long) = when {
        n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
        n >= 10_000 -> "${n / 1000}K"
        else -> "$n"
    }

    // ---------------- уровень защиты ----------------

    private val levelDesc = listOf(
        "Только рекламные домены. Сайты не ломаются.",
        "Плюс скрытие баннеров, липкие и казино-баннеры. Рекомендуется.",
        "Плюс большие списки и трекеры. Иногда может спрятать лишнее."
    )

    private fun levelPicker(g: LinearLayout) {
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        wrap.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(iconTile(R.drawable.ic_layers, cRed))
            addView(TextView(ctx).apply {
                text = "Уровень защиты"; textSize = 16f; setTextColor(color(R.color.text))
                setPadding(dp(14), 0, 0, 0)
            })
        })
        val desc = TextView(ctx).apply { textSize = 13f; setTextColor(color(R.color.text2)); setPadding(dp(4), dp(8), 0, 0) }
        val seg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_segment)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val items = AdBlock.LEVELS.mapIndexed { i, name ->
            TextView(ctx).apply {
                text = name; gravity = Gravity.CENTER; textSize = 14f
                setTextColor(Color.WHITE)
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_segment_item)
                setPadding(dp(6), dp(10), dp(6), dp(10))
                isFocusable = true; isClickable = true
            }.also { seg.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        }
        fun select(l: Int) {
            items.forEachIndexed { i, v -> v.isSelected = i == l; v.setTypeface(null, if (i == l) Typeface.BOLD else Typeface.NORMAL) }
            desc.text = levelDesc[l]
        }
        select(AdBlock.level())
        items.forEachIndexed { i, v ->
            v.setOnClickListener {
                if (AdBlock.level() == i) return@setOnClickListener
                AdBlock.setLevel(i); select(i)
                say("Загружаю фильтры…")
                AdBlock.update(ctx) { msg -> if (isAdded) { say(msg.lines().first()); build() } }
            }
        }
        wrap.addView(seg, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        wrap.addView(desc)
        g.addView(wrap)
    }

    private fun filtersInfo(): String {
        val at = AdBlock.lastUpdate()
        val n = "%,d".format(AdBlock.count()).replace(',', ' ').replace(' ', ' ')
        return if (at == 0L) "Ещё не загружены" else "Правил: $n · " +
            com.kino.app.ui.Ago.ru(at)
    }

    private fun updateFilters(sub: TextView) {
        sub.text = "Загрузка…"
        AdBlock.update(ctx) { msg -> if (isAdded) { sub.text = filtersInfo(); if (msg.contains("Не загрузились")) info("Фильтры", msg) } }
    }

    // ---------------- диалоги ----------------

    // ---------- TMDB: вход через подтверждение на сайте ----------

    private fun tmdbLogin() {
        Thread {
            val r = runCatching { com.kino.app.data.TmdbAccount.begin(ctx) }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                r.onFailure { Toast.makeText(ctx, "TMDB: ${it.message}", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val url = r.getOrThrow().second
                MaterialAlertDialogBuilder(ctx).setTitle("Вход в TMDB")
                    .setMessage("1. «Открыть TMDB» — войдите и нажмите «Approve» (Разрешить).\n2. Вернитесь сюда и нажмите «Готово».")
                    .setNeutralButton("Открыть TMDB") { _, _ ->
                        startActivity(android.content.Intent(ctx, WebPlayerActivity::class.java).putExtra("url", url))
                    }
                    .setNegativeButton("Отмена", null)
                    .setPositiveButton("Готово") { _, _ -> tmdbFinish() }
                    .show()
            }
        }.start()
    }

    private fun tmdbFinish() {
        Thread {
            val r = runCatching { com.kino.app.data.TmdbAccount.finish(ctx) }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                Toast.makeText(ctx, r.fold({ "TMDB: вход выполнен ($it)" }, { "Не получилось: ${it.message}. Нажали «Approve» на сайте?" }), Toast.LENGTH_LONG).show()
                if (r.isSuccess) com.kino.app.data.Accounts.load(ctx, force = true) {}
                build()
            }
        }.start()
    }

    // ---------- Trakt: своё приложение + вход по коду ----------

    private fun traktSetup() {
        MaterialAlertDialogBuilder(ctx).setTitle("Подключить Trakt")
            .setMessage("Один раз, бесплатно:\n" +
                "1. Зарегистрируйтесь на trakt.tv.\n" +
                "2. Откройте trakt.tv/oauth/applications/new.\n" +
                "3. Name — Kino, Redirect uri — urn:ietf:wg:oauth:2.0:oob, остальное можно не заполнять. «Save App».\n" +
                "4. Скопируйте Client ID и Client Secret и вставьте сюда.")
            .setNeutralButton("Открыть Trakt") { _, _ ->
                startActivity(android.content.Intent(ctx, WebPlayerActivity::class.java).putExtra("url", "https://trakt.tv/oauth/applications/new"))
            }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Ввести ключи") { _, _ ->
                input("Client ID", "длинная строка из букв и цифр", "", ok = "Далее") { id ->
                    input("Client Secret", "длинная строка из букв и цифр", "", ok = "Сохранить") { sec ->
                        com.kino.app.data.Trakt.setApp(ctx, id, sec)
                        build(); traktLogin()
                    }
                }
            }.show()
    }

    private fun traktLogin() {
        val K = com.kino.app.data.Trakt
        Thread {
            val r = runCatching { K.deviceCode(ctx) }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                val code = r.getOrElse { Toast.makeText(ctx, "Trakt: ${it.message}", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val big = TextView(ctx).apply {
                    text = code.user; textSize = 38f; letterSpacing = 0.15f; gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(4))
                }
                val dlg = MaterialAlertDialogBuilder(ctx).setTitle("Вход в Trakt")
                    .setMessage("На телефоне или компьютере откройте ${code.url.removePrefix("https://")} и введите код:")
                    .setView(big)
                    .setNegativeButton("Отмена", null).show()
                // ждём, пока введут код
                Thread {
                    val until = System.currentTimeMillis() + code.expires * 1000L
                    var result: Result<Boolean> = Result.success(false)
                    while (dlg.isShowing && System.currentTimeMillis() < until) {
                        Thread.sleep(code.interval * 1000L)
                        result = runCatching { K.poll(ctx, code) }
                        if (result.isFailure || result.getOrNull() == true) break
                    }
                    activity?.runOnUiThread {
                        if (!isAdded) return@runOnUiThread
                        if (result.getOrNull() == true) {
                            dlg.dismiss()
                            Toast.makeText(ctx, "Trakt: вход выполнен", Toast.LENGTH_LONG).show()
                            com.kino.app.data.Accounts.load(ctx, force = true) {}
                            build()
                        } else if (result.isFailure && dlg.isShowing) {
                            dlg.dismiss()
                            Toast.makeText(ctx, "Trakt: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }.start()
    }

    /** Как в SmartTube: для каждой категории SponsorBlock — что делать; цвет — как на шкале плеера. */
    private fun subtitleDialog() {
        val sizes = arrayOf("Авто", "Мелкие", "Обычные", "Крупные", "Очень крупные")
        val sizeVals = intArrayOf(0, 20, 16, 12, 8)
        val colors = arrayOf("Белые", "Жёлтые", "Голубые", "Зелёные")
        val colorVals = intArrayOf(0xFFFFFF, 0xFFEB3B, 0x80D8FF, 0xB9F6CA)
        MaterialAlertDialogBuilder(ctx).setTitle("Размер субтитров")
            .setSingleChoiceItems(sizes, sizeVals.indexOf(prefs.getInt("sub_size", 0)).coerceAtLeast(0)) { d, w ->
                prefs.edit().putInt("sub_size", sizeVals[w]).apply(); d.dismiss()
                MaterialAlertDialogBuilder(ctx).setTitle("Цвет субтитров")
                    .setSingleChoiceItems(colors, colorVals.indexOf(prefs.getInt("sub_color", 0xFFFFFF)).coerceAtLeast(0)) { d2, c ->
                        prefs.edit().putInt("sub_color", colorVals[c]).apply(); d2.dismiss()
                        MaterialAlertDialogBuilder(ctx).setTitle("Тёмная подложка под текстом?")
                            .setPositiveButton("Да") { _, _ -> prefs.edit().putBoolean("sub_bg", true).apply() }
                            .setNegativeButton("Нет") { _, _ -> prefs.edit().putBoolean("sub_bg", false).apply() }.show()
                    }.show()
            }.show()
    }

    /** Настройка регуляторов яркости и громкости в плеере. */
    private fun gestureDialog() {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
        val on = android.widget.CheckBox(ctx).apply { text = "Включены (свайп вверх/вниз у края)"; isChecked = GestureCfg.on(ctx) }
        val swap = android.widget.CheckBox(ctx).apply { text = "Яркость справа, громкость слева"; isChecked = GestureCfg.swap(ctx) }
        box.addView(on); box.addView(swap)
        fun slider(title: String, key: String, min: Int, max: Int, cur: Int, unit: String) {
            val label = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f; setPadding(0, dp(12), 0, 0) }
            val sb = android.widget.SeekBar(ctx).apply { this.max = max - min; progress = cur - min }
            fun upd() { label.text = "$title: ${sb.progress + min}$unit" }
            upd()
            sb.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: android.widget.SeekBar, p: Int, u: Boolean) { upd(); GestureCfg.set(ctx, key, p + min) }
                override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
            })
            box.addView(label); box.addView(sb)
        }
        slider("Толщина полосы", "g_w", 4, 28, GestureCfg.width(ctx), " dp")
        slider("Высота", "g_h", 20, 85, GestureCfg.height(ctx), " % экрана")
        slider("Отступ от края", "g_edge", 0, 160, GestureCfg.edge(ctx), " dp")
        slider("Положение (0 — верх, 100 — низ)", "g_vpos", 0, 100, GestureCfg.vpos(ctx), "")
        slider("Зона свайпа у края", "g_zone", 10, 50, GestureCfg.zone(ctx), " % ширины")
        val scroll = android.widget.ScrollView(ctx).apply { addView(box) }
        MaterialAlertDialogBuilder(ctx).setTitle("Регуляторы яркости и звука").setView(scroll)
            .setNeutralButton("Сбросить") { _, _ -> GestureCfg.reset(ctx); build() }
            .setPositiveButton("Готово") { _, _ ->
                GestureCfg.setBool(ctx, "g_on", on.isChecked); GestureCfg.setBool(ctx, "g_swap", swap.isChecked); build()
            }.show()
    }

    private fun confirm(title: String, ok: () -> Unit) {
        MaterialAlertDialogBuilder(ctx).setTitle(title).setNegativeButton("Отмена", null).setPositiveButton("Да") { _, _ -> ok() }.show()
    }

    // ---------- сопряжение устройств по PIN ----------

    /** Телефон: выбрать устройство и ввести PIN с его экрана. */
    private fun pairSend() {
        val S = com.kino.app.data.Sync
        Toast.makeText(ctx, "Ищу устройства с Kino…", Toast.LENGTH_SHORT).show()
        Thread {
            val list = runCatching { S.discover() }.getOrDefault(emptyList())
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (list.isEmpty()) {
                    MaterialAlertDialogBuilder(ctx).setTitle("Устройства не найдены")
                        .setMessage("Откройте Kino на ТВ или проекторе. Оба устройства должны быть в одной Wi‑Fi сети (только для первого подключения), «Обмен по Wi‑Fi» включён.")
                        .setPositiveButton("ОК", null).show()
                    return@runOnUiThread
                }
                MaterialAlertDialogBuilder(ctx).setTitle("Какое устройство добавить?")
                    .setItems(list.map { it.name }.toTypedArray()) { _, w ->
                        val d = list[w]
                        // просим ТВ показать PIN, затем спрашиваем его здесь
                        Thread {
                            val req = runCatching { S.requestPin(d) }
                            activity?.runOnUiThread {
                                if (!isAdded) return@runOnUiThread
                                req.onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show(); return@runOnUiThread }
                                askPin(d)
                            }
                        }.start()
                    }.show()
            }
        }.start()
    }

    private fun askPin(d: com.kino.app.data.Sync.Device) {
        val S = com.kino.app.data.Sync
                        input("PIN с экрана «${d.name}»", "6 цифр", "", ok = "Подключить") { pin ->
                            Thread {
                                val r = runCatching { S.pair(d, pin.replace(" ", "")) }
                                activity?.runOnUiThread {
                                    if (!isAdded) return@runOnUiThread
                                    Toast.makeText(ctx, r.fold({ "«${d.name}» подключено ✓" }, { "Не получилось: ${it.message}" }), Toast.LENGTH_LONG).show()
                                    build()
                                }
                            }.start()
                        }
    }

    private fun cloudLogin() {
        val url = "https://github.com/settings/tokens/new?scopes=gist&description=Kino%20sync"
        MaterialAlertDialogBuilder(ctx).setTitle("Вход через GitHub")
            .setMessage("1. Нажмите «Открыть GitHub» и войдите.\n" +
                "2. Срок (Expiration) — «No expiration», галочка «gist» уже стоит.\n" +
                "3. Внизу «Generate token», скопируйте токен (ghp_…).\n" +
                "4. Вернитесь и нажмите «Ввести токен».\n\n" +
                "Токен хранится только на этом устройстве. Копия — в вашем приватном Gist «tvhub-sync».")
            .setNeutralButton("Открыть GitHub") { _, _ ->
                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Ввести токен") { _, _ ->
                input("Токен GitHub", "ghp_…", "", help = "Вставьте скопированный токен", ok = "Войти") { tok ->
                    if (tok.isBlank()) return@input
                    Toast.makeText(ctx, "Проверяю…", Toast.LENGTH_SHORT).show()
                    Thread {
                        val res = runCatching { com.kino.app.data.Cloud.signIn(tok) }
                        activity?.runOnUiThread {
                            if (!isAdded) return@runOnUiThread
                            Toast.makeText(ctx, res.fold({ "Вход выполнен: $it" }, { "Не получилось: ${it.message}" }), Toast.LENGTH_LONG).show()
                            build()
                            // в аккаунте уже есть главное — показать код для подтверждения
                            if (res.isSuccess && com.kino.app.data.Devices.waitingCode() != null && !com.kino.app.data.Vault.has(ctx))
                                DevicesUi.showWaiting(requireActivity()) { if (isAdded) build() }
                        }
                    }.start()
                }
            }.show()
    }

    private fun input(title: String, hint: String, value: String, multiline: Boolean = false, help: String? = null,
                      ok: String = "Сохранить", onOk: (String) -> Unit) {
        val e = EditText(ctx).apply {
            this.hint = hint; setText(value)
            inputType = if (multiline) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            if (multiline) { minLines = 3; maxLines = 8; gravity = Gravity.TOP } else isSingleLine = true
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(6), dp(22), 0)
            help?.let { addView(TextView(ctx).apply { text = it; textSize = 13f; setTextColor(color(R.color.text2)); setPadding(0, 0, 0, dp(8)) }) }
            addView(e)
        }
        MaterialAlertDialogBuilder(ctx).setTitle(title).setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton(ok) { _, _ -> onOk(e.text.toString().trim()) }.show()
    }

    private fun info(title: String, text: String) =
        MaterialAlertDialogBuilder(ctx).setTitle(title).setMessage(text).setPositiveButton("Понятно", null).show()

    private fun tmdbKeyDialog() = input("Ключ TMDB", "API Key или Read Access Token", Tmdb.key(ctx),
        help = "Бесплатно: themoviedb.org → войти → Настройки → API → создать ключ. Скопируйте его сюда.") { k ->
        prefs.edit().putString("tmdb_key", k).apply()
        say(if (k.isEmpty()) "Ключ удалён" else "Ключ сохранён"); build()
    }

    private fun catalogsDialog() = input("Каталоги по ссылке", "https://…/catalog.json", Catalogs.urls(ctx).joinToString("\n"),
        multiline = true, help = "JSON (формат Kino) или M3U — по одной ссылке в строке. Тайтлы добавятся и будут обновляться сами.",
        ok = "Сохранить и обновить") { text ->
        Catalogs.setUrls(ctx, text)
        say("Обновляю каталоги…")
        Catalogs.update(ctx) { msg -> if (isAdded) { say(msg); build() } }
    }

    private fun formats() = buildString {
        append("Видео: ${Formats.video.sorted().joinToString(", ")}\n\n")
        append("Аудио: ${Formats.audio.sorted().joinToString(", ")}\n\n")
        append("Плейлисты: ${Formats.playlist.sorted().joinToString(", ")}\n\n")
        append("Субтитры: ${Formats.subtitles.sorted().joinToString(", ")} + встроенные (MKV/MP4/TS)\n\n")
        append("Потоки: http(s), HLS, DASH, rtsp, rtmp, rtp, udp, mms, smb, ftp, sftp\n\n")
        append("Кодеки: H.264/H.265/AV1/VP8/VP9/MPEG-2/4, DivX/XviD, WMV, RealVideo, ProRes; AAC, AC3/E-AC3, DTS, TrueHD, FLAC, ALAC, Opus, Vorbis, WMA и др.")
    }

    // ---------------- режим разработчика ----------------

    private fun devSection(r: LinearLayout) {
        section(r, "Для разработчика", cDev)
        group(r).apply {
            row(this, R.drawable.ic_history, cDev, "Отчёт за ${com.kino.app.Trail.KEEP_MIN} минут", "Что делал Kino: страницы, потоки, решения плеера, ошибки. Скопировать или отправить на телефон — после этого собранное стирается")
                .view.setOnClickListener { com.kino.app.Trail.open(requireActivity()) }
            switchRow(this, R.drawable.ic_code, cDev, "Ошибки на экране", "Всплывают в момент, когда случились; нажмите — подробности, отправить в gist или поделиться",
                prefs.getBoolean("dev_errors", true)) { prefs.edit().putBoolean("dev_errors", it).apply(); com.kino.app.DevErrors.refresh() }
            row(this, R.drawable.ic_history, cDev, "Пойманные ошибки", "За этот запуск: ${com.kino.app.DevErrors.list.size}")
                .view.setOnClickListener { com.kino.app.DevErrors.showAll(requireActivity()) }
            switchRow(this, R.drawable.ic_code, cDev, "Отправлять в gist сами", "Раз в 10 минут новые ошибки — в ваш gist (kino-errors.txt), без паролей, cookies и e-mail. Нужен вход в GitHub (Синхронизация)",
                prefs.getBoolean("dev_auto_gist", true)) { prefs.edit().putBoolean("dev_auto_gist", it).apply() }
            row(this, R.drawable.ic_history, cDev, "Отправить ошибки в gist сейчас", "Неотправленных: ${com.kino.app.DevErrors.list.count { !it.sent }}")
                .view.setOnClickListener { com.kino.app.DevErrors.flushAuto { ok -> if (isAdded) { say(if (ok) "Отправлено в gist" else "Не отправилось — нет входа в GitHub или сети"); build() } } }
        }
        group(r).apply {
            val rt = Runtime.getRuntime()
            row(this, R.drawable.ic_code, cDev, "Устройство",
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "ТВ: ${if (isTv(ctx)) "да" else "нет"} · память ${(rt.totalMemory() - rt.freeMemory()) shr 20} / ${rt.maxMemory() shr 20} МБ",
                clickable = false)
        }

        subTitle(r, "Слои блокировки")
        group(r).apply {
            switchRow(this, R.drawable.ic_shield, cDev, "Сеть: домены", "Запросы к рекламным серверам", AdBlock.layer(AdBlock.L_NET)) { AdBlock.setLayer(AdBlock.L_NET, it) }
            switchRow(this, R.drawable.ic_link, cDev, "Адреса", "VAST, prebid, пути вида /ads/", AdBlock.layer(AdBlock.L_PATHS)) { AdBlock.setLayer(AdBlock.L_PATHS, it) }
            switchRow(this, R.drawable.ic_palette, cDev, "Косметика (CSS)", "Скрытие блоков по правилам ##", AdBlock.layer(AdBlock.L_COSMETIC)) { AdBlock.setLayer(AdBlock.L_COSMETIC, it) }
            switchRow(this, R.drawable.ic_layers, cDev, "Умная защита", "Оверлеи, липкие баннеры, прозрачные ловушки", AdBlock.layer(AdBlock.L_SMART)) { AdBlock.setLayer(AdBlock.L_SMART, it) }
            switchRow(this, R.drawable.ic_block, cDev, "Всплывающие окна", "window.open, поп-андеры, _blank на чужие сайты", AdBlock.layer(AdBlock.L_POPUPS)) { AdBlock.setLayer(AdBlock.L_POPUPS, it) }
        }

        subTitle(r, "Фильтры")
        group(r).apply {
            val on = AdBlock.enabledIds()
            row(this, R.drawable.ic_list, cDev, "Списки фильтров", "Включено ${AdBlock.CATALOG.count { it.id in on }} из ${AdBlock.CATALOG.size}")
                .view.setOnClickListener { listsDialog() }
            val custom = AdBlock.customLists()
            row(this, R.drawable.ic_add, cDev, "Свои списки", if (custom.isEmpty()) "hosts или AdBlock, по ссылке в строке" else "Ссылок: ${custom.size}")
                .view.setOnClickListener {
                    input("Свои списки фильтров", "https://…", custom.joinToString("\n"), multiline = true,
                        help = "Форматы: hosts, домены, AdBlock (||домен^, ##селектор).", ok = "Сохранить и загрузить") {
                        AdBlock.setCustomLists(it); say("Загружаю…")
                        AdBlock.update(ctx) { m -> if (isAdded) { info("Фильтры", m); build() } }
                    }
                }
            row(this, R.drawable.ic_history, cDev, "Журнал блокировок", "За эту сессию: ${AdBlock.sessionBlocked}")
                .view.setOnClickListener {
                    val l = synchronized(AdBlock.log) { AdBlock.log.toList() }
                    info("Последние блокировки", if (l.isEmpty()) "Пока пусто — откройте сайт во встроенном браузере." else l.take(100).joinToString("\n"))
                }
            row(this, R.drawable.ic_refresh, cDev, "Сбросить настройки сайтов", "Блокировка, вид и скрытые элементы для каждого сайта")
                .view.setOnClickListener {
                    val e = prefs.edit()
                    prefs.all.keys.filter { it.startsWith("block:") || it.startsWith("mode:") || it.startsWith("hide:") }.forEach { e.remove(it) }
                    e.apply(); say("Сброшено")
                }
        }

        subTitle(r, "TMDB")
        group(r).apply {
            val api = row(this, R.drawable.ic_key, cDev, "Адрес API", prefs.getString("tmdb_api", "").orEmpty().ifBlank { Tmdb.DEFAULT_API })
            api.view.setOnClickListener {
                input("Адрес API TMDB", Tmdb.DEFAULT_API, prefs.getString("tmdb_api", "").orEmpty(), help = "Пусто — официальный. Можно указать зеркало/прокси.") {
                    prefs.edit().putString("tmdb_api", it).apply(); build()
                }
            }
            val img = row(this, R.drawable.ic_image, cDev, "Адрес картинок", prefs.getString("tmdb_img", "").orEmpty().ifBlank { Tmdb.DEFAULT_IMG })
            img.view.setOnClickListener {
                input("Адрес картинок TMDB", Tmdb.DEFAULT_IMG, prefs.getString("tmdb_img", "").orEmpty()) {
                    prefs.edit().putString("tmdb_img", it).apply(); build()
                }
            }
            row(this, R.drawable.ic_globe, cDev, "Язык описаний", Tmdb.lang(ctx)).view.setOnClickListener {
                input("Язык TMDB", "ru-RU", Tmdb.lang(ctx), help = "Например: ru-RU, uk-UA, en-US") {
                    prefs.edit().putString("tmdb_lang", it.ifBlank { "ru-RU" }).apply(); build()
                }
            }
        }

        subTitle(r, "Обновления")
        group(r).apply {
            row(this, R.drawable.ic_link, cDev, "Файл обновления", com.kino.app.data.Updater.manifestUrl(ctx)).view.setOnClickListener {
                input("Файл обновления (JSON)", com.kino.app.data.Updater.DEFAULT_MANIFEST, prefs.getString("upd_url", "").orEmpty(),
                    help = "Общий updates.json (запись pkg = com.kino.app) или свой JSON. Пусто — tvhub/updates.json.") {
                    prefs.edit().putString("upd_url", it).apply(); build()
                }
            }
            row(this, R.drawable.ic_code, cDev, "Репозиторий GitHub", com.kino.app.data.Updater.repo(ctx)).view.setOnClickListener {
                input("Репозиторий (владелец/имя)", com.kino.app.data.Updater.DEFAULT_REPO, prefs.getString("upd_repo", "").orEmpty(),
                    help = "Если файла обновления нет — ищется .apk с «kino» в имени среди релизов.") {
                    prefs.edit().putString("upd_repo", it).apply(); build()
                }
            }
            row(this, R.drawable.ic_delete, cDev, "Сбросить «пропущенную» версию", prefs.getString("upd_skip", "").orEmpty().ifBlank { "нет" })
                .view.setOnClickListener { prefs.edit().remove("upd_skip").apply(); build() }
        }

        subTitle(r, "Прочее")
        group(r).apply {
            row(this, R.drawable.ic_delete, cDev, "Очистить кэш постеров", cacheSize()).view.setOnClickListener {
                File(ctx.cacheDir, "img").listFiles()?.forEach { it.delete() }
                say("Кэш очищен"); build()
            }
            row(this, R.drawable.ic_tv, cDev, "Открыть ТВ-интерфейс", "Главный экран для Android TV")
                .view.setOnClickListener { startActivity(Intent(ctx, com.kino.app.ui.tv.TvMainActivity::class.java)) }
            row(this, R.drawable.n_close, cGray, "Выключить режим разработчика", null).view.setOnClickListener {
                prefs.edit().putBoolean("dev_mode", false).apply(); com.kino.app.DevErrors.refresh(); say("Режим разработчика выключен"); build()
            }
        }
    }

    private fun listsDialog() {
        val cat = AdBlock.CATALOG
        val on = AdBlock.enabledIds().toMutableSet()
        val names = cat.map { "${it.name}  ${"★".repeat(it.level)}\n${it.desc}" }.toTypedArray()
        val checked = cat.map { it.id in on }.toBooleanArray()
        MaterialAlertDialogBuilder(ctx).setTitle("Списки фильтров")
            .setMultiChoiceItems(names, checked) { _, i, c -> if (c) on += cat[i].id else on -= cat[i].id }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                AdBlock.setEnabledIds(on); say("Загружаю фильтры…")
                AdBlock.update(ctx) { m -> if (isAdded) { info("Фильтры", m); build() } }
            }.show()
    }

    private fun cacheSize(): String {
        val b = File(ctx.cacheDir, "img").listFiles()?.sumOf { it.length() } ?: 0L
        return "${b shr 20} МБ"
    }

    // ---------------- подвал и счётчик нажатий ----------------

    private fun footer(r: LinearLayout) {
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val ver = pi?.versionName ?: "?"
        val code = pi?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(16), dp(18), dp(16), dp(18))
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_row)
            isFocusable = true; isClickable = true
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_movie); imageTintList = ColorStateList.valueOf(color(R.color.accent))
            }, LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(TextView(ctx).apply {
                text = "Kino Player"; textSize = 16f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.text)); gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0)
            })
            addView(TextView(ctx).apply {
                text = "Версия $ver · сборка $code" + if (dev()) " · разработчик" else ""
                textSize = 13f; setTextColor(color(R.color.text2)); gravity = Gravity.CENTER
            })
            setOnClickListener { onBuildTap() }
        }
        r.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
        // ссылка на репозиторий: автор и другие приложения семейства
        r.addView(TextView(ctx).apply {
            text = "github.com/Izak701/tvhub\nавтор и другие приложения: Лаунчер, Пульт, Передача, Спектр"
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(color(R.color.accent))
            setPadding(dp(16), dp(10), dp(16), dp(24)); isFocusable = true; isClickable = true
            setOnClickListener {
                startActivity(android.content.Intent(ctx, WebPlayerActivity::class.java).putExtra("url", REPO_URL))
            }
        })
    }

    private fun onBuildTap() {
        if (dev()) { say("Режим разработчика уже включён"); return }
        val now = System.currentTimeMillis()
        taps = if (now - lastTap > 2000) 1 else taps + 1
        lastTap = now
        val left = 7 - taps
        when {
            left <= 0 -> {
                taps = 0
                prefs.edit().putBoolean("dev_mode", true).apply()
                com.kino.app.DevErrors.refresh()
                say("Вы стали разработчиком! Ошибки теперь всплывают на экране")
                build()
                view?.findViewById<android.widget.ScrollView>(R.id.scroll)?.post {
                    view?.findViewById<android.widget.ScrollView>(R.id.scroll)?.fullScroll(View.FOCUS_DOWN)
                }
            }
            taps >= 3 -> say("До режима разработчика: ${stepWord(left)}")
        }
    }

    private fun stepWord(n: Int) = "$n " + when {
        n % 10 == 1 && n % 100 != 11 -> "нажатие"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "нажатия"
        else -> "нажатий"
    }

    // =====================================================================
    //                         строительные блоки
    // =====================================================================

    private class Row(val view: LinearLayout, val sub: TextView)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(ctx, id)

    private fun say(s: String) {
        toast?.cancel()
        toast = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).also { it.show() }
    }

    private fun section(r: LinearLayout, title: String, c: Int = color(R.color.text2)) {
        r.addView(TextView(ctx).apply {
            text = title.uppercase(); textSize = 12f; letterSpacing = 0.08f
            setTypeface(typeface, Typeface.BOLD); setTextColor(c)
            setPadding(dp(8), dp(24), 0, dp(8))
        })
    }

    private fun subTitle(r: LinearLayout, title: String) {
        r.addView(TextView(ctx).apply {
            text = title; textSize = 13f; setTextColor(color(R.color.text2))
            setPadding(dp(8), dp(14), 0, dp(6))
        })
    }

    private fun group(r: LinearLayout): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(ctx, R.drawable.bg_group)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        r.addView(this)
    }

    private fun iconTile(icon: Int, tint: Int) = FrameLayout(ctx).apply {
        // цветная плитка с переливом
        background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(tint, Color.WHITE, 0.18f),
                androidx.core.graphics.ColorUtils.blendARGB(tint, Color.parseColor("#B721FF"), 0.45f))).apply { cornerRadius = dp(11).toFloat() }
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        addView(ImageView(ctx).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(Color.WHITE)
        }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
    }

    private fun baseRow(g: LinearLayout, icon: Int, tint: Int, title: String, sub: String?, clickable: Boolean = true): Row {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            if (clickable) {
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_row)
                isFocusable = true; isClickable = true
            }
        }
        row.addView(iconTile(icon, tint))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(8), 0) }
        texts.addView(TextView(ctx).apply { text = title; textSize = 16f; setTextColor(color(R.color.text)) })
        val subView = TextView(ctx).apply {
            text = sub.orEmpty(); textSize = 13f; setTextColor(color(R.color.text2))
            visibility = if (sub.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        texts.addView(subView)
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        g.addView(row)
        return Row(row, subView)
    }

    private fun row(g: LinearLayout, icon: Int, tint: Int, title: String, sub: String?, clickable: Boolean = true): Row {
        val r = baseRow(g, icon, tint, title, sub, clickable)
        if (clickable) r.view.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron); imageTintList = ColorStateList.valueOf(color(R.color.text2))
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        return r
    }

    private fun switchRow(g: LinearLayout, icon: Int, tint: Int, title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): Row {
        val r = baseRow(g, icon, tint, title, sub)
        val sw = MaterialSwitch(ctx).apply {
            isChecked = checked; isFocusable = false; isClickable = false
        }
        r.view.addView(sw)
        r.view.setOnClickListener { sw.isChecked = !sw.isChecked; onChange(sw.isChecked) }
        return r
    }

    companion object {
        const val REPO_URL = "https://github.com/Izak701/tvhub"
        private const val HELP =
            "• Одна строка — одна серия: «ссылка» или «Название | ссылка».\n\n" +
                "• Несколько качеств одной серии: «Серия 1 | [1080p]ссылка,[720p]ссылка».\n\n" +
                "• Ссылка на страницу — плеер сам найдёт видео и качества. Файл вида film_720p.mp4 — сам проверит 1080p, 480p и др.\n\n" +
                "• Можно вставить M3U-плейлист целиком.\n\n" +
                "• Прямые ссылки (.mp4, .m3u8, .mkv, .webm, .mpd) играют во встроенном плеере, страницы и iframe-плееры — в веб-плеере.\n\n" +
                "• Долгое нажатие на серию — выбор плеера и отметка просмотра.\n\n" +
                "• Referer — если сайт отдаёт видео только со своей страницы.\n\n" +
                "• Общая ссылка у источника (M3U, JSON, Playerjs, HLS или страница) — приложение само найдёт серии и будет проверять новые.\n\n" +
                "• Если видео подгружается скриптом после загрузки страницы, вставьте ссылки на серии вручную."
    }
}
