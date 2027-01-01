package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator

/**
 * Общий вид приложений: цветная плитка со значком слева у пунктов, переключатель, появление страницы.
 * Значок подбирается по русскому названию пункта (L.src находит его и на другом языке) — новые пункты получают значок сами.
 */
object Look {
    private const val RED = 0xFFFF1744.toInt()
    private const val BLUE = 0xFF3D8BFF.toInt()
    private const val CYAN = 0xFF1FB6D9.toInt()
    private const val GREEN = 0xFF2FB36A.toInt()
    private const val ORANGE = 0xFFFF8A1F.toInt()
    private const val VIOLET = 0xFF8A5BFF.toInt()
    private const val PINK = 0xFFFF4F8B.toInt()
    private const val GRAY = 0xFF77809A.toInt()

    private class Rule(val keys: List<String>, val icon: Int, val color: Int)
    private fun r(icon: Int, color: Int, vararg keys: String) = Rule(keys.toList(), icon, color)

    /** Порядок важен: срабатывает первое совпадение. */
    private val rules by lazy { listOf(
        r(R.drawable.lk_bug, ORANGE, "ошибк"),
        r(R.drawable.lk_power, RED, "выключить пульт", "остановить и выйти", "принудительн", "выключить через", "выключить устройство", "отключиться"),
        r(R.drawable.lk_delete, RED, "удалить", "очистить список"),
        r(R.drawable.lk_block, GRAY, "скрыть", "скрыт", "скрывать", "убрать", "забыть"),
        r(R.drawable.lk_cloud, CYAN, "облачн", "облако"),
        r(R.drawable.lk_globe, BLUE, "язык /", "язык"),
        r(R.drawable.lk_link, BLUE, "адрес", "открыть ссылку"),
        r(R.drawable.lk_star, ORANGE, "бета-верс"),
        r(R.drawable.lk_apps, VIOLET, "приложения автора", "автор и другие"),
        r(R.drawable.lk_refresh, GREEN, "обновить", "обновлен", "автообновл", "искать снова", "проверить", "сбросить", "как было", "вернуть"),
        r(R.drawable.lk_info, GRAY, "версия", "сведения", "состояние", "безопасный режим"),
        r(R.drawable.lk_lock, PINK, "замок", "pin", "какие приложения закрыть", "безопасност"),
        r(R.drawable.lk_people, VIOLET, "каким приложениям"),
        r(R.drawable.lk_link, ORANGE, "кабел"),
        r(R.drawable.lk_mic, PINK, "микрофон", "голос"),
        r(R.drawable.lk_bluetooth, BLUE, "bluetooth"),
        r(R.drawable.lk_gamepad, GREEN, "игра", "игры", "игре"),
        r(R.drawable.lk_send, BLUE, "автоотправка", "отправить", "поделиться"),
        r(R.drawable.lk_download, GREEN, "принять управление", "приём", "принят", "восстановить", "загрузки"),
        r(R.drawable.lk_upload, BLUE, "резервная копия", "сохранить"),
        r(R.drawable.lk_bars, PINK, "спектр", "эффект", "осциллограф"),
        r(R.drawable.lk_sleep, VIOLET, "таймер", "через ", "заставк", "таймер сна"),
        r(R.drawable.lk_history, VIOLET, "недавн", "продолжить", "история", "автозапуск"),
        r(R.drawable.lk_tv, RED, "iptv", "телепрограмм", "канал", "android-устройство", "главный экран", "плейлист"),
        r(R.drawable.lk_play_circle, RED, "kino", "видео", "youtube", "ролики"),
        r(R.drawable.lk_subtitles, CYAN, "субтитр"),
        r(R.drawable.lk_sun, ORANGE, "яркость"),
        r(R.drawable.lk_palette, PINK, "цвет"),
        r(R.drawable.lk_text, CYAN, "размер", "написать текст", "мелкий", "крупный"),
        r(R.drawable.lk_image, GREEN, "^фон", "ракурс", "обои", "картинк", "фото", "посмотреть"),
        r(R.drawable.lk_speed, ORANGE, "анимац", "скорость", "ускорение", "кадров", "задержк", "облегчённ", "память"),
        r(R.drawable.lk_aspect_ratio, CYAN, "разрешение", "формат кадра", "обрезка", "курсор на"),
        r(R.drawable.lk_keyboard, BLUE, "кнопк", "клавиатур", "нажатие"),
        r(R.drawable.lk_mouse, CYAN, "курсор", "мыш", "прокрутк", "касани", "вибрац", "трекпад", "управление"),
        r(R.drawable.lk_volume, PINK, "звук", "громкост"),
        r(R.drawable.lk_wifi, GREEN, "wi‑fi", "wi-fi", "сеть", "соединение"),
        r(R.drawable.lk_computer, VIOLET, "компьютер"),
        r(R.drawable.lk_phone, GREEN, "телефон", "показать меня", "сопрячь"),
        r(R.drawable.lk_home, RED, "домой"),
        r(R.drawable.lk_rotate, VIOLET, "переместить"),
        r(R.drawable.lk_edit, BLUE, "переименовать", "изменить", "вручную"),
        r(R.drawable.lk_add, GREEN, "добавить", "новая строка", "новое устройство", "+ "),
        r(R.drawable.lk_folder, ORANGE, "папк", "файл", "накопител"),
        r(R.drawable.lk_list, CYAN, "строк", "рядов", "группы", "группа"),
        r(R.drawable.lk_apps, VIOLET, "приложени"),
        r(R.drawable.lk_tune, GRAY, "режим", "качество", "настро", "внешний вид", "буфер"),
        r(R.drawable.lk_phone, GRAY, "устройств"),
        r(R.drawable.lk_share, BLUE, "github", "telegram"),
        r(R.drawable.lk_file_open, CYAN, "скопир", "открыть"),
    ) }

