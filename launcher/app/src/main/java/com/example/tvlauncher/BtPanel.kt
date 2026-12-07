package com.example.tvlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast

/**
 * Своё окно Bluetooth вместо системного поиска: вкл/выкл, сопряжённые устройства (подключить/отключить),
 * «Новое устройство» (поиск) и системные настройки.
 */
@SuppressLint("MissingPermission")
object BtPanel {
    private val h = Handler(Looper.getMainLooper())
    private val connected = HashSet<String>()
    private val proxies = HashMap<Int, BluetoothProfile>()
    private val PROFILES = intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 4 /* HID_HOST */)

    private fun adapter(c: Context): BluetoothAdapter? =
        (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun hasPerm(a: Activity) = Build.VERSION.SDK_INT < 31 ||
        a.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun show(a: Activity, fallback: () -> Unit) {
        val ad = adapter(a) ?: return fallback()
        if (!hasPerm(a)) {
            if (Build.VERSION.SDK_INT >= 31) a.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 77)
            return fallback()
        }
        // узнаём, что подключено сейчас, затем рисуем окно
        connected.clear()
        var left = PROFILES.size
        val done = { if (--left == 0) h.post { draw(a, ad, fallback) } }
        for (p in PROFILES) {
            val ok = try {
                ad.getProfileProxy(a.applicationContext, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        proxies[profile] = proxy
                        try { proxy.connectedDevices.forEach { connected += it.address } } catch (e: Throwable) {}
                        done()
                    }
                    override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
                }, p)
            } catch (e: Throwable) { false }
            if (!ok) done()
        }
        h.postDelayed({ if (left > 0) { left = 0; draw(a, ad, fallback) } }, 1500) // не ждём вечно
    }

    private fun icon(d: BluetoothDevice): String = when (d.bluetoothClass?.majorDeviceClass) {
        BluetoothClass.Device.Major.AUDIO_VIDEO -> "🎧"
        BluetoothClass.Device.Major.PERIPHERAL -> "🎮"
        BluetoothClass.Device.Major.PHONE -> "📱"
        BluetoothClass.Device.Major.COMPUTER -> "💻"
        else -> "🔹"
    }

    private fun draw(a: Activity, ad: BluetoothAdapter, fallback: () -> Unit) {
        if (a.isFinishing) return
        val on = ad.isEnabled
        val devices = if (on) ad.bondedDevices.orEmpty().sortedByDescending { it.address in connected } else emptyList()
        val entries = ArrayList<MenuEntry>()
        entries += MenuEntry(if (on) L.t("Bluetooth включён") else L.t("Bluetooth выключен"), if (on) L.t("Нажмите, чтобы выключить") else L.t("Нажмите, чтобы включить"))
        if (on) {
            entries += MenuEntry(L.t("Сопряжённые устройства"), header = true)
            devices.forEach { d ->
                val c = d.address in connected
                entries += MenuEntry(icon(d) + "  " + (d.name ?: d.address), if (c) L.t("Подключено · нажмите, чтобы отключить") else L.t("Не подключено · нажмите, чтобы подключить"))
            }
            if (devices.isEmpty()) entries += MenuEntry(L.t("Пока нет сопряжённых устройств"), header = true)
            entries += MenuEntry(L.t("Ещё"), header = true)
            entries += MenuEntry("＋  " + L.t("Новое устройство"), L.t("Поиск колонок, наушников, пультов"))
        }
        entries += MenuEntry("⚙  " + L.t("Системные настройки Bluetooth"))
        UiDialogs.menuEx(a, "Bluetooth", entries) { i ->
            val e = entries[i]
            when {
                i == 0 -> toggle(a, ad, fallback)
                e.text.startsWith("＋") -> pairNew(a, fallback)
                e.text.startsWith("⚙") -> fallback()
                else -> {
                    val idx = entries.subList(0, i).count { !it.header } - 1 // минус строка вкл/выкл
                    devices.getOrNull(idx)?.let { d -> connect(a, d, d.address !in connected, fallback) }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun toggle(a: Activity, ad: BluetoothAdapter, fallback: () -> Unit) {
        val ok = try { if (ad.isEnabled) ad.disable() else ad.enable() } catch (e: Throwable) { false }
        if (!ok) {
            // Android 13+: включать может только система
            try { a.startActivity(Intent(if (ad.isEnabled) Settings.ACTION_BLUETOOTH_SETTINGS else BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            catch (e: Throwable) { fallback() }
            return
        }
        Toast.makeText(a, L.t("Подождите…"), Toast.LENGTH_SHORT).show()
        h.postDelayed({ show(a, fallback) }, 2500)
    }

    /** Подключить/отключить через скрытые методы профилей (работает на большинстве приставок и проекторов). */
    private fun connect(a: Activity, d: BluetoothDevice, on: Boolean, fallback: () -> Unit) {
        var any = false
        for ((_, p) in proxies) {
            try {
                val m = p.javaClass.getMethod(if (on) "connect" else "disconnect", BluetoothDevice::class.java)
                if (m.invoke(p, d) == true) any = true
            } catch (e: Throwable) {}
        }
        if (!any) {
            Toast.makeText(a, L.t("Система не дала подключить отсюда — откроются настройки Bluetooth"), Toast.LENGTH_LONG).show()
            fallback(); return
        }
        Toast.makeText(a, if (on) L.f("Подключаю {}…", d.name ?: "") else L.f("Отключаю {}…", d.name ?: ""), Toast.LENGTH_SHORT).show()
        h.postDelayed({ show(a, fallback) }, 3500)
    }

    private fun pairNew(a: Activity, fallback: () -> Unit) {
        for (i in listOf(
            Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity"),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        )) try { a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Throwable) {}
        fallback()
    }
}
