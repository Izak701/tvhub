P=com.kino.app; L=com.example.tvlauncher; mkdir -p e2e-out
(python3 tools/e2e-bg.py > /tmp/srv.log 2>&1 &); sleep 3; adb root; sleep 4
for d in kino launcher; do adb install -r -g $(ls $d/app/build/outputs/apk/debug/*.apk | head -1) || exit 1; done
for p in $P $L; do adb shell appops set $p REQUEST_INSTALL_PACKAGES allow; done
shot() { adb exec-out screencap -p > /tmp/$1.png; ffmpeg -loglevel error -y -i /tmp/$1.png -vf scale=640:-1 /tmp/$1.jpg; echo "IMG-BEGIN $1"; base64 -w0 /tmp/$1.jpg; echo; echo "IMG-END"; }
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; }
foc() { dump; python3 - "$1" <<'X'
import re,sys
t=open('/tmp/u.xml').read(); m=re.search(r'<node[^>]*focused="true"[^>]*>',t)
s=m[0] if m else ''; i=t.find(s)
print('FOC',sys.argv[1],'|',re.search(r'class="([^"]*)"',s)[1] if s else 'нет','|',re.search(r'bounds="([^"]*)"',s)[1] if s else '','|',re.findall(r'text="([^"]+)"',t[i:i+1500])[:1])
X
}
tap() { for k in 1 2 3 4 5 6; do dump; XY=$(python3 - "$1" <<'X'
import re,sys
for m in re.finditer(r'<node[^>]*>',open('/tmp/u.xml').read()):
    if re.search(r'text="'+sys.argv[1]+'"',m[0],re.I):
        b=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',m[0]).groups())); print((b[0]+b[2])//2,(b[1]+b[3])//2); break
X
); [ -n "$XY" ] && { adb shell input tap $XY; echo "TAP $1"; return 0; }; sleep 2; done; echo "TAP $1 — НЕТ"; return 1; }
nt() { echo "NOTIF $1: $(adb shell dumpsys notification --noredact | grep -A40 "pkg=$2" | grep -E 'android.(title|text)=' | head -4 | tr -s ' \n' ' ')"; }
adb shell wm size 1920x1080; adb shell wm density 320
adb shell am start -W -n $P/.ui.MainActivity >/dev/null; sleep 5; adb shell am force-stop $P
put() { adb push /tmp/x.xml /data/local/tmp/x.xml >/dev/null; adb shell "run-as $1 sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/x.xml shared_prefs/$2.xml'"; }
S1=a.10.0.2.2.nip.io; S2=b.10.0.2.2.nip.io
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"ui_mode\">tv</string><boolean name=\"upd_auto\" value=\"false\" /><string name=\"sites\">[{&quot;name&quot;:&quot;A&quot;,&quot;url&quot;:&quot;http://$S1:8000/&quot;,&quot;web&quot;:true,&quot;t&quot;:1},{&quot;name&quot;:&quot;B&quot;,&quot;url&quot;:&quot;http://$S2:8000/&quot;,&quot;web&quot;:true,&quot;t&quot;:1}]</string></map>" > /tmp/x.xml; put $P settings
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"last\">$S2</string><string name=\"t:$S1\">http://$S1:8000/s?q={q}</string><string name=\"t:$S2\">http://$S2:8000/s?q={q}</string></map>" > /tmp/x.xml; put $P site_search
for v in old new; do echo "==== поиск $v"
[ $v = old ] && adb shell "run-as $P sh -c 'mkdir -p files; touch files/old'" || adb shell "run-as $P rm -f files/old"
adb logcat -c; adb shell am start -W -n $P/.ui.MultiSearchActivity --es q "Тест" >/dev/null
for i in $(seq 1 30); do adb logcat -d | grep -q "a.10.*быстро" && break; sleep 0.5; done; sleep 0.7
foc $v-первый; shot search_${v}_1; sleep 12; foc $v-все; shot search_${v}_2
adb logcat -d | grep KinoSearch | cut -c1-160
adb shell am force-stop $P
echo "-- сразу нажать ОК"; adb logcat -c; adb shell am start -W -n $P/.ui.MultiSearchActivity --es q "Тест" >/dev/null
for i in $(seq 1 30); do adb logcat -d | grep -q "a.10.*быстро" && break; sleep 0.5; done; sleep 0.5
[ $v = old ] && { adb shell input keyevent KEYCODE_DPAD_DOWN; sleep 0.3; }
adb shell input keyevent KEYCODE_DPAD_RIGHT; adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 4
echo "ОТКРЫТО: $(adb shell dumpsys activity activities | grep -m1 mResumedActivity | cut -c1-120) · $(grep -a film- /tmp/srv.log | tail -1)"
adb shell am force-stop $P; done
echo "==== обновление Kino"
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"ui_mode\">phone</string><string name=\"upd_url\">http://10.0.2.2:8000/updates.json</string></map>" > /tmp/x.xml; put $P settings
adb logcat -c; adb shell am start -W -n $P/.ui.MainActivity >/dev/null; sleep 6
tap "Обновить"; sleep 2; shot kino_dl; tap "В фоне"; sleep 2; adb shell input keyevent KEYCODE_HOME; sleep 5; nt "идёт" $P
for i in $(seq 1 60); do adb shell dumpsys notification --noredact | grep -q "Обновление Kino скачано" && break; sleep 2; done; nt "готово" $P
adb shell am start -W -n $P/.ui.MainActivity >/dev/null; sleep 5; shot kino_ready; tap "Установить"; sleep 4; echo "УСТАНОВЩИК: $(adb shell dumpsys activity activities | grep -m1 mResumedActivity | cut -c1-140)"; adb shell input keyevent KEYCODE_BACK
adb shell am force-stop $P
echo "==== обновление Лаунчера"
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 4; adb shell am force-stop $L
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"url\">http://10.0.2.2:8000/updates.json</string><boolean name=\"family_shown\" value=\"true\" /></map>" > /tmp/x.xml; put $L updater
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"lang\">ru</string></map>" > /tmp/x.xml; put $L lang_prefs
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 7
tap "Обновить"; sleep 2; shot l_dl; tap "В фоне"; sleep 6; nt "идёт" $L; shot l_bg
for i in $(seq 1 90); do dump; grep -q "Обновления скачаны" /tmp/u.xml && break; sleep 2; done; shot l_ready; tap "Установить"; sleep 6; shot l_inst; echo "УСТАНОВЩИК: $(adb shell dumpsys activity activities | grep -m1 mResumedActivity | cut -c1-140)"
echo ==== ; grep -aE "apk|updates" /tmp/srv.log | cut -c1-120 | head -40; adb logcat -b crash -d | head -40
