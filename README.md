# tvhub

A small family of Android apps for TVs, projectors and phones. Built and tested on a 1 GB RAM projector, a 4 GB Android TV box and a phone with Android 16. Apps are developed directly on a phone with *Code On The Go*.

**Languages:** Русский · English · Қазақша · Українська · Türkçe · Français (Settings → Language / Язык / Тіл)

| App | Package | What it does |
|---|---|---|
| **Launcher** (Лаунчер) | `com.example.tvlauncher` | Android TV style home screen: rows of apps (1–4 lines per row), wallpapers, spectrometer, built-in IPTV player, screensaver, sleep timer, one-tap memory clean. |
| **Pult** (Пульт) | `com.example.pult` | Phone as a remote: trackpad, keyboard, TV-remote pad, screen mirroring both ways between phone, Android TV and PC. |
| **Peredacha** (Передача) | `com.example.peredacha` | Send files and text between devices over Wi‑Fi or Bluetooth, even without a router (phone hotspot works). |

Step-by-step ADB / accessibility guide: [docs/SETUP.md](docs/SETUP.md)

## Install

1. Download the APKs from the latest [Release](../../releases/latest): `Launcher.apk`, `Pult.apk`, `Peredacha.apk`.
2. Allow *Install unknown apps* for your browser / file manager and install.
3. Launcher: Settings → *Home screen* → make it the default. On projectors that ignore it:
   `adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity`
4. Pult / Launcher: enable the accessibility service when asked (needed for remote control and the Home button).

## Updates over the internet

All three apps can update themselves. They read `updates.json` from this repository:

```json
{"apps":[
 {"pkg":"com.example.pult","code":12,"name":"2.0","url":"https://github.com/<user>/tvhub/releases/latest/download/Pult.apk","notes":""}
]}
```

* Launcher: Settings → *Updates*. Pult: Settings → *Updates*. Peredacha: button at the bottom.
* To publish a new version: upload new APKs to a Release, raise `code` in `updates.json`.
* The update must be signed with the same key as the installed app.

## Pult on a PC

```
pip install pynput
python3 pult_pc.py
```

`ffmpeg` / `ffplay` must be in `PATH` for screen mirroring. The program prints a PIN and an address; in Pult choose *Control a computer*.

## Build

Android Studio or *Code On The Go*, Gradle, Kotlin, no external libraries. Each app is a separate Gradle project (`app/`).

## Translations

All UI strings in the code are Russian: `L.t("Текст")`. Translations live in `app/src/main/assets/lang/<code>.json` as `{"Русский текст": "Translation"}`. To add a language, add a JSON file and a code to `L.CODES` / `L.NAMES`.

## Status

Hobby project, code is shared as is. Bug reports are welcome: in each app open *Errors and log* (Pult) and attach the text.

---

# tvhub (по-русски)

Семейство приложений для Android: **Лаунчер** (главный экран для ТВ и проекторов с IPTV), **Пульт** (телефон как пульт, трекпад, клавиатура, показ экрана) и **Передача** (файлы и текст между устройствами по Wi‑Fi и Bluetooth). Языки: русский, English, Қазақша, Українська, Türkçe, Français.

Скачайте APK из последнего релиза, разрешите установку из неизвестных источников, включите службу «Специальные возможности» для Пульта и Лаунчера. Обновление по интернету: Настройка → Обновления.
# tvhub

A small family of Android apps for TVs, projectors and phones. Built and tested on a 1 GB RAM projector, a 4 GB Android TV box and a phone with Android 16. Apps are developed directly on a phone with *Code On The Go*.

**Languages:** Русский · English · Қазақша · Українська · Türkçe · Français (Settings → Language / Язык / Тіл)

