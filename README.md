<p align="center">
  <img src="docs/img/banner.png" alt="tvhub — семейство приложений для Android TV, проекторов и телефонов" width="100%">
</p>

<p align="center">
  <a href="https://github.com/Izak701/tvhub/releases/latest"><img src="https://img.shields.io/github/v/release/Izak701/tvhub?label=релиз&style=flat-square" alt="Последний релиз"></a>
  <a href="https://github.com/Izak701/tvhub/releases/latest"><img src="https://img.shields.io/github/downloads/Izak701/tvhub/total?label=скачиваний&style=flat-square" alt="Скачивания"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+ (Kino и Спектр — с 5.0)">
  <img src="https://img.shields.io/badge/Kotlin-100%25-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin">
</p>

<p align="center">
  <b>Русский</b> · <a href="#english">English</a>
</p>

---

Пять бесплатных приложений, которые работают вместе: главный экран для телевизора, видеоплеер, пульт в телефоне, передача файлов и визуализатор звука. Всё без рекламы, обновляется само по интернету. Сделано и проверено на проекторе с 1 ГБ памяти, ТВ‑приставке на 4 ГБ и телефоне с Android 16. Код написан прямо на телефоне в *Code On The Go*.

## Приложения

| | Приложение | Версия | Для чего | Скачать |
|:-:|---|:-:|---|:-:|
| <img src="docs/img/launcher.png" width="56"> | **Лаунчер**<br><sub>`com.example.tvlauncher`</sub> | 14.30 | Главный экран в стиле Android TV: строки приложений, обои, IPTV, заставки, кнопки пульта под себя, голосовой поиск, детский замок | [Launcher.apk](https://github.com/Izak701/tvhub/releases/latest/download/Launcher.apk) |
| <img src="docs/img/kino.png" width="56"> | **Kino**<br><sub>`com.kino.app`</sub> | 4.16 | Плеер почти любых форматов и каталог фильмов для телефона и ТВ: свой YouTube без рекламы, браузер без рекламы, серии, субтитры, озвучка, загрузки, синхронизация | [Kino.apk](https://github.com/Izak701/tvhub/releases/latest/download/Kino.apk)<br><sub>[телефон](https://github.com/Izak701/tvhub/releases/latest/download/Kino-arm64.apk) · [ТВ‑приставка](https://github.com/Izak701/tvhub/releases/latest/download/Kino-arm32.apk)</sub> |
| <img src="docs/img/pult.png" width="56"> | **Пульт**<br><sub>`com.example.pult`</sub> | 3.15 | Телефон как пульт: трекпад, клавиатура, голосовые команды, «открыть скопированное» на ТВ, показ экрана в обе стороны, управление компьютером | [Pult.apk](https://github.com/Izak701/tvhub/releases/latest/download/Pult.apk) |
| <img src="docs/img/peredacha.png" width="56"> | **Передача**<br><sub>`com.example.peredacha`</sub> | 3.12 | Файлы, текст и ссылки между устройствами по Wi‑Fi и Bluetooth, даже без роутера; докачка после обрыва | [Peredacha.apk](https://github.com/Izak701/tvhub/releases/latest/download/Peredacha.apk) |
| <img src="docs/img/spectrum.png" width="56"> | **Спектр**<br><sub>`com.example.spectrum`</sub> | 1.11 | Визуализатор звука: 8 эффектов, свои стили, заставка для лаунчера, управление светодиодной лентой ESP32 | [Spectrum.apk](https://github.com/Izak701/tvhub/releases/latest/download/Spectrum.apk) |

## Скриншоты

<table>
  <tr>
    <td width="50%"><img src="docs/screens/launcher-home.jpg" alt="Лаунчер — главный экран"><br><sub>Лаунчер: главный экран и строка «Продолжить в Kino»</sub></td>
    <td width="50%"><img src="docs/screens/kino-tv.jpg" alt="Kino на телевизоре"><br><sub>Kino на телевизоре: меню сбоку, новинки и история</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screens/kino-player.jpg" alt="Плеер Kino"><br><sub>Плеер Kino: серии, озвучка, субтитры, качество</sub></td>
    <td><img src="docs/screens/clock-saver.jpg" alt="Заставка Часы и погода"><br><sub>Заставка «Часы и погода»</sub></td>
  </tr>
</table>

<table>
  <tr>
    <td width="25%"><img src="docs/screens/kino-phone.jpg" alt="Kino на телефоне"><br><sub>Kino на телефоне</sub></td>
    <td width="25%"><img src="docs/screens/pult.jpg" alt="Пульт"><br><sub>Пульт: трекпад и кнопки</sub></td>
    <td width="25%"><img src="docs/screens/peredacha.jpg" alt="Передача"><br><sub>Передача</sub></td>
    <td width="25%"><img src="docs/screens/spectrum.jpg" alt="Спектр"><br><sub>Спектр</sub></td>
  </tr>
</table>

## Как всё связано

<p align="center"><img src="docs/img/how-it-works.png" alt="Схема: телефон, ТВ, лента ESP32 и общий облачный аккаунт" width="100%"></p>

## Установка

1. Скачайте нужные APK по ссылкам в таблице (или из [последнего релиза](https://github.com/Izak701/tvhub/releases/latest)). Kino: `Kino.apk` подходит всем; `Kino-arm64.apk` меньше и для телефонов, `Kino-arm32.apk` — для большинства ТВ‑приставок и проекторов.
2. Разрешите установку из неизвестных источников для браузера или файлового менеджера и установите.
3. **Лаунчер** — Настройка → «Главный экран» → сделать главным. Если приставка не даёт выбрать, через ADB:
   ```
   adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity
   ```
4. **Пульт и Лаунчер** — включите их службу в «Специальных возможностях», когда приложение попросит. Это нужно для управления с телефона, кнопки «Домой» и заставки поверх приложений.

Дальше приложения обновляются сами: при запуске проверяют новую версию, скачивают её со шкалой загрузки и сверяют контрольную сумму; старый файл APK потом удаляется. Вручную: Лаунчер и Пульт — Настройка → «Обновления», Передача — кнопка внизу экрана, Kino и Спектр — в настройках.

## Возможности

<details open>
<summary><b>Лаунчер</b></summary>

- Строки приложений в 1–4 ряда, свои подборки, цвета плиток, скрытые приложения
- Строка «Продолжить в Kino»: недосмотренные фильмы и серии запускаются с того же места
- Обои (свои картинки с выбором ракурса), акцентный цвет, анимации, спектрометр
- Встроенный IPTV‑плеер, режим телевизора при включении
- Заставки: чёрный экран, выключение экрана, «Спектр» поверх приложений, «Часы и погода» (open‑meteo, без ключа)
- Детский замок: выбранные приложения открываются только по PIN
- Кнопки Bluetooth‑пульта под себя: короткое и долгое нажатие на любое действие или приложение
- Голосовой поиск с кнопки микрофона пульта (системное распознавание) и из Пульта на телефоне
- «Состояние системы» и облегчённый режим для слабых приставок
- Своё окно Bluetooth, таймер сна, очистка памяти в одно касание, резервная копия
</details>

<details>
<summary><b>Kino</b></summary>

- Плеер на libVLC: почти любые форматы, аппаратное и программное декодирование, скорость, качество потока; если видео не идёт — сам пробует качество ниже и программное декодирование
- **YouTube в своём плеере**, без рекламы: главная (рекомендации вашего аккаунта, лента без конца), подписки (в том числе из Google Takeout — папка или zip), «Смотреть позже», история, каналы, поиск; подписка из Kino появляется и на YouTube
- Как в SmartTube: пропуск спонсорских вставок (SponsorBlock), субтитры YouTube, просмотренное попадает в историю аккаунта; в конце ролика — панель «Дальше» с похожими, автопереход включается по желанию
- Ссылки на YouTube из «Поделиться» открываются в плеере Kino
- Встроенный браузер с блокировкой рекламы: найденное на сайте видео Kino предлагает открыть в своём плеере (спрашивает, на страницах поиска не мешает); потоки с защитой по Referer и «замаскированные» куски идут через локальный посредник
- Серии и сезоны прямо со страницы сайта, переключение кнопками пульта, следующая серия готовится заранее
- Кнопки «Субтитры» и «Озвучка» появляются, только если их можно выбрать (в видео или на сайте)
- Пропуск заставки, таймер сна, картинка в картинке, настройки вида субтитров
- Профили, в том числе детский; голосовой поиск; уведомления о новых сериях; скачивание серий и сезонов целиком
- История с продолжением с того же места, новинки и тренды, TMDB и Trakt
- Синхронизация между устройствами по Wi‑Fi и через облако, «Продолжить на другом устройстве»: видео с телефона сразу запускается на проекторе, даже если Kino там закрыт
- Порядок строк на главной меняется, как в лаунчере
- Подсветка за телевизором (Ambilight) через ленту ESP32
- Домашний кинотеатр: несколько колонок по Wi‑Fi, калибровка микрофоном телефона, план комнаты
- Режимы интерфейса для телефона и ТВ (боковое меню)
</details>

<details>
<summary><b>Пульт</b></summary>

- Трекпад, клавиатура, кнопки пульта, голосовой ввод: говорите в телефон, текст печатается на ТВ
- Показ экрана в обе стороны: телефон ↔ Android TV ↔ компьютер
- Микрофон телефона для проектора без своего микрофона
- Кнопки в шторке телефона: «Микрофон» и «Мой экран»
- Управление компьютером с Windows, Linux или macOS (`pult_pc.py`)
- Голосовые команды с телефона («громче», «пауза», «найди…») и кнопка «Открыть скопированное» — ссылка из буфера телефона открывается на ТВ
</details>

<details>
<summary><b>Передача</b></summary>

- Файлы и текст по Wi‑Fi или Bluetooth, работает и через точку доступа телефона
- Шкала со скоростью и оставшимся временем, работает в фоне, докачивает после обрыва
- Присланная ссылка открывается на ТВ в Kino
- Автоотправка новых фото и видео с камеры на ТВ, «Принимать всегда» от своих устройств
- Пункт «Передача» в меню «Поделиться»
</details>

<details>
<summary><b>Спектр</b></summary>

- 8 эффектов (столбцы, зеркало, LED, волна, круг, осциллограф, частицы, спектрограмма), свои стили
- Источник звука: микрофон, звук самого устройства или микрофон телефона по Wi‑Fi
- Заставка для лаунчера поверх любых приложений
- Управление лентой ESP32 по Wi‑Fi (цветомузыка от звука телефона)
</details>

## Облачная синхронизация

Один общий аккаунт на все приложения. В **Kino** включите синхронизацию: Ещё → «Синхронизация» → вход через GitHub. В остальных приложениях откройте «Облачная синхронизация» → «Подключить через Kino», и Kino спросит «Разрешить?».

- Данные лежат в вашем **приватном** GitHub Gist и зашифрованы AES‑256.
- Ключ шифрования хранится только на ваших устройствах и в облако не попадает. Новое устройство получает его по PIN‑коду от главного.
- Каждое приложение хранит свой файл (`<пакет>.enc`) и обновляет его само, когда вы из него выходите.

## Домашний кинотеатр

Kino → Ещё → **Домашний кинотеатр**.

- **Источник** — ТВ с Kino (Android 10+): звук плеера уходит по Wi‑Fi на колонки, картинка сама задерживается под них.
- **Колонки** — телефоны, планшеты, старые Android-устройства с Kino («Это устройство — колонка») или ESP32 с усилителем MAX98357A ([`esp32/HomeSpeaker_ESP32.ino`](esp32/HomeSpeaker_ESP32.ino)). Роли: фронт, центр, тыл, сабвуфер; стерео раскладывается автоматически.
- **Калибровка** — телефон на месте зрителя слушает тестовый звук каждой колонки и выставляет задержку, громкость и эквалайзер. Ещё три замера рядом дают **план комнаты** и гулкость (RT60).

## Обычный пульт

Bluetooth‑пульт с микрофоном работает сразу. В Лаунчере (Настройка → «Кнопки пульта») любой кнопке можно назначить действие на короткое и на долгое нажатие. Кнопка микрофона отдаётся системному голосовому поиску, а Kino отвечает на него своими результатами. Если системного распознавания на приставке нет, говорите в Пульт на телефоне.

## Лента ESP32 (цветомузыка и Ambilight)

Прошивка: [`esp32/ColorMusic_ESP32.ino`](esp32/ColorMusic_ESP32.ino), 11 режимов, управление через веб‑страницу и кнопку.

| Режим | Откуда цвета | Порт |
|---|---|---|
| «От телефона» | Спектр на телефоне | UDP 47810 (`CM1`) |
| «Подсветка ТВ» | Плеер Kino: цвета по краям кадра | UDP 47811 (`AM1`) |

Лента клеится по периметру телевизора, начиная с левого нижнего угла, по часовой стрелке. Если иначе, поправьте `AMBI_START` и `AMBI_REV` в прошивке. В Kino: Ещё → «Подсветка за ТВ» → IP ленты.

## Пульт на компьютере

```
pip install pynput
python3 pult_pc.py
```

Для показа экрана нужны `ffmpeg` и `ffplay` в `PATH`. Программа покажет PIN и адрес, в Пульте выберите «Компьютер».

## Обновления по интернету

Приложения читают [`updates.json`](updates.json) из этого репозитория:

```json
{"apps":[
 {"pkg":"com.kino.app","code":119,"name":"4.16","url":"https://github.com/Izak701/tvhub/releases/latest/download/Kino.apk","sha256":"…","notes":"Что нового"}
]}
```

Выпуск делает GitHub Actions (см. «Сборка»): он сам пишет `updates.json` с контрольными суммами. Тексты «Что нового» — в `release-notes.json`. У Kino в релизе три файла: `Kino-arm64.apk` (телефоны), `Kino-arm32.apk` (большинство ТВ-приставок) и общий `Kino.apk`; приложения сами берут нужный.

## Сборка

Всё в одном репозитории, каждое приложение — отдельный Gradle-проект:

```
launcher/  kino/  pult/  peredacha/  spectrum/   приложения (собираются и в Code On The Go)
common/                                          общий код: облако, обновления, журнал ошибок
tools/sync-common.sh                             раскладывает common/ по приложениям
esp32/                                           прошивки: цветомузыка + Ambilight, колонка кинотеатра
.github/workflows/build.yml                      сборка и выпуск
```

Общий код правится только в `common/`, затем `bash tools/sync-common.sh`.

**Автосборка.** Изменения делаются в отдельной ветке, GitHub собирает все 5 приложений и проверяет их (lint: вызовы, которых нет на старых Android). Затем открывается pull request; когда его сливают (MERGE) в `main`, выпуск идёт сам: релиз со всеми APK и новый `updates.json` с версиями и контрольными суммами sha256 — приложения проверят файл перед установкой. Вручную: Actions → *Build & release* → *Run workflow* → «Выпустить».

**NewPipe.** Раз в неделю проверяется новая версия библиотеки разбора YouTube (NewPipe Extractor); если она вышла, создаётся задача со ссылкой на готовую ветку.

**Ключ подписи** (Settings → Secrets and variables → Actions): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Это должен быть тот же ключ, которым подписаны установленные приложения, иначе обновление не встанет. Если приложения собирались в Code On The Go без своего ключа, это отладочный ключ телефона: в терминале Code On The Go выполните `base64 -w0 ~/.android/debug.keystore > /sdcard/Download/ks.txt` и вставьте текст файла в `KEYSTORE_BASE64`; пароль и пароль ключа — `android`, имя — `androiddebugkey`. Если у приложения свой ключ — секреты `KEYSTORE_KINO_BASE64` и т.п. Ключи в репозиторий не кладутся (они в `.gitignore`).

## Языки

Русский, English, Қазақша, Українська, Türkçe, Français (Настройка → Язык / Language / Тіл). Строки в коде на русском: `L.t("Текст")`, переводы — в `app/src/main/assets/lang/<код>.json`.

## Обратная связь

Хобби‑проект, код открыт как есть. Нашли ошибку — в любом приложении есть «Сообщить об ошибке»: оно соберёт описание, устройство, последний сбой или зависание и журнал и создаст [issue](https://github.com/Izak701/tvhub/issues) (или отправит текст любым способом). После вылета или зависания приложение само предложит отправить отчёт.

---

<a id="english"></a>

## English

**tvhub** is a family of five free Android apps that work together: an Android TV–style **Launcher** (rows of apps, IPTV, screensavers, parental PIN, *Continue in Kino* row), **Kino** (a libVLC player and catalog for phone and TV: ad‑free YouTube with subscriptions and SponsorBlock, ad‑blocking browser, episodes from site pages, subtitles and voice‑over choice, downloads, sync), **Pult** (phone as a remote: trackpad, keyboard, voice typing, screen mirroring both ways, PC control), **Peredacha** (files, text and links over Wi‑Fi/Bluetooth with resume, auto‑send camera photos to the TV) and **Spectrum** (sound visualizer, launcher screensaver, ESP32 LED strip control).

- **Install:** download the APKs from the [latest release](https://github.com/Izak701/tvhub/releases/latest), allow unknown sources, enable the accessibility service for Pult and Launcher when asked.
- **Cloud sync:** enable sync in Kino (GitHub, private Gist, AES‑256; the key never leaves your devices), then tap *Cloud sync → Connect via Kino* in the other apps.
- **Home theater:** Kino → More → *Home theater*: several Wi‑Fi speakers (Android devices or ESP32 + MAX98357A), calibration with the phone microphone, room plan.
- **Remote:** any Bluetooth remote works; remap short/long presses in Launcher, the mic key opens system voice search.
- **ESP32:** firmware `esp32/ColorMusic_ESP32.ino`; *From phone* mode listens on UDP 47810, *TV backlight (Ambilight)* on UDP 47811.
- **Updates:** apps read `updates.json` and verify sha256; merging a pull request into `main` builds and publishes a release automatically.
- **Bug reports:** every app has *Report a problem* (device info, last crash or freeze, log → GitHub issue).
- **Languages:** Russian, English, Kazakh, Ukrainian, Turkish, French.
