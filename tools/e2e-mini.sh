#!/bin/bash
# Свернуть видео в мини-плеер: обычное (картинка должна быть) и при пропавшей сети (экран не должен зависать).
PKG=com.kino.app; OUT=e2e-out; R=$OUT/mini.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
play() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:$1' --esal names 'Мини $2' --ei index 0" >/dev/null; }
[ -f /tmp/mockv/snd1.mp4 ] || { python3 -c "import numpy" 2>/dev/null || pip install -q numpy; python3 tools/mock-site/sound.py; }
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb logcat -b crash -c; adb logcat -c
for t in "1 8001/v/snd1.mp4 90_mini_ok" "2 8000/stall/snd1.mp4 91_mini_stall" "3 8001/v/snd1.mp4 92_mini_again"; do set -- $t
  adb shell am force-stop $PKG; adb shell "run-as $PKG rm -f files/last_crash.txt"; adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 5
  play $2 $1; sleep 10
  if [ $1 = 2 ]; then adb shell input keyevent KEYCODE_MEDIA_FAST_FORWARD KEYCODE_MEDIA_FAST_FORWARD KEYCODE_MEDIA_FAST_FORWARD; sleep 1; fi
  s=$(adb shell wm size | tail -1); land=$(adb shell dumpsys window displays | grep -oE "cur=[0-9]+x[0-9]+" | head -1 | cut -d= -f2); W=${land%x*}; H=${land#*x}
  for k in 1 2 3 4 5; do adb shell input swipe $((W/2)) $((H*20/100)) $((W/2)) $((H*85/100)) 60; sleep 2; [ $(adb logcat -d -s KinoMini:V | grep -c goMini) -ge $1 ] && break; done; sleep 8; shot $3
  echo "$1: экран $land, сверху $(adb shell dumpsys activity activities | grep -m1 -oE 'ResumedActivity.*com[^ ]*' | sed 's/.* //')" | tee -a $R
  ok $(adb logcat -d -s KinoMini:V | grep -c goMini | awk -v n=$1 '{print ($1>=n)?1:0}') "смахивание $1 дошло до мини-плеера"
  ok $(adb shell "run-as $PKG sh -c 'grep -rl ЗАВИСАНИЕ files 2>/dev/null'" | grep -q . && echo 0 || echo 1) "нет зависания ($1)"
done
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d | grep -E "KinoMini|KinoPlay|Skipped|ANR in" | tail -80 > $OUT/mini_log.txt; adb logcat -d -b crash > $OUT/mini_crash.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
