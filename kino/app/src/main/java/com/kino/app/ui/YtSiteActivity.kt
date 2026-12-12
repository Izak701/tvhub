package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kino.app.R
import com.kino.app.player.YouTube
import org.json.JSONObject

/**
 * Ролики, которые YouTube не отдаёт нашему плееру («This video is not available» — обычно «для детей»).
 * Видео играет официальный плеер YouTube (IFrame Player API) внутри WebView, а поверх — наши кнопки:
 * пауза, перемотка, шкала, следующий/предыдущий, список плейлиста. Пульт работает как в нашем плеере.
 */
class YtSiteActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, uris: List<String>, names: List<String>, index: Int, listTitle: String?) {
            ctx.startActivity(Intent(ctx, YtSiteActivity::class.java)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                .putStringArrayListExtra("uris", ArrayList(uris)).putStringArrayListExtra("names", ArrayList(names))
                .putExtra("index", index).putExtra("listTitle", listTitle))
        }
    }

    private lateinit var web: WebView
    private lateinit var ctrl: View
    private lateinit var title: TextView
    private lateinit var timeV: TextView
    private lateinit var bar: SeekBar
    private lateinit var playBtn: ImageButton
    private lateinit var adV: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var uris = listOf<String>()
    private var names = listOf<String>()
    private var idx = 0
    private var listTitle: String? = null
    private var dur = 0.0
    private var pos = 0.0
    private var paused = false
    private var dragging = false

    private fun px(dp: Float) = (dp * resources.displayMetrics.density).toInt()

    private val poll = object : Runnable {
        override fun run() {
            web.evaluateJavascript("typeof st=='function'?st():''") { r -> onPoll(r) }
            ui.postDelayed(this, 500)
        }
    }
    private val hide = Runnable { ctrl.visibility = View.GONE }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!isTv(this)) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        uris = intent.getStringArrayListExtra("uris").orEmpty()
        names = intent.getStringArrayListExtra("names").orEmpty()
        idx = intent.getIntExtra("index", 0).coerceIn(0, (uris.size - 1).coerceAtLeast(0))
        listTitle = intent.getStringExtra("listTitle")

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = WebView(this).apply {
            isFocusable = false; isFocusableInTouchMode = false
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            addJavascriptInterface(Bridge(), "K")
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))

        // прозрачный слой над видео: касание — показать/спрятать кнопки (сам сайт касаний не получает)
        root.addView(View(this).apply { setOnClickListener { toggleCtrl() } }, FrameLayout.LayoutParams(-1, -1))
        adV = TextView(this).apply { text = "Реклама YouTube"; setTextColor(Color.WHITE); textSize = 12f; visibility = View.GONE
            setPadding(px(10f), px(4f), px(10f), px(4f)); background = GradientDrawable().apply { setColor(0x99000000.toInt()); cornerRadius = px(6f).toFloat() } }
        root.addView(adV, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(px(16f), px(16f), px(16f), px(16f)) })

        ctrl = buildControls()
        root.addView(ctrl, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        load()
        showCtrl()
    }

    private fun btn(icon: Int, rot: Float = 0f, desc: String, size: Float = 52f, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon); rotation = rot; contentDescription = desc; setColorFilter(Color.WHITE)
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; setPadding(px(10f), px(10f), px(10f), px(10f))
        isFocusable = true
        val off = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
        val on = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCCFF0033.toInt()) }
        background = off
        setOnFocusChangeListener { _, f -> background = if (f) on else off }
        setOnClickListener { click(); showCtrl() }
        layoutParams = LinearLayout.LayoutParams(px(size), px(size)).apply { setMargins(px(10f), 0, px(10f), 0) }
    }

    private fun chip(text: String, click: () -> Unit) = TextView(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 14f; isFocusable = true
        setPadding(px(14f), px(8f), px(14f), px(8f))
        val off = GradientDrawable().apply { setColor(0x66000000); cornerRadius = px(18f).toFloat() }
        val on = GradientDrawable().apply { setColor(0xCCFF0033.toInt()); cornerRadius = px(18f).toFloat() }
        background = off
        setOnFocusChangeListener { _, f -> background = if (f) on else off }
        setOnClickListener { click(); showCtrl() }
    }

    private fun buildControls(): View {
        val box = FrameLayout(this).apply { setBackgroundColor(0x55000000) }
        box.setOnClickListener { toggleCtrl() }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), px(12f), px(12f), px(12f)) }
        top.addView(btn(R.drawable.ic_back, 0f, "Назад", 44f) { finish() })
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        if (uris.size > 1) top.addView(chip("Плейлист") { playlist() })
        top.addView(chip("Сайт YouTube") { site() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
        box.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER }
        if (uris.size > 1) mid.addView(btn(R.drawable.ic_back, 0f, "Предыдущий") { go(idx - 1) })
        mid.addView(chip("−10") { seekBy(-10.0) })
        playBtn = btn(R.drawable.ic_pause, 0f, "Пауза", 68f) { togglePlay() }
        mid.addView(playBtn)
        mid.addView(chip("+10") { seekBy(10.0) })
        if (uris.size > 1) mid.addView(btn(R.drawable.ic_back, 180f, "Следующий") { go(idx + 1) })
        box.addView(mid, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(8f), px(16f), px(16f)) }
        timeV = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f }
        bar = SeekBar(this).apply {
            max = 1000; isFocusable = true
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            keyProgressIncrement = 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) { timeV.text = "${fmt(dur * p / 1000)} / ${fmt(dur)}"; showCtrl()
                        if (!dragging) seekTo(dur * p / 1000) }
                }
                override fun onStartTrackingTouch(sb: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(sb: SeekBar) { dragging = false; seekTo(dur * sb.progress / 1000) }
            })
        }
        bottom.addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(timeV)
        box.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return box
    }

    private fun load() {
        val id = YouTube.videoId(uris.getOrNull(idx).orEmpty())
        if (id == null) { site(); return }
        title.text = names.getOrNull(idx).orEmpty() + (if (uris.size > 1) "  ·  ${idx + 1} / ${uris.size}" else "")
        dur = 0.0; pos = 0.0; paused = false
        val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:fixed;left:0;top:0;width:100%;height:100%}</style></head>
