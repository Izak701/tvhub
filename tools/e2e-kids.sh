#!/bin/bash
PKG=com.kino.app; mkdir -p e2e-out
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6
adb logcat -c
for v in _WVvPDwCT9g XqZsoesa55w dQw4w9WgXcQ; do
  adb shell am force-stop $PKG; echo "=== $v"
  adb shell am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://www.youtube.com/watch?v=$v" -n $PKG/.ui.OpenLinkActivity >/dev/null 2>&1
  sleep 75; adb exec-out screencap -p > e2e-out/kids_$v.png
  adb logcat -d | grep -E "KinoYT|KinoPlay|FATAL" | cut -c1-500; adb logcat -d >> e2e-out/logcat_full.txt; adb logcat -c
done
