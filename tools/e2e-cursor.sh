#!/bin/bash
# Курсор-мышь лаунчера: включить службу, вызвать курсор кнопкой F1, двигать стрелками, нажать ОК.
OUT=e2e-out; mkdir -p $OUT
PKG=com.example.tvlauncher
# кнопки «как с настоящей клавиатуры» (через эмулятор), а не adb input: те служба спец. возможностей может не видеть
k() { adb emu event send EV_KEY:$1:1 EV_SYN:SYN_REPORT:0 >/dev/null; sleep 0.15; adb emu event send EV_KEY:$1:0 EV_SYN:SYN_REPORT:0 >/dev/null; sleep 0.3; }
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
APK=$(ls launcher/app/build/outputs/apk/debug/*.apk | head -1)
adb install -r -g "$APK"
adb logcat -c
# кнопке F1 — действие «курсор-мышь» (настройки лаунчера — файл keys)
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs; echo \"<?xml version=\\\"1.0\\\" encoding=\\\"utf-8\\\" standalone=\\\"yes\\\" ?><map><string name=\\\"s_131\\\">cursor</string><boolean name=\\\"mig_mic\\\" value=\\\"true\\\" /></map>\" > shared_prefs/keys.xml; cat shared_prefs/keys.xml'"
adb shell settings put secure enabled_accessibility_services $PKG/$PKG.LauncherAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 8
adb shell dumpsys accessibility | grep -iE "tvlauncher|Bound services|enabled|flags|filter" | cut -c1-400 | head -20
shot c0_start 1
adb shell input keyevent KEYCODE_BACK; sleep 1
k KEY_F1; sleep 2; shot c05_f1 0
adb shell am start -n $PKG/.MainActivity --es keys_action cursor; shot c1_cursor 3
for i in 1 2 3 4 5 6; do adb shell input keyevent KEYCODE_DPAD_RIGHT; done
for i in 1 2 3 4; do adb shell input keyevent KEYCODE_DPAD_DOWN; done
adb shell input keyevent KEYCODE_DPAD_LEFT; adb shell input keyevent KEYCODE_DPAD_LEFT
shot c2_moved 1
adb shell input keyevent KEYCODE_DPAD_CENTER; shot c3_tap 2
adb shell input keyevent KEYCODE_BACK; shot c4_off 2
adb logcat -d | grep -E "KeysDbg|AndroidRuntime" | head -120 > $OUT/cursor_log.txt
cat $OUT/cursor_log.txt
