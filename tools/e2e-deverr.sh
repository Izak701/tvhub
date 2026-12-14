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
adb root >/dev/null 2>&1; sleep 3
adb install -r -g "$APK" || exit 1
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 5
adb shell am force-stop $PKG
F=/data/data/$PKG/shared_prefs/settings.xml
adb shell "[ -f $F ] || echo '<map></map>' > $F; sed -i 's|</map>|<boolean name=\"dev_mode\" value=\"true\" /></map>|' $F; cat $F | head -c 400"
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 5
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:9/broken.mp4?token=SECRET123&sig=abc' --esal names 'Битое видео'"
sleep 4; shot de_banner 2
tap "нажмите — подробности" || true
b=$(adb exec-out uiautomator dump /dev/tty 2>/dev/null | grep -o 'text="⚠[^"]*"[^>]*bounds="[^"]*"' | head -1 | grep -o 'bounds="[^"]*"' | grep -oE '[0-9]+' | tr '\n' ' ' | awk '{print int(($1+$3)/2), int(($2+$4)/2)}')
[ -n "$b" ] && adb shell input tap $b
shot de_details 2
adb exec-out uiautomator dump /dev/tty 2>/dev/null | grep -o 'SECRET123' | head -1 | sed 's/^/УТЕЧКА: /'
adb exec-out uiautomator dump /dev/tty 2>/dev/null | grep -c 'broken.mp4?…' | sed 's/^/вырезано ссылок: /'
adb logcat -d | grep -E "FATAL|E AndroidRuntime" | head
