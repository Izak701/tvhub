package com.kino.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.kino.app.player.DownloadService
import com.kino.app.player.Downloads
import com.kino.app.player.Downloads.Item
import com.kino.app.player.Downloads.St
import org.json.JSONObject

/**
 * Скачивание серий с сайта: получает ссылки для загрузок в состоянии [St.PREP].
 * Свой невидимый браузер, не привязанный к плееру: из плеера можно выйти, серии продолжают готовиться.
 * Ссылки сайтов живут недолго, поэтому берём их по мере скачивания (не больше [AHEAD] про запас), а не все сразу.
 */
@SuppressLint("StaticFieldLeak") // здесь только applicationContext; окно экрана отпускаем в onActivityDestroyed
object SeasonPrep {
    private const val AHEAD = 2
    private const val LIMIT = 150_000L   // дольше серию не ждём ни при каких обстоятельствах
    private lateinit var app: Context
    private val h = Handler(Looper.getMainLooper())
    private var front: Activity? = null
    private var box: FrameLayout? = null
    private var drv: EpisodeDriver? = null
    private var cur: Item? = null
    private var seq = 0
    private var restUntil = 0L
    /** Kino свёрнут, и сайт без экрана видео не отдал — попробуем снова, когда Kino откроют. */
    private val needScreen = HashSet<String>()

    fun init(a: Application) {
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(x: Activity) {
                front = x
                needScreen.clear()
                attach()
                if (waiting()) { Downloads.kick(); kick() }
            }
            override fun onActivityStopped(x: Activity) { if (front === x) front = null }
            override fun onActivityDestroyed(x: Activity) { if (front === x) front = null; if (box?.parent === x.window.decorView) detach() }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityPaused(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
        })
    }

    private fun waiting() = Downloads.items.any { it.state == St.PREP }
    /** Есть серии, которым прямо сейчас можно получать ссылку (служба загрузок ждёт, а не закрывается). */
    fun busy() = Downloads.items.any { it.state == St.PREP && it.id !in needScreen }

    fun kick() { h.post { pump() } }

    private fun pump() {
        if (cur != null) return
        val rest = restUntil - System.currentTimeMillis()
        if (rest > 0) { h.removeCallbacks(again); h.postDelayed(again, rest); return }
        if (!waiting()) { free(); return }
        if (Downloads.items.count { it.state == St.QUEUED && it.ep.isNotEmpty() } >= AHEAD) return   // хватит про запас
        val j = Downloads.items.filter { it.state == St.PREP && it.id !in needScreen }.minByOrNull { it.time } ?: return
        cur = j
        val my = ++seq
        j.note = "получаю ссылку с сайта…"
        android.util.Log.i("KinoSeason", "готовлю «${j.name}» экран=${front != null}")
        h.postDelayed({ if (seq == my && cur === j) { drv?.release(); drv = null; end(j, my, null, "сайт не ответил") } }, LIMIT)
        val o = runCatching { JSONObject(j.ep) }.getOrNull() ?: return end(j, my, null, "нет данных о серии")
        val page = o.optString("page"); val label = o.optString("label"); val season = o.optString("season"); val href = o.optString("href")
        val d = drv?.takeIf { it.page == page } ?: run {
            drv?.release()
            EpisodeDriver(app, page, ::room).also { drv = it }
        }
        fun go() {
            if (seq != my) return
            val ep = d.find(label, season) ?: if (href.isNotBlank()) EpisodeDriver.Ep(0, label, false, href) else null
            if (ep == null) { d.forget(); end(j, my, null, "на странице сайта эта серия не нашлась"); return }
            d.fetch(ep) { url -> end(j, my, url, "сайт не отдал видео") }
        }
        if (d.ready || href.isNotBlank()) go() else d.load { go() }
    }
    private val again = Runnable { pump() }

    private fun end(j: Item, my: Int, url: String?, why: String) {
        if (seq != my || cur !== j) return
        seq++; cur = null
        j.note = ""
        drv?.stopPage()
        restUntil = System.currentTimeMillis() + 1500   // пустая страница должна успеть открыться до следующей серии
        // та же ссылка у другой серии — сайт включил не то, что просили
        val twin = url != null && Downloads.items.any { it !== j && it.name != j.name && it.ep.isNotEmpty() && it.url == url }
        android.util.Log.i("KinoSeason", "«${j.name}» -> ${if (twin) "повтор" else url ?: why}")
        if (j.state == St.PREP && j in Downloads.items) when {
            url != null && !twin -> { j.url = url; j.error = ""; j.state = St.QUEUED }
            front == null -> needScreen += j.id
            else -> { j.error = (if (twin) "сайт включил другую серию" else why) + " — нажмите, чтобы попробовать ещё раз"; j.state = St.ERROR }
        }
        Downloads.changed(); Downloads.kick(); DownloadService.poke()
        kick()
    }

    // ---------------- место для невидимого браузера ----------------

    private fun room(): ViewGroup = box ?: object : FrameLayout(app) {
        // лежит под экраном Kino: нажатия мимо кнопок не должны попадать на сайт (сам браузер «нажимаем» напрямую)
        override fun dispatchTouchEvent(e: MotionEvent) = false
    }.also {
        it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        it.alpha = 0.01f   // под прозрачной строкой состояния сайт не должен просвечивать
        it.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        box = it
        attach()
        // Kino свёрнут — размер задаём сами, иначе у страницы нулевая ширина и плеер на ней не найти
        it.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(p: View, c: View) { if (it.parent == null) size() }
            override fun onChildViewRemoved(p: View, c: View) {}
        })
    }

    private fun size() {
        val b = box ?: return
        val m = app.resources.displayMetrics
        b.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        b.layout(0, 0, m.widthPixels, m.heightPixels)
    }

    private fun attach() {
        val b = box ?: return
        val root = front?.window?.decorView as? ViewGroup ?: return
        if (b.parent === root) return
        (b.parent as? ViewGroup)?.removeView(b)
        root.addView(b, 0, FrameLayout.LayoutParams(-1, -1))
    }

    private fun detach() { box?.let { (it.parent as? ViewGroup)?.removeView(it) }; size() }

    /** Всё готово — браузер из памяти убираем. */
    private fun free() {
        drv?.release(); drv = null
        box?.let { (it.parent as? ViewGroup)?.removeView(it) }; box = null
    }
}
