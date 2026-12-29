package com.kino.app.ui

import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** «Смотреть в VR»: видео из плеера открывается в приложении «VR Видео» (3D на лету, для очков). Только на телефоне. */
object VrOpen {
    const val PKG = "com.vrvideo.app"
    private const val SITE = "https://github.com/Izak701/VRhub/releases/latest"

    /** @return true — видео ушло в VR, плеер можно остановить */
    fun open(a: Activity, src: String, name: String, referer: String): Boolean {
        if (runCatching { a.packageManager.getPackageInfo(PKG, 0) }.isFailure) {
            MaterialAlertDialogBuilder(a).setTitle("Нужно приложение «VR Видео»").setMessage("Скачать его можно на GitHub.")
                .setPositiveButton("Скачать") { _, _ -> runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SITE))) } }
                .setNegativeButton("Отмена", null).show()
            return false
        }
        val u = uri(a, src)
        if (u == null) {
            MaterialAlertDialogBuilder(a).setTitle("Сначала скачайте видео")
                .setMessage("Этот поток идёт кусочками, VR Видео умеет открывать только целые файлы. Нажмите ⋮ → «Скачать», а потом откройте скачанное и снова выберите «Смотреть в VR».")
                .setPositiveButton("Понятно", null).show()
            return false
        }
        val i = Intent(Intent.ACTION_VIEW).setClassName(PKG, "$PKG.MainActivity").setDataAndType(u, "video/*")
            .putExtra("name", name).putExtra("watch", true).putExtra("referer", referer).putExtra("ua", Play.currentUa)
        if (u.scheme == "content") i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return runCatching { a.startActivity(i) }.onFailure { Toast.makeText(a, "Обновите «VR Видео»: эта версия не принимает видео из Kino", Toast.LENGTH_LONG).show() }.isSuccess
    }

    private fun uri(a: Activity, src: String): Uri? {
        if (src.startsWith("content://")) return Uri.parse(src)
        if (src.startsWith("http")) {
            val stream = Regex("(?i)\\.(m3u8|mpd)(\\?|$)|/hls/|manifest").containsMatchIn(src) || com.kino.app.player.YouTube.isYoutube(src)
            return if (stream) null else Uri.parse(src)
        }
        // файл из памяти: другому приложению путь не отдать, нужен адрес из галереи Android
        val path = if (src.startsWith("file://")) Uri.parse(src).path ?: return null else src
        @Suppress("DEPRECATION")
        return runCatching {
            a.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID), MediaStore.Video.Media.DATA + "=?", arrayOf(path), null)
                ?.use { if (it.moveToFirst()) ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) else null }
        }.getOrNull()
    }
}