| App | Package | What it does |
|---|---|---|
| **Launcher** (Лаунчер) | `com.example.tvlauncher` | Android TV style home screen: rows of apps (1–4 lines per row), wallpapers, spectrometer, built-in IPTV player, screensaver, sleep timer, one-tap memory clean. |
| **Pult** (Пульт) | `com.example.pult` | Phone as a remote: trackpad, keyboard, voice typing (speak into the phone — text is typed on the TV, e.g. in Kinopoisk search), TV-remote pad, screen mirroring both ways between phone, Android TV and PC; can share the phone microphone with the projector. |
| **Peredacha** (Передача) | `com.example.peredacha` | Send files and text between devices over Wi‑Fi or Bluetooth, even without a router (phone hotspot works). Progress bar with speed and time left, keeps going in the background, notifies whether the transfer finished or was interrupted. |
| **Kino** | `com.kino.app` | Universal video player and catalog for phone and Android TV: almost any format, built-in browser with ad blocking, quality choice, downloads, TMDB posters. |
| **Spectrum** (Спектр) | `com.example.spectrum` | Smooth, highly customizable sound visualizer: 8 effects, own styles. Listens to the microphone, the device's own sound, or a phone's microphone over Wi‑Fi. |

Step-by-step ADB / accessibility guide: [docs/SETUP.md](docs/SETUP.md)

## Install

1. Download the APKs from the latest [Release](../../releases/latest): `Launcher.apk`, `Pult.apk`, `Peredacha.apk`, `Kino.apk`, `Spectrum.apk`.
2. Allow *Install unknown apps* for your browser / file manager and install.
3. Launcher: Settings → *Home screen* → make it the default. On projectors that ignore it:
   `adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity`
4. Pult / Launcher: enable the accessibility service when asked (needed for remote control and the Home button).

## Updates over the internet

All apps can update themselves. They read `updates.json` from this repository:

```json
{"apps":[
 {"pkg":"com.example.pult","code":12,"name":"2.0","url":"https://github.com/<user>/tvhub/releases/latest/download/Pult.apk","notes":""}
]}
```

* Launcher: Settings → *Updates*. Pult: Settings → *Updates*. Peredacha: button at the bottom.
* To publish a new version: upload new APKs to a Release, raise `code` in `updates.json`.
* The update must be signed with the same key as the installed app.

## Phone microphone over Wi‑Fi

Devices without a microphone (projectors, TV boxes) can hear the room through a phone: in **Spectrum** (*Share microphone*) or **Pult** (*Settings → Microphone for the projector*) on the phone turn sharing on and choose which apps may listen. On the projector: Launcher → Spectrometer → *Sound source* → *Phone microphone over Wi‑Fi*, or Spectrum → *Source*. Apps of the family find the phone in the local network automatically (UDP 47800/47801, protocol `SPMIC1`). Third-party apps (e.g. Kinopoisk) cannot use it: Android does not allow a virtual system microphone without root — use Pult's voice typing for search, or a USB microphone.

## Pult on a PC

```
pip install pynput
python3 pult_pc.py
```

`ffmpeg` / `ffplay` must be in `PATH` for screen mirroring. The program prints a PIN and an address; in Pult choose *Control a computer*.

## Build

Android Studio or *Code On The Go*, Gradle, Kotlin, no external libraries. Each app is a separate Gradle project (`app/`).

## Translations

All UI strings in the code are Russian: `L.t("Текст")`. Translations live in `app/src/main/assets/lang/<code>.json` as `{"Русский текст": "Translation"}`. To add a language, add a JSON file and a code to `L.CODES` / `L.NAMES`.

## Status

Hobby project, code is shared as is. Bug reports are welcome: in each app open *Errors and log* (Pult) and attach the text.

---

# tvhub (по-русски)

Семейство приложений для Android: **Лаунчер** (главный экран для ТВ и проекторов с IPTV), **Пульт** (телефон как пульт, трекпад, клавиатура, показ экрана) **Передача** (файлы и текст между устройствами по Wi‑Fi и Bluetooth), **Kino** (плеер и каталог фильмов) и **Спектр** (визуализатор звука; умеет слушать микрофон телефона по Wi‑Fi, если у проектора нет своего). Языки: русский, English, Қазақша, Українська, Türkçe, Français.

Скачайте APK из последнего релиза, разрешите установку из неизвестных источников, включите службу «Специальные возможности» для Пульта и Лаунчера. Обновление по интернету: Настройка → Обновления.

