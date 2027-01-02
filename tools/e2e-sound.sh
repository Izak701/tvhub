#!/bin/bash
# Поиск заставок и титров по звуку (IntroFinder) и форма маленького окна. Сайт-заглушка уже запущен.
PKG=com.kino.app; OUT=e2e-out; R=$OUT/sound.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ui() { adb shell rm -f /sdcard/ui.xml; for k in 1 2 3; do adb shell uiautomator dump /sdcard/ui.xml 2>/dev/null | grep -q dumped && break; done; adb shell cat /sdcard/ui.xml 2>/dev/null; }
play() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/$2' --esal names 'Звуковой сериал · 1 сезон Серия $1' --ei index 0 --es referer '$3' --el startAt ${4:-0}" >/dev/null; }
found() { adb logcat -d -s KinoSound:V | grep "s1e$1:" | tail -1 | sed 's/.*KinoSound: //'; }
wait4() { for i in $(seq 1 60); do sleep 3; adb logcat -d -s KinoSound:V | grep -qE "s1e$1:|не вышло" && break; done; }
# в строке «intro 61–101» начало и конец не дальше 2 с от нужных
near() { python3 -c "
import re,sys
m=re.findall(sys.argv[2]+r' (\d+)–(\d+)(\??)',sys.argv[1]); a,b=int(sys.argv[3]),int(sys.argv[4])
print(1 if len(m)==1 and abs(int(m[0][0])-a)<3 and abs(int(m[0][1])-b)<3 and not m[0][2] else 0)" "$1" "$2" "$3" "$4"; }
pos() { adb shell dumpsys media_session | grep -A25 "$PKG" | grep -oE "position=[0-9]+" | head -1 | cut -d= -f2; }

python3 -c "import numpy" 2>/dev/null || pip install -q numpy
[ -f /tmp/mockv/snd8.mp4 ] || python3 tools/mock-site/sound.py
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
echo "настройка заставок до теста: $(adb shell run-as $PKG grep -o 'intro_mode\">[a-z]*' shared_prefs/settings.xml)" | tee -a $R
mode() { adb shell am force-stop $PKG; printf 'f=shared_prefs/settings.xml\nrm -f $f.bak\nsed -i "s#<string name=\\"intro_mode\\">[a-z]*</string>##" $f\nsed -i "s#</map>#<string name=\\"intro_mode\\">%s</string></map>#" $f\n' "$1" > /tmp/mode.sh; adb push /tmp/mode.sh /data/local/tmp/mode.sh >/dev/null; adb shell "run-as $PKG sh /data/local/tmp/mode.sh"; }
mode ask
adb shell "run-as $PKG rm -rf files/sound"; adb logcat -b crash -c; adb logcat -G 16M; adb logcat -c
play 1 snd1.mp4 ""; wait4 1; echo "1: $(found 1)" | tee -a $R
play 2 snd2.mp4 "http://10.0.2.2:8000/none.html"; wait4 2; f=$(found 2); echo "2: $f" | tee -a $R
ok $(near "$f" intro 61 101) "mp4: заставка второй серии найдена"
ok $(near "$f" outro 210 240) "mp4: титры второй серии найдены"
play 3 snd3.m3u8 "http://10.0.2.2:8000/none.html"; wait4 3; f=$(found 3); echo "3: $f" | tee -a $R
ok $(near "$f" intro 45 85) "HLS: заставка третьей серии найдена"
ok $(near "$f" outro 210 240) "HLS: титры третьей серии найдены"
ok $(python3 -c "import re,sys; m=re.findall(r'recap (\d+)–(\d+)',sys.argv[1]); print(1 if len(m)==1 and int(m[0][0])<=6 and 26<=int(m[0][1])<=37 else 0)" "$f") "HLS: пересказ прошлой серии найден"
echo "HLS: кусков лёгкого качества $(grep -c 'snd3b_' $OUT/mock.log), полного $(grep -c 'snd3a_' $OUT/mock.log)" | tee -a $R
adb shell am force-stop $PKG; sleep 1
# плашка: 10 секунд, потом только вместе с меню, после заставки пропадает
chip() { adb logcat -d -s KinoChip:V | grep -c "$1"; }
waitc() { for i in $(seq 1 ${3:-40}); do [ $(chip "$1") -ge $2 ] && return; sleep 0.5; done; }
at() { adb logcat -d -s KinoChip:V | grep "$1" | tail -1 | grep -oE '[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]+' | awk -F: '{print $1*3600+$2*60+$3}'; }
adb logcat -c; play 2 snd2.mp4 "http://10.0.2.2:8000/none.html" 62000; waitc показана 1 80; sleep 4; shot 95_skip
waitc скрыта 1; t=$(python3 -c "print(round($(at скрыта)-$(at показана),1))"); ok $(python3 -c "print(1 if 9.5<=$t<=12 else 0)") "плашка сама ушла через $t с"
adb shell input tap 700 500; waitc "с меню" 1 12; sleep 0.5; shot 95b_menu; ok $([ $(chip "с меню") = 1 ] && echo 1 || echo 0) "нажали на экран — плашка вернулась вместе с меню"
waitc скрыта 2 20; ok $([ $(chip скрыта) = 2 ] && echo 1 || echo 0) "меню ушло — ушла и плашка"
adb shell input tap 700 500; waitc "с меню" 2 12; b=$(adb logcat -d -s KinoChip:V | grep "с меню" | tail -1 | sed 's/.*центр=//; s/,/ /'); adb shell input tap $b; sleep 2; shot 96_skipped; p=$(pos)
ok $([ "${p:-0}" -ge 99000 ] && [ "${p:-0}" -le 125000 ] && echo 1 || echo 0) "нажали плашку в меню — перемотало на конец заставки ($p мс)"
adb shell am force-stop $PKG; adb logcat -c; play 2 snd2.mp4 "http://10.0.2.2:8000/none.html" 90000; waitc показана 1 60; sleep 14; adb shell input tap 700 500; sleep 2; shot 96b_after; ok $([ $(chip "с меню") = 0 ] && echo 1 || echo 0) "заставка прошла — плашки нет и в меню"
# «Пропускать сразу»: перематывает само, без нажатия
mode auto; play 2 snd2.mp4 "http://10.0.2.2:8000/none.html" 62000; for i in $(seq 1 14); do sleep 2; p=$(pos); [ "${p:-0}" -ge 99000 ] && break; done; shot 98_auto
ok $([ "${p:-0}" -ge 99000 ] && [ "${p:-0}" -le 125000 ] && echo 1 || echo 0) "«Пропускать сразу»: перемотало само ($p мс)"
# музыка внутри сцены: сериал слушаем впервые, соседняя серия — следующая в списке; клуб (110–165) заставкой не считаем
mode ask; printf 'sed -i "/ai_mobile/d;s#</map>#\\n<boolean name=\\"ai_mobile\\" value=\\"true\\" />\\n</map>#" shared_prefs/settings.xml\n' > /tmp/am.sh; cat /tmp/am.sh; adb push /tmp/am.sh /data/local/tmp/am.sh >/dev/null; adb shell "run-as $PKG sh /data/local/tmp/am.sh"   # эмулятор бывает на мобильной сети
 adb shell "run-as $PKG rm -rf files/sound"; adb logcat -c
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/snd4.mp4,http://10.0.2.2:8001/v/snd1.mp4' --esal names 'Клубный сериал · 1 сезон Серия 4,Клубный сериал · 1 сезон Серия 1' --ei index 0" >/dev/null
for i in $(seq 1 50); do sleep 3; [ $(adb logcat -d -s KinoSound:V | grep -c 's1e4:') -ge 2 ] && break; done; adb logcat -d -s KinoSound:V | grep '«' | sed 's/.*KinoSound: /клуб: /' | tee -a $R
f=$(found 4); adb shell run-as $PKG ls -la files/sound-school.bin | tee -a $R
ok $(near "$f" intro 33 73) "соседняя серия прослушана сразу: заставка найдена, клуб ею не считается"
# длинные серии, заставка «плавает»: в соседней она начинается позже 10-й минуты — Kino дослушивает
adb shell am force-stop $PKG; adb shell "run-as $PKG rm -rf files/sound"; adb logcat -c
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/snd5.mp4,http://10.0.2.2:8001/v/snd6.mp4' --esal names 'Плавающий сериал · 1 сезон Серия 5,Плавающий сериал · 1 сезон Серия 6' --ei index 0" >/dev/null
for i in $(seq 1 80); do sleep 3; adb logcat -d -s KinoSound:V | grep -q 's1e5: .*intro' && break; done; adb logcat -d -s KinoSound:V | grep -E '«|дальше' | sed 's/.*KinoSound: /длинные: /' | tee -a $R
ok $(near "$(found 5)" intro 400 440) "длинная серия: заставка на 7-й минуте найдена"
ok $(near "$(found 6)" intro 800 840) "соседняя: заставка на 14-й минуте найдена"
# видео считается запущенным, когда время пошло: до этого плеер уже сообщает место старта
# отметка рекламы: отмечаем кусок в одном сериале — в другом она находится по звуку и пропускается сама
tapx() { ui > /tmp/u.xml; b=$(python3 - "$1" <<'P'
import re,sys
for m in re.finditer(r'<node[^>]*>',open('/tmp/u.xml',encoding='utf-8').read()):
    n=m.group(0)
    if sys.argv[1] in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1)))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
