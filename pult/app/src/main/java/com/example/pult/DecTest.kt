package com.example.pult
import android.app.Activity
import android.media.*
import android.os.Bundle
import android.util.Log
import android.view.*
class DecTest : Activity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b)
        val sv = SurfaceView(this); setContentView(sv)
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {}
            override fun surfaceCreated(h: SurfaceHolder) { Thread { try { run(h) } catch (e: Throwable) { Log.e("DECTEST", "fail", e) } }.start() }
        })
    }
    fun run(h: SurfaceHolder) {
        val w = 720; val hh = 1600
        var d = VideoDecoder(h.surface, w, hh); d.start(); Log.i("DECTEST", "start err='${d.error}'")
        d.stop(); d = VideoDecoder(h.surface, w, hh); d.start()   // та же поверхность сразу после закрытия
        val c = MediaCodec.createEncoderByType("video/avc")
        val f = MediaFormat.createVideoFormat("video/avc", w, hh)
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        f.setInteger(MediaFormat.KEY_BIT_RATE, 2000000); f.setInteger(MediaFormat.KEY_FRAME_RATE, 30); f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); val s = c.createInputSurface(); c.start()
        val info = MediaCodec.BufferInfo(); var cfg = ByteArray(0); var n = 0
        for (k in 0 until 150) {
            val cv = s.lockHardwareCanvas(); cv.drawColor(if (k % 2 == 0) 0xFF22AA44.toInt() else 0xFF2244AA.toInt()); s.unlockCanvasAndPost(cv); Thread.sleep(33)
            while (true) { val i = c.dequeueOutputBuffer(info, 5000); if (i < 0) break
                val bb = c.getOutputBuffer(i)!!; val a = ByteArray(info.size); bb.position(info.offset); bb.get(a)
                if (info.flags and 2 != 0) cfg = a else { val key = info.flags and 1 != 0; d.feed(if (key) cfg + a else a, key); n++ }
                c.releaseOutputBuffer(i, false) }
        }
        Log.i("DECTEST", "RESULT sent=$n fed=${d.fed} shown=${d.shown} err='${d.error}'")
    }
}
