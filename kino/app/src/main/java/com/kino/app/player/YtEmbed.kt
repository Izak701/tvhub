package com.kino.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONObject

/**
 * Официальный плеер YouTube (IFrame Player API) в WebView — для роликов, которые YouTube не отдаёт нашему плееру
 * (обычно «для детей»). Без своих кнопок: ими управляет экран Kino (экран просмотра, ТВ-плеер).
 * Субтитры по умолчанию выключены. Свои надписи плеера YouTube (название сверху, «Другие видео» и логотип снизу)
 * обрезаны: окно плеера выше экрана на 80px сверху и снизу — видео 16:9 остаётся целиком, а полосы с надписями уходят за край.
 */
@SuppressLint("SetJavaScriptEnabled")
class YtEmbed(ctx: Context) : YtPlayer {
    interface Callback {
        fun onTick() {}
        fun onEnded() {}
        fun onFailed(code: Int) {}
    }

    companion object {
        /** процесс плеера YouTube закрылся (упал или не хватило памяти) */
        const val GONE = -100
        /** плеер YouTube за [START_MS] так и не начал играть */
        const val SILENT = -101
        private const val START_MS = 45_000L
        /** YouTube требует, чтобы приложение представлялось адресом со своим именем пакета, иначе отказывает (ошибки 152/153) */
        private const val ME = "http://com.kino.app"
        const val GONE_TEXT = "Плеер YouTube закрылся: устройству не хватило памяти. Закройте другие приложения и включите ролик ещё раз."
    }

    private var released = false
    override var cb: Callback? = null
    /** касания не забирает: жесты и кнопки — у экрана Kino поверх */
    override val view: WebView = object : WebView(ctx) {
        override fun dispatchTouchEvent(e: android.view.MotionEvent) = false
    }
    override var timeMs = 0L; private set
    override var lenMs = 0L; private set
    /** 1 играет, 2 пауза, 3 буферизация, 0 конец, -1 ещё не началось */
    override var state = -1; private set
    override var captions = false; private set
    /** скорость: плеер YouTube умеет 0.25…2 */
    var rate = 1f; private set
    override var videoId: String? = null; private set
    override val playing get() = state == 1
    /** WebView сам просит звук, когда ролик пошёл, и сам ставит паузу, если звук забрало другое приложение */
    override val ownFocus get() = !java.io.File(view.context.filesDir, "old").exists()
    /** не на паузе пользователем и не досмотрено: идёт или грузится — заставке нельзя */
    val busy get() = state == 1 || state == 3 || state == -1 || state == 5

    private val ui = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            view.evaluateJavascript("typeof st=='function'?st():''") { r -> onPoll(r) }
            if (busy) Awake.ping(view.context)
            ui.postDelayed(this, 500)
        }
    }

    private val silent = Runnable { if (!released && timeMs == 0L && (state == -1 || state == 5)) cb?.onFailed(SILENT) }

    init {
        view.isFocusable = false; view.isFocusableInTouchMode = false
        view.setBackgroundColor(Color.BLACK)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.webChromeClient = WebChromeClient()
        view.webViewClient = SafeWebClient { if (!released) cb?.onFailed(GONE) }
        view.addJavascriptInterface(Bridge(), "K")
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
    }

    fun load(id: String, startSec: Long = 0) {
        videoId = id; timeMs = 0; lenMs = 0; state = -1
        val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="strict-origin-when-cross-origin">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:fixed;left:0;top:-80px;width:100%;height:calc(100% + 160px);pointer-events:none}</style></head>
<body><div id="p"></div><script>
var p,ready=false,cc=false;
function noCc(){try{if(!cc){p.unloadModule('captions');p.unloadModule('cc');}}catch(e){}}
function onYouTubeIframeAPIReady(){p=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',
 playerVars:{autoplay:1,playsinline:1,controls:0,rel:0,fs:0,iv_load_policy:3,disablekb:1,cc_load_policy:0,start:$startSec,origin:'$ME',widget_referrer:'$ME'},
 events:{onReady:function(e){ready=true;try{e.target.setPlaybackRate($rate)}catch(x){}e.target.playVideo();noCc();},
  onApiChange:function(){noCc();},
  onStateChange:function(e){if(e.data==1)noCc();K.state(e.data);},onError:function(e){K.error(e.data);}}});}
