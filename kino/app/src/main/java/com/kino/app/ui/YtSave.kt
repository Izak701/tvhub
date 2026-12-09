package com.kino.app.ui

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.widget.EditText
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
        val d = YtSheet.show(a, "Сохранить в…", body)
        fun row(name: String, sub: String, checked: Boolean, click: (TextView) -> Unit) = TextView(a).apply {
            fun paint(on: Boolean) { text = (if (on) "☑  " else "☐  ") + name + if (sub.isNotBlank()) "\n      $sub" else "" }
            paint(checked); tag = checked
            setTextColor(Color.WHITE); textSize = 15.5f; setPadding(YtSheet.dp(a, 18f), YtSheet.dp(a, 12f), YtSheet.dp(a, 18f), YtSheet.dp(a, 12f))
            isFocusable = true; isClickable = true
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.ColorDrawable(0x33FFFFFF))
                addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(0x22FFFFFF))
            }
            setOnClickListener { val on = !(tag as Boolean); tag = on; paint(on); click(this) }
        }
        fun refill(accountLists: List<YouTube.Chan>?) {
            body.removeAllViews()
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
                    if (!(t.tag as Boolean)) { toast(a, "Убрать из плейлиста аккаунта можно на youtube.com"); t.tag = true; return@row }
                    Thread { val ok = runCatching { YtAccount.addToPlaylist(id, vid) }.isSuccess
                        a.runOnUiThread { toast(a, if (ok) "Добавлено в «${pl.name}»" else "Не удалось добавить") } }.start()
                })
            }
            // «+ Новый плейлист»
            body.addView(TextView(a).apply {
                text = "＋  Новый плейлист"; setTextColor(Color.WHITE); textSize = 15.5f
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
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