<body><div id="p"></div><script>
var p,ready=false;
function onYouTubeIframeAPIReady(){p=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',
 playerVars:{autoplay:1,playsinline:1,controls:0,rel:0,fs:0,iv_load_policy:3,disablekb:1,origin:'https://kino.app'},
 events:{onReady:function(e){ready=true;e.target.playVideo();},onStateChange:function(e){K.state(e.data);},onError:function(e){K.error(e.data);}}});}
function st(){if(!ready)return '';return JSON.stringify({t:p.getCurrentTime()||0,d:p.getDuration()||0,s:p.getPlayerState()});}
</script><script src="https://www.youtube.com/iframe_api"></script></body></html>"""
        web.loadDataWithBaseURL("https://kino.app/", html, "text/html", "utf-8", null)
    }

    private fun onPoll(r: String?) {
        val s = r?.trim('"')?.replace("\\\"", "\"").orEmpty()
        if (!s.startsWith("{")) return
        val o = runCatching { JSONObject(s) }.getOrNull() ?: return
        pos = o.optDouble("t", 0.0); dur = o.optDouble("d", 0.0)
        paused = o.optInt("s", -1) == 2
        playBtn.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        if (!dragging && dur > 0) { bar.progress = (pos / dur * 1000).toInt(); timeV.text = "${fmt(pos)} / ${fmt(dur)}" }
    }

    private inner class Bridge {
        @JavascriptInterface fun state(s: Int) { ui.post { if (s == 0) go(idx + 1, endOfList = true) } }
        /** 101/150 — автор запретил встраивание, 2/5/100 — ролик не открылся: тогда обычный сайт YouTube */
        @JavascriptInterface fun error(code: Int) { ui.post { toast("Плеер YouTube: ошибка $code — открываю сайт"); site() } }
    }

    private fun js(code: String) = web.evaluateJavascript("if(window.p&&ready){$code}", null)
    private fun togglePlay() = js(if (paused) "p.playVideo()" else "p.pauseVideo()")
    private fun seekTo(sec: Double) = js("p.seekTo(${sec.coerceAtLeast(0.0)},true)")
    private fun seekBy(d: Double) { seekTo((pos + d).coerceIn(0.0, if (dur > 0) dur else Double.MAX_VALUE)); pos += d }

    private fun go(i: Int, endOfList: Boolean = false) {
        if (i !in uris.indices) { if (endOfList) finish(); return }
        idx = i
        val next = uris[i]
        if (!YouTube.isYoutube(next)) { PlayerActivity.open(this, uris, names, i); finish(); return }
        load()
    }

    private fun playlist() {
        val items = names.mapIndexed { i, n -> (if (i == idx) "▶ " else "${i + 1}. ") + n }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("${listTitle ?: "Плейлист"} · ${idx + 1} / ${uris.size}")
            .setItems(items) { _, i -> if (i != idx) go(i) }
            .show().listView?.setSelection(idx)
    }

    /** запасной путь — обычная страница YouTube в браузере Kino */
    private fun site() {
        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", uris.getOrNull(idx).orEmpty()).putExtra("stay", true))
        finish()
    }

    private fun showCtrl() {
        val was = ctrl.visibility == View.VISIBLE
        ctrl.visibility = View.VISIBLE
        if (!was) playBtn.requestFocus()
        ui.removeCallbacks(hide); ui.postDelayed(hide, 4000)
    }
    private fun toggleCtrl() { if (ctrl.visibility == View.VISIBLE) { ui.removeCallbacks(hide); ctrl.visibility = View.GONE } else showCtrl() }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (e.action == KeyEvent.ACTION_DOWN && k != KeyEvent.KEYCODE_BACK) {
            when (k) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> { togglePlay(); showCtrl(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { go(idx + 1); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { go(idx - 1); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10.0); showCtrl(); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10.0); showCtrl(); return true }
            }
            if (ctrl.visibility != View.VISIBLE) {
                // кнопки спрятаны: ←/→ — перемотка, OK — пауза, остальное — показать кнопки
                when (k) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10.0); showCtrl(); return true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10.0); showCtrl(); return true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { togglePlay(); showCtrl(); return true }
                }
                showCtrl(); return true
            }
            showCtrl()
        }
        if (k == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && ctrl.visibility == View.VISIBLE && isTv(this)) {
            ui.removeCallbacks(hide); ctrl.visibility = View.GONE; return true
        }
        if (k == KeyEvent.KEYCODE_BACK && ctrl.visibility == View.VISIBLE && isTv(this)) return true
        return super.dispatchKeyEvent(e)
    }

    override fun onResume() { super.onResume(); web.onResume(); ui.post(poll) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(poll); if (isFinishing) web.loadUrl("about:blank") else web.onPause() }
    override fun onDestroy() { ui.removeCallbacksAndMessages(null); web.destroy(); super.onDestroy() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun fmt(sec: Double): String {
        val t = sec.toLong().coerceAtLeast(0); val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
