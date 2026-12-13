#!/bin/bash
# Снимки YouTube для ТВ (1920x1080): главная, меню, поиск, подписки, библиотека, разделы, канал, плейлист.
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.7; done; }
adb install -r -g "$APK" || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4; adb shell am force-stop $PKG
cat > /tmp/settings.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="ui_mode">tv</string>
    <boolean name="yt_autoplay" value="false" />
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
source tools/e2e-login.sh; yt_login
adb shell wm size 1920x1080; adb shell wm density 320; sleep 2
adb logcat -c
adb shell am start -W -n $PKG/.ui.YtTvActivity >/dev/null
shot t01_home 25
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_UP; shot t30_title_focus 2
key KEYCODE_DPAD_CENTER; shot t31_all 15
key KEYCODE_BACK; shot t32_back 2
key KEYCODE_DPAD_DOWN; shot t02_home_focus 2
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; shot t03_home_row2 2
for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_LEFT; sleep 0.4; done; shot t04_rail 2
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_CENTER; shot t05_search 4
# набрать «мульт»: м у л ь т — клавиатура 7 в ряд: а б в г д е ё / ж з и й к л м / н о п р с т у / ф х ц ч ш щ ъ / ы ь э ю я
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
shot t06_search_typed 6
for k in "" ; do :; done
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YtTvActivity --ez search true >/dev/null; sleep 6
shot t07_search_open 2
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YtTvActivity --es channel "https://www.youtube.com/@MrLololoshka" >/dev/null
shot t10_channel 20
key KEYCODE_DPAD_DOWN; shot t11_channel_focus 2
key KEYCODE_DPAD_UP KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER; shot t12_ch_playlists 15
key KEYCODE_DPAD_DOWN; shot t13_ch_pl_focus 2
key KEYCODE_DPAD_CENTER; shot t14_playlist 15
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot t15_playlist_focus 2
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YtTvActivity --es page settings >/dev/null
shot t40_settings 6
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot t41_settings_sb 2
key KEYCODE_DPAD_UP KEYCODE_DPAD_CENTER; sleep 0.15; shot t42_toggle_mid 0; shot t43_toggle 1
adb shell am force-stop $PKG
# разделы через меню: Подписки, Библиотека, Трансляции, Игры, Музыка, Аниме
adb shell am start -W -n $PKG/.ui.YtTvActivity >/dev/null; sleep 15
key KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT
n=0
for name in subs library live games music anime; do
  key KEYCODE_DPAD_DOWN
  key KEYCODE_DPAD_CENTER; shot t2${n}_$name 18
  key KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT KEYCODE_DPAD_LEFT
  n=$((n+1))
done
adb logcat -d | grep -E "KinoYT|AndroidRuntime: (FATAL|Process|java)|FATAL" | grep -v "RuntimeInit|Shutting|boot image|lock profiling|commands" | tail -60
adb logcat -d > $OUT/logcat_full.txt
adb logcat -d -b crash > $OUT/logcat_crash.txt
