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
adb shell wm size 1080x2400; adb shell wm density 440; sleep 2
# немного данных: запись в «Продолжить» через настройки нельзя — кладём прогресс как ручной ввод (ничего личного)
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6
echo "prefs до:"; adb shell run-as $PKG ls shared_prefs | tr '\n' ' '; echo
adb shell run-as $PKG sh -c 'mkdir -p cache/img && dd if=/dev/zero of=cache/img/x bs=1024 count=2048 2>/dev/null'
adb shell am start -W -n $PKG/.ui.ManageSpaceActivity >/dev/null; shot m01_manage 3
tap "Очистить кэш"; shot m02_cleared 2
echo "prefs после очистки кэша:"; adb shell run-as $PKG ls shared_prefs | tr '\n' ' '; echo
adb shell run-as $PKG ls cache/img 2>&1 | head -2
tap "Удалить все данные Kino…"; shot m03_confirm 2
tap "Отмена"; sleep 1
key KEYCODE_BACK
# синхронизация: строка в настройках и окно со шкалой (без сопряжения — только облако/поиск)
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 5
tap "Ещё"; sleep 2
for i in 1 2 3 4 5 6; do adb shell input swipe 540 1800 540 700 300; sleep 1; done
shot m04_more 2
tap "Резервная копия в файл"; shot m05_export 4
key KEYCODE_BACK
adb logcat -d | grep -E "AndroidRuntime|FATAL" | head -5
for f in $OUT/m*.png; do n=$(basename $f .png); ffmpeg -loglevel error -y -i $f -vf scale=540:-1 /tmp/$n.jpg; echo "IMG-BEGIN $n"; base64 -w0 /tmp/$n.jpg; echo; echo "IMG-END"; done
