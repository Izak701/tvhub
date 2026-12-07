package com.example.pult

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Кнопки в шторке (быстрые настройки): «Микрофон» — раздача микрофона по Wi‑Fi,
 * «Мой экран» — показ экрана телефона на подключённом устройстве.
 * Добавить: опустить шторку → карандаш «Изменить» → перетащить кнопки Пульта.
 */
object Tiles {
    fun refresh(ctx: Context) {
        runCatching { TileService.requestListeningState(ctx, ComponentName(ctx, MicTile::class.java)) }
        runCatching { TileService.requestListeningState(ctx, ComponentName(ctx, ScreenTile::class.java)) }
    }

    /** Открыть экран из шторки (шторка сворачивается). */
    @Suppress("DEPRECATION")
    fun launch(svc: TileService, i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(svc, i.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            svc.startActivityAndCollapse(pi)
        } else svc.startActivityAndCollapse(i)
    }

    fun paint(tile: Tile?, on: Boolean, label: String, sub: String?) {
        tile ?: return
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = label
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = sub
        tile.updateTile()
    }
}

/** Раздача микрофона телефона по Wi‑Fi (для проектора/ТВ без микрофона). */
class MicTile : TileService() {
    override fun onStartListening() = update()

    private fun update() {
        val on = MicShareService.running
        Tiles.paint(qsTile, on, L.t("Микрофон"),
            if (on) L.f("слушают: {}", MicShareService.listeners) else L.t("выкл"))
    }

    override fun onClick() {
        if (MicShareService.running) {
            MicShareService.stop(this)
            Tiles.paint(qsTile, false, L.t("Микрофон"), L.t("выкл"))
            return
        }
        // Включаем через короткий невидимый экран: Android разрешает запуск микрофона только из открытого приложения
        // (и там же можно спросить разрешение).
        Tiles.launch(this, Intent(this, TileActionActivity::class.java).setAction(TileActionActivity.MIC_ON))
    }
}

/** Показ экрана телефона на устройстве, которым управляет Пульт. */
class ScreenTile : TileService() {
    override fun onStartListening() = update()

    private fun update() {
        val connected = ControlActivity.running
        Tiles.paint(qsTile, ControlActivity.pushing, L.t("Мой экран"),
            when {
                ControlActivity.pushing -> L.t("показывается")
                connected -> L.t("выкл")
                else -> L.t("нет подключения")
            })
        if (!connected) qsTile?.let { it.state = Tile.STATE_INACTIVE; it.updateTile() }
    }

    override fun onClick() {
        if (ControlActivity.running) {
            Tiles.launch(this, Intent(this, ControlActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(ControlActivity.EXTRA_TOGGLE_PUSH, true))
        } else {
            Tiles.launch(this, Intent(this, MainActivity::class.java).putExtra("tile_hint", true))
        }
    }
}

/** Невидимый экран-посредник для кнопок шторки: спросить разрешение и запустить службу. */
class TileActionActivity : Activity() {
    companion object {
        const val MIC_ON = "com.example.pult.tile.MIC_ON"
        private const val REQ = 41
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (intent?.action == MIC_ON) micOn() else finish()
    }

    private fun micOn() {
        val need = ArrayList<String>()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need += android.Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need += android.Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), REQ); return }
        MicShareService.start(this)
        Ui.toast(this, L.t("Микрофон раздаётся по Wi‑Fi"))
        Tiles.refresh(this)
        finish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) micOn()
        else { Ui.toast(this, L.t("Без доступа к микрофону раздавать звук нельзя")); finish() }
    }
}
