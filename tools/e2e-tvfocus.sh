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
# пульт: выйти из режима касаний, как на настоящем ТВ
adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 1
adb shell am start -W -n $PKG/.ui.YtTvActivity >/dev/null
shot t01_home 25
key KEYCODE_DPAD_RIGHT; shot t02_right 2
key KEYCODE_DPAD_DOWN; shot t03_down 2
key KEYCODE_DPAD_UP KEYCODE_DPAD_UP; shot t04_up_chips 2
for f in $OUT/t*.png; do n=$(basename $f .png); ffmpeg -loglevel error -y -i $f -vf scale=640:-1 /tmp/$n.jpg; echo "IMG-BEGIN $n"; base64 -w0 /tmp/$n.jpg; echo; echo "IMG-END"; done
adb shell pm clear $PKG >/dev/null
