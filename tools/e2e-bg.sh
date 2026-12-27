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
echo "==== сайт встаёт выше"
adb shell am start -W -n $P/.ui.MultiSearchActivity --es q "Тест" >/dev/null
for i in $(seq 1 30); do adb logcat -d | grep -q "a.10.*быстро" && break; sleep 0.5; done; sleep 0.6; foc до; sleep 14; foc после; shot above; adb shell am force-stop $P
echo "==== обновление Лаунчера"
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 4; adb shell am force-stop $L
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"url\">http://10.0.2.2:8000/updates.json</string><boolean name=\"family_shown\" value=\"true\" /></map>" > /tmp/x.xml; put $L updater
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"lang\">ru</string></map>" > /tmp/x.xml; put $L lang_prefs
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 7
wait_done() { for i in $(seq 1 100); do adb shell dumpsys activity services $L/.UpdateHold | grep -q ServiceRecord || break; sleep 2; done; }
tap "Обновить"; sleep 2; adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 5; nt "идёт" $L; shot l_bg
adb shell am start -W -a android.settings.SETTINGS >/dev/null; wait_done; sleep 3; shot l_other; nt "готово" $L
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 5; shot l_ready; adb shell input keyevent KEYCODE_DPAD_CENTER; sleep 5; shot l_inst
adb shell am force-stop $L; adb shell pm clear com.google.android.packageinstaller >/dev/null
echo "==== автообновление"
echo "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"url\">http://10.0.2.2:8000/updates.json</string><boolean name=\"family_shown\" value=\"true\" /><boolean name=\"auto_silent\" value=\"true\" /></map>" > /tmp/x.xml; put $L updater
echo SRV-MARK >> /tmp/srv.log
adb shell am start -W -n $L/.MainActivity >/dev/null; sleep 5; nt "авто" $L; shot l_auto; wait_done; sleep 6; shot l_auto2
echo ====; grep -aE "apk|updates|MARK" /tmp/srv.log | cut -c1-120; adb logcat -b crash -d | head -40; adb logcat -d | grep -E "ANR in|FATAL"
