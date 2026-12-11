package com.kino.app.ui

import android.app.Activity
import android.widget.ImageView
import com.google.android.material.snackbar.Snackbar
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount

/**
 * 👍 👎 🔖 одного ролика — как в YouTube: нажатая кнопка подпрыгивает, вспыхивает и становится красной,
 * повторное нажатие снимает отметку. Kino помнит отметки само и, если вы вошли, сверяет их с аккаунтом.
 * Значок «не нравится» — тот же палец, перевёрнутый (у вью уже стоит поворот).
 */
class YtActions(private val a: Activity, private val v: YouTube.Vid) {
    var like: ImageView? = null
    var dislike: ImageView? = null
    var save: ImageView? = null

    /** [sync] — сверить с аккаунтом (в ленте не нужно: запрос на каждую карточку). */
    fun bind(like: ImageView?, dislike: ImageView?, save: ImageView?, sync: Boolean = true): YtActions {
        this.like = like; this.dislike = dislike; this.save = save
        like?.setOnClickListener { rate(if (YtStore.rating(a, v.url) == 1) 0 else 1) }
        dislike?.setOnClickListener { rate(if (YtStore.rating(a, v.url) == -1) 0 else -1) }
        save?.setOnClickListener { toggleSave() }
        save?.setOnLongClickListener { YtSave.show(a, v); true }
        paint()
        if (sync) sync()
        return this
    }

    fun paint() {
        val r = YtStore.rating(a, v.url)
        like?.let { it.setImageResource(if (r == 1) R.drawable.ic_thumb_up else R.drawable.ic_yt_like); it.setColorFilter(if (r == 1) RED else WHITE) }
        dislike?.let { it.setImageResource(if (r == -1) R.drawable.ic_thumb_up else R.drawable.ic_yt_like); it.setColorFilter(if (r == -1) RED else WHITE) }
        val s = YtStore.saved(a, v.url)
        save?.let { it.setImageResource(if (s) R.drawable.ic_bookmark else R.drawable.ic_yt_save); it.setColorFilter(if (s) RED else WHITE) }
    }

    /** 1 — нравится, -1 — не нравится, 0 — снять. */
    fun rate(r: Int) {
        YtStore.setRating(a, v.url, r)
        paint()
        (if (r == 1) like else if (r == -1) dislike else null)?.let { YtSheet.pop(it, true) }
        val id = YouTube.videoId(v.url) ?: return
        if (!YtAccount.signedIn()) return
        Thread { runCatching { YtAccount.rate(id, when (r) { 1 -> "like"; -1 -> "dislike"; else -> "removelike" }) }
            .onFailure { e -> android.util.Log.w("KinoYT", "rate failed", e); fail("Отметка не сохранилась в YouTube: ${e.message}") } }.start()
    }

    /** 🔖: «Смотреть позже» и подсказка «Изменить» (долгое нажатие — сразу «Сохранить в…»). */
    fun toggleSave() {
        val was = YtStore.saved(a, v.url)
        if (was && !YtStore.isLater(a, v.url)) { YtSave.show(a, v); return }   // лежит в своём плейлисте — выбрать, откуда убрать
        val now = YtStore.toggleLater(a, v)
        paint()
        // и в «Смотреть позже» аккаунта YouTube
        YouTube.videoId(v.url)?.takeIf { YtAccount.signedIn() }?.let { id ->
            Thread { runCatching { YtAccount.watchLater(id, now) }
                .onFailure { e -> android.util.Log.w("KinoYT", "later failed", e); fail("«Смотреть позже» не сохранилось в YouTube: ${e.message}") } }.start()
        }
        save?.let { if (now) YtSheet.pop(it, true) }
        val root = a.findViewById<android.view.View>(android.R.id.content)
        Snackbar.make(root, if (now) "Сохранено в «Смотреть позже»" else "Удалено из «Смотреть позже»", Snackbar.LENGTH_LONG)
            .setAction("Изменить") { YtSave.show(a, v) }.setActionTextColor(0xFF3EA6FF.toInt()).show()
    }

    /** Вошли в аккаунт — узнать, как отмечен ролик там (например, лайкнули в настоящем YouTube). */
    private fun sync() {
        val id = YouTube.videoId(v.url) ?: return
        if (!YtAccount.signedIn()) return
        Thread {
            val st = runCatching { YtAccount.likeStatus(id) }.getOrNull() ?: return@Thread
            a.runOnUiThread {
                if (a.isFinishing || st == YtStore.rating(a, v.url)) return@runOnUiThread
                YtStore.setRating(a, v.url, st); paint()
            }
        }.start()
    }

    private fun fail(msg: String) = a.runOnUiThread { if (!a.isFinishing) android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_LONG).show() }

    companion object {
        const val RED = 0xFFFF0033.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
