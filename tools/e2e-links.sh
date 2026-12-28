#!/bin/bash
# Связи и новое: телепрограмма IPTV (своя, из файла-заглушки), поиск субтитров в интернете, «Найти телефон», сценарий «Кино».
OUT=e2e-out; R=$OUT/links.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ui() { adb shell rm -f /sdcard/ui.xml; for k in 1 2 3 4; do adb shell uiautomator dump /sdcard/ui.xml 2>/dev/null | grep -q dumped && break; done; adb shell cat /sdcard/ui.xml 2>/dev/null; }
tapt() { b=$(ui | python3 -c "
import sys,re
for m in re.finditer(r'<node [^>]*>',sys.stdin.read()):
    n=m.group(0); t=re.search(r' text=\"([^\"]*)\"',n); d=re.search(r' content-desc=\"([^\"]*)\"',n)
    if (t and re.search(sys.argv[1],t.group(1))) or (d and re.fullmatch(sys.argv[1],d.group(1))):
        q=list(map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',n).groups())); print((q[0]+q[2])//2,(q[1]+q[3])//2); break" "$1"); [ -n "$b" ] && adb shell input tap $b; echo "tap '$1' -> $b"; }
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; adb shell settings put system accelerometer_rotation 0
adb logcat -b crash -c

echo "== телепрограмма"
mkdir -p /tmp/iptv; python3 - <<'P'
import gzip,time
f=lambda t: time.strftime("%Y%m%d%H%M%S +0000",time.gmtime(t)); now=time.time(); x=['<?xml version="1.0" encoding="UTF-8"?>\n<!DOCTYPE tv SYSTEM "xmltv.dtd">\n<tv>']
for i in range(3000): x.append(f'<channel id="z{i}"><display-name>Чужой {i}</display-name></channel>')
x.append('<channel id="one"><display-name lang="ru">Первый канал</display-name><display-name>Первый канал HD</display-name></channel>')
for i in range(60000): x.append(f'<programme start="{f(now-600)}" stop="{f(now+600)}" channel="z{i%3000}"><title>Мимо {i}</title><desc>текст</desc></programme>')
for k,t in enumerate(["Проверочные новости","Следующая передача","Вечернее кино"]): x.append(f'<programme start="{f(now-1200+k*3600)}" stop="{f(now+2400+k*3600)}" channel="one"><title lang="ru">{t}</title></programme>')
x.append('</tv>'); gzip.open('/tmp/iptv/epg.xml.gz','wb').write("\n".join(x).encode())
open('/tmp/iptv/list.m3u','w').write('#EXTM3U x-tvg-url="http://10.0.2.2:8124/epg.xml.gz"\n#EXTINF:-1 group-title="Тест",ПЕРВЫЙ КАНАЛ (1080p)\nhttp://10.0.2.2:8001/v/ep1.mp4\n#EXTINF:-1 group-title="Тест",Без программы\nhttp://10.0.2.2:8001/v/ep2.mp4\n')
P
nohup python3 -m http.server 8124 -d /tmp/iptv >/dev/null 2>&1 & sleep 1
L=com.example.tvlauncher; adb shell am force-stop $L
cat > /tmp/launcher.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="iptv_lists">[{&quot;name&quot;:&quot;Тест&quot;,&quot;url&quot;:&quot;http://10.0.2.2:8124/list.m3u&quot;}]</string>
    <int name="iptv_active" value="0" />
    <boolean name="iptv_autostart" value="true" />
    <boolean name="iptv_resume" value="false" />
</map>
X
adb push /tmp/launcher.xml /data/local/tmp/launcher.xml >/dev/null; adb shell chmod 644 /data/local/tmp/launcher.xml
adb shell "run-as $L sh -c 'mkdir -p shared_prefs; cp /data/local/tmp/launcher.xml shared_prefs/launcher.xml; echo \"<map><boolean name='family_shown' value='true' /></map>\" > shared_prefs/updater.xml'"
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 25; shot 55_epg; ui > $OUT/epg_ui.xml
ok $(grep -q "Проверочные новости" $OUT/epg_ui.xml && echo 1 || echo 0) "в списке каналов видно, что идёт"
adb shell run-as $L cat files/epg.tsv > $OUT/epg.tsv; ok $([ "$(wc -l < $OUT/epg.tsv)" = 4 ] && echo 1 || echo 0) "сохранены только каналы плейлиста ($(wc -l < $OUT/epg.tsv) строк)"
adb shell am force-stop $L; adb shell "run-as $L rm -f shared_prefs/launcher.xml"

echo "== субтитры из интернета"
K=com.kino.app; adb shell am force-stop $K; adb shell "run-as $K sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb shell "run-as $K rm -rf cache/subs"
adb shell "am start -n $K/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep1.mp4?tok=subs' --esal names 'Матрица.1999.BDRip.mp4' --ei index 0" >/dev/null; sleep 14
adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 1; adb shell input keyevent KEYCODE_MENU; sleep 1; tapt "Ещё"; sleep 2; shot 56_more; tapt "Найти в интернете"; sleep 8; shot 57_films
F=$(ui | grep -c "The Matrix (1999)"); ok $([ "$F" -ge 1 ] && echo 1 || echo 0) "«Матрица» нашлась"
tapt "The Matrix .1999."; sleep 8; shot 58_subs; ok $(ui | grep -q 'text="Русские · ' && echo 1 || echo 0) "русские субтитры есть"
tapt "^Русские · "; sleep 8; shot 59_subs_on; N=$(adb shell "run-as $K ls cache/subs 2>/dev/null" | grep -c srt); ok $([ "$N" -ge 1 ] && echo 1 || echo 0) "субтитры скачаны и подключены"
adb shell am force-stop $K; adb shell "run-as $K sh /data/local/tmp/uimode.sh restore"

echo "== сценарий «Кино» и поиск телефона"
adb shell wm size reset; adb shell wm density reset
adb shell am start -W -a android.intent.action.MAIN -n $K/.ui.tv.TvMainActivity --ez ambi true >/dev/null; sleep 6
ok $(adb shell run-as $K cat shared_prefs/settings.xml | grep -q 'name="ambi_on" value="true"' && echo 1 || echo 0) "сценарий включил подсветку"
adb shell am start -W -a android.intent.action.MAIN -f 0x24000000 -n $K/.ui.tv.TvMainActivity --ez ambi false >/dev/null; sleep 4
ok $(adb shell run-as $K cat shared_prefs/settings.xml | grep -q 'name="ambi_on" value="false"' && echo 1 || echo 0) "и выключил"
adb shell am broadcast -a com.example.pult.FIND_PHONE -n 'com.example.pult/.FindPhone\$FindReceiver' >/dev/null; sleep 6
adb logcat -d -b crash > $OUT/links_crash.txt; ok $(grep -qE "Process: com\.(kino|example)" $OUT/links_crash.txt && echo 0 || echo 1) "без вылетов"
grep -E -A20 "Process: com\.(kino|example)" $OUT/links_crash.txt | head -60
cat $R
