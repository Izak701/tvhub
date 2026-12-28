#!/bin/bash
mkdir -p e2e-out /tmp/mockv
for n in 1 2; do ffmpeg -loglevel error -y -f lavfi -i "testsrc=s=320x240:r=15:d=120" -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/mockv/ep$n.mp4; done
nohup python3 tools/mock-site/server.py e2e-out/mock.log >/dev/null 2>&1 &
for d in kino launcher pult peredacha; do adb install -r -g $(ls $d/app/build/outputs/apk/debug/*.apk | head -1); done
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh
adb shell am start -W -n com.kino.app/.ui.tv.TvMainActivity >/dev/null; sleep 6
exit 0
