package com.kino.app.player

import android.content.Context

/**
 * Отрезки видео: SponsorBlock (YouTube) и заставки сериалов. Для каждой категории — что делать,
 * как в SmartTube: пропускать сразу, спрашивать (кнопка «Пропустить»), только отметить на шкале, не показывать.
 */
object Segments {
    /** [sure] = false — догадка по одной серии: только предлагаем, сами не перематываем. */
    data class Seg(val start: Long, val end: Long, val cat: String, val sure: Boolean = true, /** отметка зрителя ([Marks]), по которой узнали */ val mark: String = "")

    const val AUTO = "auto"; const val ASK = "ask"; const val MARK = "mark"; const val OFF = "off"
    val MODES = listOf(AUTO to "Пропускать сразу", ASK to "Спрашивать (кнопка «Пропустить»)", MARK to "Только отметка на шкале", OFF to "Не показывать")

    /** категория → (название, цвет на шкале как в SponsorBlock/SmartTube, по умолчанию) */
    val CATS = linkedMapOf(
        "sponsor" to Triple("Реклама спонсора", 0xFF00D400.toInt(), AUTO),
        "selfpromo" to Triple("Самореклама", 0xFFFFFF00.toInt(), ASK),
        "interaction" to Triple("Просьба подписаться", 0xFFCC00FF.toInt(), ASK),
        "intro" to Triple("Заставка / вступление", 0xFF00FFFF.toInt(), ASK),
        "outro" to Triple("Концовка / титры", 0xFF0202ED.toInt(), ASK),
        "preview" to Triple("Превью / повтор", 0xFF008FD6.toInt(), MARK),
        "filler" to Triple("Отступление не по теме", 0xFF7300FF.toInt(), MARK),
        "music_offtopic" to Triple("Не музыка (в клипах)", 0xFFFF9900.toInt(), ASK)
    )

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun mode(c: Context, cat: String): String = prefs(c).getString("sb_$cat", null) ?: CATS[cat]?.third ?: MARK
    fun setMode(c: Context, cat: String, m: String) = prefs(c).edit().putString("sb_$cat", m).apply()
    /** Находим сами в сериалах, в SponsorBlock таких нет. */
    const val RECAP = "recap"; const val TEASER = "teaser"; const val AD = "ad"
    /** Только по отметке зрителя. */
    const val ENDING = "ending"; const val OTHER = "other"
    /** Что предлагаем выбрать после записи отметки. */
    val KINDS = listOf("intro" to "Вступление", ENDING to "Концовка", "outro" to "Титры", AD to "Реклама", OTHER to "Другое", RECAP to "Пересказ прошлых серий", TEASER to "Анонс следующей серии")
    fun name(cat: String) = when (cat) { RECAP -> "Пересказ прошлых серий"; TEASER -> "Анонс следующей серии"; AD -> "Реклама"; ENDING -> "Концовка"; OTHER -> "Отмеченное"; else -> CATS[cat]?.first ?: "вставка" }
    fun color(cat: String) = if (cat == AD) 0xFF00D400.toInt() else if (cat == RECAP || cat == TEASER) 0xFF008FD6.toInt() else if (cat == ENDING) 0xFF0202ED.toInt() else CATS[cat]?.second ?: 0xFFAAAAAA.toInt()
    /** «Пропускать сразу»: что сказать */
    fun skipped(cat: String) = when (cat) { "outro" -> "Титры пропущены"; RECAP -> "Пересказ пропущен"; TEASER -> "Анонс пропущен"; AD -> "Реклама пропущена"; ENDING -> "Концовка пропущена"; OTHER -> "Пропущено"; else -> "Заставка пропущена" }
    fun modeName(m: String) = MODES.firstOrNull { it.first == m }?.second ?: m
    /** категории, которые вообще запрашивать */
    fun wanted(c: Context) = CATS.keys.filter { mode(c, it) != OFF }

    /** Заставки сериалов на сайтах: спрашивать (по умолчанию) / пропускать сразу / выключено. */
    fun introMode(c: Context): String = prefs(c).getString("intro_mode", ASK) ?: ASK
    /** Реклама внутри фильмов и серий: узнанную по отметке пропускаем сразу (по умолчанию), догадку только предлагаем. */
    fun adMode(c: Context): String = prefs(c).getString("ad_mode", AUTO) ?: AUTO
}