Микрофон телефона для проектора: в «Спектре» («Раздать микрофон») или в Пульте («Настройки → Микрофон для проектора») включите раздачу и отметьте, каким приложениям можно слышать. На проекторе: Лаунчер → Спектрометр → «Источник звука» → «Микрофон телефона по Wi‑Fi». Голосовой поиск в Кинопоиске и других приложениях — кнопка 🎤 в Пульте: говорите в телефон, текст печатается на ТВ.
tvhub
A small family of Android apps for TVs, projectors and phones. Built and tested on a 1 GB RAM projector, a 4 GB Android TV box and a phone with Android 16. Apps are developed directly on a phone with Code On The Go.
Languages: Русский · English · Қазақша · Українська · Türkçe · Français (Settings → Language / Язык / Тіл)
App
Package
What it does
Launcher (Лаунчер)
com.example.tvlauncher
Android TV style home screen: rows of apps (1–4 lines per row), wallpapers, spectrometer, built-in IPTV player, screensaver, sleep timer, one-tap memory clean.
Pult (Пульт)
com.example.pult
Phone as a remote: trackpad, keyboard, voice typing (speak into the phone — text is typed on the TV, e.g. in Kinopoisk search), TV-remote pad, screen mirroring both ways between phone, Android TV and PC; can share the phone microphone with the projector; quick-settings tiles Microphone and My screen.
Peredacha (Передача)
com.example.peredacha
Send files and text between devices over Wi‑Fi or Bluetooth, even without a router (phone hotspot works). Progress bar with speed and time left, keeps going in the background, notifies whether the transfer finished or was interrupted.
Kino
com.kino.app
Universal video player and catalog for phone and Android TV: almost any format, built-in browser with ad blocking, quality choice, downloads, TMDB posters.
Spectrum (Спектр)
com.example.spectrum
Smooth, highly customizable sound visualizer: 8 effects, own styles. Listens to the microphone, the device's own sound, or a phone's microphone over Wi‑Fi.
Step-by-step ADB / accessibility guide: docs/SETUP.md
Install
Download the APKs from the latest Release: Launcher.apk, Pult.apk, Peredacha.apk, Kino.apk, Spectrum.apk.
Allow Install unknown apps for your browser / file manager and install.
Launcher: Settings → Home screen → make it the default. On projectors that ignore it: adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity
Pult / Launcher: enable the accessibility service when asked (needed for remote control and the Home button).
Updates over the internet
All apps can update themselves. They read updates.json from this repository:
{"apps":[
 {"pkg":"com.example.pult","code":12,"name":"2.0","url":"https://github.com/<user>/tvhub/releases/latest/download/Pult.apk","notes":""}
]}
Launcher: Settings → Updates. Pult: Settings → Updates. Peredacha: button at the bottom.
To publish a new version: upload new APKs to a Release, raise code in updates.json.
The update must be signed with the same key as the installed app.
Phone microphone over Wi‑Fi
Devices without a microphone (projectors, TV boxes) can hear the room through a phone: in Spectrum (Share microphone) or Pult (Settings → Microphone for the projector) on the phone turn sharing on and choose which apps may listen. On the projector: Launcher → Spectrometer → Sound source → Phone microphone over Wi‑Fi, or Spectrum → Source. Apps of the family find the phone in the local network automatically (UDP 47800/47801, protocol SPMIC1). Third-party apps (e.g. Kinopoisk) cannot use it: Android does not allow a virtual system microphone without root — use Pult's voice typing for search, or a USB microphone.
Pult on a PC
pip install pynput
python3 pult_pc.py
ffmpeg / ffplay must be in PATH for screen mirroring. The program prints a PIN and an address; in Pult choose Control a computer.
Build
Android Studio or Code On The Go, Gradle, Kotlin, no external libraries. Each app is a separate Gradle project (app/).
Translations
All UI strings in the code are Russian: L.t("Текст"). Translations live in app/src/main/assets/lang/<code>.json as {"Русский текст": "Translation"}. To add a language, add a JSON file and a code to L.CODES / L.NAMES.
Status
Hobby project, code is shared as is. Bug reports are welcome: in each app open Errors and log (Pult) and attach the text.
tvhub (по-русски)
Семейство приложений для Android: Лаунчер (главный экран для ТВ и проекторов с IPTV), Пульт (телефон как пульт, трекпад, клавиатура, показ экрана) Передача (файлы и текст между устройствами по Wi‑Fi и Bluetooth), Kino (плеер и каталог фильмов) и Спектр (визуализатор звука; умеет слушать микрофон телефона по Wi‑Fi, если у проектора нет своего). Языки: русский, English, Қазақша, Українська, Türkçe, Français.
Скачайте APK из последнего релиза, разрешите установку из неизвестных источников, включите службу «Специальные возможности» для Пульта и Лаунчера. Обновление по интернету: Настройка → Обновления.
Микрофон телефона для проектора: в «Спектре» («Раздать микрофон») или в Пульте («Настройки → Микрофон для проектора») включите раздачу и отметьте, каким приложениям можно слышать. На проекторе: Лаунчер → Спектрометр → «Источник звука» → «Микрофон телефона по Wi‑Fi». Голосовой поиск в Кинопоиске и других приложениях — кнопка 🎤 в Пульте: говорите в телефон, текст печатается на ТВ. В шторке телефона можно добавить кнопки Пульта «Микрофон» и «Мой экран» (шторка → карандаш «Изменить»).
tvhub

