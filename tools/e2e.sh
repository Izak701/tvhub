#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device; adb logcat -G 16M; adb shell settings put global hide_error_dialogs 1
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8; adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"
echo "T== YUPIX"; adb logcat -c
S=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${S%x*}; H=${S#*x}; D=$(adb shell wm density | grep -oE '[0-9]+' | tail -1); echo "$W $H $D"
MY=$((H - 64*D/160 - 31*D/160 - 24*D/160)); MX=$((200*D/160))
top() { adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | grep -o "ui\.[A-Za-z]*"; }
P=0; chk() { q=$(adb shell pidof $PKG); if [ "$q" != "$P" ]; then echo "T! $1 pid $P -> $q $(top)"; [ "$P" != 0 ] && adb shell ls /data/tombstones | tail -2; [ -z "$q" ] && adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null && sleep 4 && q=$(adb shell pidof $PKG); P=$q; fi; }
V=(aqz-KE-bpKQ M7lc1UVf-VE YE7VzlLtp-4 eRsGyueVLvQ)
w() { adb shell "am start -n $PKG/.ui.YtWatchActivity --esal uris 'https://www.youtube.com/watch?v=$1' --esal names 'T' --ei index 0" >/dev/null; }
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 8; chk start; adb exec-out screencap -p > $OUT/11-yt.png
END=$((SECONDS+780)); i=0
while [ $SECONDS -lt $END ]; do i=$((i+1)); r=$((RANDOM%8))
 w ${V[$((i%4))]}; sleep $((RANDOM%9)).$((RANDOM%9)); chk "$i open r=$r"
 [ $i = 2 ] && { sleep 8; adb exec-out screencap -p > $OUT/12-watch.png; }
 adb shell input keyevent BACK; sleep $((RANDOM%3)).$((RANDOM%9)); chk "$i mini"
 [ $i = 3 ] && adb exec-out screencap -p > $OUT/13-mini.png
 case $r in
  0) adb shell input tap $MX $MY; sleep 1; adb shell input keyevent BACK;;
  1) adb shell input keyevent HOME; sleep 2; adb shell am start -n $PKG/.ui.YouTubeActivity >/dev/null;;
  2) adb shell input swipe $MX $MY $MX $((MY+300)) 120;;
  3) w ${V[$(((i+1)%4))]}; w ${V[$(((i+2)%4))]}; adb shell input keyevent BACK;;
  4) adb shell am start -n $PKG/.ui.MainActivity >/dev/null; sleep 1; adb shell input keyevent BACK;;
  5) adb shell input tap $MX $MY; adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 2; adb shell settings put system user_rotation 0; adb shell input keyevent BACK;;
  6) adb shell input keyevent POWER; sleep 2; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard;;
  7) adb shell input swipe $((W/2)) $((H*2/3)) $((W/2)) $((H/4)) 150; adb shell input tap $((W/2)) $((H/2)); sleep 3; adb shell input keyevent BACK;;
 esac
 sleep 0.7; chk "$i after r=$r"; [ "$(top)" = "" ] && adb shell am start -n $PKG/.ui.YouTubeActivity >/dev/null
done
echo "T iterations $i"; adb logcat -d | grep -cE "playing ok"
adb logcat -d -b crash | grep -vE "^-+" | cut -c1-230 | head -90
echo "T-- искусственный вылет: отчёт"; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 4; adb logcat -c; adb shell kill -11 $(adb shell pidof $PKG); sleep 6; adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8; adb shell cat /data/data/$PKG/files/crash_last.txt | cut -c1-220
