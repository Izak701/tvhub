package com.kino.app.ui

import android.app.Activity
import android.widget.Toast
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.player.YouTube

/** Избранное Kino: страница любого сайта, ролик YouTube, файл — один список на главной и во вкладке «Избранное». */
object Favs {
    /** Страница сайта (не конкретный поток): открываем её в браузере Kino. */
    fun isPage(r: Repo.Recent) = r.page.isNotBlank() && r.uri == r.page

    /** Адрес и страница, под которыми ссылка из браузера лежит в избранном. Ролик YouTube — как ролик, остальное — как страница сайта. */
    private fun keyOf(url: String) = if (YouTube.isYoutube(url) && YouTube.videoId(url) != null) url to "" else url to url

    fun hasPage(url: String) = keyOf(url).let { (u, p) -> Repo.isFav(u, p) }
    fun togglePage(url: String, title: String) = keyOf(url).let { (u, p) -> Repo.toggleFav(u, title, p) }

    fun say(a: Activity, on: Boolean) =
        Toast.makeText(a, if (on) "★ В избранном Kino" else "Убрано из избранного", Toast.LENGTH_SHORT).show()

    /** Пункт меню ⋮ у ролика YouTube / ВК. */
    fun ytItem(a: Activity, v: YouTube.Vid): YtSheet.Item =
        YtSheet.Item(R.drawable.ic_star, if (Repo.isFav(v.url, "")) "Убрать из избранного Kino" else "В избранное Kino") { say(a, Repo.toggleFav(v.url, v.title, "")) }
}