A small family of Android apps for TVs, projectors and phones. Built and tested on a 1 GB RAM projector, a 4 GB Android TV box and a phone with Android 16. Apps are developed directly on a phone with Code On The Go.

Languages: Русский · English · Қазақша · Українська · Türkçe · Français (Settings → Language / Язык / Тіл)

App
Package
What it does
Launcher (Лаунчер)
com.example.tvlauncher
Android TV style home screen: rows of apps (1–4 lines per row), wallpapers, spectrometer, built-in IPTV player, screensaver, sleep timer, one-tap memory clean.
Pult (Пульт)
com.example.pult
Phone as a remote: trackpad, keyboard, voice typing (speak into the phone — text is typed on the TV, e.g. in Kinopoisk search), TV-remote pad, screen mirroring both ways between phone, Android TV and PC; can share the phone microphone with the projector; quick-settings tiles Microphone and My screen.
Peredacha (Передача)
com.example.peredacha
Send files and text between devices over Wi‑Fi or Bluetooth, even without a router (phone hotspot works). Progress bar with speed and time left, keeps going in the background, notifies whether the transfer finished or was interrupted. Resumes after a dropped connection from where it stopped.
Kino
com.kino.app
Universal video player and catalog for phone and Android TV: almost any format, built-in browser with ad blocking, quality choice, downloads, TMDB posters. Syncs progress and history between devices in the same Wi‑Fi and can hand the current video over to another device (Continue on another device).
Spectrum (Спектр)
com.example.spectrum
Smooth, highly customizable sound visualizer: 8 effects, own styles. Listens to the microphone, the device's own sound, or a phone's microphone over Wi‑Fi. Can drive an ESP32 LED strip (ColorMusic) over Wi‑Fi.

Step-by-step ADB / accessibility guide: docs/SETUP.md

Install

1. Download the APKs from the latest Release: Launcher.apk, Pult.apk, Peredacha.apk, Kino.apk, Spectrum.apk.
2. Allow Install unknown apps for your browser / file manager and install.
3. Launcher: Settings → Home screen → make it the default. On projectors that ignore it:
adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity
4. Pult / Launcher: enable the accessibility service when asked (needed for remote control and the Home button).

Updates over the internet

All apps can update themselves. They read updates.json from this repository:

{"apps":[
 {"pkg":"com.example.pult","code":12,"name":"2.0","url":"https://github.com/<user>/tvhub/releases/latest/download/Pult.apk","notes":""}
]}
• Launcher: Settings → Updates. Pult: Settings → Updates. Peredacha: button at the bottom.
• To publish a new version: upload new APKs to a Release, raise code in updates.json.
• The update must be signed with the same key as the installed app.

Phone microphone over Wi‑Fi

Devices without a microphone (projectors, TV boxes) can hear the room through a phone: in Spectrum (Share microphone) or Pult (Settings → Microphone for the projector) on the phone turn sharing on and choose which apps may listen. On the projector: Launcher → Spectrometer → Sound source → Phone microphone over Wi‑Fi, or Spectrum → Source. Apps of the family find the phone in the local network automatically (UDP 47800/47801, protocol SPMIC1). Third-party apps (e.g. Kinopoisk) cannot use it: Android does not allow a virtual system microphone without root — use Pult's voice typing for search, or a USB microphone.

Pult on a PC

