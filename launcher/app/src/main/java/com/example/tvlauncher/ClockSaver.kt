package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** Заставка «Часы и погода»: крупное время, дата и погода (open-meteo.com, без ключа). Работает и поверх приложений. */
object ClockSaver {
    const val MODE = 3
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    fun active(ctx: Context) = prefs(ctx).getInt("saver_mode", 0) == MODE

    fun launch(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(ctx, ClockSaverActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        true
    } catch (e: Throwable) { false }

    fun city(ctx: Context) = prefs(ctx).getString("weather_city", "").orEmpty()

    /** Найти город (в фоне). done(название или null). */
    fun setCity(ctx: Context, name: String, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        val h = Handler(Looper.getMainLooper())
        Thread {
            val r = runCatching {
                val q = URLEncoder.encode(name, "UTF-8")
                val o = JSONObject(URL("https://geocoding-api.open-meteo.com/v1/search?count=1&language=ru&name=$q").readText())
                    .getJSONArray("results").getJSONObject(0)
                val title = o.optString("name") + (o.optString("country").takeIf { it.isNotBlank() }?.let { ", $it" } ?: "")
                prefs(app).edit().putString("weather_city", title)
                    .putFloat("weather_lat", o.getDouble("latitude").toFloat())
                    .putFloat("weather_lon", o.getDouble("longitude").toFloat())
                    .remove("weather_cache").apply()
                title
            }.getOrNull()
            h.post { done(r) }
        }.start()
    }

    /** Текущая погода: «−3°, снег», кэш на 30 минут. Вызывать не из главного потока. */
    fun weather(ctx: Context): String? {
        val p = prefs(ctx)
        if (!p.contains("weather_lat")) return null
        val cached = p.getString("weather_cache", "").orEmpty()
        if (cached.isNotBlank() && System.currentTimeMillis() - p.getLong("weather_at", 0) < 30 * 60_000L) return cached
        return runCatching {
            val o = JSONObject(URL("https://api.open-meteo.com/v1/forecast?latitude=${p.getFloat("weather_lat", 0f)}&longitude=${p.getFloat("weather_lon", 0f)}&current=temperature_2m,weather_code&timezone=auto").readText())
                .getJSONObject("current")
            val t = Math.round(o.getDouble("temperature_2m")).toInt()
            val s = (if (t > 0) "+" else if (t < 0) "−" else "") + Math.abs(t) + "°  " + codeName(o.optInt("weather_code"))
            p.edit().putString("weather_cache", s).putLong("weather_at", System.currentTimeMillis()).apply()
            s
        }.getOrElse { cached.ifBlank { null } }
    }

    private fun codeName(c: Int) = L.t(when (c) {
        0 -> "☀ ясно"; 1, 2 -> "🌤 малооблачно"; 3 -> "☁ пасмурно"; 45, 48 -> "🌫 туман"
        in 51..57 -> "🌦 морось"; in 61..67, in 80..82 -> "🌧 дождь"; in 71..77, 85, 86 -> "❄ снег"
        in 95..99 -> "⛈ гроза"; else -> ""
    })
}

class ClockSaverActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var box: LinearLayout
    private lateinit var time: TextView
    private lateinit var date: TextView
    private lateinit var weather: TextView
    private val fmtTime = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val fmtDate = SimpleDateFormat("EEEE, d MMMM", Locale("ru"))
    private var ticks = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        fun tv(size: Float, alpha: Int) = TextView(this).apply {
            textSize = size; setTextColor(Color.argb(alpha, 255, 255, 255)); gravity = Gravity.CENTER
        }
        time = tv(110f, 230).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) }
        date = tv(26f, 170)
        weather = tv(30f, 200)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(time); addView(date); addView(weather)
        }
        root.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        root.post { drift() }
        tick.run()
        loadWeather()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            time.text = fmtTime.format(now)
            date.text = fmtDate.format(now).replaceFirstChar { it.uppercase() }
            if (++ticks % 60 == 0) drift()       // раз в минуту сдвигаем, чтобы экран не выгорал
            if (ticks % 600 == 0) loadWeather()  // раз в 10 минут
            h.postDelayed(this, 1000)
        }
    }

    private fun drift() {
        val p = box.parent as View
        val maxX = (p.width - box.width).coerceAtLeast(1)
        val maxY = (p.height - box.height).coerceAtLeast(1)
        box.animate().x(Random.nextInt(maxX).toFloat()).y(Random.nextInt(maxY).toFloat()).setDuration(2500).start()
    }

    private fun loadWeather() {
        val city = ClockSaver.city(this)
        if (city.isBlank()) { weather.text = ""; return }
        Thread {
            val w = ClockSaver.weather(this)
            runOnUiThread { weather.text = if (w == null) "" else "$w\n" + city.substringBefore(',') }
        }.start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean { finish(); return true }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean { if (ev.action == MotionEvent.ACTION_UP) finish(); return true }
    override fun onPause() { super.onPause(); finish() }
    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }
}
