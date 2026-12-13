#!/bin/bash
# Снимки экранов YouTube (телефон 1080x2400) для сверки с оригиналом: канал (все вкладки), «Вы», просмотр.
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done; }
# нажать на элемент с текстом (uiautomator)
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  b=$(python3 - "$1" <<'P'
import sys,re
t=sys.argv[1]; x=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if m.group(1)==t or ('content-desc="%s"'%t) in m.group(0):
        a,b,c,d=map(int,m.groups()[1:])
        if t!="Вы" and (b+d)//2>2050: continue   # не нижнее меню
        print((a+c)//2,(b+d)//2); break
P
)
  [ -n "$b" ] && { adb shell input tap $b; echo "tap '$1' $b"; } || echo "нет '$1' на экране"
}
adb install -r -g "$APK" || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4; adb shell am force-stop $PKG
cat > /tmp/settings.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="ui_mode">phone</string>
    <boolean name="yt_autoplay" value="false" />
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
source tools/e2e-login.sh; yt_login
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
adb logcat -c
CH=${CH:-https://www.youtube.com/@MrLololoshka}
adb shell am start -W -n $PKG/.ui.YouTubeActivity --ez search true >/dev/null
shot s01_empty 6
adb shell input text "minecraft"; shot s02_suggest 4
adb shell input keyevent KEYCODE_ENTER; shot s03_results 12
adb shell input swipe 540 1900 540 600 300; shot s04_scroll 3
adb shell input swipe 540 1900 540 600 300; shot s05_scroll2 3
tap "Shorts"; shot s06_chip_shorts 10
tap "Фильтры поиска"; shot s07_filters 3
adb shell input keyevent KEYCODE_BACK; sleep 1
tap "Каналы"; shot s08_channels 10
adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am start -W -n $PKG/.ui.YouTubeActivity --ez search true >/dev/null
shot s09_history 5
adb logcat -d | grep -E "KinoYT|FATAL|AndroidRuntime: (java|Process)" | tail -30
