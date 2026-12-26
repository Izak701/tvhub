PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
mkdir -p /tmp/h && cd /tmp/h
ffmpeg -loglevel error -y -f lavfi -i testsrc2=s=1920x1080:r=25:d=240 -f lavfi -i sine=440:d=240 -map 0:v -s 1920x1080 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -b:v 2M -f hls -hls_time 4 -hls_playlist_type vod v1080.m3u8 -map 0:v -s 1280x720 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -b:v 1M -f hls -hls_time 4 -hls_playlist_type vod v720.m3u8 -map 0:v -s 640x360 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 50 -b:v 400k -f hls -hls_time 4 -hls_playlist_type vod v360.m3u8 -map 1:a -c:a aac -f segment -segment_time 4 -segment_format adts -segment_list a.m3u8 -segment_list_type m3u8 a%03d.aac
cat > m.m3u8 <<'X'
#EXTM3U
#EXT-X-VERSION:6
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="ru",LANGUAGE="ru",DEFAULT=YES,AUTOSELECT=YES,URI="a.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=500000,CODECS="avc1.42c01e,mp4a.40.2",RESOLUTION=640x360,AUDIO="a"
v360.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1200000,CODECS="avc1.42c01f,mp4a.40.2",RESOLUTION=1280x720,AUDIO="a"
v720.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2300000,CODECS="avc1.42c028,mp4a.40.2",RESOLUTION=1920x1080,AUDIO="a"
v1080.m3u8
X
ls | wc -l; (python3 -m http.server 8000 >/tmp/http.log 2>&1 &) ; cd - >/dev/null
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1) || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
shot() { adb exec-out screencap -p > $OUT/$1.png; ffmpeg -loglevel error -y -i $OUT/$1.png -vf scale=480:-1 /tmp/$1.jpg; echo "IMG-BEGIN $1"; base64 -w0 /tmp/$1.jpg; echo; echo "IMG-END"; }
ses() { echo "SES $1: $(adb shell dumpsys media_session | grep -E 'state=PlaybackState' | head -2 | cut -c1-90 | tr -s ' ')"; }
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
adb shell run-as $PKG cat shared_prefs/settings.xml | grep -c . ; echo "сегменты: $(grep -oE "GET /v[0-9]+[0-9]{0}" /tmp/http.log | cut -c1-9 | sort | uniq -c | tr '\n' ' ')"
if [ $m = phone ]; then adb shell input keyevent KEYCODE_BACK; sleep 4; shot phone_back; fi
echo "LOG $m"; adb logcat -d | grep -E "KinoYT|KinoPlay|FATAL|AndroidRuntime.*kino|Fatal signal" | cut -c1-300 | tail -40
adb shell am force-stop $PKG
done
adb logcat -b crash -d | head -60

tail -5 /tmp/http.log
