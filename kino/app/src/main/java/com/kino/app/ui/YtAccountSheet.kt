package com.kino.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.player.YtAccount
import com.kino.app.player.YtCommunity

/**
 * «Аккаунты» — как «Сменить аккаунт» в YouTube: все вошедшие аккаунты Google и их каналы,
 * галочка на текущем, «Добавить аккаунт», «Выйти». Общая для телефона, планшета и ТВ.
 */
object YtAccountSheet {
    const val LOGIN = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"
    private const val ADD = "https://accounts.google.com/AddSession?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"

    /** Ушли в браузер входа — по возвращении экран должен перечитать аккаунт. */
    @Volatile private var pending = false
    fun consume(): Boolean = pending.also {
        if (it) Thread { runCatching { YtAccount.rememberCurrent() } }.start()   // вошли — запомнить этот аккаунт
        pending = false
    }

    private val ui = Handler(Looper.getMainLooper())

    fun show(a: Activity, changed: () -> Unit) {
        val tv = isTv(a)
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, YtSheet.dp(a, 8f)) }
        val status = TextView(a).apply { text = "Загрузка…"; setTextColor(0xFFAAAAAA.toInt()); textSize = 14f
            setPadding(YtSheet.dp(a, 20f), YtSheet.dp(a, 14f), YtSheet.dp(a, 20f), YtSheet.dp(a, 14f)) }
        body.addView(status)
        val d = YtSheet.show(a, "Аккаунты", body, wrap = true)
        var current: YtAccount.Acc? = null

        fun web(url: String) { pending = true; d.dismiss(); a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", url)) }
        fun tail() {
            body.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = YtSheet.dp(a, 6f); bottomMargin = YtSheet.dp(a, 6f) })
            // Google в браузере Kino часто держит только один вход: запоминаем текущий и входим заново —
            // оба аккаунта окажутся в списке, переключение в одно касание
            body.addView(action(a, R.drawable.ic_add, "Добавить аккаунт") {
                current?.let { YtAccount.remember(it) }
                YtAccount.signOut(); YtCommunity.reset(); web(LOGIN) })
            body.addView(action(a, R.drawable.ic_close_x, "Выйти") {
                MaterialAlertDialogBuilder(a).setTitle("Выйти из аккаунта YouTube?")
                    .setMessage("Kino перестанет видеть ваши рекомендации, подписки YouTube и историю. Подписки, сохранённые в Kino, останутся.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Выйти") { _, _ ->
                        d.dismiss(); current?.let { YtAccount.forget(it.key) }; YtAccount.signOut(); YtCommunity.reset()
                        Toast.makeText(a, "Вы вышли из YouTube", Toast.LENGTH_SHORT).show(); changed()
                    }.show()
            })
        }

        if (!YtAccount.signedIn()) {
            body.removeAllViews()
            for (s in YtAccount.savedAccounts()) body.addView(accountRow(a, s, false, tv, savedMenu(a, s, d)) { d.dismiss(); restore(a, s, changed) })
            body.addView(action(a, R.drawable.ic_yt_account, "Войти в аккаунт YouTube") { web(LOGIN) })
            if (tv) body.getChildAt(0)?.requestFocus()
            return
        }
        Thread {
            val r = runCatching { YtAccount.accounts() }
            ui.post {
                if (!d.isShowing) return@post
                body.removeAllViews()
                val google = r.getOrDefault(emptyList())
                // текущий: как отметил YouTube, иначе — по выбранному в Kino
                current = google.firstOrNull { it.selected } ?: google.firstOrNull { it.authUser == YtAccount.authUser && it.pageId == YtAccount.pageId }
                current?.let { YtAccount.remember(it) }
                val local = YtAccount.savedAccounts().filter { s -> google.none { it.key == s.key } }
                val list = google + local
                if (list.isEmpty()) body.addView(status.apply { text = if (r.isFailure) "Не удалось загрузить список аккаунтов" else "Других аккаунтов нет" })
                val cur = current
                var group: String? = null
                for (acc in list) {
                    if (acc.group.isNotBlank() && acc.group != group) {
                        group = acc.group
                        body.addView(TextView(a).apply { text = acc.group; setTextColor(0xFFAAAAAA.toInt()); textSize = 13f
                            setPadding(YtSheet.dp(a, 20f), YtSheet.dp(a, 12f), YtSheet.dp(a, 20f), YtSheet.dp(a, 4f)) })
                    }
                    body.addView(accountRow(a, acc, acc === cur, tv, if (acc.local != null) savedMenu(a, acc, d) else null) {
                        d.dismiss()
                        when {
                            acc === cur -> {}
                            acc.local != null -> restore(a, acc, changed)
                            else -> switch(a, acc, changed)
                        }
                    })
                }
                tail()
                if (tv) body.getChildAt(0)?.takeIf { it.isFocusable }?.requestFocus()
            }
        }.start()
    }

    /** Сохранённый в Kino аккаунт: подставить его вход. */
    private fun restore(a: Activity, acc: YtAccount.Acc, changed: () -> Unit) {
        YtCommunity.reset()
        if (YtAccount.restore(acc.local ?: return)) Toast.makeText(a, "Аккаунт: ${acc.name}", Toast.LENGTH_SHORT).show()
        else Toast.makeText(a, "Вход в «${acc.name}» устарел — войдите заново", Toast.LENGTH_LONG).show()
        changed()
    }

    /** Долгое нажатие на сохранённом — убрать из списка. */
    private fun savedMenu(a: Activity, acc: YtAccount.Acc, d: android.app.Dialog): () -> Unit = {
        MaterialAlertDialogBuilder(a).setTitle(acc.name).setMessage("Убрать аккаунт из списка Kino? Чтобы вернуть, войдите в него снова.")
            .setNegativeButton("Отмена", null).setPositiveButton("Убрать") { _, _ -> YtAccount.forget(acc.local ?: acc.key); d.dismiss() }.show()
    }

    /** Переключиться: запросы Kino — от имени выбранного, а сайт youtube.com (браузер Kino) — тоже на него. */
    private fun switch(a: Activity, acc: YtAccount.Acc, changed: () -> Unit) {
        YtAccount.select(acc); YtCommunity.reset()
        Toast.makeText(a, "Аккаунт: ${acc.name}", Toast.LENGTH_SHORT).show()
        val url = acc.signin
        if (url == null) { changed(); return }
        // сайт переключает аккаунт сам по своей ссылке — открываем её незаметно
        var done = false
        val w = runCatching { WebView(a) }.getOrNull()
        if (w == null) { changed(); return }
        fun finish() { if (done) return; done = true; android.webkit.CookieManager.getInstance().flush()
            runCatching { w.stopLoading(); w.destroy() }; changed() }
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.webViewClient = object : com.kino.app.player.SafeWebClient() {
            override fun onPageFinished(view: WebView, u: String?) {
                val p = android.net.Uri.parse(u ?: return)
                if (p.host?.endsWith("youtube.com") == true && p.path?.startsWith("/signin") != true) ui.postDelayed({ finish() }, 500)
            }
        }
        w.loadUrl(url)
        ui.postDelayed({ finish() }, 10000)
    }

    private fun accountRow(a: Activity, acc: YtAccount.Acc, current: Boolean, tv: Boolean, long: (() -> Unit)? = null, click: () -> Unit): View {
        val row = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
            setPadding(YtSheet.dp(a, 20f), YtSheet.dp(a, 8f), YtSheet.dp(a, 16f), YtSheet.dp(a, 8f))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { setColor(0x33FFFFFF) })
                addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.GradientDrawable().apply { setColor(0x22FFFFFF) })
            }
            setOnClickListener { click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        val s = YtSheet.dp(a, if (tv) 44f else 40f)
        row.addView(ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = YtSheet.circle()
            setBackgroundColor(0xFF3F3F3F.toInt()); ImageLoader.load(this, acc.photo) }, LinearLayout.LayoutParams(s, s).apply { marginEnd = YtSheet.dp(a, 16f) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(a).apply { text = acc.name; setTextColor(Color.WHITE); textSize = if (tv) 17f else 15.5f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; if (current) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        if (acc.handle.isNotBlank()) col.addView(TextView(a).apply { text = acc.handle; setTextColor(0xFFAAAAAA.toInt()); textSize = 13f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(a).apply { setImageResource(R.drawable.ic_check); setColorFilter(Color.WHITE)
            visibility = if (current) View.VISIBLE else View.INVISIBLE }, LinearLayout.LayoutParams(YtSheet.dp(a, 24f), YtSheet.dp(a, 24f)))
        if (current) row.contentDescription = "${acc.name}, текущий аккаунт"
        return row
    }

    private fun action(a: Activity, icon: Int, label: String, click: () -> Unit): View {
        val tv = isTv(a)
        val row = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
            setPadding(YtSheet.dp(a, 20f), 0, YtSheet.dp(a, 20f), 0)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { setColor(0x33FFFFFF) })
                addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.GradientDrawable().apply { setColor(0x22FFFFFF) })
            }
            setOnClickListener { click() }
        }
        row.addView(ImageView(a).apply { setImageResource(icon); setColorFilter(Color.WHITE) },
            LinearLayout.LayoutParams(YtSheet.dp(a, 24f), YtSheet.dp(a, 24f)).apply { marginStart = YtSheet.dp(a, 8f); marginEnd = YtSheet.dp(a, 28f) })
        row.addView(TextView(a).apply { text = label; setTextColor(Color.WHITE); textSize = if (tv) 17f else 15.5f })
        row.layoutParams = LinearLayout.LayoutParams(-1, YtSheet.dp(a, if (tv) 56f else 50f))
        return row
    }
}
