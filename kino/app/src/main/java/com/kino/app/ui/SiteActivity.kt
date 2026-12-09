package com.kino.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Episode
import com.kino.app.data.Formats
import com.kino.app.data.Repo
import com.kino.app.data.SiteParser
import com.kino.app.data.Source
import com.kino.app.data.Title
import android.net.Uri

/** Просмотр сайта как файлового менеджера: папки → видео → плеер (стриминг). */
class SiteActivity : AppCompatActivity() {
    /** Ушли из Kino с открытым мини-плеером — видео продолжается в «картинке в картинке». */
    override fun onUserLeaveHint() { super.onUserLeaveHint(); MiniPlayer.onLeave(this) }

    /** Переход внутри Kino — не «уход из приложения»: мини-плеер остаётся мини-плеером. */
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: android.os.Bundle?) {
        MiniPlayer.noteInternalNav(); super.startActivityForResult(intent, requestCode, options)
    }

    private val stack = ArrayList<String>()
    private var entries: List<SiteParser.Entry> = emptyList()
    private var siteName = ""
    private lateinit var adapter: FileAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_site)
        siteName = intent.getStringExtra("name").orEmpty()
        val start = intent.getStringExtra("url") ?: run { finish(); return }
        savedInstanceState?.getStringArrayList("stack")?.let { stack += it } ?: stack.add(start)

        adapter = FileAdapter({ click(it) }, { long(it) })
        findViewById<RecyclerView>(R.id.list).apply { setupGrid(); adapter = this@SiteActivity.adapter }
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { back() }
        findViewById<ImageButton>(R.id.reloadBtn).setOnClickListener { load() }
        findViewById<ImageButton>(R.id.playAllBtn).setOnClickListener { playFrom(null) }
        findViewById<ImageButton>(R.id.webBtn).setOnClickListener {
            startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", current()))
        }
        findViewById<ImageButton>(R.id.catalogBtn).setOnClickListener { addToCatalog() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        load()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putStringArrayList("stack", stack) }

    override fun onResume() { super.onResume(); adapter.notifyDataSetChanged() } // обновить прогресс

    private fun current() = stack.last()

    private fun load() {
        val url = current()
        val loading = findViewById<View>(R.id.loading)
        val empty = findViewById<TextView>(R.id.empty)
        loading.visibility = View.VISIBLE; empty.visibility = View.GONE
        val depth = stack.size
        findViewById<TextView>(R.id.header).text =
            if (depth == 1) siteName.ifBlank { Uri.parse(url).host.orEmpty() } else Uri.decode(url.trimEnd('/').substringAfterLast('/'))
        findViewById<TextView>(R.id.path).text = Uri.decode(url)
        Thread {
            val r = runCatching { SiteParser.list(url) }
            runOnUiThread {
                if (isFinishing || stack.size != depth || current() != url) return@runOnUiThread
                loading.visibility = View.GONE
                r.onSuccess { list ->
                    entries = list
                    adapter.submit(list.map { e ->
                        val info = when {
                            e.isDir -> "Папка"
                            e.size > 0 -> "${Formats.ext(e.name).uppercase()} · ${Formatter.formatShortFileSize(this, e.size)}"
                            else -> Formats.ext(e.name).uppercase().ifBlank { "Видео" }
                        }
                        FileAdapter.Row(e.url, e.name, info, e.isDir)
                    })
                    if (list.isEmpty()) { empty.text = "На странице нет папок и видео"; empty.visibility = View.VISIBLE }
                }.onFailure {
                    adapter.submit(emptyList())
                    empty.text = "Не удалось открыть:\n${it.message}"; empty.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    private fun media() = entries.filter { !it.isDir && !Formats.isPlaylist(it.name) }

    private fun click(r: FileAdapter.Row) {
        val e = entries.firstOrNull { it.url == r.key } ?: return
        if (e.isDir) { stack += e.url; load(); return }
        if (Formats.isPlaylist(e.name)) PlayerActivity.open(this, listOf(e.url), listOf(e.name), 0, referer = current())
        else playFrom(e.url)
    }

    /** Все видео папки — плейлист; старт с выбранного (или с первого непросмотренного). */
    private fun playFrom(url: String?) {
        val list = media()
        if (list.isEmpty()) { Toast.makeText(this, "Здесь нет видео", Toast.LENGTH_SHORT).show(); return }
        val i = if (url != null) list.indexOfFirst { it.url == url }
        else list.indexOfFirst { !Repo.isWatched(it.url) }.takeIf { it >= 0 } ?: 0
        PlayerActivity.open(this, list.map { it.url }, list.map { it.name }, i.coerceAtLeast(0), referer = current())
    }

    private fun long(r: FileAdapter.Row) {
        MaterialAlertDialogBuilder(this).setTitle(r.name)
            .setItems(arrayOf("Копировать ссылку", "Открыть во внешнем плеере", "Сбросить позицию")) { _, w ->
                when (w) {
                    0 -> {
                        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", r.key))
                        Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show()
                    }
                    1 -> runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(r.key), "video/*"), "Открыть в…")) }
                    2 -> { Repo.progress.remove(r.key); Repo.saveProgress(); adapter.notifyDataSetChanged() }
                }
            }.show()
    }

    /** Папка → сериал в каталоге; новые файлы на сайте подтянутся сами (общая ссылка). */
    private fun addToCatalog() {
        val list = media()
        if (list.isEmpty()) { Toast.makeText(this, "В этой папке нет видео", Toast.LENGTH_SHORT).show(); return }
        val url = current()
        val name = Uri.decode(url.trimEnd('/').substringAfterLast('/')).ifBlank { siteName }
        if (Repo.titles.any { t -> t.sources.any { it.autoUrl == url } }) {
            Toast.makeText(this, "Уже в каталоге", Toast.LENGTH_SHORT).show(); return
        }
        val t = Title(
            name = name, isMovie = list.size == 1,
            sources = mutableListOf(Source(name = siteName.ifBlank { Uri.parse(url).host.orEmpty() }, referer = url,
                autoUrl = url, updatedAt = System.currentTimeMillis(),
                episodes = list.map { Episode(it.name.substringBeforeLast('.'), it.url) }.toMutableList()))
        )
        Repo.upsert(t)
        Toast.makeText(this, "Добавлено в каталог: $name (${list.size})", Toast.LENGTH_SHORT).show()
    }

    private fun back() {
        if (stack.size > 1) { stack.removeAt(stack.lastIndex); load() } else finish()
    }
}
