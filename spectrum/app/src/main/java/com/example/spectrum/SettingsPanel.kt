package com.example.spectrum

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Панель настроек поверх эффекта: всё меняется сразу, видно вживую.
 * Работает пальцем и пультом (стрелки, ОК; ползунки — влево/вправо).
 */
class SettingsPanel(
    private val act: Activity,
    private val cfg: Cfg,
    private val onAudioChange: () -> Unit,
    private val onClose: () -> Unit,
    private val extra: Extra
) : ScrollView(act) {

    interface Extra {
        fun audioInfo(): String
        fun checkUpdates()
        fun version(): String
        fun applyOrientation()
        fun setShare(on: Boolean)
        fun shareInfo(): String
        fun setLed(on: Boolean)
        fun ledInfo(): String
    }

    private val d = act.resources.displayMetrics.density
    private val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
    private val accent = Family.accent(act)
    private val textCol = Color.parseColor("#F2F2F5")
    private val text2 = Color.parseColor("#9A9AA8")

    init {
        background = GradientDrawable().apply { setColor(Color.parseColor("#E6121218")); cornerRadius = dp(18).toFloat() }
        isVerticalScrollBarEnabled = false
        addView(box)
        build()
    }

    private fun dp(v: Int) = (v * d).toInt()

    fun build() {
        box.removeAllViews()
        // заголовок
        box.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(TextView(act).apply {
                text = "Настройки"; textSize = 22f; setTypeface(typeface, Typeface.BOLD); setTextColor(textCol)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("✕  Закрыть") { onClose() })
        })

        section("Эффект")
        chips(Modes.NAMES, { cfg.mode }) { cfg.selectMode(it); build() }
        section("Готовые стили")
        chips(Cfg.PRESETS, { -1 }) { cfg.applyPreset(it); build() }

        section("Мои стили")
        val styles = cfg.userStyles()
        if (styles.isNotEmpty()) chips(styles.map { "${it.name} · ${Modes.NAMES.getOrElse(it.mode) { "" }}" }, { -1 }) { cfg.applyStyle(styles[it]); build() }
        else info { "Настройте эффект как нравится и сохраните — он появится здесь." }
        box.addView(button("＋  Сохранить текущий вид как стиль") { saveStyleDialog() }, full())
        if (styles.isNotEmpty()) box.addView(button("Удалить стиль…") {
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Удалить стиль")
                .setItems(styles.map { it.name }.toTypedArray()) { _, w -> cfg.deleteStyle(styles[w].name); build() }
                .setNegativeButton("Отмена", null).show()
        }, full())
        toggle("Свои настройки у каждого эффекта", { cfg.perMode }) { cfg.perMode = it }
        box.addView(button("Вернуть исходный вид «${Modes.NAMES[cfg.mode]}»") { cfg.resetModeLook(); build() }, full())

        section("Вид — ${Modes.NAMES[cfg.mode]}")
        choice("Палитра", Palette.ALL.map { it.name }, { cfg.palette }) { cfg.palette = it }
        choice("Раскраска", listOf("По ширине", "По высоте", "По громкости"), { cfg.colorMode }) { cfg.colorMode = it }
        slider("Перелив цветов", 0, 100, { cfg.hueSpeed }, { cfg.hueSpeed = it }) { if (it == 0) "выкл" else "$it" }
        slider("Полос", 8, 128, { cfg.bars }, { cfg.bars = it })
        slider("Промежуток", 0, 80, { cfg.gap }, { cfg.gap = it }) { "$it %" }
        slider("Скругление", 0, 100, { cfg.round }, { cfg.round = it }) { "$it %" }
        slider("Высота", 30, 100, { cfg.scale }, { cfg.scale = it }) { "$it %" }
        slider("Толщина линии", 1, 12, { cfg.lineWidth }, { cfg.lineWidth = it })
        slider("Свечение", 0, 100, { cfg.glow }, { cfg.glow = it }) { if (it == 0) "выкл" else "$it %" }
        slider("Яркость", 20, 200, { cfg.brightness }, { cfg.brightness = it }) { "$it %" }
        toggle("Отражение", { cfg.reflection }) { cfg.reflection = it }
        toggle("Пики («шапки»)", { cfg.peaks }) { cfg.peaks = it }
        slider("Падение пиков", 1, 100, { cfg.peakFall }, { cfg.peakFall = it })
        choice("Фон", listOf("Чёрный", "Тёмный градиент", "Подсветка палитрой"), { cfg.background }) { cfg.background = it }
        toggle("Вспышка на ударных", { cfg.beatFlash }) { cfg.beatFlash = it }
        slider("Вращение круга", 0, 100, { cfg.rotation }, { cfg.rotation = it }) { if (it == 0) "стоп" else "$it" }

        section("Движение")
        slider("Подъём", 1, 100, { cfg.rise }, { cfg.rise = it }) { "$it" }
        slider("Спад", 1, 100, { cfg.fall }, { cfg.fall = it }) { "$it" }
        slider("Сглаживание полос", 0, 3, { cfg.spread }, { cfg.spread = it }) { listOf("нет", "слабое", "среднее", "сильное")[it] }

        section("Звук")
        info { extra.audioInfo() }
        choice("Источник", listOf("Микрофон (внешний звук)", "Звук устройства", "Микрофон телефона по Wi‑Fi"), { cfg.source }, restart = true) { cfg.source = it }
        if (cfg.source == 2) {
            input("IP телефона", { cfg.remoteHost }, "авто", "Пусто — телефон найдётся сам. Если не находится, впишите IP телефона (видно в его «Спектре» в разделе «Раздать микрофон»).") {
                cfg.remoteHost = it; onAudioChange(); build()
            }
        }
        choice("Микрофон", listOf("Без обработки (лучше для музыки)", "Обычный", "Распознавание речи"), { cfg.micType }, restart = true) { cfg.micType = it }
        choice("Детализация", listOf("Быстро (1024)", "Обычно (2048)", "Детально, басы (4096)"), { cfg.detail }, restart = true) { cfg.detail = it }
        toggle("Автоусиление", { cfg.agc }) { cfg.agc = it }
        slider("Чувствительность", -20, 40, { cfg.gain }, { cfg.gain = it }) { (if (it > 0) "+" else "") + "$it дБ" }
        slider("Диапазон", 30, 90, { cfg.range }, { cfg.range = it }) { "$it дБ" }
        slider("Порог тишины", -100, -40, { cfg.silence }, { cfg.silence = it }) { "$it дБ" }
        slider("Низ, Гц", 20, 200, { cfg.fMin }, { cfg.fMin = it }) { "$it Гц" }
        slider("Верх, кГц", 2, 20, { cfg.fMax / 1000 }, { cfg.fMax = it * 1000 }) { "$it кГц" }
        slider("Подъём высоких", 0, 6, { cfg.tilt }, { cfg.tilt = it }) { "$it дБ/окт" }

        section("Раздать микрофон")
        info { "Этот телефон будет слушать звук и передавать его по Wi‑Fi проектору или ТВ без микрофона. " +
            "Там в «Источник» выберите «Микрофон телефона по Wi‑Fi». Работает в фоне и при выключенном экране." }
        toggle("Раздавать микрофон по Wi‑Fi", { MicShareService.running }) { extra.setShare(it); postDelayed({ build() }, 600) }
        if (MicShareService.running) info { extra.shareInfo() }
        accessRow()

        section("Цветомузыка ESP32")
        info { "«Спектр» шлёт полосы по Wi‑Fi на ленту с ESP32 (прошивка ColorMusic, режим «От телефона»). " +
            "Лента повторяет этот эффект без своего микрофона." }
        toggle("Управлять лентой", { cfg.ledOn }) { cfg.ledOn = it; extra.setLed(it); postDelayed({ build() }, 400) }
        if (cfg.ledOn) {
            input("IP ленты", { cfg.ledHost }, "все в сети", "IP ESP32 (виден в её веб-панели). Пусто — отправлять всем в сети.") { cfg.ledHost = it }
            slider("Яркость от звука", 20, 200, { cfg.ledGain }, { cfg.ledGain = it }) { "$it %" }
            info { extra.ledInfo() }
        }

        section("Экран")
        choice("Частота кадров", listOf("30", "60", "Максимум экрана"), { cfg.fps }) { cfg.fps = it }
        choice("Ориентация", listOf("Авто", "Альбомная", "Портретная"), { cfg.orientation }) { cfg.orientation = it; extra.applyOrientation() }
        toggle("Показывать FPS", { cfg.showFps }) { cfg.showFps = it }

        section("Приложение")
        toggle("Проверять обновления", { cfg.autoUpdate }) { cfg.autoUpdate = it }
        box.addView(button("Проверить обновления") { extra.checkUpdates() }, full())
        box.addView(button("Сообщить об ошибке") { CrashLog.report(act) }, full())
        box.addView(button(if (CloudLite.connected(act)) "Облачная синхронизация · подключена" else "Облачная синхронизация (общий аккаунт Kino)") { cfg.save(); CloudLite.menu(act) }, full())
        box.addView(button("Сбросить все настройки") {
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Сбросить настройки?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сбросить") { _, _ -> cfg.reset(); onAudioChange(); extra.applyOrientation(); build() }.show()
        }, full())
        box.addView(TextView(act).apply {
            text = "Спектр ${extra.version()} · автор и другие приложения:\ngithub.com/Izak701/tvhub"; textSize = 12f; setTextColor(text2); gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            isFocusable = true
            background = focusBg(dp(10).toFloat())
            setOnClickListener {
                try { act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(CloudLite.REPO_URL))) }
                catch (e: Throwable) { android.widget.Toast.makeText(act, CloudLite.REPO_URL, android.widget.Toast.LENGTH_LONG).show() }
            }
        })
    }

    // ================= элементы =================

    private fun full() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }

    private fun focusBg(radius: Float, normal: Int = Color.TRANSPARENT): StateListDrawable {
        val f = GradientDrawable().apply { setColor(Color.parseColor("#33FFFFFF")); cornerRadius = radius; setStroke(dp(2), accent) }
        val pr = GradientDrawable().apply { setColor(Color.parseColor("#22FFFFFF")); cornerRadius = radius }
        val n = GradientDrawable().apply { setColor(normal); cornerRadius = radius }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), f)
            addState(intArrayOf(android.R.attr.state_pressed), pr)
            addState(intArrayOf(), n)
        }
    }

    private fun section(title: String) {
        box.addView(TextView(act).apply {
            text = title.uppercase(); textSize = 12f; letterSpacing = 0.08f
            setTypeface(typeface, Typeface.BOLD); setTextColor(accent)
            setPadding(dp(4), dp(18), 0, dp(6))
        })
    }

    private fun info(text: () -> String) {
        box.addView(TextView(act).apply {
            this.text = text(); textSize = 12f; setTextColor(text2); setPadding(dp(4), 0, 0, dp(4))
        })
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(act).apply {
        text = label; textSize = 14f; setTextColor(textCol); gravity = Gravity.CENTER
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = focusBg(dp(12).toFloat(), Color.parseColor("#2A2A34"))
        isFocusable = true; isClickable = true
        setOnClickListener { onClick() }
    }

    private fun chips(names: List<String>, sel: () -> Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val views = ArrayList<TextView>()
        fun refresh() = views.forEachIndexed { i, v ->
            val on = i == sel()
            v.background = focusBg(dp(16).toFloat(), if (on) accent else Color.parseColor("#2A2A34"))
            v.setTextColor(if (on) Color.BLACK else textCol)
        }
        names.forEachIndexed { i, name ->
            val v = TextView(act).apply {
                text = name; textSize = 14f; gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isFocusable = true; isClickable = true
                setOnClickListener { onPick(i); cfg.save(); refresh() }
            }
            views += v
            row.addView(v, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        refresh()
        box.addView(HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    }

    private fun rowBase(): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8)); minimumHeight = dp(48)
        background = focusBg(dp(12).toFloat())
        isFocusable = true; isClickable = true
    }

    private fun toggle(label: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val row = rowBase()
        row.addView(TextView(act).apply { text = label; textSize = 15f; setTextColor(textCol) }, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(act).apply {
            isChecked = get(); isFocusable = false; isClickable = false
            if (android.os.Build.VERSION.SDK_INT >= 23)
                thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, Color.LTGRAY))
        }
        row.addView(sw)
        row.setOnClickListener { sw.isChecked = !sw.isChecked; set(sw.isChecked); cfg.save() }
        box.addView(row)
    }

    private fun choice(label: String, options: List<String>, get: () -> Int, restart: Boolean = false, set: (Int) -> Unit) {
        val row = rowBase()
        row.addView(TextView(act).apply { text = label; textSize = 15f; setTextColor(textCol) }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(act).apply {
            text = options.getOrElse(get()) { "" }; textSize = 14f; setTextColor(accent); gravity = Gravity.END
            maxWidth = dp(200)
        }
        row.addView(value)
        row.setOnClickListener {
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(label)
                .setSingleChoiceItems(options.toTypedArray(), get()) { dlg, w ->
                    set(w); cfg.save(); value.text = options[w]; dlg.dismiss()
                    if (restart) { onAudioChange(); build() }
                }.show()
        }
        box.addView(row)
    }

    /** Каким приложениям телефон отдаёт звук. */
    private fun accessRow() {
        MicShareService.clients().forEach { MicAccess.remember(act, it.pkg, it.label) }
        val row = rowBase()
        row.addView(TextView(act).apply { text = "Каким приложениям можно"; textSize = 15f; setTextColor(textCol) }, LinearLayout.LayoutParams(0, -2, 1f))
        val summary = if (MicAccess.allowAll(act)) "всем" else {
            val names = MicAccess.known(act).filterKeys { it in MicAccess.allowedSet(act) }.values
            if (names.isEmpty()) "никому" else names.joinToString(", ")
        }
        row.addView(TextView(act).apply { text = summary; textSize = 14f; setTextColor(accent); maxWidth = dp(220) })
        row.setOnClickListener {
            val known = MicAccess.known(act)
            val active = MicShareService.clients().associateBy { it.pkg }
            val pkgs = listOf("*") + known.keys.toList()
            val labels = pkgs.map { p ->
                if (p == "*") "Всем приложениям"
                else known[p] + (active[p]?.let { "  · слушает сейчас (${it.host})" } ?: "") +
                    (if (p !in MicAccess.FAMILY) "\n$p" else "")
            }.toTypedArray()
            val all = MicAccess.allowAll(act)
            val set = MicAccess.allowedSet(act).toMutableSet()
            val checked = BooleanArray(pkgs.size) { i -> if (i == 0) all else pkgs[i] in set }
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Кто может слышать телефон")
                .setMultiChoiceItems(labels, checked) { _, i, c -> checked[i] = c }
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Готово") { _, _ ->
                    MicAccess.setAllowAll(act, checked[0])
                    MicAccess.setAllowed(act, pkgs.indices.filter { it > 0 && checked[it] }.map { pkgs[it] }.toSet())
                    build()
                }.show()
        }
        box.addView(row)
        info { "Новые приложения, которые попросят звук, появятся в этом списке — их можно разрешить." }
    }

    private fun saveStyleDialog() {
        val e = android.widget.EditText(act).apply {
            setText("${Modes.NAMES[cfg.mode]} ${cfg.userStyles().size + 1}"); isSingleLine = true; selectAll()
        }
        val wrap = LinearLayout(act).apply { setPadding(dp(22), dp(8), dp(22), 0); addView(e, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Название стиля").setView(wrap)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val name = e.text.toString().trim().ifBlank { Modes.NAMES[cfg.mode] }
                cfg.save(); cfg.saveStyle(name); build()
            }.show()
    }

    private fun input(label: String, get: () -> String, empty: String, help: String, set: (String) -> Unit) {
        val row = rowBase()
        row.addView(TextView(act).apply { text = label; textSize = 15f; setTextColor(textCol) }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(act).apply { text = get().ifBlank { empty }; textSize = 14f; setTextColor(accent) }
        row.addView(value)
        row.setOnClickListener {
            val e = android.widget.EditText(act).apply {
                setText(get()); hint = "192.168.1.5"; isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
            val wrap = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0)
                addView(TextView(act).apply { text = help; textSize = 13f })
                addView(e)
            }
            AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(label).setView(wrap)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Готово") { _, _ -> set(e.text.toString().trim()); cfg.save() }.show()
        }
        box.addView(row)
    }

    private fun slider(label: String, min: Int, max: Int, get: () -> Int, set: (Int) -> Unit, fmt: (Int) -> String = { "$it" }) {
        val wrap = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(2))
        }
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(TextView(act).apply { text = label; textSize = 15f; setTextColor(textCol) }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(act).apply { text = fmt(get()); textSize = 14f; setTextColor(accent) }
        head.addView(value)
        wrap.addView(head)
        val sb = SeekBar(act).apply {
            this.max = max - min
            progress = (get() - min).coerceIn(0, max - min)
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            background = focusBg(dp(10).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(10))
            keyProgressIncrement = maxOf(1, (max - min) / 50)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    val v = p + min
                    set(v); value.text = fmt(v)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) { cfg.save() }
            })
            setOnKeyListener { _, code, ev ->
                if (ev.action == KeyEvent.ACTION_UP && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) cfg.save()
                false
            }
        }
        wrap.addView(sb, LinearLayout.LayoutParams(-1, -2))
        box.addView(wrap)
    }

    /** Первый фокус для пульта. */
    fun focusFirst() {
        box.post {
            for (i in 0 until box.childCount) {
                val v = box.getChildAt(i)
                if (v.isFocusable) { v.requestFocus(); return@post }
                if (v is ViewGroup) {
                    for (j in 0 until v.childCount) if (v.getChildAt(j).isFocusable) { v.getChildAt(j).requestFocus(); return@post }
                }
            }
        }
    }

    fun visible() = visibility == View.VISIBLE
}