    private fun find(title: String): Rule? {
        val s = L.src(title.trim()).lowercase()
        return rules.firstOrNull { x -> x.keys.any { if (it[0] == '^') s.startsWith(it.substring(1)) else s.contains(it) } }
    }

    /** Плитка по названию; null — подходящего значка нет. */
    fun tile(ctx: Context, title: String, sizeDp: Float = 36f): Drawable? = find(title)?.let { Tile(ctx, it.icon, it.color, sizeDp) }
    fun tileOr(ctx: Context, title: String, sizeDp: Float = 36f): Drawable = tile(ctx, title, sizeDp) ?: Tile(ctx, R.drawable.lk_tune, GRAY, sizeDp)
    fun phone(ctx: Context): Drawable = Tile(ctx, R.drawable.lk_phone, GREEN, 36f)
    fun bt(ctx: Context): Drawable = Tile(ctx, R.drawable.lk_bluetooth, BLUE, 36f)
    fun computer(ctx: Context): Drawable = Tile(ctx, R.drawable.lk_computer, VIOLET, 36f)
    fun file(ctx: Context, image: Boolean, video: Boolean): Drawable = when {
        image -> Tile(ctx, R.drawable.lk_image, GREEN, 36f)
        video -> Tile(ctx, R.drawable.lk_play_circle, RED, 36f)
        else -> Tile(ctx, R.drawable.lk_folder, ORANGE, 36f)
    }

    private fun mix(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) * (1 - k) + Color.red(b) * k).toInt(), (Color.green(a) * (1 - k) + Color.green(b) * k).toInt(), (Color.blue(a) * (1 - k) + Color.blue(b) * k).toInt())

    /** Цветная плитка с переливом, как в настройках Kino. */
    private class Tile(ctx: Context, icon: Int, private val color: Int, sizeDp: Float) : Drawable() {
        private val px = (sizeDp * ctx.resources.displayMetrics.density + 0.5f).toInt()
        private val glyph = ctx.resources.getDrawable(icon, null).mutate()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        override fun onBoundsChange(b: android.graphics.Rect) {
            box.set(b)
            p.shader = LinearGradient(box.left, box.top, box.right, box.bottom, mix(color, Color.WHITE, 0.18f), mix(color, 0xFFB721FF.toInt(), 0.45f), Shader.TileMode.CLAMP)
            val m = (b.width() * 0.22f).toInt()
            glyph.setBounds(b.left + m, b.top + m, b.right - m, b.bottom - m)
        }
        override fun draw(c: Canvas) {
            c.drawRoundRect(box, box.width() * 0.3f, box.width() * 0.3f, p)
            glyph.draw(c)
        }
        override fun getIntrinsicWidth() = px
        override fun getIntrinsicHeight() = px
        override fun setAlpha(a: Int) { p.alpha = a; glyph.alpha = a }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Переключатель вместо слов «Вкл / Выкл». */
    class Toggle(ctx: Context, private val on: Boolean, private val accent: Int) : Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val b = RectF(bounds)
            p.color = if (on) accent else 0x33FFFFFF
            c.drawRoundRect(b, b.height() / 2, b.height() / 2, p)
            p.color = if (on) onAccent(accent) else 0xCCFFFFFF.toInt()
            val r = b.height() / 2 - 4 * d
            c.drawCircle(if (on) b.right - b.height() / 2 else b.left + b.height() / 2, b.centerY(), r, p)
        }
        override fun getIntrinsicWidth() = (46 * d).toInt()
        override fun getIntrinsicHeight() = (26 * d).toInt()
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Цвет надписи поверх акцента: на светлом (белый, жёлтый, лайм) — тёмный. */
    fun onAccent(a: Int): Int = if (Color.red(a) * 0.3f + Color.green(a) * 0.59f + Color.blue(a) * 0.11f > 170) 0xFF121419.toInt() else Color.WHITE

    /** «Вкл»/«выкл.» → true/false, иначе null. */
    fun onOff(value: String): Boolean? = when (L.src(value.trim()).lowercase().trimEnd('.')) { "вкл" -> true; "выкл" -> false; else -> null }

    private val seen = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Activity, Boolean>())

    /** Первое появление страницы: блоки всплывают по очереди; при обновлении той же страницы — без анимации. */
    fun appear(act: Activity, root: ViewGroup) {
        if (!seen.add(act)) return
        val d = act.resources.displayMetrics.density
        root.post {
            val ease = PathInterpolator(0.2f, 0f, 0f, 1f)
            for (i in 0 until minOf(root.childCount, 14)) {
                val v: View = root.getChildAt(i)
                v.alpha = 0f
                v.translationY = 18 * d
                v.animate().alpha(1f).translationY(0f).setStartDelay(i * 35L).setDuration(340).setInterpolator(ease).start()
            }
        }
    }
}
