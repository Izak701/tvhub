#!/bin/bash
mkdir -p e2e-out /tmp/mockv
ffmpeg -loglevel error -y -f lavfi -i "testsrc=s=640x360:r=25:d=300" -f lavfi -i sine=d=300 -c:v libx264 -pix_fmt yuv420p -c:a aac -movflags +faststart /tmp/mockv/ep1.mp4
nohup python3 tools/mock-site/server.py e2e-out/mock.log >/dev/null 2>&1 &
adb install -r -g $(ls kino/app/build/outputs/apk/debug/*.apk | head -1)
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh
adb shell am start -W -n com.kino.app/.ui.tv.TvMainActivity >/dev/null; sleep 6
exit 0
