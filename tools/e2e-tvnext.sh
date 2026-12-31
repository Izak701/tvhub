#!/bin/bash
# ТВ: плашка «Следующая серия» — пульт сразу на ней: ◀/▶ выбирают «Смотреть»/«Скрыть», видео не перематывается, ОК нажимает выбранное.
PKG=com.kino.app; OUT=e2e-out; R=$OUT/tvnext.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "KEYCODE_$k"; sleep 1.2; done; }
play() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep$1.mp4?tok=n$RANDOM' --esal names 'Второй сериал · 1 сезон Серия $1' --ei index 0 --es referer 'http://10.0.2.2:8000/range.html' --el startAt ${2:-0}" >/dev/null; }
last() { grep -o "/v/ep[0-9]*.mp4?tok=[^ ]* VLC" $OUT/mock.log | tail -1 | grep -oE "ep[0-9]+" | head -1; }
# место сейчас: в сеансе записано место на момент updated — прибавляем прошедшее, если играет
pos() { adb shell "cat /proc/uptime; dumpsys media_session" | python3 -c "
import re,sys
t=sys.stdin.read(); up=float(t.split()[0])*1000
m=re.search(r'package=$PKG.*?state=(\d+), position=(\d+).*?speed=([\d.]+), updated=(\d+)',t,re.S)
print(int(int(m[2])+((up-int(m[4]))*float(m[3]) if m[1]=='3' else 0)) if m else 0)"; }
n() { adb logcat -d -s KinoNext:V | grep -c "$1"; }
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh tv"; adb shell wm size 1920x1080; adb shell wm density 320; sleep 2
adb logcat -b crash -c; adb logcat -c
play 1 60000; sleep 16; shot 69_tv_early; key DPAD_RIGHT; ok $([ $(n "выбрано") = 0 ] && echo 1 || echo 0) "за 40 с до конца плашки ещё нет"; adb shell am force-stop $PKG; sleep 1
play 1 88000; sleep 15; shot 70_tv_next; a=$(pos)
key DPAD_RIGHT; shot 71_tv_hide; b=$(pos)
ok $([ $(n 'выбрано 1') = 1 ] && echo 1 || echo 0) "▶ — выбрано «Скрыть»"
ok $([ $((b - a)) -lt 9000 ] && [ $((b - a)) -ge 0 ] && echo 1 || echo 0) "видео не перемоталось ($a → $b)"
key DPAD_LEFT; ok $([ $(n 'выбрано 0') = 1 ] && echo 1 || echo 0) "◀ — снова «Смотреть»"
key DPAD_RIGHT DPAD_CENTER; sleep 1; shot 72_tv_hidden
sw=$(adb logcat -d -s KinoEp:V | grep -c 'job#[0-9]* user')   # «bg» — это тихая подготовка следующей, не переключение
ok $([ $(n 'ОК на 1') = 1 ] && [ $sw = 0 ] && echo 1 || echo 0) "ОК на «Скрыть»: серия та же"
# третья серия досмотрена раньше — при открытии посреди неё предлагают следующую
# «snd…» заглушка отдаёт с поддержкой перемотки (Range), как настоящие серверы; «ep…» — без неё, там назад не перемотать
cp /tmp/mockv/ep3.mp4 /tmp/mockv/sndep3.mp4
play3() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/sndep3.mp4?tok=n$RANDOM' --esal names 'Второй сериал · 1 сезон Серия 3' --ei index 0 --es referer 'http://10.0.2.2:8000/range.html' --el startAt $1" >/dev/null; }
adb shell am force-stop $PKG; play3 100000; sleep 18; adb shell am force-stop $PKG; play3 40000; sleep 14; shot 72b_tv_seen; was=$(n 'выбрано'); key DPAD_RIGHT DPAD_LEFT; c=$(pos); key DPAD_LEFT; d=$(pos)
ok $([ $(($(n 'выбрано') - was)) = 2 ] && [ $(n 'плашка убрана') = 1 ] && echo 1 || echo 0) "«уже посмотрели»: ▶ и ◀ выбирают, ◀ у края убирает плашку"
ok $([ "$d" -lt $((c - 3000)) ] && echo 1 || echo 0) "и сразу перематывает назад ($c → $d)"
sleep 3; c=$(pos); key DPAD_LEFT; d=$(pos); shot 72c_tv_back; ok $([ "$d" -lt $((c - 3000)) ] && echo 1 || echo 0) "плашки нет — ◀ перематывает назад ($c → $d)"
c=$(pos); key DPAD_RIGHT; d=$(pos); ok $([ "$d" -gt $((c + 8000)) ] && echo 1 || echo 0) "и ▶ вперёд ($c → $d)"
adb shell am force-stop $PKG; play 1 88000; sleep 15; key DPAD_CENTER; sleep 14; shot 73_tv_second
ok $([ $(n 'ОК на 0') = 1 ] && [ "$(last)" = ep2 ] && echo 1 || echo 0) "ОК на «Смотреть»: включилась вторая ($(last))"
ok $(adb logcat -d | grep -q 'mid end\|early end' && echo 0 || echo 1) "перемотка не открывала видео заново"
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d | grep -E "KinoNext|KinoEp" | tail -60 > $OUT/tvnext_log.txt; adb logcat -d -b crash > $OUT/tvnext_crash.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
