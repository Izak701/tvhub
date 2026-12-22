#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1 $(adb shell dumpsys activity activities | grep -m1 -E 'ResumedActivity')"; }
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1; }
tap() { dump; b=$(python3 - "$1" "${2:-0}" <<'P'
import sys,re
t=sys.argv[1].lower(); n=int(sys.argv[2]); x=open('/tmp/ui.xml',encoding='utf-8').read(); r=[]
for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if t in m.group(1).lower():
        a,b,c,d=map(int,m.groups()[1:]); r.append(((a+c)//2,(b+d)//2))
if len(r)>n: print(*r[n])
P
); [ -n "$b" ] && { adb shell input tap $b; echo "tap '$1' $b"; return 0; }; echo "нет '$1'"; return 1; }
tapx() { dump; b=$(python3 - "$1" <<'P'
import sys,re
x=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if m.group(1).lower()==sys.argv[1].lower():
        a,b,c,d=map(int,m.groups()[1:]); print((a+c)//2,(b+d)//2); break
P
); [ -n "$b" ] && adb shell input tap $b; echo "tapx '$1' $b"; }
crash() { echo "### $1"; adb logcat -d -b crash | tail -40; adb logcat -b crash -c; }
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure anr_show_background 0
[ "$API" = 30 ] && for x in com.android.chrome com.google.android.gm com.google.android.apps.messaging com.google.android.apps.docs com.google.android.bluetooth com.android.bluetooth org.chromium.webview_shell; do adb shell pm disable-user --user 0 $x; done
adb shell dumpsys package com.google.android.webview | grep -m1 versionName
adb install -r -g "$APK" || exit 1
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6; adb shell am force-stop $PKG; adb logcat -b crash -c

echo "=== заставка"
ffmpeg -loglevel error -y -f lavfi -i testsrc=s=1280x720:d=20 -f lavfi -i sine=d=20 -c:v libx264 -pix_fmt yuv420p -c:a aac /tmp/intro.mp4
adb push /tmp/intro.mp4 /data/local/tmp/intro.mp4 >/dev/null; adb shell chmod 644 /data/local/tmp/intro.mp4
adb shell "run-as $PKG sh -c 'mkdir -p files/splash && cp /data/local/tmp/intro.mp4 files/splash/intro.mp4'"
for n in 1 2 3; do adb shell am force-stop $PKG; adb shell am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $PKG/.ui.MainActivity >/dev/null; sleep 5; [ $n = 1 ] && { shot sp1; tap "Телефон"; sleep 1; adb shell am force-stop $PKG; adb shell am start -a android.intent.action.MAIN -n $PKG/.ui.MainActivity >/dev/null; sleep 5; }; shot sp_$n; adb shell input keyevent DPAD_CENTER; shot sp_after_$n 1; done
crash "заставка"; adb shell "run-as $PKG rm -f files/splash/intro.mp4"
echo "=== отчёт"
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.MainActivity --es tab more >/dev/null; sleep 6
for i in $(seq 1 25); do dump; grep -q 'Описание + журнал' /tmp/ui.xml && { tap "Описание + журнал"; break; }; adb shell input swipe 540 1700 540 900 400; sleep 1; done
sleep 2; adb shell input text "test"; sleep 1; tapx "Далее"; shot r1 5; tapx "На GitHub"; shot r2 5
crash "отчёт без входа"
adb shell am force-stop $PKG
adb shell "run-as $PKG sh -c 'echo \"<map><string name=\\\"token\\\">bad</string><string name=\\\"gist\\\">x</string></map>\" > shared_prefs/cloud.xml'"
adb shell am start -W -n $PKG/.ui.MainActivity --es tab more >/dev/null; sleep 6
for i in $(seq 1 25); do dump; grep -q 'Описание + журнал' /tmp/ui.xml && { tap "Описание + журнал"; break; }; adb shell input swipe 540 1700 540 900 400; sleep 1; done
sleep 2; adb shell input text "test"; sleep 1; tapx "Далее"; shot r3 5; tapx "Отправить"; shot r4 8
crash "отчёт: вход есть, токен негодный"
adb shell "run-as $PKG rm -f shared_prefs/cloud.xml"
echo "=== юпикс"
adb logcat -c; adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://yupikex.com/serial/ledi-bag-i-kot-nuar/7-sezon/7-seriya" >/dev/null
sleep 14; adb shell input swipe 540 1700 540 1150 600; shot y1 4
P=$([ "$API" = 34 ] && echo 1100 || echo 1100)
adb shell input tap 540 $P; shot y2 5; adb shell input tap 540 $P; shot y3 25; shot y4 30
adb shell "run-as $PKG cat shared_prefs/site_only.xml"; echo; adb shell "run-as $PKG cat files/recent.json" | head -c 600; echo; adb shell "run-as $PKG cat files/progress.json" | head -c 900; echo
adb shell input keyevent BACK; sleep 2; adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.MainActivity --es tab recent >/dev/null; shot h1 7
tap "Леди Баг"; shot h2 3; tap "Продолжить с" || tap "Смотреть"; sleep 14; adb shell input swipe 540 1700 540 1150 600; shot h3 4
adb shell input tap 540 $P; sleep 5; adb shell input tap 540 $P; shot h4 25
adb shell "run-as $PKG cat files/progress.json" | head -c 900; echo
crash "юпикс"
adb logcat -d | grep -E "Kino(Net|Ep|Play|YT)|ANR in" > $OUT/log.txt
