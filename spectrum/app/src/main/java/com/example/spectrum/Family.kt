package com.example.spectrum

import android.content.Context
import android.graphics.Color
import android.net.Uri

/** Единый стиль семейства: акцентный цвет берём из Лаунчера (если он есть), иначе фирменный красный. */
object Family {
    const val RED = 0xFFFF1744.toInt()
    private var cached: Int? = null

    fun accent(c: Context): Int = cached ?: (runCatching {
        c.contentResolver.query(Uri.parse("content://com.example.tvlauncher.theme/accent"), null, null, null, null)?.use {
            if (it.moveToFirst()) it.getInt(0) else null
        }
    }.getOrNull() ?: RED).also { cached = it }
}
