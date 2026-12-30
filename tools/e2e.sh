#!/bin/bash
# Прогон Kino на эмуляторе: главная, меню, разделы, YouTube, плеер (YouTube и обычный mp4), «обезьянка».
# Скриншоты, logcat и журнал сбоев — в e2e-out/ (артефакт сборки).
PKG=com.kino.app
OUT=e2e-out; mkdir -p $OUT
APK=$(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done; }
adb install -r -g "$APK" || exit 1
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 25
mkdir -p /tmp/mockv; nohup python3 tools/mock-site/server.py $OUT/mock.log >/dev/null 2>&1 &
sleep 2
