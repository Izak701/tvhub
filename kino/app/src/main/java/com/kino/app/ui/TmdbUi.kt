package com.kino.app.ui

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Repo
import com.kino.app.data.Title
import com.kino.app.data.Tmdb

/** Диалоги и фоновые задачи TMDB. */
object TmdbUi {
    private val main = Handler(Looper.getMainLooper())

    private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    /** Поиск по названию → список вариантов → выбранный тайтл заполняется в [target]. */
    fun pick(act: Activity, query: String, isMovie: Boolean?, target: Title, onDone: () -> Unit) {
        if (!Tmdb.hasKey(act)) { askKey(act); return }
        val (q, y) = Tmdb.cleanName(query)
        toast(act, "Ищу «$q»…")
        Thread {
            val r = runCatching {
                var hits = Tmdb.search(act, q, y, isMovie)
                if (hits.isEmpty()) hits = Tmdb.search(act, q, null, null)
                hits
            }
            main.post {
                if (act.isFinishing) return@post
                r.onFailure { toast(act, "Ошибка: ${it.message}") }
                val hits = r.getOrNull() ?: return@post
                if (hits.isEmpty()) { toast(act, "В TMDB ничего не найдено"); return@post }
                MaterialAlertDialogBuilder(act).setTitle("Выберите")
                    .setItems(hits.take(15).map { it.toString() }.toTypedArray()) { _, i ->
                        Thread {
                            val res = runCatching { Tmdb.apply(act, target, hits[i], overwrite = true) }
                            main.post {
                                res.onSuccess { onDone() }.onFailure { toast(act, "Ошибка: ${it.message}") }
                            }
                        }.start()
                    }.setNegativeButton("Отмена", null).show()
            }
        }.start()
    }

    /** Тихо дополнить тайтл в фоне (только пустые поля). */
    fun fillQuiet(ctx: Context, t: Title, onDone: (() -> Unit)? = null) {
        if (!Tmdb.hasKey(ctx) || t.tmdbId != 0) return
        val app = ctx.applicationContext
        val copy = t.copy(sources = t.sources)
        Thread {
            val ok = runCatching { Tmdb.autoFill(app, copy, overwrite = false) }.getOrDefault(false)
            if (ok) main.post {
                Repo.get(t.id)?.let { cur ->
                    cur.originalName = copy.originalName; cur.description = copy.description
                    cur.year = copy.year; cur.genres = copy.genres; cur.poster = copy.poster
                    cur.backdrop = copy.backdrop; cur.rating = copy.rating; cur.tmdbId = copy.tmdbId
                    Repo.save()
                }
                onDone?.invoke()
            }
        }.start()
    }

    /** При запуске: дополнить тайтлы без постера (например, пришедшие из каталога или с сайта). */
    fun fillMissing(ctx: Context, onDone: () -> Unit) {
        if (!Tmdb.hasKey(ctx) || !Tmdb.autoOnSave(ctx)) return
        Repo.titles.filter { it.tmdbId == 0 && it.poster.isBlank() }.take(30).forEach { fillQuiet(ctx, it, onDone) }
    }

    /** Заполнить весь каталог. */
    fun fillAll(act: Activity, overwrite: Boolean, onDone: () -> Unit) {
        if (!Tmdb.hasKey(act)) { askKey(act); return }
        val list = Repo.titles.filter { overwrite || it.tmdbId == 0 }.map { it.id to it.copy(sources = it.sources) }
        if (list.isEmpty()) { toast(act, "Все тайтлы уже заполнены"); return }
        val dlg = MaterialAlertDialogBuilder(act).setTitle("TMDB").setMessage("0 из ${list.size}…")
            .setCancelable(false).show()
        Thread {
            var found = 0
            var err: String? = null
            list.forEachIndexed { i, (_, c) ->
                runCatching { if (Tmdb.autoFill(act, c, overwrite)) found++ }
                    .onFailure { e -> if (err == null) err = e.message }
                main.post { dlg.setMessage("${i + 1} из ${list.size}…") }
                if (err?.contains("ключ") == true) return@forEachIndexed
            }
            main.post {
                list.forEach { (id, c) ->
                    val cur = Repo.get(id) ?: return@forEach
                    if (c.tmdbId == 0) return@forEach
                    cur.name = c.name; cur.isMovie = c.isMovie
                    cur.originalName = c.originalName; cur.description = c.description
                    cur.year = c.year; cur.genres = c.genres; cur.poster = c.poster
                    cur.backdrop = c.backdrop; cur.rating = c.rating; cur.tmdbId = c.tmdbId
                }
                Repo.save()
                dlg.dismiss()
                toast(act, "Найдено: $found из ${list.size}" + (err?.let { " (ошибка: $it)" } ?: ""))
                onDone()
            }
        }.start()
    }

    fun askKey(act: Activity) {
        MaterialAlertDialogBuilder(act).setTitle("Нужен ключ TMDB")
            .setMessage("Бесплатно: themoviedb.org → Профиль → Настройки → API → создать ключ.\n\nЗатем вставьте его в «Ещё» → «Постеры и описания».")
            .setPositiveButton("Понятно", null).show()
    }
}