pip install pynput
python3 pult_pc.py

ffmpeg / ffplay must be in PATH for screen mirroring. The program prints a PIN and an address; in Pult choose Control a computer.

Build

Android Studio or Code On The Go, Gradle, Kotlin, no external libraries. Each app is a separate Gradle project (app/).

Translations

All UI strings in the code are Russian: L.t("Текст"). Translations live in app/src/main/assets/lang/<code>.json as {"Русский текст": "Translation"}. To add a language, add a JSON file and a code to L.CODES / L.NAMES.

Status

Hobby project, code is shared as is. Bug reports are welcome: in each app open Errors and log (Pult) and attach the text.

tvhub (по-русски)

Семейство приложений для Android: Лаунчер (главный экран для ТВ и проекторов с IPTV), Пульт (телефон как пульт, трекпад, клавиатура, показ экрана) Передача (файлы и текст между устройствами по Wi‑Fi и Bluetooth), Kino (плеер и каталог фильмов; синхронизация между устройствами) и Спектр (визуализатор звука; умеет слушать микрофон телефона по Wi‑Fi, если у проектора нет своего). Языки: русский, English, Қазақша, Українська, Türkçe, Français.

Скачайте APK из последнего релиза, разрешите установку из неизвестных источников, включите службу «Специальные возможности» для Пульта и Лаунчера. Обновление по интернету: Настройка → Обновления.

Микрофон телефона для проектора: в «Спектре» («Раздать микрофон») или в Пульте («Настройки → Микрофон для проектора») включите раздачу и отметьте, каким приложениям можно слышать. На проекторе: Лаунчер → Спектрометр → «Источник звука» → «Микрофон телефона по Wi‑Fi». Kino: начните фильм на телефоне, затем в плеере «⋮ → Продолжить на другом устройстве» — он продолжится на проекторе с той же секунды (оба в одной Wi‑Fi, Kino открыт). Передача сама докачивает файл после обрыва связи. «Спектр» управляет лентой ESP32: «Цветомузыка ESP32» в настройках, прошивка — esp32/PhoneLink.h. Голосовой поиск в Кинопоиске и других приложениях — кнопка 🎤 в Пульте: говорите в телефон, текст печатается на ТВ. В шторке телефона можно добавить кнопки Пульта «Микрофон» и «Мой экран» (шторка → карандаш «Изменить»).
# tvhub

A small family of Android apps for TVs, projectors and phones. Built and tested on a 1 GB RAM projector, a 4 GB Android TV box and a phone with Android 16. Apps are developed directly on a phone with *Code On The Go*.

**Languages:** Русский · English · Қазақша · Українська · Türkçe · Français (Settings → Language / Язык / Тіл)

| App | Package | What it does |
|---|---|---|
| **Launcher** (Лаунчер) | `com.example.tvlauncher` | Android TV style home screen: rows of apps (1–4 lines per row), wallpapers, spectrometer, built-in IPTV player, screensaver, sleep timer, one-tap memory clean. |
| **Pult** (Пульт) | `com.example.pult` | Phone as a remote: trackpad, keyboard, voice typing (speak into the phone — text is typed on the TV, e.g. in Kinopoisk search), TV-remote pad, screen mirroring both ways between phone, Android TV and PC; can share the phone microphone with the projector; quick-settings tiles *Microphone* and *My screen*. |
| **Peredacha** (Передача) | `com.example.peredacha` | Send files and text between devices over Wi‑Fi or Bluetooth, even without a router (phone hotspot works). Progress bar with speed and time left, keeps going in the background, notifies whether the transfer finished or was interrupted. Resumes after a dropped connection from where it stopped. |
| **Kino** | `com.kino.app` | Universal video player and catalog for phone and Android TV: almost any format, built-in browser with ad blocking, quality choice, downloads, TMDB posters. Syncs progress and history between devices in the same Wi‑Fi and can hand the current video over to another device (*Continue on another device*). |
| **Spectrum** (Спектр) | `com.example.spectrum` | Smooth, highly customizable sound visualizer: 8 effects, own styles. Listens to the microphone, the device's own sound, or a phone's microphone over Wi‑Fi. Can drive an ESP32 LED strip (ColorMusic) over Wi‑Fi. |

