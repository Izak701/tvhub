package com.example.tvlauncher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.io.File

/**
 * Kino присылает видео (content:// с правом чтения): «Сделать фоном лаунчера».
 * Копируем к себе в bg.mp4, включаем фон «Видео» и показываем главный экран.
 */
class VideoBgActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = intent.data
        if (uri == null) { finish(); return }
        Toast.makeText(this, L.t("Ставлю видеофон…"), Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val ok = runCatching {
                val dst = VideoBg.file(app)
                val tmp = File(app.filesDir, "bg.mp4.tmp")
                (contentResolver.openInputStream(uri) ?: error("no stream")).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                if (tmp.length() < 1024) error("empty")
                dst.delete()
                if (!tmp.renameTo(dst)) error("rename")
                app.getSharedPreferences("launcher", MODE_PRIVATE).edit().putString("bg", "video").apply()
            }.isSuccess
            runOnUiThread {
                if (ok) {
                    Toast.makeText(app, L.t("Видеофон установлен"), Toast.LENGTH_SHORT).show()
                    startActivity(Intent(app, MainActivity::class.java).putExtra("video_bg", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                } else {
                    Toast.makeText(app, L.t("Не удалось поставить видеофон"), Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }.start()
    }
}
