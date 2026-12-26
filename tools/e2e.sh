#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb install -r -g "$(ls pult/app/build/outputs/apk/debug/*.apk | head -1)"
adb shell pm disable-user --user 0 com.android.chrome >/dev/null
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
top() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|topResumedActivity" | grep -o "ui\.[A-Za-z.]*"; }
N=10; shot() { sleep "${2:-0}"; N=$((N+1)); adb exec-out screencap -p > "$OUT/$N-$1.png"; echo "T shot $N-$1 $(top)"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.8; done; }
trail() { echo "T-- trail $1"; adb shell cat /data/data/$PKG/files/trail.log | cut -c15-260 | tail -${2:-40}; }
mode() { adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh $1"; }
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8
kid() { adb shell "am start -W -n $PKG/.ui.$1 --esal uris 'https://www.youtube.com/watch?v=$2' --esal names 'KIDS' --ei index 0" >/dev/null; }
echo "T== YUPIX"
mode tv; adb shell wm size 1920x1080; adb shell wm density 320; sleep 2
adb logcat -c
adb shell am start -W -n $PKG/.ui.WebPlayerActivity --es url https://yupikex.com/serial/ledi-bag-i-kot-nuar/7-sezon/5-seriya >/dev/null
shot yu-page 20; key DPAD_CENTER; shot yu-start 35
key DPAD_UP; shot yu-up 2; sleep 8; shot yu-autohide 0
key DPAD_CENTER; shot yu-ok-pause 2; sleep 7; shot yu-still-paused 0
key DPAD_CENTER; shot yu-resume 2
key BACK; key DPAD_CENTER; sleep 1; key DPAD_RIGHT DPAD_RIGHT; shot yu-focus-next 1; key DPAD_CENTER; shot yu-opening 2; shot yu-ep6 45
echo "T== KIDS без входа"
for t in tv phone; do mode $t; [ $t = phone ] && { adb shell wm size 1080x2400; adb shell wm density 420; sleep 2; }
 adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6
 kid $([ $t = phone ] && echo YtWatchActivity || echo PlayerActivity) aqz-KE-bpKQ; shot kid-$t 25; done
trail embed 40
adb logcat -d -b crash | tail -30; adb logcat -d > $OUT/logcat_full.txt
pip install -q pillow; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    try:
        i=Image.open(f).convert('RGB'); i.thumbnail((640,640)); b=io.BytesIO(); i.save(b,'JPEG',quality=55)
        print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
    except Exception as e: print(f,e)
P
