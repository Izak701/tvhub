package com.example.pult

import android.app.Application
import android.content.Context
import java.io.File

/** Журнал событий и запись аварий: помогает понять, что пошло не так, без компьютера. */
object Dbg {
    private val lines = ArrayDeque<String>()
    private var dir: File? = null

    fun init(ctx: Context) {
        dir = ctx.filesDir
        try {
            val f = File(dir, "log.txt")
            if (f.exists()) synchronized(this) { f.readLines().takeLast(300).forEach { lines.addLast(it) } }
        } catch (e: Throwable) {
        }
    }

    fun clearLog() {
        synchronized(this) { lines.clear() }
        try {
            File(dir, "log.txt").delete()
        } catch (e: Throwable) {
        }
    }

    /** Устройство пересылает свой журнал управляющему телефону — так причину видно в одном журнале. */
    @Volatile
    var forward: ((String) -> Unit)? = null

    fun log(s: String) {
        write(s)
        try { forward?.invoke(s) } catch (e: Throwable) {}
    }

    @Synchronized
    private fun write(s: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val line = "${t} ${s}"
        lines.addLast(line)
        while (lines.size > 300) lines.removeFirst()
        try {
            val f = File(dir, "log.txt")
            if (f.length() > 60_000) f.writeText(lines.joinToString("\n") + "\n") else f.appendText(line + "\n")
        } catch (e: Throwable) {
        }
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")

    fun crashText(): String = try {
        File(dir, "crash.txt").takeIf { it.exists() }?.readText() ?: ""
    } catch (e: Throwable) {
        ""
    }

    fun clearCrash() {
        try {
            File(dir, "crash.txt").delete()
        } catch (e: Throwable) {
        }
    }

    fun saveCrash(t: Throwable) {
        try {
            File(dir, "crash.txt").writeText(android.util.Log.getStackTraceString(t) + "\n--- журнал перед аварией ---\n" + text())
        } catch (e: Throwable) {
        }
    }
}

class PultApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L.init(this)
        Dbg.init(this)
        CrashLog.install(this)
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            Dbg.saveCrash(e)
            old?.uncaughtException(th, e)
        }
    }
}
