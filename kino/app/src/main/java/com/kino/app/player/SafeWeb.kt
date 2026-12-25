package com.kino.app.player

import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi

/**
 * Страницы рисует отдельный процесс Android. Когда ему не хватает памяти или он падает (тяжёлый плеер YouTube на простом
 * планшете), Android по умолчанию закрывает и всё приложение: Kino «вылетал» на главную. Здесь мы это переживаем.
 */
open class SafeWebClient(private val gone: (() -> Unit)? = null) : WebViewClient() {
    @RequiresApi(26)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        com.kino.app.Trail.add("web", "процесс страницы закрылся: " + if (detail.didCrash()) "упал" else "не хватило памяти")
        android.util.Log.w("KinoWeb", "renderer gone, crash=${detail.didCrash()}")
        // не прямо отсюда: обработчик уничтожает этот же WebView
        android.os.Handler(android.os.Looper.getMainLooper()).post { gone?.invoke() }
        return true
    }
}
