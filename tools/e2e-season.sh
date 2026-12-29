#!/bin/bash
# Серии с сайта: выбор галочками → сразу видны в «Загрузках» и качаются после выхода из плеера; плашка «Следующая серия»,
# отметка «просмотрена», кнопки «Папка» и «Открыть страницу на сайте». Сайт-заглушка уже запущен (tools/e2e.sh).
PKG=com.kino.app; OUT=e2e-out; R=$OUT/season.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ui() { adb shell rm -f /sdcard/ui.xml; for k in 1 2 3; do adb shell uiautomator dump /sdcard/ui.xml 2>/dev/null | grep -q dumped && break; done; adb shell cat /sdcard/ui.xml 2>/dev/null; }
has() { ui > /tmp/ui.xml; grep -qE "$1" /tmp/ui.xml && echo 1 || echo 0; }
# нажать на элемент по тексту или описанию (регулярное выражение)
tapt() { b=$(ui | python3 -c "
import sys,re
for m in re.finditer(r'<node [^>]*>',sys.stdin.read()):
    n=m.group(0); t=re.search(r' text=\"([^\"]*)\"',n); d=re.search(r' content-desc=\"([^\"]*)\"',n)
    if (t and re.search(sys.argv[1],t.group(1))) or (d and re.fullmatch(sys.argv[1],d.group(1))):
        q=list(map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',n).groups())); print((q[0]+q[2])//2,(q[1]+q[3])//2); break" "$1"); echo "tap '$1' -> $b"; [ -n "$b" ] && adb shell input tap $b; }
# кнопка панели плеера (плеер лежит на боку, 2400×1080): панель сама прячется быстрее, чем её читает uiautomator, — нажимаем по месту
ctl() { adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 6; adb shell input tap 400 540; sleep 0.8
  if [ "$1" = list ]; then adb shell input tap 2186 85; else adb shell input tap 2310 85; fi; }
js() { adb shell run-as $PKG cat files/downloads.json | python3 -c "import sys,json; d=[i for i in json.load(sys.stdin) if 'Второй сериал' in i['name']]; d.sort(key=lambda i:i['name']); print(eval(sys.argv[1]))" "$1" 2>&1; }
play() { adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep$1.mp4?tok=s$RANDOM' --esal names 'Второй сериал · 1 сезон Серия $1' --ei index 0 --es referer 'http://10.0.2.2:8000/range.html' --el startAt ${2:-0}" >/dev/null; }
last() { grep -o "/v/ep[0-9]*.mp4?tok=[^ ]* VLC" $OUT/mock.log | tail -1 | grep -oE "ep[0-9]+" | head -1; }

adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow; adb logcat -b crash -c; adb logcat -c
adb shell settings put system accelerometer_rotation 0
adb shell "rm -rf /sdcard/Download/Kino/Второй*"
play 1; sleep 22
ctl list; sleep 5; shot 80_season_list; tapt "Скачать серии"; sleep 3; shot 81_season_pick
ok $(has 'Скачать \(6\)') "выбор серий: отмечены все шесть"
tapt "^Снять все$"; sleep 1; tapt "^Серия 2"; tapt "^Серия 4"; sleep 1; shot 82_season_two
ok $(has 'Скачать \(2\)') "выбраны две"
tapt "^Скачать \(2\)"; sleep 1
# сразу уходим из плеера в «Загрузки»: раньше здесь всё молча обрывалось
adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null; sleep 2; shot 83_season_dl
ui > /tmp/ui.xml; ok $(grep -q "Серия 2" /tmp/ui.xml && grep -q "Серия 4" /tmp/ui.xml && echo 1 || echo 0) "обе серии сразу видны в «Загрузках»"
for i in $(seq 1 50); do sleep 3; [ "$(js "len(d)==2 and all(i['st']=='DONE' for i in d)")" = True ] && break; done; shot 84_season_done
ok $([ "$(js "len(d)==2 and all(i['st']=='DONE' for i in d)")" = True ] && echo 1 || echo 0) "скачаны после выхода из плеера ($(js "[(i['name'],i['st'],i['err']) for i in d]"))"
rm -rf /tmp/kds; adb pull /sdcard/Download/Kino /tmp/kds >/dev/null 2>&1
for n in 2 4; do f=$(ls /tmp/kds/*"Серия $n"* 2>/dev/null | head -1); cmp -s "$f" /tmp/mockv/ep$n.mp4 && r=1 || r=0; ok $r "файл — именно серия $n"; done
tapt "Папка"; sleep 3; shot 85_folder; ok $(has 'Download/Kino') "«Папка» открыла Download/Kino"

play 1 92000; sleep 17; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 1; shot 86_next_card; ui > /tmp/ui.xml
ok $(grep -q 'Следующая серия через' /tmp/ui.xml && echo 1 || echo 0) "под конец появилась плашка"
tapt "Смотреть"; sleep 12; ok $([ "$(last)" = ep2 ] && echo 1 || echo 0) "«Смотреть» включило вторую ($(last))"
ctl list; sleep 5; shot 87_seen; ok $(has '✓  Серия 1') "первая отмечена просмотренной"
ok $(grep -q 'Серия 4[^"]*скачана' /tmp/ui.xml && echo 1 || echo 0) "у скачанной серии есть отметка"
adb shell input keyevent KEYCODE_BACK; sleep 1
play 1; sleep 14; for i in 1 2 3; do [ "$(has 'уже посмотрели')" = 1 ] && break; done; shot 88_seen_offer
ok $(grep -q 'уже посмотрели' /tmp/ui.xml && echo 1 || echo 0) "просмотренная серия: предложена следующая"
sleep 12; ctl more; sleep 2; shot 89_menu
for k in 1 2 3 4; do [ "$(has 'Открыть страницу на сайте')" = 1 ] && break; adb shell input swipe 2200 900 2200 400 300; sleep 1; done
tapt "Открыть страницу на сайте"; sleep 6; shot 89_site
ok $(adb shell dumpsys activity activities | grep -m1 -i "ResumedActivity" | grep -q WebPlayerActivity && echo 1 || echo 0) "открылась страница на сайте"

# Kino свёрнут посреди подготовки: серии не теряются, после возврата докачиваются
adb shell am force-stop $PKG; play 1; sleep 20; ctl list; sleep 4; tapt "Скачать серии"; sleep 3; tapt "^Снять все$"; tapt "^Все$"; sleep 1
if [ "$(has 'Скачать \([1-9]')" = 1 ]; then tapt "^Скачать \([1-9]"; fi; sleep 2; adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null; sleep 1; adb shell input keyevent KEYCODE_HOME; sleep 45
echo "в фоне: $(js "[(i['name'][-8:],i['st']) for i in d]")" | tee -a $R
adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null
for i in $(seq 1 60); do sleep 3; [ "$(js "len(d)>=6 and all(i['st']=='DONE' for i in d)")" = True ] && break; done; shot 90_season_back
ok $([ "$(js "len(d)>=6 and all(i['st']=='DONE' for i in d)")" = True ] && echo 1 || echo 0) "свернули и вернулись: весь сезон скачан ($(js "[(i['name'][-8:],i['st'],i['err']) for i in d]"))"
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d | grep -E "KinoSeason|KinoEp|KinoDL" | tail -150 > $OUT/season_log.txt; adb logcat -d -b crash > $OUT/season_crash.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
