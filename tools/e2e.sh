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

adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
mkdir -p /tmp/mockv; nohup python3 tools/mock-site/server.py $OUT/mock.log >/dev/null 2>&1 &
sleep 2; bash tools/e2e-dl.sh
adb logcat -d > $OUT/logcat_full.txt
