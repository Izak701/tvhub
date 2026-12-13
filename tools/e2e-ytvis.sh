#!/bin/bash
# Снимки экранов YouTube (телефон 1080x2400) для сверки с оригиналом: канал (все вкладки), «Вы», просмотр.
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done; }
# нажать на элемент с текстом (uiautomator)
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1
  b=$(python3 - "$1" <<'P'
import sys,re
t=sys.argv[1]; x=open('/tmp/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x):
    if m.group(1)==t or ('content-desc="%s"'%t) in m.group(0):
        a,b,c,d=map(int,m.groups()[1:])
        if t!="Вы" and (b+d)//2>2050: continue   # не нижнее меню
        print((a+c)//2,(b+d)//2); break
P
)
  [ -n "$b" ] && { adb shell input tap $b; echo "tap '$1' $b"; } || echo "нет '$1' на экране"
}
adb install -r -g "$APK" || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4; adb shell am force-stop $PKG
cat > /tmp/settings.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="ui_mode">phone</string>
    <boolean name="yt_autoplay" value="false" />
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
source tools/e2e-login.sh; yt_login
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
adb logcat -c
CH=${CH:-https://www.youtube.com/@MrLololoshka}
adb shell am start -W -n $PKG/.ui.YouTubeActivity --es channel "$CH" >/dev/null
shot ch1_home 20
adb shell input swipe 540 1800 540 900 400; shot ch1_home_scroll 3
adb shell input swipe 540 900 540 1900 300; sleep 2
tap "Видео"; shot ch2_videos 12
tap "Популярные"; shot ch2_videos_pop 12
tap "Shorts"; shot ch3_shorts 12
tap "Трансляции"; shot ch4_live 12
adb shell input swipe 900 1053 150 1053 300; sleep 1
tap "Плейлисты"; shot ch5_playlists 12
adb shell input tap 300 1250; shot pl1 14
adb shell input swipe 540 1900 540 900 400; shot pl2 3
key KEYCODE_BACK; sleep 2
tap "Записи"; shot ch6_posts 12
adb shell input tap 540 1700; shot img1 4
adb shell input swipe 540 1200 540 1200 900; shot img2 2
key KEYCODE_BACK KEYCODE_BACK; sleep 1
adb shell input swipe 540 1900 540 700 400; shot ch6_posts_scroll 3
key KEYCODE_BACK; sleep 2
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 12
tap "Вы"; shot you1 12
adb shell input swipe 540 1900 540 800 400; shot you2 3
key KEYCODE_BACK; adb shell am force-stop $PKG
# экран просмотра (телефон): вертикально, кнопки, полный экран, «Другие видео»
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'Big Buck Bunny' --ei index 0"
shot w1_watch 30
adb shell input tap 540 420; shot w2_watch_ctl 1
adb shell input swipe 540 560 540 100 120; shot w3_full 12
adb shell input tap 1200 540; shot w4_full_ctl 1
tap "Другие видео"; shot w5_more 8
adb logcat -d | grep -E "KinoYT|AndroidRuntime|FATAL" | grep -v "commands\.|RuntimeInit|Shutting|boot image|lock profiling" | tail -60
adb logcat -d > $OUT/logcat_full.txt
adb logcat -d -b crash > $OUT/logcat_crash.txt
