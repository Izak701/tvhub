package com.kino.app.ht

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R

/** Настройки → «Домашний кинотеатр»: источник, колонки, калибровка, план комнаты. */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
class HomeTheaterActivity : AppCompatActivity() {

    private lateinit var root: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private var calib: HtCalib? = null
    private var calibDialog: androidx.appcompat.app.AlertDialog? = null

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) HtSender.start(this, r.resultCode, r.data)
        else MaterialAlertDialogBuilder(this).setTitle("Без разрешения звук не снять")
            .setMessage("Запустить без записи звука? Колонки будут на связи и калибровка заработает, но фильм на колонках звучать не будет.")
            .setPositiveButton("Запустить") { _, _ -> HtSender.start(this, 0, null) }.setNegativeButton("Отмена", null).show()
        h.postDelayed({ build() }, 600)
    }

    /** Снимать звук других приложений Android разрешает только с доступом к «микрофону». */
    private val micForSource = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) askProjection() else { say("Без этого разрешения звук не снять — запускаю только для калибровки"); HtSender.start(this, 0, null); h.postDelayed({ build() }, 600) }
    }

    private fun askProjection() = runCatching {
        projection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent())
    }.onFailure { HtSender.start(this, 0, null); h.postDelayed({ build() }, 600) }

    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startCalib() else say("Нужен доступ к микрофону") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(32)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(ContextCompat.getColor(context, R.color.bg)); addView(root) })
        build()
    }

    override fun onResume() {
        super.onResume()
        HtSender.onChange = { runOnUiThread { build() } }
        h.post(tick)
    }

    override fun onPause() {
        super.onPause()
        HtSender.onChange = null
        h.removeCallbacks(tick)
    }

    override fun onDestroy() { calib?.cancel(); super.onDestroy() }

    private val tick = object : Runnable {
        override fun run() { status?.text = statusText(); spkStatus?.text = HtSpeaker.status; h.postDelayed(this, 2000) }
    }

    private var status: TextView? = null
    private var spkStatus: TextView? = null

    // ---------------- экран ----------------

    private fun build() {
        val focus = currentFocus?.id
        root.removeAllViews()
        root.addView(text("Домашний кинотеатр", 26f, true).apply { setPadding(0, 0, 0, dp(4)) })
        root.addView(text("Несколько колонок по Wi‑Fi, калибровка микрофоном телефона и план комнаты", 14f, false, true))

        // источник
        section("Источник звука — этот ТВ")
        card().apply {
            status = text(statusText(), 14f, false, true).also { addView(it) }
            if (Build.VERSION.SDK_INT < 29) addView(text("Снимать звук плеера можно с Android 10. Здесь можно включить источник без звука — для калибровки.", 13f, false, true))
            addView(button(if (HtSender.running) "Выключить" else "Включить") {
                if (HtSender.running) { HtSender.stop(this@HomeTheaterActivity); h.postDelayed({ build() }, 400) }
                else if (Build.VERSION.SDK_INT >= 29) {
                    if (ContextCompat.checkSelfPermission(this@HomeTheaterActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) askProjection()
                    else micForSource.launch(Manifest.permission.RECORD_AUDIO)
                }
                else { HtSender.start(this@HomeTheaterActivity, 0, null); h.postDelayed({ build() }, 600) }
            })
            addView(text("Звук самого ТВ убавьте пультом до нуля — иначе он будет раньше колонок.", 13f, false, true))
            addView(toggle("Ночной режим", "Тихие сцены громче, взрывы тише — можно смотреть, не будя соседей", Ht.night(context)) { Ht.setNight(context, it) })
            addView(toggle("Чёткие диалоги", "Голос громче и разборчивее, остальное чуть тише", Ht.dialog(context)) { Ht.setDialog(context, it) })
        }

        // колонки
        section("Колонки")
        card().apply {
            val list = Ht.all(context)
            if (list.isEmpty()) addView(text("Пока нет. На телефоне, планшете или старом устройстве откройте Kino → Ещё → Домашний кинотеатр → «Это устройство — колонка». Или прошейте ESP32 с усилителем (HomeSpeaker_ESP32.ino).", 14f, false, true))
            for (s in list) {
                val on = HtSender.online[s.id]
                val sub = buildString {
                    append(Ht.roleName(s.role))
                    append(if (on != null) " · на связи" else if (HtSender.running) " · нет связи" else "")
                    if (s.muted) append(" · без звука")
                    val g = s.gainDb + s.calGainDb; if (g != 0f) append(" · ${"%+.1f".format(g)} дБ")
                    val dl = s.delayMs + s.calDelayMs; if (dl != 0f) append(" · +${"%.0f".format(dl)} мс")
                    if (s.eq.any { it != 0f }) append(" · EQ")
                }
                addView(row(s.name, sub) { speakerMenu(s) })
            }
        }

        // эта колонка
        section("Это устройство — колонка")
        card().apply {
            addView(toggle("Играть звук кинотеатра", "Имя: ${HtSpeaker.name(context)}", HtSpeaker.running) { on ->
                if (on) HtSpeaker.start(context) else HtSpeaker.stop(context)
                h.postDelayed({ build() }, 400)
            })
            spkStatus = text(HtSpeaker.status, 13f, false, true).also { addView(it) }
            addView(row("Имя колонки", HtSpeaker.name(context)) {
                input("Имя колонки", HtSpeaker.name(this@HomeTheaterActivity), false) { HtSpeaker.setName(this@HomeTheaterActivity, it); build() }
            })
        }

        // калибровка
        section("Калибровка")
        card().apply {
            addView(text("Сядьте на место зрителя с телефоном, включите на ТВ источник и нажмите кнопку. Каждая колонка по очереди издаст короткий звук — " +
                "телефон подберёт задержку, громкость и эквалайзер. Потом можно сделать ещё 3 замера рядом (влево, вправо, вперёд) — получится план комнаты.", 14f, false, true))
            addView(button("Калибровать с этого телефона") {
                if (ContextCompat.checkSelfPermission(this@HomeTheaterActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startCalib()
                else mic.launch(Manifest.permission.RECORD_AUDIO)
            })
            addView(row("Сбросить калибровку", "Задержки, громкость и эквалайзер из замеров") {
                for (s in Ht.all(context)) { s.calDelayMs = 0f; s.calGainDb = 0f; s.eq = FloatArray(Dsp.BANDS.size); s.x = Double.NaN; s.y = Double.NaN; Ht.save(context, s) }
                build()
            })
        }

        // план
        section("План комнаты")
        card().apply {
            val (w, l) = Ht.room(context)
            addView(RoomPlanView(context).apply { speakers = Ht.all(context); roomW = w; roomL = l })
            val rt = Ht.rt60(context)
            if (rt > 0) addView(text("Гулкость (RT60): ${"%.2f".format(rt)} с — " + when { rt < 0.3 -> "сухая комната, хорошо для кино"; rt < 0.6 -> "обычная"; else -> "гулкая: помогут ковёр, шторы, мягкая мебель" }, 14f, false, true))
            addView(row("Размер комнаты", if (w > 0) "${"%.1f".format(w)} × ${"%.1f".format(l)} м" else "не задан — для рамки на плане") {
                input("Ширина × длина, м (например 4 5.5)", if (w > 0) "$w $l" else "", false) { t ->
                    val n = t.replace(',', '.').split(Regex("[^0-9.]+")).mapNotNull { it.toFloatOrNull() }
                    if (n.size >= 2) { Ht.setRoom(this@HomeTheaterActivity, n[0], n[1]); build() }
                }
            })
        }

        // синхронизация
        section("Синхронизация")
        card().apply {
            val lats = listOf(80, 120, 150, 200, 300, 400)
            addView(row("Буфер Wi‑Fi", "${Ht.latencyMs(context)} мс · больше — надёжнее при плохом Wi‑Fi") {
                MaterialAlertDialogBuilder(this@HomeTheaterActivity).setTitle("Буфер Wi‑Fi")
                    .setSingleChoiceItems(lats.map { "$it мс" + if (it == 150) " (обычно)" else "" }.toTypedArray(), lats.indexOf(Ht.latencyMs(this@HomeTheaterActivity))) { d, i ->
                        Ht.setLatency(this@HomeTheaterActivity, lats[i]); d.dismiss(); build()
                    }.show()
            })
            val lips = listOf(-200, -150, -100, -60, -30, 0, 30, 60, 100, 150, 200)
            addView(row("Звук и картинка", "сдвиг ${"%+d".format(Ht.lipMs(context))} мс · плеер Kino сам задерживает картинку под колонки") {
                MaterialAlertDialogBuilder(this@HomeTheaterActivity).setTitle("Звук раньше (−) или позже (+)")
                    .setSingleChoiceItems(lips.map { "%+d мс".format(it) }.toTypedArray(), lips.indexOf(Ht.lipMs(this@HomeTheaterActivity))) { d, i ->
                        Ht.setLip(this@HomeTheaterActivity, lips[i]); d.dismiss(); build()
                    }.show()
            })
        }

        root.addView(text("Звук берётся из плеера Kino и других приложений, которые разрешают запись звука. Обычное стерео раскладывается на центр, тыл и сабвуфер автоматически.", 12f, false, true).apply { setPadding(dp(4), dp(18), dp(4), 0) })
        focus?.let { root.findViewById<View>(it)?.requestFocus() }
    }

    private fun statusText() = when {
        !HtSender.running -> "Выключен"
        HtSender.capturing -> "Работает · звук снимается · колонок на связи: ${HtSender.online.size}"
        else -> "Работает без звука (только калибровка) · колонок на связи: ${HtSender.online.size}"
    }

    // ---------------- колонка ----------------

    private fun speakerMenu(s: Ht.Spk) {
        val items = arrayOf(
            "Роль: ${Ht.roleName(s.role)}",
            "Громкость: ${"%+.1f".format(s.gainDb)} дБ (калибровка ${"%+.1f".format(s.calGainDb)})",
            "Задержка: +${"%.0f".format(s.delayMs)} мс (калибровка +${"%.1f".format(s.calDelayMs)})",
            if (s.muted) "Включить звук" else "Без звука",
            "Проверить звук",
            "Переименовать",
            "Забыть колонку"
        )
        MaterialAlertDialogBuilder(this).setTitle(s.name).setItems(items) { _, w ->
            when (w) {
                0 -> MaterialAlertDialogBuilder(this).setTitle("Роль").setSingleChoiceItems(Ht.ROLES.map { it.second }.toTypedArray(), Ht.ROLES.indexOfFirst { it.first == s.role }) { d, i ->
                    s.role = Ht.ROLES[i].first; Ht.save(this, s); d.dismiss(); build()
                }.show()
                1 -> pickNum("Громкость, дБ", (-15..6).map { it.toFloat() }, s.gainDb) { s.gainDb = it; Ht.save(this, s); build() }
                2 -> pickNum("Задержка, мс", listOf(0f, 5f, 10f, 20f, 30f, 50f, 75f, 100f, 150f, 200f), s.delayMs) { s.delayMs = it; Ht.save(this, s); build() }
                3 -> { s.muted = !s.muted; Ht.save(this, s); build() }
                4 -> if (HtSender.test(s.id)?.let { it > 0 } == true) say("Сейчас прозвучит «${s.name}»") else say("Включите источник и проверьте, что колонка на связи")
                5 -> input("Имя", s.name, false) { s.name = it; Ht.save(this, s); build() }
                6 -> { Ht.forget(this, s.id); build() }
            }
        }.show()
    }

    // ---------------- калибровка ----------------

    private fun startCalib() {
        val msg = text("Подготовка…", 15f, false).apply { setPadding(dp(24), dp(16), dp(24), dp(8)) }
        calibDialog = MaterialAlertDialogBuilder(this).setTitle("Калибровка").setView(msg).setCancelable(false)
            .setNegativeButton("Отмена") { _, _ -> calib?.cancel() }.show()
        calib = HtCalib(this, object : HtCalib.Ui {
            override fun step(text: String) = runOnUiThread { msg.text = text }
            override fun move(text: String, ok: () -> Unit, skip: () -> Unit) = runOnUiThread {
                MaterialAlertDialogBuilder(this@HomeTheaterActivity).setTitle("План комнаты").setMessage(text).setCancelable(false)
                    .setPositiveButton("Готово, замерить") { _, _ -> ok() }
                    .setNegativeButton("Пропустить") { _, _ -> skip() }.show()
                Unit
            }
            override fun done(report: String) = runOnUiThread {
                calibDialog?.dismiss()
                MaterialAlertDialogBuilder(this@HomeTheaterActivity).setTitle("Готово ✓").setMessage(report).setPositiveButton("ОК", null).show()
                h.postDelayed({ build() }, 500)
                Unit
            }
            override fun fail(text: String) = runOnUiThread {
                calibDialog?.dismiss()
                MaterialAlertDialogBuilder(this@HomeTheaterActivity).setTitle("Не получилось").setMessage(text).setPositiveButton("ОК", null).show()
                Unit
            }
        }).also { it.run() }
    }

    // ---------------- элементы ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun say(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    private fun text(s: String, size: Float, bold: Boolean, dim: Boolean = false) = TextView(this).apply {
        text = s; textSize = size
        setTextColor(ContextCompat.getColor(context, if (dim) R.color.text2 else R.color.text))
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    private fun section(t: String) = root.addView(text(t.uppercase(), 12f, true, true).apply { letterSpacing = 0.08f; setPadding(dp(8), dp(22), 0, dp(8)) })

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.bg_group)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        root.addView(this)
    }

    private fun row(title: String, sub: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        id = View.generateViewId()
        background = ContextCompat.getDrawable(context, R.drawable.bg_row)
        isFocusable = true; isClickable = true
        setPadding(dp(8), dp(10), dp(8), dp(10))
        addView(text(title, 16f, false).apply { setPadding(0, 0, 0, 0) })
        addView(text(sub, 13f, false, true).apply { setPadding(0, dp(2), 0, 0) })
        setOnClickListener { onClick() }
    }

    private fun toggle(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) = row((if (on) "✓  " else "○  ") + title, sub) { onChange(!on); build() }

    private fun button(t: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = t; isAllCaps = false; id = View.generateViewId()
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
    }

    private fun input(title: String, value: String, numeric: Boolean, done: (String) -> Unit) {
        val et = EditText(this).apply { setText(value); setSingleLine(); if (numeric) inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE); gravity = Gravity.START }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> et.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun pickNum(title: String, values: List<Float>, cur: Float, done: (Float) -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title)
            .setSingleChoiceItems(values.map { if (it == 0f) "0" else "%+.0f".format(it) }.toTypedArray(), values.indexOfFirst { it == cur }) { d, i -> done(values[i]); d.dismiss() }
            .show()
    }
}
