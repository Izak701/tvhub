package com.example.tvlauncher.spectrum

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.reflect.KMutableProperty0

/** Все настройки. Храним в SharedPreferences, читаем на лету (рисование и анализ берут значения каждый кадр). */
class Cfg(ctx: Context) {
    private val p = ctx.getSharedPreferences("spectrum_cfg", Context.MODE_PRIVATE)

    // ---------- эффект и вид ----------
    var mode = 0            // см. Modes
    var bars = 48           // 8…128
    var gap = 25            // % промежутка между столбцами
    var round = 60          // скругление, %
    var lineWidth = 3       // dp
    var reflection = true
    var peaks = true
    var peakFall = 50       // скорость падения «шапок», 1…100
    var glow = 40           // свечение, 0…100
    var palette = 0         // см. Palette
    var colorMode = 0       // 0 — по ширине, 1 — по высоте, 2 — по громкости
    var hueSpeed = 0        // перелив цветов, 0…100
    var brightness = 100    // 20…200 (больше 100 — ярче палитры, к белому)
    var background = 1      // 0 — чёрный, 1 — тёмный градиент, 2 — подсветка палитрой
    var beatFlash = true    // вспышка фона на ударных
    var rotation = 20       // вращение «Круга», 0…100
    var scale = 85          // высота эффекта, 30…100 %

    // ---------- звук ----------
    var source = 0          // 0 — микрофон, 1 — звук устройства, 2 — микрофон телефона по Wi‑Fi
    var remoteHost = ""     // IP телефона для «по Wi‑Fi» (пусто — найти автоматически)
    var micType = 0         // 0 — без обработки, 1 — обычный, 2 — распознавание речи
    var gain = 0            // −20…+40 дБ
    var agc = true          // автоусиление
    var range = 45          // динамический диапазон, 30…90 дБ
    var silence = -80       // порог тишины, −100…−40 дБ
    var fMin = 30           // Гц
    var fMax = 16000        // Гц
    var tilt = 3            // наклон, дБ/октаву (0…6)
    var rise = 70           // скорость подъёма, 1…100
    var fall = 35           // скорость спада, 1…100
    var spread = 1          // сглаживание между соседними полосами, 0…3
    var detail = 1          // 0 — быстро (1024), 1 — норма (2048), 2 — детально (4096)

    // ---------- экран ----------
    var fps = 1             // 0 — 30, 1 — 60, 2 — без ограничения
    var showFps = false
    var orientation = 0     // 0 — авто, 1 — альбомная, 2 — портретная
    var hint = true
    var autoUpdate = true
    var perMode = true      // свои настройки вида у каждого эффекта

    // ---------- цветомузыка ESP32 ----------
    var ledOn = false       // слать полосы на ленту
    var ledHost = ""        // IP ESP32 (пусто — всем в сети)
    var ledGain = 100       // яркость ленты от звука, 20…200 %

    init { load() }

    /** Был ли выбор источника сохранён (для автоподстановки на устройствах без микрофона). */
    fun hasSource() = p.contains("source")

    fun load() {
        mode = p.getInt("mode", mode); bars = p.getInt("bars", bars); gap = p.getInt("gap", gap)
        round = p.getInt("round", round); lineWidth = p.getInt("lineWidth", lineWidth)
        reflection = p.getBoolean("reflection", reflection); peaks = p.getBoolean("peaks", peaks)
        peakFall = p.getInt("peakFall", peakFall); glow = p.getInt("glow", glow); palette = p.getInt("palette", palette)
        colorMode = p.getInt("colorMode", colorMode); hueSpeed = p.getInt("hueSpeed", hueSpeed)
        brightness = p.getInt("brightness", brightness); background = p.getInt("background", background)
        beatFlash = p.getBoolean("beatFlash", beatFlash); rotation = p.getInt("rotation", rotation)
        scale = p.getInt("scale", scale)
        remoteHost = p.getString("remoteHost", remoteHost) ?: ""
        source = p.getInt("source", source); micType = p.getInt("micType", micType); gain = p.getInt("gain", gain)
        agc = p.getBoolean("agc", agc); range = p.getInt("range", range); silence = p.getInt("silence", silence)
        fMin = p.getInt("fMin", fMin); fMax = p.getInt("fMax", fMax); tilt = p.getInt("tilt", tilt)
        rise = p.getInt("rise", rise); fall = p.getInt("fall", fall); spread = p.getInt("spread", spread)
        detail = p.getInt("detail", detail)
        fps = p.getInt("fps", fps); showFps = p.getBoolean("showFps", showFps)
        orientation = p.getInt("orientation", orientation); hint = p.getBoolean("hint", hint)
        autoUpdate = p.getBoolean("autoUpdate", autoUpdate)
        perMode = p.getBoolean("perMode", perMode)
        ledOn = p.getBoolean("ledOn", ledOn); ledHost = p.getString("ledHost", ledHost) ?: ""; ledGain = p.getInt("ledGain", ledGain)
    }

