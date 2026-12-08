#!/bin/bash
# Прогон остальных приложений семейства: запуск, скриншот, «обезьянка» (случайные нажатия), сбор вылетов.
OUT=e2e-out; mkdir -p $OUT
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
for d in launcher pult peredacha spectrum; do
  APK=$(ls $d/app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1)
  [ -z "$APK" ] && { echo "нет APK $d"; continue; }
  PKG=$(case $d in launcher) echo com.example.tvlauncher;; pult) echo com.example.pult;; peredacha) echo com.example.peredacha;; spectrum) echo com.example.spectrum;; esac)
  echo "== $d ($PKG)"
  adb install -r -g "$APK" || { echo "не установился $d"; continue; }
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  shot "50_${d}_start" 6
  adb shell monkey -p $PKG --pct-syskeys 0 --pct-appswitch 0 --throttle 200 -s 7 -v 800 > $OUT/monkey_$d.txt 2>&1
  shot "51_${d}_after" 2
  grep -E "CRASH|NOT RESPONDING" -A12 $OUT/monkey_$d.txt | head -40
  adb shell am force-stop $PKG
done
adb logcat -d -b crash > $OUT/apps_crash.txt
adb logcat -d | grep -E "AndroidRuntime|ANR in" > $OUT/apps_runtime.txt
# следы зависаний (ANR): на эмуляторе с google_apis можно root
adb root >/dev/null 2>&1; sleep 3
adb shell 'for f in /data/anr/anr_*; do echo "##### $f"; cat "$f"; done' > $OUT/anr.txt 2>&1
echo apps done
