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
    <string name="yt_subs">[{&quot;u&quot;:&quot;https://www.youtube.com/@MrLololoshka&quot;,&quot;n&quot;:&quot;MrLololoshka&quot;,&quot;a&quot;:&quot;&quot;},{&quot;u&quot;:&quot;https://www.youtube.com/@MrBeast&quot;,&quot;n&quot;:&quot;MrBeast&quot;,&quot;a&quot;:&quot;&quot;},{&quot;u&quot;:&quot;https://www.youtube.com/@A4&quot;,&quot;n&quot;:&quot;A4&quot;,&quot;a&quot;:&quot;&quot;},{&quot;u&quot;:&quot;https://www.youtube.com/@Wylsacom&quot;,&quot;n&quot;:&quot;Wylsacom&quot;,&quot;a&quot;:&quot;&quot;}]</string>
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"

adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
nohup python3 tools/mock-site/server.py $OUT/mock.log >/dev/null 2>&1 &
sleep 2; adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
# сайт «где смотрели»: история с этой страницей
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep1.mp4?tok=start' --esal names 'Тестовый сериал · Серия 1' --ei index 0 --es referer 'http://10.0.2.2:8000/series.html' --el startAt 0"
sleep 10; adb shell am force-stop $PKG
# закреплённый сайт (как плитка на главной)
cat > /tmp/settings.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="ui_mode">phone</string>
    <boolean name="ui_mode_chosen" value="true" />
    <string name="sites">[{&quot;name&quot;:&quot;Тест-сайт&quot;,&quot;url&quot;:&quot;http://10.0.2.2:8000/&quot;,&quot;web&quot;:true,&quot;t&quot;:1}]</string>
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml >/dev/null
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
adb logcat -c
adb shell "am start -n $PKG/.ui.MultiSearchActivity --es q 'Тестовый сериал'"
shot s01_search 20
shot s02_search 25
# второй поиск: адрес выдачи уже известен — быстрый путь
adb shell "am start --activity-clear-top -n $PKG/.ui.MultiSearchActivity --es q 'Тестовый фильм'"
shot s04_fast 5
echo "журнал:"; adb logcat -d -v time | grep KinoSearch | sed -E 's/^[0-9-]+ ([0-9:.]+).*KinoSearch: /\1 /' | head -24
echo "сайты в настройках:"; adb shell "run-as $PKG cat shared_prefs/settings.xml" | grep -o "name=\"sites\"[^<]*" | head -2
echo "запросы к сайту:"; grep -E " /(search|img)" $OUT/mock.log | head -8
adb shell input keyevent KEYCODE_DPAD_DOWN; adb shell input keyevent KEYCODE_DPAD_DOWN; shot s03_focus 2
adb logcat -d | grep -E "AndroidRuntime|FATAL" | head -5
for f in $OUT/s*.png; do n=$(basename $f .png); ffmpeg -loglevel error -y -i $f -vf scale=540:-1 /tmp/$n.jpg; echo "IMG-BEGIN $n"; base64 -w0 /tmp/$n.jpg; echo; echo "IMG-END"; done