P
); [ -n "$b" ] && adb shell input tap $b && return 0; return 1; }
adb shell am force-stop $PKG; adb logcat -c
ad() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/snd$1.mp4' --esal names '$2 · 1 сезон Серия $1' --ei index 0 --el startAt $3" >/dev/null; }
ad 7 "Первый сериал" 206000; for i in $(seq 1 30); do sleep 1; p=$(pos); [ "${p:-0}" -ge 208000 ] && break; done; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 1
for k in 1 2 3 4; do tapx 'Начать запись отметки' && break; adb shell input tap 700 500; sleep 1; done; sleep 1; shot 99_mark1
ok $(ui | grep -q 'Остановить запись отметки\|Стоп' && echo 1 || echo 0) "одно нажатие — запись пошла"
adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 14; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 1
b=$(adb logcat -d -s KinoChip:V | grep центр= | tail -1 | sed 's/.*центр=//; s/,/ /'); echo "кнопка «Стоп»: $b"; adb shell input tap $b; sleep 2; shot 99_mark2; tapx 'text="Реклама"'; sleep 1; shot 99_mark3
for i in $(seq 1 40); do sleep 3; adb logcat -d -s KinoSound:V | grep -q 'отметка ad' && break; done; m=$(adb logcat -d -s KinoSound:V | grep 'отметка ad' | tail -1 | sed 's/.*KinoSound: //'); echo "$m" | tee -a $R
ok $(echo "$m" | grep -qE 'отметка ad [0-9]+–[0-9]+: [0-9]+' && echo 1 || echo 0) "реклама отмечена, отпечаток звука есть"
adb shell am force-stop $PKG; adb logcat -c; ad 8 "Второй сериал" 100000
for i in $(seq 1 60); do sleep 3; adb logcat -d -s KinoSound:V | grep -q 'ad [0-9–]*\*' && break; done; f=$(found 8); echo "8: $f" | tee -a $R
ok $(python3 -c "
import re,sys
a=re.search(r'ad (\d+)–(\d+)\*',sys.argv[1]); b=re.search(r'ad (\d+)–(\d+)',sys.argv[2])
print(1 if a and b and abs(int(a[1])-int(b[1])-7)<=1 and abs(int(a[2])-int(b[2])-7)<=1 else 0)" "$f" "$m") "та же реклама найдена в другом сериале"
adb shell am force-stop $PKG; e=$(echo "$f" | grep -oE 'ad [0-9]+–[0-9]+' | grep -oE '[0-9]+$'); adb logcat -c; ad 8 "Второй сериал" 205000
for i in $(seq 1 60); do sleep 1; adb logcat -d -s KinoChip:V | grep -q "пропущено само: ad" && break; done; sleep 2; shot 99_adskip
ok $([ $i -lt 60 ] && echo 1 || echo 0) "реклама пропущена сама ($(adb logcat -d -s KinoChip:V | grep "пропущено само" | tail -1 | sed "s/.*KinoChip: //"))"
# то же с пульта: кнопка в нижнем ряду, потом ОК без меню, выбор стрелками; закрыли выбор — не сохранено
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh tv"; adb shell wm size 1920x1080; adb shell wm density 320; sleep 2
adb logcat -c; ad 7 "Третий сериал" 20000; for i in $(seq 1 30); do sleep 1; p=$(pos); [ "${p:-0}" -ge 22000 ] && break; done
k() { for x in "$@"; do adb shell input keyevent KEYCODE_DPAD_$x; sleep 0.4; done; }
k DOWN DOWN; for i in 1 2 3 4; do ui | grep -oE '<node[^>]*focused="true"[^>]*>' | grep -q 'запись отметки' && break; k LEFT; k LEFT; for n in $(seq 1 $i); do k RIGHT; done; done; shot 99_tv_rec0; k CENTER; sleep 7; shot 99_tv_rec
ok $([ $(chip показана) -ge 1 ] && echo 1 || echo 0) "ТВ: запись начата с пульта"
k CENTER; sleep 2; shot 99_tv_pick; ok $(ui | grep -q 'Что это?' && echo 1 || echo 0) "ТВ: второе нажатие ОК — выбор, что это"
k DOWN CENTER; for i in $(seq 1 30); do sleep 2; adb logcat -d -s KinoSound:V | grep -q 'отметка ending' && break; done
ok $([ $i -lt 30 ] && echo 1 || echo 0) "ТВ: сохранено как концовка"
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb shell am force-stop $PKG; play 2 snd2.mp4 "http://10.0.2.2:8000/none.html" 0; sleep 14
adb shell input keyevent KEYCODE_HOME; sleep 5; shot 97_pip
adb shell dumpsys activity activities > /tmp/act.txt
r=$(python3 -c "
import re
t=open('/tmp/act.txt').read(); i=t.find('pinned'); m=re.search(r'(?:mBounds=|bounds=|appBounds=)Rect\((-?\d+), (-?\d+) - (-?\d+), (-?\d+)\)',t[max(0,i-1500):i+1500]) if i>=0 else None
print('%.2f'%((int(m[3])-int(m[1]))/(int(m[4])-int(m[2]))) if m else 0)")
ok $(python3 -c "print(1 if abs($r-2.39)<0.06 else 0)") "маленькое окно по форме видео 2,40:1 ($r)"
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d -s KinoSound:V KinoChip:V > $OUT/sound_log.txt; adb logcat -d | grep -iE "KinoSound|VLC.*(sout|mux|transcode|error)" | tail -150 > $OUT/sound_vlc.txt; adb logcat -d -b crash > $OUT/sound_crash.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