    fun save() {
        p.edit()
            .putInt("mode", mode).putInt("bars", bars).putInt("gap", gap).putInt("round", round)
            .putInt("lineWidth", lineWidth).putBoolean("reflection", reflection).putBoolean("peaks", peaks)
            .putInt("peakFall", peakFall).putInt("glow", glow).putInt("palette", palette).putInt("colorMode", colorMode)
            .putInt("hueSpeed", hueSpeed).putInt("brightness", brightness).putInt("background", background)
            .putBoolean("beatFlash", beatFlash).putInt("rotation", rotation).putInt("scale", scale)
            .putString("remoteHost", remoteHost).putInt("source", source).putInt("micType", micType).putInt("gain", gain).putBoolean("agc", agc)
            .putInt("range", range).putInt("silence", silence).putInt("fMin", fMin).putInt("fMax", fMax)
            .putInt("tilt", tilt).putInt("rise", rise).putInt("fall", fall).putInt("spread", spread)
            .putInt("detail", detail)
            .putInt("fps", fps).putBoolean("showFps", showFps).putInt("orientation", orientation)
            .putBoolean("hint", hint).putBoolean("autoUpdate", autoUpdate).putBoolean("perMode", perMode)
            .putBoolean("ledOn", ledOn).putString("ledHost", ledHost).putInt("ledGain", ledGain)
            .apply()
        if (perMode) saveModeLook(mode)
    }

    fun reset() {
        val styles = p.getString("styles", null)
        p.edit().clear().apply()
        if (styles != null) p.edit().putString("styles", styles).apply()
        perMode = true
        val d = Defaults
        mode = d.mode; bars = d.bars; gap = d.gap; round = d.round; lineWidth = d.lineWidth; reflection = d.reflection
        peaks = d.peaks; peakFall = d.peakFall; glow = d.glow; palette = d.palette; colorMode = d.colorMode
        hueSpeed = d.hueSpeed; brightness = d.brightness; background = d.background; beatFlash = d.beatFlash
        rotation = d.rotation; scale = d.scale; source = d.source; remoteHost = ""; micType = d.micType; gain = d.gain; agc = d.agc
        range = d.range; silence = d.silence; fMin = d.fMin; fMax = d.fMax; tilt = d.tilt; rise = d.rise
        fall = d.fall; spread = d.spread; detail = d.detail; fps = d.fps; showFps = d.showFps
        orientation = d.orientation; hint = d.hint; autoUpdate = d.autoUpdate
        save()
    }

    private object Defaults {
        const val mode = 0; const val bars = 48; const val gap = 25; const val round = 60; const val lineWidth = 3
        const val reflection = true; const val peaks = true; const val peakFall = 50; const val glow = 40
        const val palette = 0; const val colorMode = 0; const val hueSpeed = 0; const val brightness = 100
        const val background = 1; const val beatFlash = true; const val rotation = 20; const val scale = 85
        const val source = 0; const val micType = 0; const val gain = 0; const val agc = true; const val range = 45
        const val silence = -80; const val fMin = 30; const val fMax = 16000; const val tilt = 3; const val rise = 70
        const val fall = 35; const val spread = 1; const val detail = 1; const val fps = 1; const val showFps = false
        const val orientation = 0; const val hint = true; const val autoUpdate = true
    }

    // ================= вид отдельно для каждого эффекта =================

    /** Настройки вида и движения (звук и экран общие для всех эффектов). */
    private fun lookInts(): List<Pair<String, KMutableProperty0<Int>>> = listOf(
        "bars" to ::bars, "gap" to ::gap, "round" to ::round, "lineWidth" to ::lineWidth, "peakFall" to ::peakFall,
        "glow" to ::glow, "palette" to ::palette, "colorMode" to ::colorMode, "hueSpeed" to ::hueSpeed,
        "brightness" to ::brightness, "background" to ::background, "rotation" to ::rotation, "scale" to ::scale,
        "rise" to ::rise, "fall" to ::fall, "spread" to ::spread
    )
    private fun lookBools(): List<Pair<String, KMutableProperty0<Boolean>>> = listOf(
        "reflection" to ::reflection, "peaks" to ::peaks, "beatFlash" to ::beatFlash
    )

    fun lookJson(): JSONObject = JSONObject().apply {
        lookInts().forEach { (k, prop) -> put(k, prop.get()) }
        lookBools().forEach { (k, prop) -> put(k, prop.get()) }
    }

    fun applyLook(o: JSONObject) {
        lookInts().forEach { (k, prop) -> if (o.has(k)) prop.set(o.optInt(k)) }
        lookBools().forEach { (k, prop) -> if (o.has(k)) prop.set(o.optBoolean(k)) }
    }

    private fun saveModeLook(m: Int) = p.edit().putString("look_$m", lookJson().toString()).apply()

    /** Сменить эффект: запомнить вид текущего и загрузить вид нового (если включено «своё для каждого»). */
    /** Показать эффект без сохранения (для заставки). */
    fun previewMode(m: Int) {
        if (m == mode || m < 0) return
        if (perMode) {
            val saved = p.getString("look_$m", null)
            mode = m
            if (saved != null) runCatching { applyLook(JSONObject(saved)) } else defaultLookFor(m)
        } else mode = m
    }

