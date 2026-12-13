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
source tools/e2e-login.sh; yt_login
# Полная проверка со входом ТЕСТОВОГО аккаунта (телефон). Снимки публичные — только тестовый аккаунт.
has() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1; grep -q "\"$1\"" /tmp/ui.xml; }
find_tap() { for i in $(seq 1 ${2:-6}); do if has "$1"; then tap "$1"; return 0; fi; adb shell input swipe 540 1800 540 900 400; sleep 2; done; echo "нет '$1' после прокрутки"; return 1; }
lg() { adb logcat -d | grep -E "$1" | sed 's/^.*KinoYT *: //' | tail -${2:-5}; }
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
adb logcat -c
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null
shot f01_home 45
echo "== аккаунт"; lg "accounts:|test login" 2
# --- записи (сообщество) и лайк записи
if find_tap "Сообщество" 8; then shot f02_posts 25
  tap "Нравится"; sleep 6; shot f03_post_liked 1; echo "== лайк записи"; lg "post vote" 2
  tap "Нравится"; sleep 6; echo "== снятие лайка"; lg "post vote" 1
  key KEYCODE_BACK; sleep 2; fi
# --- подписки и Shorts
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 25
tap "Подписки"; shot f04_subs 35
tap "Shorts"; shot f05_subs_shorts 6
tap "Все"; sleep 4
# --- просмотр видео: воспроизведение, лайк, масштаб
adb shell input tap 540 950; sleep 40; shot f06_watch 1
echo "== воспроизведение"; lg "playing ok|vlc error|resolve failed|qualities|loop:" 6
tap "Нравится"; sleep 6; shot f07_watch_liked 1; echo "== лайк видео"; lg "rate " 2
tap "Нравится"; sleep 6; echo "== снятие лайка видео"; lg "rate " 1
tap "Масштаб"; shot f08_scale 3
tap "Масштаб"; sleep 1; tap "Масштаб"; sleep 1; tap "Масштаб"; sleep 1; tap "Масштаб"; sleep 1; tap "Масштаб"; sleep 2
adb shell input swipe 540 560 540 100 120; shot f09_full 8
key KEYCODE_BACK; sleep 2; key KEYCODE_BACK; sleep 3
# --- «Вы»: история, аккаунты, создать и удалить плейлист
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 20
tap "Вы"; shot f10_you 15
tap "Аккаунты"; shot f11_accounts 12; key KEYCODE_BACK; sleep 2
tap "Вы"; sleep 10
if find_tap "Новый плейлист" 6; then sleep 2; adb shell input text "e2e_test"; sleep 1; tap "Создать"; sleep 3
  tap "Ограниченный доступ"; sleep 10; shot f12_pl_created 1
  find_tap "Действия: e2e_test" 4 && { sleep 2; tap "Удалить плейлист"; sleep 2; tap "Удалить"; sleep 8; shot f13_pl_deleted 1; } ; fi
# --- поиск
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 20
adb shell input tap 1010 200; sleep 3; adb shell input text "minecraft"; key KEYCODE_ENTER; shot f14_search 15
echo "== ошибки"; adb logcat -d | grep -E "KinoYT|AndroidRuntime|FATAL" | grep -iE "fail|error|ответил|не принял|FATAL|Exception" | sed 's/^.*KinoYT *: //' | cut -c1-200 | tail -20
adb logcat -d -b crash > $OUT/logcat_crash.txt
for f in $OUT/f*.png; do n=$(basename $f .png); ffmpeg -loglevel error -y -i $f -vf scale=540:-1 /tmp/$n.jpg; echo "IMG-BEGIN $n"; base64 -w0 /tmp/$n.jpg; echo; echo "IMG-END"; done
adb shell pm clear $PKG >/dev/null
