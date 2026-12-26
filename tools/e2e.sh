#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
top() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|topResumedActivity"; }
for t in phone tv; do
 adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8
 adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh $t"
 adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8
 cls=$([ $t = phone ] && echo YtWatchActivity || echo PlayerActivity)
 for v in XqZsoesa55w _WVvPDwCT9g; do
  adb logcat -c; echo "T== $t $v pid $(adb shell pidof $PKG)"
  adb shell "am start -W -n $PKG/.ui.$cls --esal uris 'https://www.youtube.com/watch?v=$v' --esal names 'KIDS' --ei index 0" >/dev/null
  for s in 1 2 3 4; do sleep 12; echo "T $s pid $(adb shell pidof $PKG) $(top)"; adb exec-out screencap -p > $OUT/$t-$v-$s.png; done
  adb logcat -d | grep -E " Kino|FATAL|AndroidRuntime|chromium|lowmemorykiller.*kino" | grep -v "	at " | cut -c1-330 | tail -45
  adb shell input keyevent 4; sleep 2; adb shell input keyevent 4; sleep 2
 done
 echo "T-- trail"; adb shell cat /data/data/$PKG/files/trail.log | cut -c1-260 | tail -70; adb shell rm -f /data/data/$PKG/files/trail.log
done
pip install -q pillow; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    try:
        i=Image.open(f).convert('RGB'); i.thumbnail((520,520)); b=io.BytesIO(); i.save(b,'JPEG',quality=55)
        print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
    except Exception as e: print(f,e)
P
