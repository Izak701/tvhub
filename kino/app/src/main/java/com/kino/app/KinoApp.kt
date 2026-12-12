package com.kino.app

import android.app.Application
import com.kino.app.data.Repo
import com.kino.app.ui.ImageLoader

class KinoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.kino.app.CrashLog.install(this)
        com.kino.app.data.Profiles.init(this) // до загрузки истории: у профиля свои файлы
        Repo.init(this)
        ImageLoader.init(this)
        com.kino.app.ui.home.Covers.init(this)
        com.kino.app.data.AdBlock.init(this)
        com.kino.app.data.Cloud.init(this)
        com.kino.app.player.Vk.init(this)
        com.kino.app.data.Devices.init(this)
        com.kino.app.ui.DevicesUi.install()
        com.kino.app.data.Sync.init(this)
        com.kino.app.ui.MiniPlayer.init(this)
        com.kino.app.data.AutoUpdate.init(this) // автообновление по расписанию (если включено)
        com.kino.app.data.NewEpisodes.schedule(this)
        com.kino.app.data.Background.start(this) // на ТВ — ждать видео с телефона
    }
}
