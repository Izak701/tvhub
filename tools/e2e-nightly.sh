#!/bin/bash
# Снимки экранов YouTube (телефон 1080x2400) для сверки с оригиналом: канал (все вкладки), «Вы», просмотр.
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)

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
# Ночная проверка YouTube в Kino со входом ТЕСТОВОГО аккаунта. Никаких снимков экрана и названий —
# в журнал идут только разделы и числа. Если YouTube поменял ответы, раздел окажется пустым → проверка красная.
has() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1; grep -q "\"$1\"" /tmp/ui.xml; }
find_tap() { for i in $(seq 1 ${2:-6}); do if has "$1"; then tap "$1" >/dev/null; return 0; fi; adb shell input swipe 540 1800 540 900 400; sleep 2; done; return 1; }
num() { adb logcat -d | grep -oE "$1" | tail -1 | grep -oE "[0-9-]+$"; }
R=$OUT/nightly.txt; : > $R
ok() { echo "✅ $1" | tee -a $R; }
bad() { echo "❌ $1" | tee -a $R; }
check() { local n=$(num "$2"); if [ -n "$n" ] && [ "$n" -ge "${3:-1}" ] 2>/dev/null; then ok "$1 ($n)"; else bad "$1 (${n:-нет ответа})"; fi; }
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
[ -z "$YT_COOKIES" ] && { bad "Вход: нет секрета YT_TEST_COOKIES"; exit 0; }
adb logcat -c
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 40
adb logcat -d | grep -q "feed tab=HOME.*signed=true" && ok "Вход в аккаунт" || bad "Вход в аккаунт (куки устарели — обновите секрет)"
check "Главная" "feed tab=HOME chip=false ch=false q=false n=[0-9]+" 3
find_tap "Сообщество" 8 && { sleep 25; check "Записи (сообщество)" "community n=[0-9]+" 1; key KEYCODE_BACK; sleep 2; } || bad "Записи: полка не появилась"
adb shell am force-stop $PKG; adb logcat -c; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 25
tap "Подписки" >/dev/null; sleep 35; check "Подписки" "feed tab=SUBS chip=false ch=false q=false n=[0-9]+" 2
tap "Shorts" >/dev/null; sleep 35; check "Shorts в подписках" "subs shorts from channels: [0-9]+" 1
tap "Вы" >/dev/null; sleep 15; check "Библиотека (плейлисты)" "playlists: [0-9]+" 1
tap "Аккаунты" >/dev/null; sleep 12; check "Аккаунты" "accounts: [0-9]+" 1
key KEYCODE_BACK; sleep 1
adb shell am force-stop $PKG; adb logcat -c; adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 20
adb shell input tap 1010 200; sleep 3; adb shell input text "minecraft"; key KEYCODE_ENTER; sleep 15
check "Поиск" "search n=[0-9-]+" 5
adb logcat -d -b crash | grep -q "Process: com.kino.app" && bad "Вылет приложения" || ok "Без вылетов"
adb shell pm clear $PKG >/dev/null