    fun selectMode(m: Int) {
        if (m == mode) return
        if (perMode) {
            saveModeLook(mode)
            val saved = p.getString("look_$m", null)
            mode = m
            if (saved != null) runCatching { applyLook(JSONObject(saved)) } else defaultLookFor(m)
        } else mode = m
        save()
    }

    /** Вернуть эффекту его исходный вид. */
    fun resetModeLook() {
        p.edit().remove("look_$mode").apply()
        defaultLookFor(mode)
        save()
    }

    /** Исходный вид эффекта — соответствующий готовый стиль. */
    private fun defaultLookFor(m: Int) {
        val preset = when (m) {
            Modes.BARS -> 0; Modes.MIRROR -> 1; Modes.LED -> 6; Modes.WAVE -> 5; Modes.CIRCLE -> 3
            Modes.SCOPE -> 4; Modes.PARTICLES -> 7; Modes.WATERFALL -> 8; else -> 0
        }
        applyPresetLook(preset)
    }

    // ================= «Мои стили» =================

    data class UserStyle(val name: String, val mode: Int, val look: JSONObject)

    fun userStyles(): List<UserStyle> = runCatching {
        val a = JSONArray(p.getString("styles", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { UserStyle(it.optString("name"), it.optInt("mode"), it.optJSONObject("look") ?: JSONObject()) } }
    }.getOrDefault(emptyList())

    private fun storeStyles(list: List<UserStyle>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name).put("mode", it.mode).put("look", it.look)) }
        p.edit().putString("styles", a.toString()).apply()
    }

    /** Сохранить текущий эффект и вид под именем (одноимённый заменяется). */
    fun saveStyle(name: String) {
        val list = userStyles().filter { it.name != name } + UserStyle(name, mode, lookJson())
        storeStyles(list)
    }

    fun deleteStyle(name: String) = storeStyles(userStyles().filter { it.name != name })

    fun applyStyle(st: UserStyle) {
        if (perMode) saveModeLook(mode)
        mode = st.mode
        applyLook(st.look)
        save()
    }

    // ================= готовые стили =================

    /** Готовый стиль: переключает на его эффект и задаёт вид (звук не трогает). */
    fun applyPreset(i: Int) {
        if (perMode) saveModeLook(mode)
        applyPresetLook(i)
        save()
    }

    private fun applyPresetLook(i: Int) {
        when (i) {
            0 -> { mode = Modes.BARS; bars = 48; gap = 25; round = 60; reflection = true; peaks = true; glow = 40; palette = 0; colorMode = 0; hueSpeed = 0; background = 1; rise = 70; fall = 35 }
            1 -> { mode = Modes.MIRROR; bars = 64; gap = 30; round = 100; reflection = false; peaks = false; glow = 80; palette = 1; colorMode = 0; hueSpeed = 30; background = 2; rise = 80; fall = 45 }
            2 -> { mode = Modes.BARS; bars = 32; gap = 15; round = 10; reflection = true; peaks = true; glow = 60; palette = 2; colorMode = 1; hueSpeed = 0; background = 1; rise = 85; fall = 30 }
            3 -> { mode = Modes.CIRCLE; bars = 72; gap = 35; round = 100; glow = 70; palette = 3; colorMode = 0; hueSpeed = 20; rotation = 25; background = 2; rise = 75; fall = 40 }
            4 -> { mode = Modes.SCOPE; lineWidth = 4; glow = 80; brightness = 140; palette = 9; colorMode = 0; hueSpeed = 10; background = 0; reflection = false; fall = 45 }
            5 -> { mode = Modes.WAVE; bars = 96; lineWidth = 3; glow = 50; palette = 5; colorMode = 0; hueSpeed = 5; background = 1; rise = 40; fall = 20; spread = 2 }
            6 -> { mode = Modes.LED; bars = 24; gap = 20; round = 20; peaks = true; glow = 30; palette = 6; colorMode = 1; background = 0; rise = 95; fall = 50 }
            7 -> { mode = Modes.PARTICLES; bars = 48; glow = 70; palette = 1; hueSpeed = 40; background = 2; rise = 90; fall = 40 }
            8 -> { mode = Modes.WATERFALL; bars = 96; palette = 7; background = 0; rise = 90; fall = 60 }
        }
    }

    companion object {
        val PRESETS = listOf("Классика", "Неон", "Огонь", "Круг", "Осциллограф", "Спокойный", "LED-табло", "Частицы", "Спектрограмма")
    }
}

object Modes {
    const val BARS = 0
    const val MIRROR = 1
    const val LED = 2
    const val WAVE = 3
    const val CIRCLE = 4
    const val SCOPE = 5
    const val PARTICLES = 6
    const val WATERFALL = 7
    val NAMES = listOf("Столбцы", "Зеркало", "LED", "Волна", "Круг", "Осциллограф", "Частицы", "Спектрограмма")
}
