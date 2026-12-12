package com.kino.app.data

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.kino.app.R
import java.io.File

/**
 * Автообновление Kino (включается в «Ещё → Обновления»): раз в 3 часа в фоне проверяет релиз на GitHub,
 * качает и ставит сам. Android 12+ — без вопросов (Kino обновляет сам себя); старее — система спросит
 * «Установить?»: если Kino открыт — окно сразу, иначе — уведомление; на ТВ кнопку нажмёт служба Лаунчера.
 * Во время просмотра не обновляет — отложит до следующей проверки.
 */
object AutoUpdate {
    private const val JOB = 4711
    private const val ACTION = "com.kino.app.AUTO_UPDATE_STATUS"

    fun enabled(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("upd_silent", false)

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("upd_silent", on).apply()
        schedule(c)
        if (on) Job.runNow(c)
    }

    /** Планировщик: периодическая проверка при наличии сети. */
    fun schedule(c: Context) {
        val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        if (!enabled(c)) { js.cancel(JOB); return }
        if (js.allPendingJobs.any { it.id == JOB }) return
        js.schedule(JobInfo.Builder(JOB, ComponentName(c, Job::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(3 * 3600_000L)
            .setPersisted(true)
            .build())
    }

    // ---- какой экран Kino сейчас на виду (для окна «Установить?») ----
    @Volatile private var top: Activity? = null
    fun init(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { top = a }
            override fun onActivityPaused(a: Activity) { if (top === a) top = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        schedule(app)
    }

    private fun playing(): Boolean = runCatching { com.kino.app.player.PlaybackService.instance?.isPlayingNow() == true }.getOrDefault(false)

    /** Проверить и обновить. Возвращает текст для журнала. */
    fun runOnce(c: Context): String {
        if (!enabled(c)) return "выключено"
        val r = Updater.latestOrNull(c) ?: return "нет данных"
        if (!Updater.newer(c, r)) { File(c.cacheDir, "updates").listFiles()?.forEach { it.delete() }; return "последняя версия" }
        if (playing()) return "идёт просмотр — позже"
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        val f = File(dir, "Kino-${r.name}.apk")
        if (!f.exists() || f.length() < 1_000_000) {
            f.delete()
            FastDownload.run(r.apk, f, "Kino-Updater") { _, _ -> }
            if (r.sha256.isNotBlank() && !Updater.sha256(f).equals(r.sha256.trim(), true)) { f.delete(); error("контрольная сумма не совпала") }
        }
        if (playing()) return "скачано, ждём конца просмотра"
        install(c, f, r.name)
        return "ставлю ${r.name}"
    }

    private fun install(c: Context, f: File, name: String) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            f.inputStream().use { inp -> s.openWrite("kino.apk", 0, f.length()).use { o -> inp.copyTo(o); s.fsync(o) } }
            // на ТВ Лаунчер нажмёт «Установить» за нас (его служба специальных возможностей)
            runCatching { c.sendBroadcast(Intent("com.example.tvlauncher.AUTO_INSTALL").setPackage("com.example.tvlauncher").putExtra("pkg", c.packageName)) }
            val pend = PendingIntent.getBroadcast(c, id, Intent(c, Status::class.java).setAction(ACTION).putExtra("name", name),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            s.commit(pend.intentSender)
        }
    }

    /** Ответ установщика. */
    class Status : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
            val name = i.getStringExtra("name").orEmpty()
            android.util.Log.i("KinoUpd", "status $st ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            if (st != PackageInstaller.STATUS_PENDING_USER_ACTION) return
            @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Kino на экране — сразу окно установки; иначе — уведомление «Обновление готово»
            val a = top
            if (a != null && runCatching { a.startActivity(confirm) }.isSuccess) return
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("updates", "Обновления Kino", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, 7, confirm, PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
            nm.notify(4712, NotificationCompat.Builder(c, "updates").setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Kino $name готов к установке").setContentText("Нажмите, чтобы обновить")
                .setContentIntent(pi).setAutoCancel(true).build())
        }
    }

    /** Фоновая проверка по расписанию. */
    class Job : JobService() {
        companion object {
            fun runNow(c: Context) { Thread { runCatching { android.util.Log.i("KinoUpd", runOnce(c.applicationContext)) }
                .onFailure { android.util.Log.w("KinoUpd", "auto update", it) } }.start() }
        }
        override fun onStartJob(p: JobParameters): Boolean {
            Thread {
                runCatching { android.util.Log.i("KinoUpd", runOnce(applicationContext)) }.onFailure { android.util.Log.w("KinoUpd", "auto update", it) }
                jobFinished(p, false)
            }.start()
            return true
        }
        override fun onStopJob(p: JobParameters) = true
    }
}
