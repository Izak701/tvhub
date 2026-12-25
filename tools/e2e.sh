#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1); adb install -r -g $(ls pult/app/build/outputs/apk/debug/*.apk | head -1)
top() { adb shell dumpsys activity activities | grep -m1 mResumedActivity; }
killr() { echo "renderers:"; adb shell ps -A | grep -i sandboxed; for p in $(adb shell ps -A | grep -i sandboxed | awk '{print $2}'); do adb shell kill -9 $p; done; }
adb logcat -c
echo "T== PULT"; adb shell am start -W -n com.example.pult/.DecTest; sleep 25; adb logcat -d | grep -E "DECTEST|декодер" | tail -40
for t in phone tv; do echo "T== KINO $t"
 adb shell am force-stop $PKG
 cls=$([ $t = phone ] && echo YtWatchActivity || echo PlayerActivity)
 adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8; adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null; adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh $t"; adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6; A=$(adb shell pidof $PKG)
 adb shell "am start -W -n $PKG/.ui.$cls --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'BBB' --ei index 0"; sleep 20
 echo "T $(top)"; adb exec-out screencap -p > $OUT/$t-1.png; killr; sleep 15; echo "T after1 pid $A -> $(adb shell pidof $PKG) $(top)"; adb exec-out screencap -p > $OUT/$t-2.png
 killr; sleep 6; echo "T after2 pid $(adb shell pidof $PKG) $(top)"; adb exec-out screencap -p > $OUT/$t-3.png
done
echo "T== SITE"; adb shell am start -W -n $PKG/.ui.WebPlayerActivity --es url https://example.com; sleep 10; echo "T $(top)"; killr; sleep 5; echo "T aftersite $(adb shell pidof $PKG) $(top)"; sleep 4; killr; sleep 5; echo "T aftersite2 $(adb shell pidof $PKG) $(top)"
echo "T== EXIT"; adb shell kill -11 $(adb shell pidof $PKG); sleep 5; adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8; adb shell cat /data/data/$PKG/files/crash_last.txt
adb logcat -d | grep -E "KinoWeb|KinoGone|FATAL|AndroidRuntime|KinoYT" | tail -40
adb logcat -d > $OUT/logcat_full.txt
pip install -q pillow; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    try:
        i=Image.open(f).convert('RGB'); i.thumbnail((640,640)); b=io.BytesIO(); i.save(b,'JPEG',quality=60)
        print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
    except Exception as e: print(f,e)
P
