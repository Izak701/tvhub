package com.kino.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Fetcher
import com.kino.app.data.Repo
import com.kino.app.data.Source
import com.kino.app.data.Title
import com.kino.app.data.episodesToText
import com.kino.app.data.parseEpisodes

class EditTitleActivity : AppCompatActivity() {
    private var existing: Title? = null
    private lateinit var sourcesBox: LinearLayout
    /** Данные TMDB, не имеющие своих полей на экране (рейтинг, фон, id). */
    private var meta = Title()

    private fun et(id: Int) = findViewById<EditText>(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        sourcesBox = findViewById(R.id.sources)
        existing = Repo.get(intent.getStringExtra("id"))

        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.addSourceBtn).setOnClickListener { addSourceView(null) }
        findViewById<MaterialButton>(R.id.saveBtn).setOnClickListener { save() }
        val del = findViewById<ImageButton>(R.id.deleteBtn)
        del.visibility = if (existing != null) View.VISIBLE else View.GONE
        del.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle("Удалить «${existing?.name}»?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Удалить") { _, _ -> existing?.let { Repo.delete(it.id) }; finish() }
                .show()
        }

        val posterPreview = findViewById<ImageView>(R.id.posterPreview)
        et(R.id.poster).setOnFocusChangeListener { v, has -> if (!has) ImageLoader.load(posterPreview, (v as EditText).text.toString().trim()) }

        existing?.let { meta = it.copy() }
        findViewById<MaterialButton>(R.id.tmdbBtn).setOnClickListener {
            val q = et(R.id.original).text.toString().trim().ifBlank { et(R.id.name).text.toString().trim() }
            if (q.isEmpty()) { et(R.id.name).error = "Введите название"; return@setOnClickListener }
            val isMovie = findViewById<MaterialButtonToggleGroup>(R.id.typeGroup).checkedButtonId == R.id.typeMovie
            TmdbUi.pick(this, q, isMovie, meta) {
                et(R.id.name).setText(meta.name)
                et(R.id.original).setText(meta.originalName)
                et(R.id.poster).setText(meta.poster)
                et(R.id.year).setText(meta.year)
                et(R.id.genres).setText(meta.genres)
                et(R.id.desc).setText(meta.description)
                findViewById<MaterialButtonToggleGroup>(R.id.typeGroup).check(if (meta.isMovie) R.id.typeMovie else R.id.typeSeries)
                ImageLoader.load(posterPreview, meta.poster)
                showTmdbInfo()
            }
        }

        val t = existing
        if (t != null) {
            findViewById<TextView>(R.id.header).text = "Редактирование"
            et(R.id.name).setText(t.name)
            et(R.id.original).setText(t.originalName)
            et(R.id.poster).setText(t.poster)
            et(R.id.year).setText(t.year)
            et(R.id.genres).setText(t.genres)
            et(R.id.desc).setText(t.description)
            findViewById<MaterialButtonToggleGroup>(R.id.typeGroup).check(if (t.isMovie) R.id.typeMovie else R.id.typeSeries)
            t.sources.forEach { addSourceView(it) }
        }
        ImageLoader.load(posterPreview, t?.poster)
        if (sourcesBox.childCount == 0) addSourceView(null)
        showTmdbInfo()
    }

    private fun showTmdbInfo() {
        val v = findViewById<TextView>(R.id.tmdbInfo)
        if (meta.tmdbId == 0) { v.visibility = View.GONE; return }
        v.visibility = View.VISIBLE
        v.text = "TMDB #${meta.tmdbId}" + (if (meta.rating.isNotBlank()) "  ·  ★ ${meta.rating}" else "")
    }

    private fun addSourceView(s: Source?) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_source_edit, sourcesBox, false)
        v.tag = s?.id
        if (s != null) {
            v.findViewById<EditText>(R.id.srcName).setText(s.name)
            v.findViewById<EditText>(R.id.srcReferer).setText(s.referer)
            v.findViewById<EditText>(R.id.srcEpisodes).setText(episodesToText(s.episodes))
            v.findViewById<EditText>(R.id.srcAuto).setText(s.autoUrl)
        }
        val loadBtn = v.findViewById<MaterialButton>(R.id.srcLoad)
        loadBtn.setOnClickListener {
            val url = v.findViewById<EditText>(R.id.srcAuto).text.toString().trim()
            if (!url.startsWith("http")) { toast("Введите ссылку"); return@setOnClickListener }
            val ref = v.findViewById<EditText>(R.id.srcReferer).text.toString().trim()
            val movie = findViewById<MaterialButtonToggleGroup>(R.id.typeGroup).checkedButtonId == R.id.typeMovie
            loadBtn.isEnabled = false; loadBtn.text = "…"
            Thread {
                val r = runCatching { Fetcher.episodes(url, ref, movie) }
                runOnUiThread {
                    loadBtn.isEnabled = true; loadBtn.text = "Загрузить"
                    r.onSuccess { eps ->
                        if (eps.isEmpty()) toast("Видео по ссылке не найдено")
                        else { v.findViewById<EditText>(R.id.srcEpisodes).setText(episodesToText(eps)); toast("Найдено: ${eps.size}") }
                    }.onFailure { toast("Ошибка: ${it.message}") }
                }
            }.start()
        }
        v.findViewById<ImageButton>(R.id.srcDelete).setOnClickListener { sourcesBox.removeView(v) }
        sourcesBox.addView(v)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun save() {
        val name = et(R.id.name).text.toString().trim()
        if (name.isEmpty()) { et(R.id.name).error = "Введите название"; et(R.id.name).requestFocus(); return }
        val isMovie = findViewById<MaterialButtonToggleGroup>(R.id.typeGroup).checkedButtonId == R.id.typeMovie

        val sources = (0 until sourcesBox.childCount).map { sourcesBox.getChildAt(it) }.mapNotNull { v ->
            val eps = parseEpisodes(v.findViewById<EditText>(R.id.srcEpisodes).text.toString(), isMovie)
            val sName = v.findViewById<EditText>(R.id.srcName).text.toString().trim()
            val auto = v.findViewById<EditText>(R.id.srcAuto).text.toString().trim()
            if (eps.isEmpty() && sName.isEmpty() && auto.isEmpty()) null
            else Source(
                id = (v.tag as? String) ?: java.util.UUID.randomUUID().toString(),
                name = sName,
                referer = v.findViewById<EditText>(R.id.srcReferer).text.toString().trim(),
                episodes = eps,
                autoUrl = v.findViewById<EditText>(R.id.srcAuto).text.toString().trim(),
                updatedAt = System.currentTimeMillis()
            )
        }.toMutableList()

        val t = existing?.copy() ?: Title()
        t.name = name
        t.originalName = et(R.id.original).text.toString().trim()
        t.poster = et(R.id.poster).text.toString().trim()
        t.year = et(R.id.year).text.toString().trim()
        t.genres = et(R.id.genres).text.toString().trim()
        t.description = et(R.id.desc).text.toString().trim()
        t.isMovie = isMovie
        t.sources = sources
        t.rating = meta.rating
        t.backdrop = meta.backdrop
        t.tmdbId = meta.tmdbId
        Repo.upsert(t)
        // ничего не искали вручную — дополнить из TMDB в фоне
        if (t.tmdbId == 0 && com.kino.app.data.Tmdb.autoOnSave(this)) TmdbUi.fillQuiet(this, t)
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        finish()
    }
}
