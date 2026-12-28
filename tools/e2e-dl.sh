#!/bin/bash
# Загрузки (проценты, время, скорость, обрыв, закрытие Kino посередине, очередь, HLS, нажатие в шторке),
# внешний накопитель (виртуальная флешка) и пауза → сон → «играть». Сайт-заглушка уже запущен (tools/e2e.sh).
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT; LOG=$OUT/dl.txt; : > $LOG
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $LOG; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ui() { adb shell rm -f /sdcard/ui.xml; for k in 1 2 3; do adb shell uiautomator dump /sdcard/ui.xml 2>/dev/null | grep -q dumped && break; done; adb shell cat /sdcard/ui.xml 2>/dev/null; }
tapt() { b=$(ui | python3 -c "
import sys,re
for m in re.finditer(r'<node [^>]*>',sys.stdin.read()):
    n=m.group(0); t=re.search(r' text=\"([^\"]*)\"',n); d=re.search(r' content-desc=\"([^\"]*)\"',n)
    if re.search(sys.argv[1],t.group(1) if t else '') or (d and re.fullmatch(sys.argv[1],d.group(1))):
        q=list(map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',n).groups())); print((q[0]+q[2])//2,(q[1]+q[3])//2); break" "$1"); [ -n "$b" ] && adb shell input tap $b; echo "tap '$1' -> $b"; }
js() { adb shell run-as $PKG cat files/downloads.json | python3 -c "import sys,json; d={i['id']:i for i in json.load(sys.stdin)}; print(eval(sys.argv[1]))" "$1" 2>&1; }
pos() { adb shell dumpsys media_session | grep -A12 "package=$PKG" | grep -m1 -oE "state=PlaybackState \{state=[0-9]+, position=[0-9]+" | grep -oE "[0-9]+" | tr '\n' ' '; }

head -c 24000000 /dev/urandom > /tmp/mockv/big1.mp4; head -c 3000000 /dev/urandom > /tmp/mockv/big2.mp4
ffmpeg -loglevel error -y -f lavfi -i testsrc=s=640x360:r=25:d=4 -f lavfi -i sine=d=4 -c:v libx264 -pix_fmt yuv420p -c:a aac -f mpegts /tmp/mockv/seg.ts
mkdir -p /tmp/mockv/hlsc; ffmpeg -loglevel error -y -f lavfi -i testsrc=s=640x360:r=25:d=40 -f lavfi -i sine=d=40 -c:v libx264 -g 50 -pix_fmt yuv420p -c:a aac -f hls -hls_time 4 -hls_list_size 0 /tmp/mockv/hlsc/list.m3u8
ffmpeg -loglevel error -y -f lavfi -i testsrc=s=640x360:r=25:d=300 -f lavfi -i sine=d=300 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart /tmp/usb.mp4
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
cat > /tmp/downloads.json <<'J'
[{"id":"t1","url":"http://10.0.2.2:8001/slow/big1.mp4","name":"Большой первый","ref":"http://10.0.2.2:8000/series.html","ua":"t","yt":0,"st":"QUEUED","got":0,"total":-1,"t":1},
 {"id":"t2","url":"http://10.0.2.2:8001/slow/big2.mp4","name":"Большой второй","ref":"","ua":"t","yt":0,"st":"QUEUED","got":0,"total":-1,"t":2},
 {"id":"t3","url":"http://10.0.2.2:8001/hls/list.m3u8","name":"Поток HLS","ref":"","ua":"t","yt":0,"st":"QUEUED","got":0,"total":-1,"t":3},
 {"id":"t4","url":"http://10.0.2.2:8001/hlsc/list.m3u8","name":"Поток в MP4","ref":"","ua":"t","yt":0,"st":"QUEUED","got":0,"total":-1,"t":4}]
J
adb push /tmp/downloads.json /data/local/tmp/downloads.json >/dev/null; adb shell chmod 644 /data/local/tmp/downloads.json
adb shell "run-as $PKG sh -c 'cp /data/local/tmp/downloads.json files/downloads.json'"
adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null; sleep 5
adb shell dumpsys notification --noredact > $OUT/dl_notif.txt
ok $(grep -qE 'android.title=.*[0-9]+ % · ещё [0-9:]+ · Большой первый' $OUT/dl_notif.txt && echo 1 || echo 0) "шторка: проценты и время в заголовке"
shot 60_dl_run; ui > $OUT/dl_ui.xml
ok $(grep -qE '[0-9]+ % · (ещё [0-9:]+ · [0-9.,]+ МБ/с|связь прервалась).* МБ из' $OUT/dl_ui.xml && echo 1 || echo 0) "вкладка: проценты, время, скорость"
ok $([ "$(js "d['t2']['st']")" = QUEUED ] && echo 1 || echo 0) "очередь: второе ждёт первое ($(js "d['t2']['st']"))"
adb shell input keyevent KEYCODE_HOME; sleep 1; adb shell cmd statusbar expand-notifications; sleep 2; shot 61_dl_shade; tapt "Большой первый"; sleep 3
shot 62_dl_from_shade; ok $(ui | grep -q 'text="Пауза всем"' && echo 1 || echo 0) "нажатие в шторке открыло «Загрузки»"
adb shell am force-stop $PKG; G=$(js "d['t1']['got']"); ok $([ "${G:-0}" -gt 200000 ] && echo 1 || echo 0) "закрыли посередине, место сохранено ($G)"
adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null; sleep 6; tapt "Пауза всем"; sleep 3
P=$(js "[i['st'] for i in d.values()]"); shot 63_dl_paused; A=$(js "d['t1']['got']"); sleep 3; B=$(js "d['t1']['got']")
ok $([ "$A" = "$B" ] && ! echo "$P" | grep -q RUNNING && echo 1 || echo 0) "пауза ($P, $A → $B)"
tapt "Продолжить все"
for i in $(seq 1 60); do sleep 3; [ "$(js "all(i['st']=='DONE' for i in d.values())")" = True ] && break; done
shot 64_dl_done; ok $([ "$(js "all(i['st']=='DONE' for i in d.values())")" = True ] && echo 1 || echo 0) "все четыре скачаны ($(js "[(i['st'],i['err']) for i in d.values()]"))"
adb pull /sdcard/Download/Kino /tmp/kinodl >/dev/null 2>&1; ls -la /tmp/kinodl; adb shell ls -la /sdcard/Download/Kino /data/media/0/Download/Kino
ok $([ $(ls /tmp/kinodl | grep -vc json.gz) = 4 ] && echo 1 || echo 0) "в папке ровно четыре видео"
for p in "Большой первый:big1" "Большой второй:big2"; do cmp "/tmp/kinodl/${p%%:*}.mp4" /tmp/mockv/${p##*:}.mp4 && r=1 || r=0; ok $r "файл «${p%%:*}» целый"; done
for i in $(seq 20); do cat /tmp/mockv/seg.ts; done > /tmp/hls.ts; cmp "/tmp/kinodl/Поток HLS.ts" /tmp/hls.ts && r=1 || r=0; ok $r "поток HLS со сбросом времени остался целым .ts"
M="/tmp/kinodl/Поток в MP4.mp4"; cat $(ls -v /tmp/mockv/hlsc/*.ts) > /tmp/hlsc.ts
# каждый кадр: картинка (md5) и время от начала; Android не отдаёт самый последний кадр .ts — допускаем пропажу одного
vf() { paste -d' ' <(ffmpeg -v error -i "$1" -map 0:v -fps_mode passthrough -f framemd5 - | grep -v '^#' | awk '{print $NF}') <(ffprobe -v error -select_streams v -show_entries frame=pts_time -of csv=p=0 "$1" | tr -d ',' | awk 'NF{if(!n++)s=$1; printf "%.2f\n",$1-s}'); }
vf "$M" > /tmp/vm.txt; vf /tmp/hlsc.ts > /tmp/vt.txt; VD=$(diff /tmp/vt.txt /tmp/vm.txt | grep -c '^<'); VA=$(diff /tmp/vt.txt /tmp/vm.txt | grep -c '^>')
ffprobe -v error -show_entries format=format_name,duration:stream=codec_name,nb_frames,start_time "$M"
ok $(ffprobe -v error -show_entries format=format_name -of csv=p=0 "$M" | grep -q mp4 && echo 1 || echo 0) "поток HLS стал настоящим MP4"
ok $([ "$(wc -l < /tmp/vm.txt)" -gt 900 ] && [ "$VD" -le 1 ] && [ "$VA" = 0 ] && echo 1 || echo 0) "MP4: кадры и их время те же ($(wc -l < /tmp/vm.txt) из $(wc -l < /tmp/vt.txt), нет $VD, чужих $VA)"
E1=$(ffmpeg -v error -i "$M" -f null - 2>&1 | head -5); ok $([ -s "$M" ] && [ -z "$E1" ] && echo 1 || echo 0) "MP4: читается без ошибок ($E1)"
AD=$(ffprobe -v error -select_streams a -show_entries stream=duration,start_time -of csv=p=0 "$M"); ok $(echo "$AD" | awk -F, '{print ($2>39 && $2<41 && $1<0.2)?1:0}') "MP4: звук целиком и вовремя ($AD)"
ok $(grep -q "CUT /slow/big1" $OUT/mock.log && grep -qE "SLOW /slow/big1.mp4 from=[1-9]" $OUT/mock.log && echo 1 || echo 0) "после обрыва продолжено с места"

# --- три сразу
adb shell am force-stop $PKG; adb shell "run-as $PKG sed -i 's#</map>#<int name=\"dl_parallel\" value=\"3\" /></map>#' shared_prefs/settings.xml"
sed 's/"id":"t/"id":"p/g; s/"name":"/"name":"Вместе /g' /tmp/downloads.json > /tmp/downloads3.json
adb push /tmp/downloads3.json /data/local/tmp/downloads.json >/dev/null; adb shell chmod 644 /data/local/tmp/downloads.json; adb shell "run-as $PKG sh -c 'cp /data/local/tmp/downloads.json files/downloads.json'"
adb shell am start -W -n $PKG/.ui.MainActivity --es tab downloads >/dev/null; sleep 6; shot 64b_dl_three
ok $([ "$(js "sum(i['st']=='RUNNING' for i in d.values())")" = 3 ] && echo 1 || echo 0) "три сразу ($(js "[i['st'] for i in d.values()]"))"
for i in $(seq 1 50); do sleep 3; [ "$(js "all(i['st']=='DONE' for i in d.values())")" = True ] && break; done
rm -rf /tmp/kinodl; adb pull /sdcard/Download/Kino /tmp/kinodl >/dev/null 2>&1
cmp "/tmp/kinodl/Вместе Большой первый.mp4" /tmp/mockv/big1.mp4 && cmp "/tmp/kinodl/Вместе Большой второй.mp4" /tmp/mockv/big2.mp4 && cmp "/tmp/kinodl/Вместе Поток HLS.ts" /tmp/hls.ts && r=1 || r=0; ok $r "три сразу: файлы целые"

# --- флешка
U=$(adb shell sm list-volumes public | tr -d '\r' | awk '/mounted/{print $3; exit}'); echo "том $U"
if [ -n "$U" ] && [ "$U" != null ]; then
  adb shell mkdir -p /storage/$U/Movies; adb push /tmp/usb.mp4 "/storage/$U/Movies/usbfilm.mp4" >/dev/null
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.MainActivity --es tab files >/dev/null; sleep 5; shot 65_files; ui > $OUT/files_ui.xml
  ok $(grep -q "Флешка, USB-диск" $OUT/files_ui.xml && echo 1 || echo 0) "флешка видна в «Файлах»"
  tapt "Флешка, USB-диск"; sleep 2; tapt "^Movies$"; sleep 2; shot 66_usb; tapt "usbfilm"; sleep 14
else ok 0 "нет SD-карты в эмуляторе"; adb push /tmp/usb.mp4 /sdcard/Movies/usbfilm.mp4; adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris /sdcard/Movies/usbfilm.mp4 --esal names usbfilm --ei index 0"; sleep 14; fi
# --- пауза → сон (как заставка) → «играть»
read s0 p0 <<< "$(pos)"; ok $([ "$s0" = 3 ] && echo 1 || echo 0) "видео играет ($s0 $p0)"
adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 3; adb shell input keyevent KEYCODE_SLEEP; sleep 12
adb shell input keyevent KEYCODE_WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4; shot 67_after_sleep
adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 9; read s1 p1 <<< "$(pos)"; shot 68_play1; sleep 5; read s2 p2 <<< "$(pos)"; shot 69_play2
cmp -s $OUT/68_play1.png $OUT/69_play2.png && same=1 || same=0
ok $([ "$s2" = 3 ] && [ "${p1:-0}" -ge "$((${p0:-0}-7000))" ] && [ $same = 0 ] && echo 1 || echo 0) "после сна играет дальше ($s0 $p0 → $s1 $p1 → $s2 $p2, картинка стоит: $same)"
# --- пауза → другой экран поверх (заставка лаунчера) → «играть»
read s0 p0 <<< "$(pos)"; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 3
adb shell am start -W -a android.settings.SETTINGS >/dev/null; sleep 12; adb shell input keyevent KEYCODE_BACK; sleep 1
adb shell am start -W -n $PKG/.ui.PlayerActivity --ez fromService true >/dev/null; sleep 4; shot 67b_after_saver
adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 9; read s1 p1 <<< "$(pos)"; shot 68b_play1; sleep 5; read s2 p2 <<< "$(pos)"; shot 69b_play2
cmp -s $OUT/68b_play1.png $OUT/69b_play2.png && same=1 || same=0
ok $([ "$s2" = 3 ] && [ "${p1:-0}" -ge "$((${p0:-0}-7000))" ] && [ $same = 0 ] && echo 1 || echo 0) "после заставки играет дальше ($s0 $p0 → $s1 $p1 → $s2 $p2, картинка стоит: $same)"
ok $(adb logcat -d | grep -q "frozen picture" && echo 0 || echo 1) "сторож застывшей картинки зря не срабатывал"
adb logcat -d | grep -E "KinoDL|экран ушёл|AndroidRuntime" | tail -60 > $OUT/dl_log.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh -c 'rm -f files/downloads.json'"; adb shell rm -rf /sdcard/Download/Kino
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $LOG