Step-by-step ADB / accessibility guide: [docs/SETUP.md](docs/SETUP.md)

## Install

1. Download the APKs from the latest [Release](../../releases/latest): `Launcher.apk`, `Pult.apk`, `Peredacha.apk`, `Kino.apk`, `Spectrum.apk`.
2. Allow *Install unknown apps* for your browser / file manager and install.
3. Launcher: Settings → *Home screen* → make it the default. On projectors that ignore it:
   `adb shell cmd package set-home-activity com.example.tvlauncher/.MainActivity`
4. Pult / Launcher: enable the accessibility service when asked (needed for remote control and the Home button).

## Updates over the internet

All apps can update themselves. They read `updates.json` from this repository:

```json
{"apps":[
 {"pkg":"com.example.pult","code":12,"name":"2.0","url":"https://github.com/<user>/tvhub/releases/latest/download/Pult.apk","notes":""}
]}
```

* Launcher: Settings → *Updates*. Pult: Settings → *Updates*. Peredacha: button at the bottom.
* To publish a new version: upload new APKs to a Release, raise `code` in `updates.json`.
* The update must be signed with the same key as the installed app.

## Phone microphone over Wi‑Fi

Devices without a microphone (projectors, TV boxes) can hear the room through a phone: in **Spectrum** (*Share microphone*) or **Pult** (*Settings → Microphone for the projector*) on the phone turn sharing on and choose which apps may listen. On the projector: Launcher → Spectrometer → *Sound source* → *Phone microphone over Wi‑Fi*, or Spectrum → *Source*. Apps of the family find the phone in the local network automatically (UDP 47800/47801, protocol `SPMIC1`). Third-party apps (e.g. Kinopoisk) cannot use it: Android does not allow a virtual system microphone without root — use Pult's voice typing for search, or a USB microphone.

## Pult on a PC

```
pip install pynput
python3 pult_pc.py
```

`ffmpeg` / `ffplay` must be in `PATH` for screen mirroring. The program prints a PIN and an address; in Pult choose *Control a computer*.

## Build

Android Studio or *Code On The Go*, Gradle, Kotlin, no external libraries. Each app is a separate Gradle project (`app/`).

## Translations

All UI strings in the code are Russian: `L.t("Текст")`. Translations live in `app/src/main/assets/lang/<code>.json` as `{"Русский текст": "Translation"}`. To add a language, add a JSON file and a code to `L.CODES` / `L.NAMES`.

## Status

Hobby project, code is shared as is. Bug reports are welcome: in each app open *Errors and log* (Pult) and attach the text.

---

# tvhub (по-русски)

Семейство приложений для Android: **Лаунчер** (главный экран для ТВ и проекторов с IPTV), **Пульт** (телефон как пульт, трекпад, клавиатура, показ экрана) **Передача** (файлы и текст между устройствами по Wi‑Fi и Bluetooth), **Kino** (плеер и каталог фильмов; синхронизация между устройствами) и **Спектр** (визуализатор звука; умеет слушать микрофон телефона по Wi‑Fi, если у проектора нет своего). Языки: русский, English, Қазақша, Українська, Türkçe, Français.

Скачайте APK из последнего релиза, разрешите установку из неизвестных источников, включите службу «Специальные возможности» для Пульта и Лаунчера. Обновление по интернету: Настройка → Обновления.

Микрофон телефона для проектора: в «Спектре» («Раздать микрофон») или в Пульте («Настройки → Микрофон для проектора») включите раздачу и отметьте, каким приложениям можно слышать. На проекторе: Лаунчер → Спектрометр → «Источник звука» → «Микрофон телефона по Wi‑Fi». Kino: начните фильм на телефоне, затем в плеере «⋮ → Продолжить на другом устройстве» — он продолжится на проекторе с той же секунды (оба в одной Wi‑Fi, Kino открыт). Передача сама докачивает файл после обрыва связи. «Спектр» управляет лентой ESP32: «Цветомузыка ESP32» в настройках, прошивка — `esp32/PhoneLink.h`. Голосовой поиск в Кинопоиске и других приложениях — кнопка 🎤 в Пульте: говорите в телефон, текст печатается на ТВ. В шторке телефона можно добавить кнопки Пульта «Микрофон» и «Мой экран» (шторка → карандаш «Изменить»).
