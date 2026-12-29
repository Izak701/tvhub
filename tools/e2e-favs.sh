#!/bin/bash
# Избранное: звезда в браузере Kino → карточка в «Избранном» → нажатие открывает страницу; YouTube там же. Сайт-заглушка уже запущен.
PKG=com.kino.app; OUT=e2e-out; R=$OUT/favs.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ui() { adb shell rm -f /sdcard/ui.xml; for k in 1 2 3; do adb shell uiautomator dump /sdcard/ui.xml 2>/dev/null | grep -q dumped && break; done; adb shell cat /sdcard/ui.xml 2>/dev/null; }
has() { ui > /tmp/ui.xml; grep -qE "$1" /tmp/ui.xml && echo 1 || echo 0; }
tapt() { b=$(ui | python3 -c "
import sys,re
for m in re.finditer(r'<node [^>]*>',sys.stdin.read()):
    n=m.group(0); t=re.search(r' text=\"([^\"]*)\"',n); d=re.search(r' content-desc=\"([^\"]*)\"',n)
    if (t and re.search(sys.argv[1],t.group(1))) or (d and re.fullmatch(sys.argv[1],d.group(1))):
        q=list(map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',n).groups())); print((q[0]+q[2])//2,(q[1]+q[3])//2); break" "$1"); echo "tap '$1' -> $b"; [ -n "$b" ] && adb shell input tap $b; }
top() { adb shell dumpsys activity activities | grep -m1 -i "ResumedActivity"; }
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb shell "run-as $PKG rm -f files/favs.json files/recent.json"; adb logcat -b crash -c
adb shell "am start -n $PKG/.ui.WebPlayerActivity --es url 'http://10.0.2.2:8000/range.html' --ez stay true" >/dev/null; sleep 10; shot 100_web
tapt "В избранное"; sleep 2; shot 101_star
ok $(has 'content-desc="Убрать из избранного"') "звезда на сайте включилась"
ok $(adb shell run-as $PKG cat files/favs.json | grep -q "range.html" && echo 1 || echo 0) "страница сохранена"
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.MainActivity --es tab favs >/dev/null; sleep 5; shot 102_favs
ok $(has 'Второй сериал') "страница видна в «Избранном»"
tapt "Второй сериал"; sleep 8; shot 103_open
ok $(top | grep -q WebPlayerActivity && echo 1 || echo 0) "нажатие открыло страницу сайта"
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh tv"; adb shell wm size 1920x1080; adb shell wm density 320; sleep 2
adb shell am start -W -n $PKG/.ui.MainActivity --es tab favs >/dev/null; sleep 6; shot 104_favs_tv
ok $(has 'Второй сериал') "ТВ: «Избранное» в меню слева"
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d -b crash > $OUT/favs_crash.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
