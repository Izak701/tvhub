package com.kino.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Fetcher
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Source
import com.kino.app.data.Title

class TitleActivity : AppCompatActivity() {
    /** Ушли из Kino с открытым мини-плеером — видео продолжается в «картинке в картинке». */
    override fun onUserLeaveHint() { super.onUserLeaveHint(); MiniPlayer.onLeave(this) }

    /** Переход внутри Kino — не «уход из приложения»: мини-плеер остаётся мини-плеером. */
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: android.os.Bundle?) {
        MiniPlayer.noteInternalNav(); super.startActivityForResult(intent, requestCode, options)
    }

    private lateinit var t: Title
    private var srcIdx = 0
    private var descExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_title)
        findViewById<ImageButton>(R.id.backBtn).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.editBtn).setOnClickListener {
            startActivity(Intent(this, EditTitleActivity::class.java).putExtra("id", t.id))
        }
        findViewById<TextView>(R.id.desc).setOnClickListener {
            descExpanded = !descExpanded
            (it as TextView).maxLines = if (descExpanded) Int.MAX_VALUE else 4
        }
        findViewById<ImageButton>(R.id.favBtn).setOnClickListener {
            t.favorite = !t.favorite; Repo.save(); bindHeader()
        }
        findViewById<MaterialButton>(R.id.statusBtn).setOnClickListener { chooseStatus() }
        // 🔍 рядом со «Смотреть»: найти на сайтах, где уже смотрели, или в Anixart / HDrezka
        findViewById<ImageButton>(R.id.findBtn).setOnClickListener { com.kino.app.ui.home.HomeActions.searchOnSites(this, t.name) }
        // долгое нажатие «Смотреть» — открыть в Anixart / HDrezka, если установлены
        findViewById<MaterialButton>(R.id.watchBtn).setOnLongClickListener {
            val items = ExtApps.menuItems(this, t.name)
            if (items.isEmpty()) { Toast.makeText(this, "Anixart или HDrezka не установлены", Toast.LENGTH_SHORT).show(); return@setOnLongClickListener true }
            MaterialAlertDialogBuilder(this).setTitle(t.name).setItems(items.map { it.first }.toTypedArray()) { _, w -> items[w].second() }.show()
            true
        }
        findViewById<MaterialButton>(R.id.watchBtn).setOnClickListener {
            val s = t.sources.getOrNull(srcIdx) ?: return@setOnClickListener
            Play.start(this, t, s, nextIndex(s))
        }
    }

    override fun onResume() {
        super.onResume()
        val found = Repo.get(intent.getStringExtra("id"))
        if (found == null) { finish(); return }
        t = found
        srcIdx = t.sources.indexOfFirst { it.id == t.lastSourceId }.coerceAtLeast(0)
        bindHeader()
        bindSources()
        bindEpisodes()
        refreshAuto()
    }

    /** Подтягивает новые серии по общим ссылкам (не чаще раза в 15 минут). */
    private fun refreshAuto() {
        val now = System.currentTimeMillis()
        val due = t.sources.filter { it.autoUrl.startsWith("http") && now - it.updatedAt > 15 * 60_000 }
        if (due.isEmpty()) return
        val title = t
        Thread {
            var added = 0
            due.forEach { s ->
                runCatching { Fetcher.episodes(s.autoUrl, s.referer, title.isMovie) }.getOrNull()?.let { eps ->
                    if (eps.isNotEmpty()) {
                        // ручные названия сохраняем, если ссылка та же
                        val old = s.episodes.associateBy { it.url }
                        eps.forEach { e -> old[e.url]?.let { e.name = it.name } }
                        added += (eps.size - s.episodes.size).coerceAtLeast(0)
                        s.episodes = eps
                    }
                }
                s.updatedAt = now
            }
            runOnUiThread {
                Repo.save()
                if (isFinishing || t !== title) return@runOnUiThread
                bindHeader(); bindSources(); bindEpisodes()
                if (added > 0) Toast.makeText(this, "Новых серий: $added", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun bindHeader() {
        val backdrop = findViewById<ImageView>(R.id.backdrop)
        ImageLoader.load(backdrop, t.backdrop.ifBlank { t.poster })
        if (Build.VERSION.SDK_INT >= 31) backdrop.setRenderEffect(RenderEffect.createBlurEffect(40f, 40f, Shader.TileMode.CLAMP))
        ImageLoader.load(findViewById(R.id.poster), t.poster)
        findViewById<TextView>(R.id.name).text = t.name
        findViewById<TextView>(R.id.original).apply {
            text = t.originalName; visibility = if (t.originalName.isBlank()) View.GONE else View.VISIBLE
        }
        val total = t.episodeCount
        findViewById<TextView>(R.id.meta).text = buildString {
            append(if (t.isMovie) "Фильм" else "Сериал")
            if (t.year.isNotBlank()) append(" • ${t.year}")
            if (t.rating.isNotBlank()) append(" • ★ ${t.rating}")
            if (!t.isMovie) append("\nЭпизоды: ${Repo.watchedCount(t)} из $total")
            append("\nИсточников: ${t.sources.size}")
        }
        findViewById<TextView>(R.id.genres).apply {
            text = t.genres.split(",").map { it.trim() }.filter { it.isNotEmpty() }.joinToString("  ·  ")
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.desc).apply {
            text = t.description; visibility = if (t.description.isBlank()) View.GONE else View.VISIBLE
        }
        findViewById<ImageButton>(R.id.favBtn).imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (t.favorite) R.color.gold else R.color.text2)
        )
        findViewById<MaterialButton>(R.id.statusBtn).apply {
            text = if (t.status == ListStatus.NONE) "Добавить в список" else t.status.label
            val c = ContextCompat.getColor(context, if (t.status == ListStatus.NONE) R.color.text else TitleAdapter.statusColor(t.status))
            setTextColor(c); iconTint = ColorStateList.valueOf(c)
        }
        bindWatchButton()
    }

    private fun bindWatchButton() {
        val btn = findViewById<MaterialButton>(R.id.watchBtn)
        val s = t.sources.getOrNull(srcIdx)
        if (s == null || s.episodes.isEmpty()) {
            btn.isEnabled = false; btn.text = "Нет ссылок — нажмите ✎"; return
        }
        btn.isEnabled = true
        val i = nextIndex(s)
        val started = t.lastWatchedAt > 0
        btn.text = when {
            t.isMovie && s.episodes.size == 1 -> if (started) "Продолжить" else "Смотреть"
            started -> "Продолжить · ${s.episodes[i].name}"
            else -> "Смотреть · ${s.episodes[i].name}"
        }
    }

    /** Следующая серия: последняя открытая (если не досмотрена) или первая непросмотренная. */
    private fun nextIndex(s: Source): Int {
        val last = s.episodes.indexOfFirst { it.url == t.lastEpisodeUrl }
        if (last >= 0) {
            return if (Repo.isWatched(s.episodes[last].url) && last < s.episodes.lastIndex) last + 1 else last
        }
        // источник сменили — ищем по номеру серии из другого источника
        val other = t.sources.firstNotNullOfOrNull { o -> o.episodes.indexOfFirst { it.url == t.lastEpisodeUrl }.takeIf { it >= 0 } }
        if (other != null) return other.coerceAtMost(s.episodes.lastIndex)
        return s.episodes.indexOfFirst { !Repo.isWatched(it.url) }.takeIf { it >= 0 } ?: 0
    }

    private fun bindSources() {
        val group = findViewById<ChipGroup>(R.id.sourceChips)
        group.removeAllViews()
        val show = t.sources.size > 1
        group.visibility = if (show) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.sourcesLabel).visibility = if (show) View.VISIBLE else View.GONE
        t.sources.forEachIndexed { i, s ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = "${s.name.ifBlank { "Источник ${i + 1}" }} (${s.episodes.size})"
                isCheckable = true
                isChecked = i == srcIdx
                setOnClickListener {
                    srcIdx = i; t.lastSourceId = s.id; Repo.save()
                    bindWatchButton(); bindEpisodes()
                }
            }
            group.addView(chip)
        }
    }

    private fun bindEpisodes() {
        val box = findViewById<LinearLayout>(R.id.episodes)
        box.removeAllViews()
        val s = t.sources.getOrNull(srcIdx)
        findViewById<TextView>(R.id.episodesLabel).text = if (t.isMovie) "Видео" else "Серии"
        if (s == null) return
        val inf = LayoutInflater.from(this)
        s.episodes.forEachIndexed { i, ep ->
            val v = inf.inflate(R.layout.item_episode, box, false)
            v.findViewById<TextView>(R.id.num).text = "${i + 1}"
            v.findViewById<TextView>(R.id.epName).text = ep.name
            val p = Repo.progress[ep.url]
            val watched = p?.watched == true
            val isLast = ep.url == t.lastEpisodeUrl
            v.findViewById<TextView>(R.id.epInfo).text = when {
                watched -> "Просмотрено"
                p != null && p.duration > 0 && p.position > 0 -> "Остановились на ${fmt(p.position)} из ${fmt(p.duration)}"
                else -> (if (Play.isDirect(ep.url)) "Видео · " else "Веб · ") + ep.url.substringAfter("://").substringBefore("/")
            }
            v.findViewById<TextView>(R.id.num).setTextColor(ContextCompat.getColor(this, if (isLast) R.color.accent else R.color.text))
            v.findViewById<ProgressBar>(R.id.epProgress).apply {
                if (!watched && p != null && p.duration > 0 && p.position > 0) {
                    visibility = View.VISIBLE; max = 1000; progress = (p.position * 1000 / p.duration).toInt()
                } else visibility = View.GONE
            }
            v.findViewById<ImageView>(R.id.epWatched).visibility = if (watched) View.VISIBLE else View.INVISIBLE
            v.setOnClickListener { Play.start(this, t, s, i) }
            v.setOnLongClickListener { episodeMenu(v, s, i); true }
            box.addView(v)
        }
    }

    private fun episodeMenu(anchor: View, s: Source, i: Int) {
        val ep = s.episodes[i]
        val watched = Repo.isWatched(ep.url)
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, if (watched) "Снять отметку просмотра" else "Отметить просмотренной")
            menu.add(0, 5, 1, "Отметить все до этой включительно")
            menu.add(0, 2, 2, "Встроенный плеер")
            menu.add(0, 3, 3, "Веб-плеер")
            menu.add(0, 4, 4, "Внешний плеер")
            menu.add(0, 6, 5, "Копировать ссылку")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> { Repo.setWatched(t, s, i, !watched); bindHeader(); bindEpisodes() }
                    5 -> { (0..i).forEach { k -> Repo.setWatched(t, s, k, true) }; bindHeader(); bindEpisodes() }
                    2 -> Play.start(this@TitleActivity, t, s, i, Play.Mode.NATIVE)
                    3 -> Play.start(this@TitleActivity, t, s, i, Play.Mode.WEB)
                    4 -> Play.start(this@TitleActivity, t, s, i, Play.Mode.EXTERNAL)
                    6 -> {
                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", ep.url))
                        Toast.makeText(this@TitleActivity, "Скопировано", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
        }.show()
    }

    private fun chooseStatus() {
        val all = ListStatus.values()
        MaterialAlertDialogBuilder(this)
            .setTitle("Список")
            .setSingleChoiceItems(all.map { it.label }.toTypedArray(), all.indexOf(t.status)) { d, which ->
                t.status = all[which]; Repo.save(); bindHeader(); d.dismiss()
            }.show()
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
