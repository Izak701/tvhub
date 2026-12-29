#!/bin/bash
mkdir -p e2e-out /tmp/mockv
for n in 1 2 3 4 5 6; do ffmpeg -loglevel error -y -f lavfi -i "color=c=0x$(printf '%02x' $((n*40)))4080:s=320x240:r=15:d=120" -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/mockv/ep$n.mp4; done
nohup python3 tools/mock-site/server.py e2e-out/mock.log >/dev/null 2>&1 &
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1); adb root; sleep 3; adb wait-for-device
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh
adb shell am start -W -n com.kino.app/.ui.tv.TvMainActivity >/dev/null; sleep 6
exit 0
