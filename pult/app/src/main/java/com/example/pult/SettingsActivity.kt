package com.example.pult

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.LinearLayout

class SettingsActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var sv: android.view.View

    private val prefs get() = getSharedPreferences("pult", Context.MODE_PRIVATE)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.accent = Ui.readAccent(this)
        build()
    }

    private fun choice(title: String, key: String, names: List<String>, values: List<Int>, def: Int, explain: String): LinearLayout {
        val cur = values.indexOf(prefs.getInt(key, def)).let { if (it < 0) 0 else it }
        return Ui.row(this, title, names[cur], explain) {
            Ui.pick(this, title, names, cur) { i ->
                prefs.edit().putInt(key, values[i]).apply()
                build()
            }
        }
    }

    private fun toggle(title: String, key: String, def: Boolean, explain: String): LinearLayout {
        val on = prefs.getBoolean(key, def)
        return Ui.row(this, title, if (on) L.t("Вкл") else L.t("Выкл"), explain) {
            prefs.edit().putBoolean(key, !on).apply()
            build()
        }
    }

    private fun localIps(): List<String> = try {
        java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
            .filter { it.isUp && !it.isLoopback }
            .flatMap { java.util.Collections.list(it.inetAddresses) }
            .filterIsInstance<java.net.Inet4Address>()
            .mapNotNull { it.hostAddress }
    } catch (e: Throwable) { emptyList() }

    private fun startShare() {
        val need = ArrayList<String>()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need += android.Manifest.permission.RECORD_AUDIO
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            need += android.Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 31); return }
        MicShareService.start(this)
        root.postDelayed({ build() }, 600)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 31) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) startShare()
        else Ui.toast(this, L.t("Без доступа к микрофону раздавать звук нельзя"))
    }

    private fun accessSummary(): String {
        if (MicAccess.allowAll(this)) return L.t("всем")
        val names = MicAccess.known(this).filterKeys { it in MicAccess.allowedSet(this) }.values
        return if (names.isEmpty()) L.t("никому") else names.joinToString(", ")
    }

    private fun accessDialog() {
        MicShareService.clients().forEach { MicAccess.remember(this, it.pkg, it.label) }
        val known = MicAccess.known(this)
        val active = MicShareService.clients().associateBy { it.pkg }
        val pkgs = listOf("*") + known.keys.toList()
        val labels = pkgs.map { p ->
            if (p == "*") L.t("Всем приложениям")
            else (known[p] ?: p) + (active[p]?.let { " · " + L.t("слушает сейчас") } ?: "")
        }.toTypedArray()
        val set = MicAccess.allowedSet(this)
        val checked = BooleanArray(pkgs.size) { i -> if (i == 0) MicAccess.allowAll(this) else pkgs[i] in set }
        android.app.AlertDialog.Builder(this, R.style.FamilyDialog)
            .setTitle(L.t("Кто может слышать телефон"))
            .setMultiChoiceItems(labels, checked) { _, i, c -> checked[i] = c }
            .setNegativeButton(L.t("Отмена"), null)
            .setPositiveButton(L.t("Готово")) { _, _ ->
                MicAccess.setAllowAll(this, checked[0])
                MicAccess.setAllowed(this, pkgs.indices.filter { it > 0 && checked[it] }.map { pkgs[it] }.toSet())
                build()
            }.show()
    }

    private fun build() {
        val (s, r) = Ui.page(this, L.t("Настройки"), L.t("Всё подобрано автоматически. Менять нужно только при проблемах"))
        // страница строится заново после каждого изменения: остаёмся на том же месте (и на той же строке с пульта)
        val oldY = if (::sv.isInitialized) sv.scrollY else 0
        val oldFocus = if (::root.isInitialized) root.indexOfChild(root.focusedChild) else -1
        root = r
        sv = s
        Ui.section(r, L.t("КАЧЕСТВО КАРТИНКИ"))
        Ui.add(r, choice(L.t("Режим"), "q_mode", listOf(L.t("Авто (рекомендуется)"), L.t("Экономный"), L.t("Сбалансированный"), L.t("Максимальный")), listOf(0, 1, 2, 3), 0,
            L.t("Авто сам выбирает по мощности обоих устройств и скорости сети. «Максимальный» — самая чёткая картинка, но может подтормаживать на слабых.")), 8f)
        Ui.add(r, choice(L.t("Макс. разрешение"), "max_res", listOf(L.t("Без ограничений"), "480p", "720p", "1080p", "1440p", "4K"), listOf(0, 480, 720, 1080, 1440, 2160), 0,
            L.t("Ограничивает чёткость. Ниже — быстрее и стабильнее, выше — детальнее. «Без ограничений» даёт мощным устройствам максимум.")), 8f)
        Ui.add(r, choice(L.t("Макс. кадров в секунду"), "max_fps", listOf(L.t("Без ограничений"), "24", "30", "60"), listOf(0, 24, 30, 60), 0,
            L.t("Больше кадров — плавнее движение курсора и видео, но выше нагрузка.")), 8f)
        Ui.add(r, choice(L.t("Скорость потока"), "kbps", listOf(L.t("Авто"), L.t("2 Мбит/с"), L.t("5 Мбит/с"), L.t("10 Мбит/с"), L.t("20 Мбит/с"), L.t("40 Мбит/с")), listOf(0, 2000, 5000, 10000, 20000, 40000), 0,
            L.t("Сколько данных в секунду уходит на картинку. Больше — меньше «мыла» и квадратиков, но нужна быстрая Wi‑Fi сеть.")), 8f)
        Ui.section(r, L.t("ИГРА НА УСТРОЙСТВЕ"))
        Ui.add(r, choice(L.t("Качество в игре"), "game_q", listOf(L.t("Авто — 720p, 60 кадров/с"), L.t("1080p, 30 кадров/с")), listOf(0, 1), 0,
            L.t("720p 60 — плавнее и с меньшей задержкой, подходит слабым проекторам. 1080p 30 — чётче, но движение рывками.")), 8f)
        Ui.add(r, choice(L.t("Звук игры"), "game_snd", listOf(L.t("На устройство"), L.t("На телефоне")), listOf(0, 1), 0,
            L.t("Некоторые игры запрещают записывать свой звук — тогда он остаётся на телефоне. Громкость телефона можно убавить.")), 8f)
        Ui.add(r, choice(L.t("Соединение в игре"), "game_net", listOf(L.t("Авто — Wi‑Fi Direct, иначе роутер"), L.t("Только через роутер")), listOf(0, 1), 0,
            L.t("Wi‑Fi Direct соединяет телефон и устройство напрямую — задержка меньше и ровнее. Не вышло — игра идёт через роутер.")), 8f)
        Ui.section(r, L.t("СКОРОСТЬ И ЗАДЕРЖКА"))
        Ui.add(r, toggle(L.t("Показывать задержку на устройстве"), "lat_stats", false,
            L.t("Когда экран телефона идёт на устройство, в углу видно: общая задержка, сколько занимает кодирование на телефоне, сеть и декодер устройства, и кадров в секунду. Помогает понять, что тормозит.")), 8f)
        Ui.hint(r, L.t("Приложение использует одно TCP-соединение без буферизации (TCP_NODELAY), кодек с минимальной задержкой и сбрасывает кадры, если сеть не успевает, — чтобы картинка не отставала. Для лучшей задержки используйте Wi‑Fi 5 ГГц и роутер рядом."))
        Ui.section(r, L.t("ТРЕКПАД И УПРАВЛЕНИЕ"))
        Ui.add(r, choice(L.t("Скорость мыши"), "sens2",
            listOf(L.t("1 — самая медленная"), "2", "3", "4", "5", L.t("6 (обычная)"), "7", "8", "9", L.t("10 — самая быстрая")),
            listOf(6, 9, 13, 18, 25, 35, 50, 75, 110, 160), 35,
            L.t("Насколько далеко уезжает курсор при движении пальца. Если курсор слишком шустрый на маленьком экране — выберите 1–3.")), 8f)
        Ui.add(r, choice(L.t("Ускорение мыши"), "accel", listOf(L.t("Выключено — ровная скорость"), L.t("Слабое"), L.t("Обычное")), listOf(0, 1, 2), 1,
            L.t("При быстром движении курсор едет дальше. Для точных движений выключите.")), 8f)
        Ui.add(r, choice(L.t("Скорость прокрутки"), "scroll2", listOf(L.t("Очень медленная"), L.t("Медленная"), L.t("Ниже обычной"), L.t("Обычная"), L.t("Быстрая"), L.t("Очень быстрая")), listOf(2, 4, 7, 10, 16, 25), 10,
            L.t("Прокрутка двумя пальцами и полосой справа.")), 8f)
        Ui.add(r, toggle(L.t("Обратная прокрутка"), "rev", false, L.t("Как на Mac: палец вниз — страница вниз.")), 8f)
        Ui.add(r, toggle(L.t("Клик касанием"), "tap", true, L.t("Лёгкое касание = левый клик, двумя пальцами = правый, касание и сразу вести = перетаскивание.")), 8f)
        Ui.add(r, toggle(L.t("Вибрация"), "vibe", true, L.t("Короткий отклик при кликах.")), 8f)
        Ui.add(r, toggle(L.t("Курсор на управляемом Android"), "show_cursor", true, L.t("Показывать круглый курсор поверх экрана управляемого Android-устройства.")), 8f)
        Ui.section(r, L.t("ВНЕШНИЙ ВИД"))
        Ui.add(r, Ui.row(this, "Язык / Language / Тіл", L.label(), "") {
            android.app.AlertDialog.Builder(this, R.style.FamilyDialog)
                .setTitle("Язык / Language / Тіл")
                .setSingleChoiceItems(L.labels().toTypedArray(), L.index()) { d, i ->
                    d.dismiss()
                    L.set(this, L.CODES[i])
                    recreate()
                }.show()
        }, 8f)
        Ui.add(r, choice(L.t("Размер кнопок и подписей"), "ui_scale", listOf(L.t("Мелкий"), L.t("Обычный"), L.t("Крупный"), L.t("Очень крупный")), listOf(80, 100, 125, 150), 100,
            L.t("Размер вкладок сверху, кнопок и клавиш. Больше — удобнее попадать пальцем.")), 8f)
        Ui.add(r, choice(L.t("Вид курсора (на управляемом Android)"), "cursor_style", listOf(L.t("Кольцо"), L.t("Стрелка"), L.t("Точка"), L.t("Прицел")), listOf(0, 1, 2, 3), 0,
            L.t("Как выглядит курсор на экране управляемого Android-устройства.")), 8f)
        Ui.add(r, choice(L.t("Размер курсора"), "cursor_size", listOf(L.t("Маленький"), L.t("Средний"), L.t("Крупный"), L.t("Огромный")), listOf(16, 24, 36, 52), 24,
            L.t("Крупный курсор лучше видно на телевизоре или проекторе.")), 8f)
        Ui.add(r, toggle(L.t("Закрывать окно «выбрать главный экран»"), "fix_chooser", true,
            L.t("Если система снова спрашивает, какой лаунчер главный, Пульт нажмёт «Назад» и откроет ваш лаунчер. Причину каждого такого окна пишет в журнал.")), 8f)
        Ui.add(r, toggle(L.t("Приём управления при включении"), "recv_boot", false,
            L.t("Пульт сам запускает приём управления, когда включается это устройство. Включается автоматически, когда вы открываете «Принять управление»; «Остановить приём» выключает.")), 8f)
        Ui.add(r, toggle(L.t("Автоподтверждение показа экрана"), "auto_capture", true,
            L.t("Когда Пульт сам просит разрешение на показ экрана, он нажимает «Начать» в системном окне. Нужна включённая служба «Пульт» в Специальных возможностях.")), 8f)
        Ui.section(r, L.t("МИКРОФОН ДЛЯ ПРОЕКТОРА"))
        Ui.hint(r, L.t("Телефон слушает звук рядом и передаёт его по Wi‑Fi устройствам без микрофона: спектрометру Лаунчера, «Спектру» и другим вашим приложениям. Работает в фоне и при выключенном экране."))
        Ui.add(r, Ui.row(this, L.t("Раздавать микрофон по Wi‑Fi"), if (MicShareService.running) L.t("Вкл") else L.t("Выкл"),
            if (MicShareService.running) L.f("IP этого телефона: {} · слушают: {}", localIps().joinToString(", ").ifBlank { "—" }, MicShareService.listeners)
            else L.t("Включите и выберите на проекторе источник «Микрофон телефона по Wi‑Fi».")) {
            if (MicShareService.running) { MicShareService.stop(this); r.postDelayed({ build() }, 300) } else startShare()
        }, 8f)
        Ui.add(r, Ui.row(this, L.t("Каким приложениям можно"), accessSummary(), L.t("Свои приложения разрешены сразу. Новые, которые попросят звук, появятся в списке.")) { accessDialog() }, 8f)
        Ui.section(r, L.t("БЕЗОПАСНОСТЬ"))
        Ui.add(r, Ui.row(this, L.t("Забыть подключённые устройства"), L.t("очистить"), L.t("Для следующего подключения снова понадобится PIN-код.")) {
            val e = prefs.edit()
            for (k in prefs.all.keys) if (k.startsWith("tok_")) e.remove(k)
            e.apply()
            Ui.toast(this, L.t("Готово"))
        }, 8f)
        Ui.add(r, Ui.row(this, L.t("Новый PIN-код этого устройства"), L.t("обновить"), L.t("Прекратит доступ всем, кто подключался раньше.")) {
            ServerService.newPin(this)
            Ui.toast(this, L.t("Новый PIN: ") + ServerService.pin(this))
        }, 8f)
        Ui.section(r, L.t("ОБНОВЛЕНИЯ"))
        Ui.add(r, Ui.row(this, L.t("Обновить приложения"), L.t("проверить"), L.t("Лаунчер, Пульт и Передача обновляются по интернету из файла обновлений.")) { Updater.run(this, true) }, 8f)
        Ui.add(r, Ui.row(this, L.t("Бета-версии"), if (Updater.beta(this)) L.t("вкл.") else L.t("выкл."), L.t("Новое раньше всех, но возможны ошибки. Только на этом устройстве.")) {
            Updater.setBeta(this, !Updater.beta(this))
            recreate()
        }, 8f)
        Ui.add(r, Ui.row(this, L.t("Адрес файла обновлений"), L.t("изменить"), Updater.url(this)) { Updater.setUrl(this) }, 8f)
        Ui.section(r, L.t("ОШИБКИ"))
        Ui.add(r, Ui.row(this, L.t("Ошибки и журнал"), L.t("открыть"), L.t("Здесь собрано всё, почему что-то не работает: состояние служб, сообщения и аварии. Можно скопировать и отправить разработчику или проверить нейросетью.")) {
            startActivity(android.content.Intent(this, DiagActivity::class.java))
        }, 8f)
        Ui.section(r, L.t("АНАЛИЗ УСТРОЙСТВА"))
        val c = Hw.analyze(this)
        Ui.add(r, Ui.card(this, L.t("Это устройство"), c.report()), 8f)
        Ui.hint(r, L.t("При каждом подключении оба устройства сообщают свои возможности, и приложение показывает, какие параметры подобрало. Ограничений для мощных устройств нет, пока вы сами не задали их выше."))
        setContentView(s)
        if (oldY > 0 || oldFocus >= 0) s.post { r.getChildAt(oldFocus)?.requestFocus(); s.scrollTo(0, oldY) }
    }
}
