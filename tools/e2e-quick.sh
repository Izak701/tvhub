#!/bin/bash
# Прогон Kino на эмуляторе: главная, меню, разделы, YouTube, плеер (YouTube и обычный mp4), «обезьянка».
# Скриншоты, logcat и журнал сбоев — в e2e-out/ (артефакт сборки).
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done; }
adb install -r -g "$APK" || exit 1
adb shell pm disable-user --user 0 com.google.android.apps.messaging >/dev/null 2>&1
adb shell pm disable-user --user 0 com.android.chrome >/dev/null 2>&1   # первый запуск Chrome перекрывал плеер на снимках
adb logcat -c
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null; mkdir -p /tmp/mockv e2e-out
nohup python3 tools/mock-site/server.py e2e-out/mock.log >/dev/null 2>&1 &
adb shell am start -n com.kino.app/.ui.MainActivity; sleep 12; bash tools/e2e-sound.sh
for f in e2e-out/99_*.png; do echo "IMG-BEGIN $(basename $f)"; python3 -c "import sys,base64;print(base64.b64encode(open(sys.argv[1],'rb').read()).decode())" $f | fold -w 4000; echo IMG-END; done
