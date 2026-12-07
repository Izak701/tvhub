package com.example.tvlauncher

import java.net.HttpURLConnection
import java.net.URL

/** Загрузка и разбор плейлистов M3U: названия без мусора, один канал — несколько источников. */
object IptvParser {
    private val reQ = Regex("(\\d{3,4})[pi]")
    private val reBr = Regex("\\s*[\\[(][^\\])]*[\\])]")
    private val reTech = Regex("\\d{3,4}[pi]|geo|24/7|\\bhd\\b|\\bsd\\b|\\bfhd\\b|uhd|4k|backup|not |test|mirror|vpn|offline|\\bweb\\b|stream|alt")

    fun download(start: String): String {
        var u = start
        for (i in 0..6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 12000
            c.readTimeout = 20000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "VLC/3.0.18 LibVLC/3.0.18")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw RuntimeException("redirect")
                u = URL(URL(u), loc).toString()
                c.disconnect()
                continue
            }
            if (code != 200) throw RuntimeException("HTTP ${code}")
            val s = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            return s
        }
        throw RuntimeException(L.t("слишком много перенаправлений"))
    }

    // ---------- Разбор и улучшение названий ----------


    private fun titleCase(s: String): String {
        return s.split(" ").joinToString(" ") { w ->
            if (w.length <= 3) w else w.substring(0, 1).uppercase() + w.substring(1).lowercase()
        }
    }

    /** Убирает мусор из названия: [Geo-blocked], (1080p), ПОДЧЁРКИВАНИЯ, КРИК ЗАГЛАВНЫМИ. */
    private fun cleanName(raw: String): Pair<String, Int> {
        var q = 0
        reQ.find(raw)?.let { q = it.groupValues[1].toIntOrNull() ?: 0 }
        var n = reBr.replace(raw) { m -> if (reTech.containsMatchIn(m.value.lowercase())) "" else m.value }
        n = n.replace('_', ' ').replace(Regex("\\s+"), " ").trim(' ', '-', '|', '.', ',', ':')
        if (n.length > 3 && n == n.uppercase() && n.any { it.isLetter() }) n = titleCase(n)
        if (n.isEmpty()) n = raw.trim()
        return n to q
    }

    private class Acc(val name: String, val group: String) {
        val urls = ArrayList<Pair<String, Int>>()
    }

    fun parse(text: String): List<IptvChannel> {
        val map = LinkedHashMap<String, Acc>()
        var name = ""
        var grp = ""
        val re = Regex("group-title=\"([^\"]*)\"")
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", true)) {
                grp = re.find(line)?.groupValues?.get(1)?.trim() ?: ""
                name = line.substringAfterLast(',', "").trim()
            } else if (line.startsWith("#EXTGRP:", true)) {
                if (grp.isEmpty()) grp = line.substringAfter(':').trim()
            } else if (!line.startsWith("#")) {
                if (name.isEmpty()) name = line.substringAfterLast('/').take(40)
                val cn = cleanName(name)
                val key = cn.first.lowercase()
                val acc = map.getOrPut(key) { Acc(cn.first, grp.ifEmpty { L.t("Без группы") }) }
                if (acc.urls.none { it.first == line }) acc.urls.add(line to cn.second)
                name = ""
                grp = ""
                if (map.size >= 20000) break
            }
        }
        val out = ArrayList<IptvChannel>(map.size)
        for (a in map.values) {
            val sorted = a.urls.sortedByDescending { it.second }
            out.add(
                IptvChannel(
                    a.name, sorted[0].first, a.group, sorted[0].second,
                    sorted.drop(1).map { it.first }
                )
            )
        }
        out.sortWith(compareBy<IptvChannel>({ if (isCyr(it.name)) 0 else 1 }, { it.name.lowercase() }))
        return out
    }

    private fun isCyr(s: String): Boolean {
        val c = s.firstOrNull() ?: return false
        return c in 'А'..'я' || c == 'Ё' || c == 'ё'
    }
}
