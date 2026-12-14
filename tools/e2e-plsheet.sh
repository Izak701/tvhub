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
U=""; N=""; for i in 1 2 3 4 5 6 1 2 3 4 5 6; do U="$U${U:+,}http://10.0.2.2:8001/v/ep$i.mp4?tok=p$RANDOM"; N="$N${N:+,}Тестовый ролик номер $i с длинным названием как у клипа (Official Video)"; done
adb shell "am start -n $PKG/.ui.YtWatchActivity --esal uris '$U' --esal names '$N' --ei index 3 --es listTitle 'Моя музыка (Izak)'"
shot pl_watch 12
tap "Моя музыка (Izak)"
shot pl_sheet 3
adb shell input swipe 540 1900 540 900 300
shot pl_sheet_scrolled 2
adb logcat -d | grep -E "AndroidRuntime|FATAL" | head -20