function cap(on){cc=on;try{if(on){p.loadModule('captions');p.setOption('captions','track',{languageCode:'ru'});}else noCc();}catch(e){}}
function st(){if(!ready)return '';return JSON.stringify({t:p.getCurrentTime()||0,d:p.getDuration()||0,s:p.getPlayerState()});}

window.YT={Player:function(id,o){var v=document.createElement('video');v.src='http://10.0.2.2:8000/v.mp4';v.style.cssText='width:100%;height:100%';document.getElementById(id).appendChild(v);
var me=this,s=-1;function set(x){s=x;console.log('YTSTUB '+x+' t='+v.currentTime);o.events.onStateChange({data:x})}
v.onplaying=function(){set(1)};v.onpause=function(){set(2)};v.onwaiting=function(){set(3)};v.onended=function(){set(0)};
this.playVideo=function(){v.play()};this.pauseVideo=function(){v.pause()};this.setPlaybackRate=function(){};this.getCurrentTime=function(){return v.currentTime};this.getDuration=function(){return v.duration||0};this.getPlayerState=function(){return s};this.seekTo=function(t){v.currentTime=t};this.unloadModule=function(){};
setTimeout(function(){o.events.onReady({target:me})},300);}};onYouTubeIframeAPIReady();</script></body></html>"""
        view.loadDataWithBaseURL("$ME/", html, "text/html", "utf-8", null)
        ui.removeCallbacks(poll); ui.post(poll)
        ui.removeCallbacks(silent); ui.postDelayed(silent, START_MS)
    }

    private fun js(code: String) = view.evaluateJavascript("if(window.p&&ready){$code}", null)
    override fun play() { js("p.playVideo()"); state = 1 }
    override fun pause() { js("p.pauseVideo()"); state = 2 }
    override fun seekTo(ms: Long) { val t = ms.coerceAtLeast(0); timeMs = t; js("p.seekTo(${t / 1000.0},true)") }
    override fun setRate(r: Float) { rate = r.coerceIn(0.25f, 2f); js("p.setPlaybackRate($rate)") }
    override fun setCaptions(on: Boolean) { captions = on; view.evaluateJavascript("window.cap&&cap($on)", null) }

    private fun svc() = PlaybackService.instance?.takeIf { it.ext === this }

    override fun release() {
        released = true
        svc()?.attachExt(null)
        ui.removeCallbacksAndMessages(null)
        runCatching { view.loadUrl("about:blank"); (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() }
    }

    private fun onPoll(r: String?) {
        val s = r?.trim('"')?.replace("\\\"", "\"").orEmpty()
        if (!s.startsWith("{")) return
        val o = runCatching { JSONObject(s) }.getOrNull() ?: return
        timeMs = (o.optDouble("t", 0.0) * 1000).toLong(); lenMs = (o.optDouble("d", 0.0) * 1000).toLong()
        state = o.optInt("s", state)
        cb?.onTick()
    }

    private inner class Bridge {
        @JavascriptInterface fun state(s: Int) { ui.post { state = s; cb?.onTick(); svc()?.extChanged(); if (s == 0) cb?.onEnded() } }
        /** 101/150 — автор запретил встраивание; 2/5/100 — ролик не открылся */
        @JavascriptInterface fun error(code: Int) { ui.post { ui.removeCallbacks(silent); com.kino.app.Trail.add("youtube", "встроенный плеер: ошибка $code"); cb?.onFailed(code) } }
    }
}

/** Сказать лаунчеру: видео идёт или грузится — заставку не включать. */
object Awake {
    private var last = 0L
    fun ping(ctx: Context) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - last < 20_000) return
        last = now
        runCatching { ctx.sendBroadcast(android.content.Intent("com.example.tvlauncher.KEEP_AWAKE").setPackage("com.example.tvlauncher")) }
    }
}
