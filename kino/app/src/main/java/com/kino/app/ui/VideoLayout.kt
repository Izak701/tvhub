package com.kino.app.ui

import android.content.Context
import android.util.AttributeSet
import com.kino.app.player.PlaybackService
import org.videolan.libvlc.util.VLCVideoLayout

/** Окно видео: узнаёт, что экран скрывается, раньше вложенного SurfaceView — и не даёт ему ждать занятый VLC. */
class VideoLayout @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : VLCVideoLayout(c, a) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != VISIBLE) PlaybackService.instance?.freePicture()
        super.onWindowVisibilityChanged(visibility)
    }
}
