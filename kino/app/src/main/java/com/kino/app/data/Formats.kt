package com.kino.app.data

object Formats {
    val video = setOf(
        "mp4", "m4v", "mkv", "mk3d", "webm", "avi", "mov", "qt", "wmv", "asf", "flv", "f4v", "3gp", "3g2",
        "ts", "m2ts", "mts", "m2t", "tp", "trp", "mpg", "mpeg", "mpe", "mpv", "m1v", "m2v", "vob", "evo",
        "ogv", "ogm", "ogx", "divx", "xvid", "rm", "rmvb", "dv", "mxf", "nut", "y4m", "h264", "h265",
        "264", "265", "hevc", "avc", "av1", "ivf", "wtv", "dvr-ms", "amv", "bik", "nsv", "gxf", "iso",
        "dat", "vro", "mod", "tod", "m4p", "f4p", "nsc", "rec", "webm", "swf", "yuv", "drc", "mjpg", "mjpeg"
    )
    val audio = setOf(
        "mp3", "aac", "adts", "m4a", "m4b", "m4r", "flac", "alac", "ape", "wav", "wv", "ogg", "oga", "opus",
        "wma", "ac3", "eac3", "ec3", "dts", "dtshd", "mka", "aiff", "aif", "aifc", "amr", "awb", "mid",
        "midi", "rmi", "kar", "mod", "xm", "it", "s3m", "mtm", "tta", "mpc", "spx", "caf", "au", "snd",
        "ra", "dsf", "dff", "mp2", "mp1", "mpa", "weba", "voc", "3ga", "w64", "gsm", "oma", "aob", "thd", "mlp", "tak"
    )
    val playlist = setOf("m3u", "m3u8", "pls", "xspf", "asx", "wpl", "cue", "b4s", "wax", "wvx", "ram")
    val subtitles = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "smi", "sami", "mpl", "txt", "usf", "jss", "psb", "rt", "pjs", "stl", "dks", "aqt", "ttml", "dfxp", "sup")

    fun ext(name: String) = name.substringAfterLast('.', "").substringBefore('?').lowercase()
    fun isVideo(name: String) = ext(name) in video
    fun isAudio(name: String) = ext(name) in audio
    fun isPlaylist(name: String) = ext(name) in playlist
    fun isMedia(name: String) = ext(name).let { it in video || it in audio || it in playlist }

    /** Естественная сортировка: «Серия 2» < «Серия 10». */
    val natural = Comparator<String> { a, b ->
        val re = Regex("\\d+|\\D+")
        val x = re.findAll(a.lowercase()).map { it.value }.toList()
        val y = re.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) {
                val d = p.trimStart('0').length - q.trimStart('0').length
                if (d != 0) d else p.trimStart('0').compareTo(q.trimStart('0'))
            } else p.compareTo(q)
            if (c != 0) return@Comparator c
        }
        x.size - y.size
    }
}
