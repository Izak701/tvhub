package com.example.pult

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.wifi.WifiManager
import android.os.Build
import org.json.JSONObject
import java.io.File

/** Описание «железа»: что умеет устройство в части картинки и сети. */
class Caps(
    val name: String,
    val os: String,
    val score: Int,
    val ramMb: Int,
    val cores: Int,
    val ghz: Float,
    val hwEnc: Boolean,
    val hwDec: Boolean,
    val encW: Int,
    val encH: Int,
    val encFps: Int,
    val decW: Int,
    val decH: Int,
    val linkMbps: Int,
    val screenW: Int,
    val screenH: Int,
    val soc: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("os", os).put("score", score).put("ramMb", ramMb).put("cores", cores)
        .put("ghz", ghz.toDouble()).put("hwEnc", hwEnc).put("hwDec", hwDec)
        .put("encW", encW).put("encH", encH).put("encFps", encFps)
        .put("decW", decW).put("decH", decH).put("linkMbps", linkMbps)
        .put("screenW", screenW).put("screenH", screenH).put("soc", soc)

    fun level(): String = when {
        score < 30 -> L.t("слабое")
        score < 55 -> L.t("среднее")
        score < 80 -> L.t("хорошее")
        else -> L.t("мощное")
    }

    fun report(): String =
        "${name} — ${score}/100 (${level()})\n" +
            L.f("Процессор: {}, ядер {}", soc, cores) + (if (ghz > 0f) L.t(", до ") + String.format("%.1f", ghz) + L.t(" ГГц") else "") + "\n" +
            L.f("Память: {} МБ\n", ramMb) +
            L.t("Кодирование видео: ") + (if (hwEnc) L.t("аппаратное") else L.t("программное")) + L.f(", до {}×{}\n", encW, encH) +
            L.t("Показ видео: ") + (if (hwDec) L.t("аппаратный") else L.t("программный")) + L.f(", до {}×{}\n", decW, decH) +
            L.f("Экран: {}×{}", screenW, screenH) + (if (linkMbps > 0) L.f("\nWi‑Fi: {} Мбит/с", linkMbps) else "")

    companion object {
        fun fromJson(o: JSONObject) = Caps(
            o.optString("name", L.t("Устройство")), o.optString("os", "pc"), o.optInt("score", 50),
            o.optInt("ramMb", 4096), o.optInt("cores", 4), o.optDouble("ghz", 0.0).toFloat(),
            o.optBoolean("hwEnc", false), o.optBoolean("hwDec", true),
            o.optInt("encW", 1920), o.optInt("encH", 1080), o.optInt("encFps", 30),
            o.optInt("decW", 1920), o.optInt("decH", 1080), o.optInt("linkMbps", 0),
            o.optInt("screenW", 1920), o.optInt("screenH", 1080), o.optString("soc", "")
        )
    }
}

