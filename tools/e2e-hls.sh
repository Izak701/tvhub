PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1) || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
shot() { adb exec-out screencap -p > $OUT/$1.png; ffmpeg -loglevel error -y -i $OUT/$1.png -vf scale=480:-1 /tmp/$1.jpg; echo "IMG-BEGIN $1"; base64 -w0 /tmp/$1.jpg; echo; echo "IMG-END"; }
ses() { echo "SES $1: $(adb shell dumpsys media_session | grep -E 'state=PlaybackState' | head -2 | cut -c1-120)"; }
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4; adb shell am force-stop $PKG
for m in phone tv; do
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"ui_mode\">$m</string><boolean name=\"yt_autoplay\" value=\"false\" /></map>" > /tmp/s.xml
adb push /tmp/s.xml /data/local/tmp/s.xml >/dev/null; adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/s.xml shared_prefs/settings.xml'"
if [ $m = phone ]; then adb shell wm size 1080x2400; adb shell wm density 420; else adb shell wm size 1920x1080; adb shell wm density 320; fi
sleep 2; adb logcat -c
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://www.youtube.com/watch?v=aqz-KE-bpKQ" >/dev/null
sleep 35; shot ${m}_play; ses play
adb shell cmd media_session dispatch pause; sleep 2; ses pause
adb shell cmd media_session dispatch play; sleep 3; ses resume
if [ $m = tv ]; then for i in 1 2 3; do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 1; done; sleep 6; ses seek; adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 2; shot tv_menu; fi
adb shell input keyevent KEYCODE_HOME; sleep 8; ses background
adb shell am force-stop $PKG; sleep 1
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://www.youtube.com/watch?v=aqz-KE-bpKQ" >/dev/null
sleep 25; shot ${m}_again; ses again
echo "LOG $m"; adb logcat -d | grep -E "KinoYT|KinoPlay|FATAL|AndroidRuntime.*kino|Fatal signal" | cut -c1-300 | tail -40
adb shell am force-stop $PKG
done
adb logcat -b crash -d | head -60
