#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device; adb logcat -G 16M
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6; adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh tv"
adb shell wm size 1920x1080; adb shell wm density 320; sleep 2; adb logcat -c; n=10
shot() { sleep $2; n=$((n+1)); adb exec-out screencap -p > $OUT/$n-$1.png; echo "T $n $1 | $(adb shell dumpsys activity activities | grep -m1 -E 'mResumedActivity' | grep -o 'ui\.[A-Za-z]*')"; }
key() { for k in "$@"; do adb shell input keyevent $k; sleep 0.8; done; }
echo "T== YUPIX"
adb shell am start -W -n $PKG/.ui.WebPlayerActivity --es url https://yupikex.com/serial/ledi-bag-i-kot-nuar/7-sezon/5-seriya >/dev/null
sleep 20; key DPAD_CENTER; sleep 70
key DPAD_CENTER; shot menu 2
key DPAD_DOWN DPAD_RIGHT DPAD_RIGHT; shot seek 2
key DPAD_DOWN; shot chips 1; key DPAD_CENTER; shot quality 1; key BACK
key DPAD_RIGHT DPAD_CENTER; shot speed 1; key DPAD_DOWN DPAD_CENTER; shot speed2 1
key DPAD_UP DPAD_UP DPAD_CENTER; shot playing 2; shot hidden 9
key DPAD_UP; sleep 1; key DPAD_UP; shot top 1; key DPAD_DOWN DPAD_RIGHT DPAD_CENTER; shot next 60
key DPAD_CENTER; shot menu6 2; key BACK; shot back1 1; key BACK; shot back2 2
echo "T-- trail"; adb shell cat /data/data/$PKG/files/trail.log | cut -c15-200 | tail -25
adb logcat -d -b crash | tail -20
pip install -q pillow 2>&1 | tail -1; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    i=Image.open(f).convert('RGB'); i.thumbnail((960,960)); b=io.BytesIO(); i.save(b,'JPEG',quality=65)
    print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
P
