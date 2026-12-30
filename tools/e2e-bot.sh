set -x
PKG=com.kino.app; O=e2e-out; mkdir -p $O
adb install -r -g kino/app/build/outputs/apk/debug/*.apk
adb logcat -c; adb logcat -G 16M
play(){ adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'Big Buck Bunny' --ei index 0"; }
shot(){ adb exec-out screencap -p > $O/$1.png; }
play; sleep 45; shot bot1; adb shell dumpsys media_session | grep -m5 -A3 "state=PlaybackState" | tee $O/ms1.txt
sleep 15; shot bot2
adb shell input keyevent BACK; sleep 2; adb shell input keyevent BACK; sleep 2; adb shell input keyevent HOME; sleep 4
play; sleep 6; shot bot3; sleep 45; shot bot4; adb shell uiautomator dump /sdcard/u.xml; adb pull /sdcard/u.xml $O/u.xml; XY=$(python3 -c "import re;s=open('e2e-out/u.xml',encoding='utf-8').read();m=re.search(r'text=\"Открыть сайт\".*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',s);print((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2) if m else None"); echo "XY=$XY"; adb shell input tap $XY; sleep 30; shot bot5; adb shell dumpsys media_session | grep -m5 -A3 "state=PlaybackState" | tee $O/ms2.txt
adb logcat -d > $O/logcat_full.txt; adb logcat -b crash -d > $O/logcat_crash.txt
adb shell dumpsys activity activities | grep -m3 ResumedActivity
