package com.example.tvlauncher

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import java.io.File

/**
 * Кнопки «Сон» и «Выключить».
 * Прав выключить устройство у обычного приложения нет, поэтому: с root — командой, иначе служба лаунчера открывает
 * системное меню питания и сама нажимает в нём «Выключить» (не нашла — меню остаётся на экране).
 */
object Power {
    private val h = Handler(Looper.getMainLooper())
    private fun on(c: Context) = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    // ---------- сон: экран выключен, устройство работает ----------

    private var awake: PowerManager.WakeLock? = null

    /**
     * Экран гаснет, а само устройство не засыпает. Без этого проектор (HA109) через минуту уходит в полный сон:
     * Wi‑Fi и Bluetooth отключаются, и пульт по Bluetooth его уже не включает. Отпускаем, как только экран включился.
     * На батарее не держим — телефон или планшет разрядился бы.
     */
    fun stayAwake(c: Context) {
        val app = c.applicationContext
        val b = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val onBattery = b != null && b.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) && b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0
        if (onBattery || awake?.isHeld == true) return
        val l = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvlauncher:sleep").apply { setReferenceCounted(false); acquire() }
        awake = l
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) { app.unregisterReceiver(this); l.release() }
        }, IntentFilter(Intent.ACTION_SCREEN_ON))
        // экран так и не погас (нет прав) — ждать его включения незачем
        h.postDelayed({ if (on(app)) l.release() }, 15_000)
    }

    /**
     * Способы по очереди: сработал ли предыдущий, проверяем по самому экрану. [ask] — нужны права, которых пока нет.
     */
    fun sleep(c: Context, ask: () -> Unit) {
        stayAwake(c)
        val ways = ArrayList<() -> Boolean>()
        if (Build.VERSION.SDK_INT >= 28) ways += {
            LauncherAccessibilityService.inst?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true
        }
        ways += {
            val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isAdminActive(ComponentName(c, AdminReceiver::class.java))) { dpm.lockNow(); true } else false
        }
        ways += { root("input keyevent 223") }
        fun next(i: Int) {
            if (!on(c)) return
            if (i >= ways.size) { ask(); return }
            val sent = runCatching { ways[i]() }.getOrDefault(false)
            if (sent) h.postDelayed({ next(i + 1) }, 3000) else next(i + 1)
        }
        next(0)
    }

    // ---------- выключение ----------

    fun askOff(a: Activity) {
        val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(L.t("Выключить устройство?"))
            .setMessage(L.t("Включить его потом можно будет только кнопкой питания."))
            .setPositiveButton(L.t("Выключить")) { _, _ -> off(a) }
            .setNegativeButton(L.t("Отмена"), null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun off(a: Activity) {
        if (root("reboot -p")) return
        val s = LauncherAccessibilityService.inst
        if (s == null) {
            Toast.makeText(a, L.t("Включите службу лаунчера в «Специальных возможностях» — без неё выключить устройство нельзя"), Toast.LENGTH_LONG).show()
            return
        }
        s.powerOff { ok ->
            if (!ok) Toast.makeText(s, L.t("Выберите «Выключить» в меню питания"), Toast.LENGTH_LONG).show()
        }
    }

    /** Команда с правами root. false — root нет. */
    private fun root(cmd: String): Boolean {
        val su = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su").firstOrNull { File(it).exists() } ?: return false
        return runCatching { ProcessBuilder(su, "-c", cmd).start() }.isSuccess
    }
}
