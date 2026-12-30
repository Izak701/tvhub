set -x
PKG=com.kino.app; O=e2e-out; mkdir -p $O
adb install -r -g kino/app/build/outputs/apk/debug/*.apk
adb logcat -c; adb logcat -G 16M
play(){ adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'Big Buck Bunny' --ei index 0"; }
shot(){ adb exec-out screencap -p > $O/$1.png; }
play; sleep 45; shot bot1; adb shell dumpsys media_session | grep -m5 -A3 "state=PlaybackState" | tee $O/ms1.txt
sleep 15; shot bot2
adb shell input keyevent BACK; sleep 2; adb shell input keyevent BACK; sleep 2; adb shell input keyevent HOME; sleep 4
play; sleep 6; shot bot3; sleep 35; shot bot4; adb shell dumpsys media_session | grep -m5 -A3 "state=PlaybackState" | tee $O/ms2.txt
adb logcat -d > $O/logcat_full.txt; adb logcat -b crash -d > $O/logcat_crash.txt
adb shell dumpsys activity activities | grep -m3 ResumedActivity
