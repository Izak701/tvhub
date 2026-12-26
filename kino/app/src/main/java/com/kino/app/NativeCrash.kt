package com.kino.app

import java.io.InputStream

/**
 * Отчёт Android о падении внутри системного кода (VLC, WebView): с Android 12 его отдают самому приложению.
 * Формат — protobuf (tombstone.proto); нужны только сигнал, причина и место, поэтому читаем поля сами, без библиотеки.
 */
object NativeCrash {
    private class Msg(val b: ByteArray, var p: Int, val end: Int) {
        var field = 0; var num = 0L; var sub: Msg? = null
        private fun varint(): Long {
            var r = 0L; var s = 0
            while (true) { val x = b[p++].toInt(); r = r or ((x and 0x7f).toLong() shl s); if (x and 0x80 == 0) return r; s += 7 }
        }
        fun next(): Boolean {
            if (p >= end) return false
            val k = varint(); field = (k shr 3).toInt(); num = 0; sub = null
            when ((k and 7).toInt()) {
                0 -> num = varint()
                1 -> p += 8
                2 -> { val n = varint().toInt(); sub = Msg(b, p, minOf(p + n, end)); p += n }
                5 -> p += 4
                else -> return false
            }
            return true
        }
        fun str() = String(b, p, end - p, Charsets.UTF_8)
    }

    /** Коротко: сигнал, сообщение, поток и до [max] верхних строк стека упавшего потока. */
    fun read(s: InputStream, max: Int = 24): String {
        val b = s.use { it.readBytes() }
        var tid = 0L; var signal = ""; var abort = ""; var cause = ""
        val threads = HashMap<Long, Msg>()
        val m = Msg(b, 0, b.size)
        while (m.next()) when (m.field) {
            6 -> tid = m.num
            10 -> m.sub?.let { g ->
                var name = ""; var code = ""; var at = ""
                while (g.next()) when (g.field) { 2 -> name = g.sub?.str().orEmpty(); 4 -> code = g.sub?.str().orEmpty(); 9 -> at = " адрес 0x" + java.lang.Long.toHexString(g.num) }
                signal = "$name $code$at"
            }
            14 -> abort = m.sub?.str().orEmpty()
            15 -> m.sub?.let { c -> while (c.next()) if (c.field == 1) cause = c.sub?.str().orEmpty() }
            16 -> m.sub?.let { e -> var id = 0L; while (e.next()) { if (e.field == 1) id = e.num else if (e.field == 2) e.sub?.let { threads[id] = it } } }
        }
        val sb = StringBuilder(signal)
        if (abort.isNotBlank()) sb.append("\n").append(abort.take(500))
        if (cause.isNotBlank()) sb.append("\n").append(cause.take(200))
        threads[tid]?.let { t ->
            val frames = ArrayList<String>(); var name = ""
            while (t.next()) when (t.field) {
                2 -> name = t.sub?.str().orEmpty()
                4 -> t.sub?.let { f ->
                    var pc = 0L; var fn = ""; var off = 0L; var file = ""
                    while (f.next()) when (f.field) { 1 -> pc = f.num; 4 -> fn = f.sub?.str().orEmpty(); 5 -> off = f.num; 6 -> file = f.sub?.str().orEmpty() }
                    frames += file.substringAfterLast('/') + " " + (if (fn.isEmpty()) "pc 0x" + java.lang.Long.toHexString(pc) else "$fn+$off").take(160)
                }
            }
            sb.append("\nПоток: ").append(name)
            frames.take(max).forEachIndexed { i, f -> sb.append("\n#").append(i).append(' ').append(f) }
        }
        return sb.toString()
    }
}
