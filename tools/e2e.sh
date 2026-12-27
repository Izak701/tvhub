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
# настройки: ТВ-интерфейс, без вопросов первого запуска
adb shell am start -W -n $PKG/.ui.tv.TvMainActivity >/dev/null; sleep 4; adb shell am force-stop $PKG
cat > /tmp/settings.xml <<'X'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="ui_mode">tv</string>
    <boolean name="yt_autoplay" value="false" />
    <string name="quality_mode">auto</string>
    <int name="qualityH" value="720" />
</map>
X
adb push /tmp/settings.xml /data/local/tmp/settings.xml
adb shell "run-as $PKG sh -c 'mkdir -p shared_prefs && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
adb shell "run-as $PKG ls -la shared_prefs" 

echo "== 1. Главная ТВ"
adb shell am start -W -n $PKG/.ui.tv.TvMainActivity; shot 01_home 10
key KEYCODE_BACK; shot 02_rail 1
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot 03_rail_files 1
key KEYCODE_DPAD_CENTER; shot 04_files 4
key KEYCODE_DPAD_LEFT; shot 05_files_rail 1
key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; shot 06_recent 3
key KEYCODE_DPAD_LEFT KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; shot 07_more 3
adb shell am start -W -n $PKG/.ui.MainActivity --es tab more; shot 07_more_0 4
for i in 1 2 3 4 5 6; do adb shell input swipe 900 1500 900 500 400; shot 07_more_$i 1; done
key KEYCODE_BACK; shot 08_back_home 3

adb root; sleep 3; adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh
mkdir -p /tmp/mockv
for n in 1 2 3 4 5 6; do
  ffmpeg -loglevel error -y -f lavfi -i "color=c=0x$(printf '%02x' $((n*40)))4080:s=320x240:r=15:d=120" \
    -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/mockv/ep$n.mp4 || echo "ffmpeg ep$n failed"
done
nohup python3 tools/mock-site/server.py $OUT/mock.log >/dev/null 2>&1 &
sleep 2
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
adb logcat -c
echo "== 5g. Загрузки, флешка, пауза и сон"
bash tools/e2e-dl.sh

adb logcat -d > $OUT/logcat_full.txt
adb logcat -d -b crash > $OUT/logcat_crash.txt
grep -E "KinoYT|AndroidRuntime|FATAL|ANR|VLC|libvlc|kino" $OUT/logcat_full.txt | tail -800 > $OUT/logcat_kino.txt
adb shell "run-as $PKG cat files/crash.txt" > $OUT/crash.txt 2>&1
adb shell "run-as $PKG cat files/crash_last.txt" > $OUT/crash_last.txt 2>&1
echo done
# прогон: 2026-12-08
