package com.kino.app.ui

import android.app.Activity
import android.widget.Toast
import com.kino.app.R
import com.kino.app.data.Sync
import com.kino.app.player.PlaybackService

/** «Продолжить на…» — передать видео с текущей позиции на другое устройство с Kino в той же Wi‑Fi сети. В стиле YouTube. */
object Handoff {
    fun pick(a: Activity, s: PlaybackService, onSent: () -> Unit = {}) {
        Toast.makeText(a, "Ищу устройства с Kino…", Toast.LENGTH_SHORT).show()
        Thread {
            val list = runCatching { Sync.discover() }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (list.isEmpty()) {
                    YtSheet.menu(a, listOf(YtSheet.Item(R.drawable.ic_refresh, "Искать снова", null) { pick(a, s, onSent) }),
                        "Устройства не найдены — откройте Kino на проекторе или ТВ в той же Wi‑Fi сети")
                    return@runOnUiThread
                }
                YtSheet.menu(a, list.map { d ->
                    YtSheet.Item(if (d.name.contains("phone", true) || d.name.contains("телефон", true)) R.drawable.ic_phone else R.drawable.ic_tv,
                        d.name, "Продолжить с этого места") { send(a, s, d, onSent) }
                }, "Продолжить на…")
            }
        }.start()
    }

    private fun send(a: Activity, s: PlaybackService, d: Sync.Device, onSent: () -> Unit) {
        val pos = s.vlcTime()
        val uris = s.items.map { it.uri }; val names = s.items.map { it.name }
        val idx = s.index; val ref = s.referer; val tid = s.titleId; val sid = s.sourceId
        val stream = s.streamUrl()
        s.savePos()
        Thread {
            val r = runCatching { Sync.handoff(d, uris, names, idx, ref, tid, sid, pos, stream) }
            a.runOnUiThread {
                if (r.isSuccess) { s.pause(); Toast.makeText(a, "Продолжается на «${d.name}» с ${PlayerActivity.fmt(pos)}", Toast.LENGTH_LONG).show(); onSent() }
                else Toast.makeText(a, "Не удалось передать: ${r.exceptionOrNull()?.message ?: "нет связи"}", Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
