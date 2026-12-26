#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device; adb logcat -G 16M
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 6; adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh tv"
adb shell wm size 1280x720; adb shell wm density 213; sleep 2; adb logcat -c
adb shell am start -W -n $PKG/.ui.WebPlayerActivity --es url https://yupikex.com/serial/ledi-bag-i-kot-nuar/7-sezon/5-seriya >/dev/null
sleep 20; adb shell input keyevent DPAD_CENTER; sleep 75
echo "T== YUPIX"; adb logcat -d | grep " KQ " | sed 's/.* KQ *: /KQ /' | cut -c1-3600
adb exec-out screencap -p > $OUT/a.png
pip install -q pillow; python3 -c "
import base64,io
from PIL import Image
i=Image.open('e2e-out/a.png').convert('RGB'); b=io.BytesIO(); i.save(b,'JPEG',quality=60); print('IMG-BEGIN e2e-out/a.png'); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')"
