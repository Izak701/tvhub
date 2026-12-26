#!/bin/bash
PKG=com.kino.app; OUT=e2e-out; mkdir -p $OUT
adb root; sleep 4; adb wait-for-device
adb install -r -g "$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)" || exit 1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 8
echo "T== YUPIX"; n=10
for v in "https://kino.app|0|" "https://com.kino.app|0|" "https://com.kino.app|1|" "https://com.kino.app|1|https://www.youtube-nocookie.com" "https://yupikex.com|1|" "https://www.youtube.com|0|"; do
 for id in aqz-KE-bpKQ M7lc1UVf-VE XqZsoesa55w; do n=$((n+1))
  adb shell am force-stop $PKG; adb shell "echo '$v' > /data/data/$PKG/files/emb; chmod 666 /data/data/$PKG/files/emb"; adb logcat -c
  adb shell "am start -W -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=$id' --esal names 'T' --ei index 0" >/dev/null; sleep 14
  adb exec-out screencap -p > $OUT/$n-$id.png
  echo "T [$v] $id: $(adb logcat -d | grep KinoEmb | sed 's/.*KinoEmb *: //' | tr '\n' ';')"
 done; done
pip install -q pillow; python3 - <<'P'
import glob,base64,io
from PIL import Image
for f in sorted(glob.glob('e2e-out/*.png')):
    i=Image.open(f).convert('RGB'); i.thumbnail((640,640)); b=io.BytesIO(); i.save(b,'JPEG',quality=55)
    print('IMG-BEGIN',f); print(base64.b64encode(b.getvalue()).decode()); print('IMG-END')
P
