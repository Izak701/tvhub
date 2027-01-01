#!/bin/bash
OUT=e2e-out; mkdir -p $OUT; PKG=com.example.tvlauncher
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
k() { for x in "$@"; do adb shell input keyevent $x; sleep 0.4; done; }
adb install -r -g $(ls launcher/app/build/outputs/apk/debug/*.apk | head -1)
adb shell settings put system system_locales ru-RU; adb logcat -c
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
shot a0 10
k KEYCODE_BACK KEYCODE_BACK; shot a1 1
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml > $OUT/u.xml
XY=$(python3 - <<'P'
import re
for n in re.findall(r'<node [^>]*>',open('e2e-out/u.xml').read()):
    if re.search(r'text="(Приложения|Apps)"',n):
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n)[1]))); print((a[0]+a[2])//2,a[1]-50); break
P
)
echo "tile $XY"
# фокус на первой плитке и ОК; если не открылось — нажать касанием
k KEYCODE_DPAD_CENTER; shot p1 3
adb shell dumpsys window | grep -E "mCurrentFocus" 
k KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; shot p2 1
k KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot p3 1
adb shell input keyevent --longpress KEYCODE_DPAD_CENTER; shot p4_menu 2
k KEYCODE_BACK; shot p5_back 2
k KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP; adb shell input text "ca"; shot p6_search 2
k KEYCODE_BACK KEYCODE_BACK; shot p7 2
[ -n "$XY" ] && { adb shell input tap $XY; shot p8_tap 3; }
adb logcat -d | grep -E "AndroidRuntime|FATAL" | head -60
