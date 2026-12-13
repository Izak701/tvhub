#!/bin/bash
# ТВ со входом ТЕСТОВОГО аккаунта: разделы + аккаунты + воспроизведение. Снимки публичные.
bash tools/e2e-ytvis-tv.sh
PKG=com.kino.app; OUT=e2e-out
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done; }
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YtTvActivity --es page settings >/dev/null; sleep 6
key KEYCODE_DPAD_RIGHT; shot t50_set_switch 2
key KEYCODE_DPAD_CENTER; shot t51_accounts 12
key KEYCODE_BACK; adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.ui.YtTvActivity >/dev/null; sleep 25
key KEYCODE_DPAD_CENTER; shot t60_watch 40
adb logcat -d | grep -E "KinoYT" | grep -E "playing ok|vlc error|resolve failed|accounts:" | sed 's/^.*KinoYT *: //' | tail -8
for f in $OUT/t*.png; do n=$(basename $f .png); ffmpeg -loglevel error -y -i $f -vf scale=640:-1 /tmp/$n.jpg; echo "IMG-BEGIN $n"; base64 -w0 /tmp/$n.jpg; echo; echo "IMG-END"; done
adb shell pm clear $PKG >/dev/null
