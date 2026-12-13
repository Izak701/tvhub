package com.kino.app.ui

import android.app.Activity
import android.widget.Toast
import com.kino.app.player.PlaybackService
import com.kino.app.player.YouTube

/** «Добавить в очередь», как в YouTube: встаёт после текущего видео; если ничего не играет — включается сразу. */
object YtQueue {
    fun add(a: Activity, v: YouTube.Vid) {
        val s = PlaybackService.instance
        if (s != null && s.enqueue(v.url, v.title)) { Toast.makeText(a, "Добавлено в очередь", Toast.LENGTH_SHORT).show(); return }
        YtWatchActivity.open(a, listOf(v.url), listOf(v.title), 0)
    }
}
