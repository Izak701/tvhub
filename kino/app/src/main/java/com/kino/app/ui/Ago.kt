package com.kino.app.ui

/** «5 мин назад», «вчера», «3 дня назад» — по-русски, даже если система на английском. */
object Ago {
    private fun plural(n: Long, one: String, few: String, many: String): String {
        val m10 = n % 10; val m100 = n % 100
        return when { m10 == 1L && m100 != 11L -> one; m10 in 2..4 && m100 !in 12..14 -> few; else -> many }
    }

    fun ru(t: Long, now: Long = System.currentTimeMillis()): String {
        if (t <= 0) return ""
        val d = (now - t).coerceAtLeast(0) / 1000
        return when {
            d < 60 -> "только что"
            d < 3600 -> (d / 60).let { "$it ${plural(it, "минуту", "минуты", "минут")} назад" }
            d < 86400 -> (d / 3600).let { "$it ${plural(it, "час", "часа", "часов")} назад" }
            d < 2 * 86400 -> "вчера"
            d < 30 * 86400 -> (d / 86400).let { "$it ${plural(it, "день", "дня", "дней")} назад" }
            d < 365 * 86400 -> (d / (30 * 86400)).let { "$it ${plural(it, "месяц", "месяца", "месяцев")} назад" }
            else -> (d / (365 * 86400)).let { "$it ${plural(it, "год", "года", "лет")} назад" }
        }
    }
}