/** Разбор «как в AIDA»: смотрим, что есть у устройства, и ставим оценку 0–100. */
object Hw {
    private fun isHw(i: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated && !i.isSoftwareOnly
        else !(i.name.startsWith("OMX.google") || i.name.startsWith("c2.android"))

    private fun findCodec(enc: Boolean): MediaCodecInfo? {
        return try {
            val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { ci ->
                ci.isEncoder == enc && ci.supportedTypes.any { it.equals("video/avc", true) }
            }
            all.firstOrNull { isHw(it) } ?: all.firstOrNull()
        } catch (e: Throwable) {
            null
        }
    }

    private class CodecLimits(val hw: Boolean, val w: Int, val h: Int, val fps: Int)

    private fun limits(enc: Boolean): CodecLimits {
        val ci = findCodec(enc) ?: return CodecLimits(false, 1280, 720, 30)
        return try {
            val vc = ci.getCapabilitiesForType("video/avc").videoCapabilities
            val w = vc.supportedWidths.upper
            val h = vc.supportedHeights.upper
            var fps = 30
            for ((sw, sh) in listOf(1920 to 1080, 1280 to 720)) {
                try {
                    fps = vc.getSupportedFrameRatesFor(sw, sh).upper.toInt()
                    break
                } catch (e: Throwable) {
                }
            }
            CodecLimits(isHw(ci), maxOf(w, h), minOf(w, h), fps)
        } catch (e: Throwable) {
            CodecLimits(isHw(ci), 1920, 1080, 30)
        }
    }

    private fun maxCpuGhz(): Float {
        var best = 0L
        try {
            val dir = File("/sys/devices/system/cpu")
            dir.listFiles()?.forEach { c ->
                if (c.name.startsWith("cpu") && c.name.length > 3 && c.name[3].isDigit()) {
                    try {
                        val v = File(c, "cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                        if (v > best) best = v
                    } catch (e: Throwable) {
                    }
                }
            }
        } catch (e: Throwable) {
        }
        return best / 1_000_000f
    }

    fun wifiMbps(ctx: Context): Int = try {
        @Suppress("DEPRECATION")
        (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.linkSpeed.coerceAtLeast(0)
    } catch (e: Throwable) {
        0
    }

    fun analyze(ctx: Context): Caps {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ram = (mi.totalMem / 1048576L).toInt()
        val cores = Runtime.getRuntime().availableProcessors()
        val ghz = maxCpuGhz()
        val e = limits(true)
        val d = limits(false)
        val dm = ctx.resources.displayMetrics
        val sw = maxOf(dm.widthPixels, dm.heightPixels)
        val sh = minOf(dm.widthPixels, dm.heightPixels)
        val soc = if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.isNotEmpty() && Build.SOC_MODEL != "unknown") Build.SOC_MODEL else Build.HARDWARE
        var s = 0
        s += when {
            ram >= 6000 -> 28
            ram >= 3000 -> 21
            ram >= 1800 -> 13
            ram >= 1000 -> 7
            else -> 3
        }
        s += when {
            cores >= 8 -> 18
            cores >= 6 -> 15
            cores >= 4 -> 10
            else -> 4
        }
        s += when {
            ghz >= 2.4f -> 12
            ghz >= 1.8f -> 8
            ghz > 0f -> 4
            else -> 6
        }
        s += (if (e.hw) 14 else 3) + (if (d.hw) 14 else 3)
        s += when {
            Build.VERSION.SDK_INT >= 33 -> 8
            Build.VERSION.SDK_INT >= 29 -> 5
            else -> 2
        }
        s += when {
            e.w * e.h >= 3840 * 2160 -> 6
            e.w * e.h >= 1920 * 1080 -> 4
            else -> 1
        }
        s = s.coerceIn(5, 100)
        val name = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()
        return Caps(name, "android", s, ram, cores, ghz, e.hw, d.hw, e.w, e.h, e.fps, d.w, d.h, wifiMbps(ctx), sw, sh, soc)
    }
}

/** Подобранные параметры картинки. */
class Plan(val w: Int, val h: Int, val fps: Int, val kbps: Int, val why: String) {
    fun toJson(): JSONObject = JSONObject().put("w", w).put("h", h).put("fps", fps).put("kbps", kbps).put("why", why)
    fun text(): String = L.f("{}×{}, {} кадров/с, ", w, h, fps) + (if (kbps >= 1000) String.format("%.1f", kbps / 1000f) + L.t(" Мбит/с") else L.f("{} Кбит/с", kbps))

    companion object {
        fun fromJson(o: JSONObject) = Plan(o.optInt("w", 1280), o.optInt("h", 720), o.optInt("fps", 30), o.optInt("kbps", 4000), o.optString("why", ""))
    }
}

object Planner {
    private val tierMax = intArrayOf(480, 720, 1080, 1080, 1440, 2160)
    private val tierFps = intArrayOf(24, 30, 30, 60, 60, 30)
    private val tierAt = intArrayOf(0, 30, 50, 68, 82, 93)

    private fun even(v: Float): Int = maxOf(16, (v.toInt() / 16) * 16)

    /**
     * enc — кто кодирует картинку, dec — кто её показывает. src — размер исходного экрана.
     * Берём слабое звено из двух устройств, потом учитываем сеть и ваши настройки.
     */
    fun plan(enc: Caps, dec: Caps, srcW: Int, srcH: Int, link: Int, p: SharedPreferences): Plan {
        val mode = p.getInt("q_mode", 0)
        var eff = minOf(enc.score, dec.score)
        eff = when (mode) {
            1 -> minOf(eff, 30)
            2 -> minOf(eff, 66)
            3 -> maxOf(eff, 70)
            else -> eff
        }
        var tier = 0
        for (i in tierAt.indices) if (eff >= tierAt[i]) tier = i
        var maxH = tierMax[tier]
        var fps = tierFps[tier]
        val userH = p.getInt("max_res", 0)
        if (userH > 0) maxH = minOf(maxH, userH)
        val userFps = p.getInt("max_fps", 0)
        if (userFps > 0) fps = minOf(fps, userFps)
        fps = minOf(fps, maxOf(15, enc.encFps))

        val srcShort = minOf(srcW, srcH).coerceAtLeast(2)
        val factor = minOf(1f, maxH.toFloat() / srcShort)
        var f = factor
        var w = even(srcW * f)
        var h = even(srcH * f)
        val maxPix = minOf(enc.encW.toLong() * enc.encH, dec.decW.toLong() * dec.decH)
        while (w.toLong() * h > maxPix && f > 0.2f) {
            f *= 0.92f
            w = even(srcW * f)
            h = even(srcH * f)
        }
        val bpp = when (mode) {
            1 -> 0.06f
            3 -> 0.12f
            else -> if (enc.hwEnc) 0.09f else 0.08f
        }
        var kbps = (w.toLong() * h * fps * bpp / 1000f).toInt().coerceIn(600, 40000)
        var why = L.t("слабое звено — «") + (if (enc.score <= dec.score) enc.name else dec.name) + "» (${minOf(enc.score, dec.score)}/100)"
        if (link > 0) {
            val cap = (link * 1000 * 0.35f).toInt().coerceAtLeast(800)
            if (kbps > cap) {
                kbps = cap
                why += L.f("; скорость Wi‑Fi {} Мбит/с ограничила качество", link)
            }
        }
        val userK = p.getInt("kbps", 0)
        if (userK > 0) kbps = userK
        return Plan(w, h, fps, kbps, why)
    }
}
