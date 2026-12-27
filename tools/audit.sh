#!/bin/bash
# Каждый экран каждого приложения открывается отдельно (без данных — как из чужого ярлыка), затем сон, поворот и случайные нажатия.
ADB=$(which adb); OUT=out; mkdir -p $OUT; R=$OUT/result.txt; : > $R
timeout 20 adb root; sleep 6; timeout 60 adb wait-for-device; timeout 10 adb logcat -G 8M; adb() { timeout ${T:-90} $ADB "$@" </dev/null; }
crash() { adb logcat -d -b crash | grep -A28 "Process: $1" ; }
AAPT=$(ls $ANDROID_HOME/build-tools/*/aapt2 | tail -1)
for d in launcher pult peredacha kino; do
  APK=$(ls $d/app/build/outputs/apk/debug/*.apk | head -1); [ -z "$APK" ] && { echo "FAIL $d: не собран" | tee -a $R; continue; }
  PKG=$($AAPT dump packagename $APK | tr -d '\r')
  for perm in "" "-g"; do   # без разрешений, как после первой установки, и со всеми
    adb uninstall $PKG >/dev/null 2>&1; adb install -r $perm $APK >/dev/null || { echo "FAIL $PKG не ставится" | tee -a $R; continue; }
    ACTS=$($AAPT dump xmltree --file AndroidManifest.xml $APK | awk '/E: activity /{a=1;next} /E: /{a=0} a&&/:name\(/{match($0,/"[^"]*"/); print substr($0,RSTART+1,RLENGTH-2); a=0}' | grep "$PKG" | sort -u)
    for a in $ACTS; do
      adb logcat -c -b crash; adb shell am start -W -n $PKG/$a >/dev/null 2>&1; sleep 3
      c=$(crash $PKG); if [ -n "$c" ]; then echo "FAIL [$perm] ${a##*.}: $(echo "$c" | grep -m1 -E "Exception|Error|signal")" | tee -a $R; { echo "##### $a [$perm]"; echo "$c"; } >> $OUT/crashes.txt; else echo "OK [$perm] ${a##*.}" >> $R; fi
      [ -n "$perm" ] && adb exec-out screencap -p > $OUT/${d}_${a##*.}.png
      adb shell am force-stop $PKG
    done
  done
  adb logcat -c -b crash; adb logcat -c
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 5
  adb shell input keyevent KEYCODE_SLEEP; sleep 4; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 2
  adb shell settings put system accelerometer_rotation 0; for r in 1 0 3 0; do adb shell settings put system user_rotation $r; sleep 2; done
  for s in 101 202 303; do T=420 adb shell monkey -p $PKG --pct-syskeys 0 --pct-appswitch 5 --pct-nav 25 --pct-majornav 15 --ignore-crashes --ignore-timeouts --throttle 120 -s $s -v 2500 > $OUT/monkey_${d}_$s.txt 2>&1; adb shell am force-stop $PKG; done
  c=$(crash $PKG); n=$(adb logcat -d | grep -c "ANR in $PKG"); echo "$([ -z "$c" ] && [ $n = 0 ] && echo OK || echo FAIL) $d: 7500 случайных нажатий, сон, поворот; зависаний $n; $(echo "$c" | grep -m3 -E "^.*(Exception|Error)" | tr '\n' ' ')" | tee -a $R
  { echo "##### $d monkey"; echo "$c"; } >> $OUT/crashes.txt
  adb logcat -d | grep -E "ANR in $PKG" -A6 >> $OUT/anr.txt
done
for f in $(adb shell ls /data/anr 2>/dev/null | tr -d '\r'); do echo "##### $f"; adb shell cat /data/anr/$f | awk '/"main" prio=/{p=1} p{print; if(++n>45) exit}'; done > $OUT/anr_main.txt
cat $R; exit 0
