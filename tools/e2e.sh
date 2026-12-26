#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT; D=/data/data/$PKG/files
adb root; sleep 4; adb wait-for-device; adb logcat -G 16M
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6; adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"
adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
python3 - <<'P'
import json,time
t=int(time.time()*1000)-3600000; r=[]; p={}
b='https://yupikex.com/serial/ledi-bag-i-kot-nuar'
for i,e in enumerate([5,4,3,2,1]):
    u='https://cdn.example/s6e%d.m3u8?t=%d'%(e,i); n='Леди Баг и Кот Нуар - 6 сезон, %d серия смотреть онлайн'%e
    r.append(dict(u=u,n=n,t=t-i*60000,p=b+'/6-sezon/%d-seriya'%e,e='',v='')); p[u]=dict(p=300000+e*1000,d=1300000,t=t-i*60000,w=False)
r.append(dict(u='https://cdn.example/other.m3u8',n='Другой сериал - 1 сезон, 2 серия',t=t-900000,p='https://yupikex.com/serial/drugoj/1-sezon/2-seriya',e='',v=''))
r.append(dict(u='https://cdn.example/film.mp4',n='Фильм',t=t-950000,p='https://yupikex.com/film/kakoj-to',e='',v=''))
r.append(dict(u='/sdcard/Movies/a.mp4',n='a.mp4',t=t-990000,p='',e='',v=''))
json.dump(r,open('/tmp/recent.json','w'),ensure_ascii=False)
P
adb push /tmp/recent.json /data/local/tmp/recent.json >/dev/null; adb shell "run-as $PKG cp /data/local/tmp/recent.json files/recent.json"
n=10; shot() { sleep $2; n=$((n+1)); adb exec-out screencap -p > $OUT/$n-$1.png; echo "T $n $1 | $(adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity' | grep -o 'ui\.[A-Za-z]*')"; }
hist() { adb shell cat $D/recent.json | python3 -c "import json,sys; [print('T   ',x['n'][:60],'|',x['p'][-45:]) for x in json.load(sys.stdin)]"; }
echo "T== YUPIX"
echo "T-- до:"; hist
adb shell am start -W -n $PKG/.ui.MainActivity --es tab recent >/dev/null; shot hist_old 10
for e in 4 5; do
 adb shell am start -W -n $PKG/.ui.WebPlayerActivity --es url https://yupikex.com/serial/ledi-bag-i-kot-nuar/7-sezon/$e-seriya >/dev/null
 sleep 25; adb shell input tap 540 900; sleep 20; shot page$e 1; adb shell input tap 540 700; shot play$e 40; echo "T-- после $e:"; hist; adb shell input keyevent BACK; sleep 2
done
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.ui.MainActivity --es tab recent >/dev/null; shot hist_new 10
adb shell input tap 270 700; shot card 3
echo "T-- позиции:"; adb shell cat $D/progress.json | python3 -c "import json,sys; [print('T   ',k[-110:],v) for k,v in json.load(sys.stdin).items() if 'yupik' in k]"
adb logcat -d -b crash | tail -20
pip install -q pillow 2>&1 | tail -1; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    i=Image.open(f).convert('RGB'); i.thumbnail((960,960)); b=io.BytesIO(); i.save(b,'JPEG',quality=65)
    print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
P
