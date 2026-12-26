PKG=com.kino.app; mkdir -p /tmp/h; cd /tmp/h
ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=640x360:r=25:d=180 -f lavfi -i sine=440:d=180 -c:v libx264 -profile:v baseline -pix_fmt yuv420p -g 50 -c:a aac -movflags +faststart v.mp4
(python3 -m http.server 8000 >/tmp/http.log 2>&1 &); cd - >/dev/null
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1) || exit 1
adb shell dumpsys package com.google.android.webview | grep -m1 versionName
shot() { adb exec-out screencap -p > /tmp/$1.png; ffmpeg -loglevel error -y -i /tmp/$1.png -vf scale=480:-1 /tmp/$1.jpg; echo "IMG-BEGIN $1"; base64 -w0 /tmp/$1.jpg; echo; echo "IMG-END"; }
ses() { echo "SES $1: $(adb shell dumpsys media_session | grep -E 'state=PlaybackState' | head -1 | cut -c1-90 | tr -s ' ')"; }
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 5; adb shell am force-stop $PKG
for v in old new; do for m in phone tv; do
echo "=========== $v $m"
if [ $v = old ]; then adb shell "run-as $PKG sh -c 'mkdir -p files; touch files/old'"; else adb shell "run-as $PKG rm -f files/old"; fi
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"ui_mode\">$m</string><boolean name=\"yt_autoplay\" value=\"false\" /></map>" > /tmp/s.xml
adb push /tmp/s.xml /data/local/tmp/s.xml >/dev/null; adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/s.xml shared_prefs/settings.xml'"
if [ $m = phone ]; then adb shell wm size 1080x2400; adb shell wm density 420; else adb shell wm size 1920x1080; adb shell wm density 320; fi
sleep 2; adb logcat -c
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://www.youtube.com/watch?v=aqz-KE-bpKQ" >/dev/null
sleep 25; ses start; shot ${v}_${m}
adb shell cmd media_session dispatch play; sleep 6; ses afterplay
adb shell cmd media_session dispatch pause; sleep 3; ses pause
adb shell cmd media_session dispatch play; sleep 6; ses resume
[ $m = tv ] && { adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE; sleep 3; ses key_pause; adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE; sleep 5; ses key_play; }
adb shell input keyevent KEYCODE_HOME; sleep 6; ses background
adb logcat -d | grep -E "YTSTUB|KinoYT|FATAL|MediaFocusControl|AudioFocus" | cut -c1-260 | tail -40
adb shell am force-stop $PKG; done; done
adb logcat -b crash -d | grep -A15 com.kino.app | head -30
