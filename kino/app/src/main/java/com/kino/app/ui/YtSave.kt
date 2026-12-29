package com.kino.app.ui

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount

/**
 * «Сохранить в плейлист» — как в YouTube: список с галочками («Смотреть позже», свои плейлисты,
 * плейлисты аккаунта) и «+ Новый плейлист» снизу. Телефон — панель снизу, ТВ — справа.
 */
object YtSave {
    fun show(a: Activity, v: YouTube.Vid) {
        val vid = YouTube.videoId(v.url)
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, YtSheet.dp(a, 4f), 0, YtSheet.dp(a, 16f)) }
        val d = YtSheet.show(a, "Сохранить в…", body, wrap = true)
        // строка как в YouTube: квадратик-галочка, название, серая подпись
        fun row(name: String, sub: String, checked: Boolean, click: (View) -> Unit): View {
            val dp = { x: Float -> YtSheet.dp(a, x) }
            val r = LinearLayout(a).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
                setPadding(dp(20f), dp(10f), dp(20f), dp(10f)); minimumHeight = dp(56f)
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.ColorDrawable(0x33FFFFFF))
                    addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(0x22FFFFFF))
                }
            }
            val box = ImageView(a).apply { setPadding(dp(2f), dp(2f), dp(2f), dp(2f)) }
            fun paint(on: Boolean) {
                r.tag = on
                box.setImageResource(if (on) R.drawable.ic_check else 0)
                box.setColorFilter(Color.BLACK)
                box.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(3f).toFloat()
                    if (on) setColor(Color.WHITE) else { setColor(Color.TRANSPARENT); setStroke(dp(2f), Color.WHITE) }
                }
            }
            paint(checked)
            r.addView(box, LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(20f) })
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(a).apply { text = name; setTextColor(Color.WHITE); textSize = 15.5f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END })
            if (sub.isNotBlank()) col.addView(TextView(a).apply { text = sub; setTextColor(0xFFAAAAAA.toInt()); textSize = 12.5f })
            r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(ImageView(a).apply { setImageResource(if (sub.startsWith("аккаунт")) R.drawable.ic_youtube else R.drawable.ic_lock)
                setColorFilter(0xFFAAAAAA.toInt()) }, LinearLayout.LayoutParams(dp(18f), dp(18f)))
            r.setOnClickListener { val on = !(r.tag as Boolean); paint(on); click(r) }
            return r
        }
        fun refill(accountLists: List<YouTube.Chan>?) {
            body.removeAllViews()
            body.addView(row("Избранное Kino", "вместе с фильмами и сайтами", com.kino.app.data.Repo.isFav(v.url, "")) { Favs.say(a, com.kino.app.data.Repo.toggleFav(v.url, v.title, "")) })
            body.addView(row("Смотреть позже", "", YtStore.isLater(a, v.url)) { YtStore.toggleLater(a, v) })
            YtStore.lists(a).forEach { p ->
                body.addView(row(p.name, "${p.vids.size} видео · в Kino", YtStore.inList(p, v.url)) { t ->
                    val on = YtStore.toggleInList(a, p.id, v)
                    toast(a, if (on) "Добавлено в «${p.name}»" else "Убрано из «${p.name}»")
                })
            }
            accountLists?.forEach { pl ->
                val id = pl.url.substringAfter("list=")
                body.addView(row(pl.name, "аккаунт YouTube", false) { t ->
                    if (vid == null) return@row
                    if (!(t.tag as Boolean)) { toast(a, "Убрать из плейлиста аккаунта можно на youtube.com"); return@row }
                    Thread { val ok = runCatching { YtAccount.addToPlaylist(id, vid) }.isSuccess
                        a.runOnUiThread { toast(a, if (ok) "Добавлено в «${pl.name}»" else "Не удалось добавить") } }.start()
                })
            }
            // «+ Новый плейлист»
            body.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = YtSheet.dp(a, 6f) })
            body.addView(TextView(a).apply {
                text = "Новый плейлист"; setTextColor(Color.WHITE); textSize = 15.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER_VERTICAL; compoundDrawablePadding = YtSheet.dp(a, 20f)
                setCompoundDrawablesRelativeWithIntrinsicBounds(androidx.core.content.ContextCompat.getDrawable(a, R.drawable.ic_add)?.mutate()?.apply { setTint(Color.WHITE) }, null, null, null)
                setPadding(YtSheet.dp(a, 18f), YtSheet.dp(a, 16f), YtSheet.dp(a, 18f), YtSheet.dp(a, 12f)); isFocusable = true; isClickable = true
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.ColorDrawable(0x33FFFFFF)) }
                setOnClickListener { newList(a, v, vid) { refill(accountLists) } }
            })
            body.getChildAt(0)?.requestFocus()
        }
        refill(null)
        if (YtAccount.signedIn() && vid != null) Thread {
            val l = runCatching { YtAccount.playlists() }.getOrDefault(emptyList()).filter { !it.url.endsWith("list=LL") }
            a.runOnUiThread { if (d.isShowing && l.isNotEmpty()) refill(l) }
        }.start()
    }

    private fun newList(a: Activity, v: YouTube.Vid, vid: String?, done: () -> Unit) {
        val name = EditText(a).apply { hint = "Название"; setSingleLine(); setPadding(YtSheet.dp(a, 20f), YtSheet.dp(a, 12f), YtSheet.dp(a, 20f), YtSheet.dp(a, 12f)) }
        val signed = YtAccount.signedIn() && vid != null
        val b = MaterialAlertDialogBuilder(a).setTitle("Новый плейлист").setView(name)
            .setNegativeButton("Отмена", null)
            .setPositiveButton(if (signed) "Создать в Kino" else "Создать") { _, _ ->
                val p = YtStore.createList(a, name.text.toString(), v)
                toast(a, "Создан «${p.name}», видео добавлено"); done()
            }
        if (signed) b.setNeutralButton("В аккаунте YouTube") { _, _ ->
            val t = name.text.toString().trim().ifBlank { "Плейлист" }
            Thread { val ok = runCatching { YtAccount.createPlaylist(t, vid!!) }.isSuccess
                a.runOnUiThread { toast(a, if (ok) "Плейлист «$t» создан в YouTube" else "Не удалось создать в YouTube"); done() } }.start()
        }
        b.show()
    }

    private fun toast(a: Activity, t: String) = Toast.makeText(a, t, Toast.LENGTH_SHORT).show()
}
