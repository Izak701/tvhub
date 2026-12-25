package com.kino.app.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kino.app.player.Vk

/** Вход через ВК: официальная страница VK ID; её ответ на https://localhost/vk перехватываем. */
class VkLoginActivity : AppCompatActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : com.kino.app.player.SafeWebClient() {
            override fun shouldOverrideUrlLoading(view: WebView, r: WebResourceRequest) = intercept(r.url.toString())
            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String) = intercept(url)
        }
        setContentView(web)
        web.loadUrl(Vk.authUrl())
    }

    private var done = false
    private fun intercept(url: String): Boolean {
        if (!url.startsWith(Vk.REDIRECT)) return false
        if (done) return true
        done = true
        Thread {
            val r = runCatching { Vk.finishAuth(url) }
            runOnUiThread {
                Toast.makeText(this, r.fold({ "Вы вошли в ВК" + Vk.userName().let { if (it.isNotBlank()) ": $it" else "" } },
                    { "Не удалось войти: ${it.message}" }), Toast.LENGTH_LONG).show()
                setResult(if (r.isSuccess) RESULT_OK else RESULT_CANCELED)
                finish()
            }
        }.start()
        return true
    }
}
