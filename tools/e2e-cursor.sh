#!/bin/bash
OUT=e2e-out; mkdir -p $OUT; PKG=com.example.tvlauncher
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
k() { for x in "$@"; do adb shell input keyevent $x; sleep 0.4; done; }
adb install -r -g $(ls launcher/app/build/outputs/apk/debug/*.apk | head -1)
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; echo \"<map><string name=\\\"lang\\\">ru</string></map>\" > shared_prefs/lang_prefs.xml; cat shared_prefs/lang_prefs.xml'"; adb logcat -c
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 90; shot a0 1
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
k KEYCODE_DPAD_CENTER KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot p0 1
k KEYCODE_DPAD_CENTER; shot p1 2; adb logcat -d -b events | grep -E "tvlauncher|wm_|am_" | tail -25; shot p1b 3
if ! adb shell dumpsys window | grep -q "PopupWindow\|tvlauncher/.*MainActivity.*DIALOG"; then adb shell dumpsys window windows | grep -E "Window #" | head; fi
k KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_DOWN; shot p2 1
adb emu event send EV_KEY:KEY_ENTER:1 EV_SYN:SYN_REPORT:0; sleep 1.2; adb emu event send EV_KEY:KEY_ENTER:0 EV_SYN:SYN_REPORT:0; shot p3_menu 2
k KEYCODE_BACK; shot p4_back 2
k KEYCODE_DPAD_UP KEYCODE_DPAD_UP KEYCODE_DPAD_UP; adb shell input text "ca"; shot p5_search 2
k KEYCODE_BACK; shot p6 2
k KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; adb shell dumpsys window | grep mCurrentFocus; shot p7 2
adb logcat -d | grep -E "AppsPanel|FATAL|E AndroidRuntime" | head -60
