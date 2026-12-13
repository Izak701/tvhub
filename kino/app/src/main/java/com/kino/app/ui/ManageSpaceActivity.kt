package com.kino.app.ui

import android.app.ActivityManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Backup
import java.io.File

/**
 * Открывается вместо «Очистить хранилище / все данные» в настройках Android (android:manageSpaceActivity).
 * По умолчанию чистит только кэш; удалить всё — после подтверждения и свежей копии в «Загрузки/Kino».
 */
class ManageSpaceActivity : AppCompatActivity() {

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun size(f: File?): Long = if (f == null || !f.exists()) 0 else if (f.isFile) f.length() else f.listFiles()?.sumOf { size(it) } ?: 0
    private fun mb(b: Long) = if (b < 1 shl 20) "${b shr 10} КБ" else "${b shr 20} МБ"

    private fun caches(): List<File> = listOfNotNull(cacheDir, codeCacheDir, externalCacheDir)
    private fun cacheSize() = caches().sumOf { size(it) }
    private fun dataSize() = (size(File(applicationInfo.dataDir)) - size(cacheDir) - size(codeCacheDir)).coerceAtLeast(0)

    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(32), dp(24), dp(24)) }
        col.addView(TextView(this).apply { text = "Хранилище Kino"; textSize = 24f; setTextColor(Color.WHITE) })
        info = TextView(this).apply { textSize = 15f; setTextColor(0xFFBBBBBB.toInt()); setPadding(0, dp(12), 0, dp(20)) }
        col.addView(info)
        fun btn(t: String, color: Int, click: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE); setBackgroundColor(color)
            setOnClickListener { click() }
        }.also { col.addView(it, LinearLayout.LayoutParams(-1, dp(56)).apply { bottomMargin = dp(12) }) }
        btn("Очистить кэш", 0xFF2E7D32.toInt()) { clearCache() }.requestFocus()
        btn("Удалить все данные Kino…", 0xFF8E1B1B.toInt()) { askWipe() }
        btn("Отмена", 0xFF333333.toInt()) { finish() }
        col.addView(TextView(this).apply {
            textSize = 13f; setTextColor(0xFF888888.toInt()); gravity = Gravity.START
            text = "«Очистить кэш» удаляет только временные файлы (картинки, кэш браузера). История, аккаунты и настройки остаются."
        })
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF121212.toInt()); addView(col) })
        refresh()
    }

    private fun refresh() { info.text = "Кэш: ${mb(cacheSize())}\nДанные (история, аккаунты, настройки): ${mb(dataSize())}" }

    private fun clearCache() {
        caches().forEach { d -> d.listFiles()?.forEach { it.deleteRecursively() } }
        runCatching { android.webkit.WebView(this).apply { clearCache(true); destroy() } }
        refresh()
        Toast.makeText(this, "Кэш очищен — данные на месте", Toast.LENGTH_LONG).show()
    }

    private fun askWipe() {
        MaterialAlertDialogBuilder(this).setTitle("Удалить все данные Kino?")
            .setMessage("Удалятся история, прогресс, каталог, входы в YouTube и другие аккаунты, ключ синхронизации и настройки.\n\n" +
                "Перед удалением Kino сохранит копию в «Загрузки/Kino» (без входов в аккаунты). Ключ синхронизации вернётся только по паролю восстановления.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить") { _, _ ->
                Toast.makeText(this, "Сохраняю копию…", Toast.LENGTH_SHORT).show()
                Thread {
                    val where = runCatching { Backup.autoIfDue(this, force = true) }.getOrNull()
                    runOnUiThread {
                        if (where == null) {
                            MaterialAlertDialogBuilder(this).setTitle("Копию сохранить не удалось")
                                .setMessage("Удалить всё равно?").setNegativeButton("Отмена", null)
                                .setPositiveButton("Удалить") { _, _ -> wipe() }.show()
                        } else { Toast.makeText(this, "Копия: $where", Toast.LENGTH_LONG).show(); wipe() }
                    }
                }.start()
            }.show()
    }

    private fun wipe() { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).clearApplicationUserData() }
}
