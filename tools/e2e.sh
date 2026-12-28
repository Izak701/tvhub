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

echo "== 2. YouTube"
adb shell am start -W -a com.kino.app.YOUTUBE -n $PKG/.ui.YouTubeActivity; shot 10_yt 20
key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; shot 11_yt_focus 2

echo "== 3. Плеер: YouTube"
adb shell am force-stop com.android.settings; key KEYCODE_HOME
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
shot 20_yt_play_10s 10; key KEYCODE_DPAD_CENTER; shot 21_yt_controls 2; shot 22_yt_play_40s 28; shot 23_yt_play_70s 30
adb shell dumpsys media_session | grep -iE "state=|package=com.kino" > $OUT/media_session_yt.txt
key KEYCODE_BACK KEYCODE_BACK; sleep 2

echo "== 4. Плеер: другое видео YouTube (короткое)"
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://www.youtube.com/watch?v=aqz-KE-bpKQ"
shot 24_yt2_25s 25
adb shell dumpsys meminfo com.kino.app > $OUT/meminfo_kino_play.txt 2>/dev/null   # сколько памяти во время YouTube
echo "== 4c. YouTube в режиме ТВ (кнопки как в YouTube для Android TV) и телефона"
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null
# размер экрана как у настоящих устройств: телефон 1080×2400 (420 dpi), ТВ 1920×1080 (320 dpi); эмулятор — планшет
scr() { case $1 in phone) adb shell wm size 1080x2400; adb shell wm density 420;; tv) adb shell wm size 1920x1080; adb shell wm density 320;; *) adb shell wm size reset; adb shell wm density reset;; esac; sleep 2; }
for m in tv phone; do
  adb shell am force-stop $PKG; adb shell am force-stop com.android.settings; key KEYCODE_HOME
  adb shell "run-as $PKG sh /data/local/tmp/uimode.sh $m"; scr $m
  adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'Big Buck Bunny 60fps 4K' --ei index 0"
  sleep 25; echo "сверху: $(adb shell dumpsys activity activities | grep -m1 mResumedActivity)"; if [ $m = tv ]; then key KEYCODE_DPAD_CENTER; else adb shell input tap 300 300; fi; shot 25_yt_layout_$m 2
  adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; shot 25b_yt_home_$m 20
  if [ "$m" = phone ]; then adb shell input tap 895 2195; shot 25e_yt_you_phone 4; adb shell input tap 180 2195; shot 25f_yt_home_again_phone 6; fi
  if [ "$m" = tv ]; then key DPAD_RIGHT; key DPAD_RIGHT; shot 25c_yt_tv_rail_hidden 3; key DPAD_LEFT; key DPAD_LEFT; key DPAD_LEFT; shot 25d_yt_tv_rail_back 3; fi
done
# планшет (эмулятор как есть, горизонтально): меню слева, сетка, похожие справа от видео
adb shell am force-stop $PKG; scr reset
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'https://www.youtube.com/watch?v=aqz-KE-bpKQ' --esal names 'Big Buck Bunny 60fps 4K' --ei index 0"
sleep 25; echo "сверху: $(adb shell dumpsys activity activities | grep -m1 mResumedActivity)"; shot 25g_yt_watch_tablet 2
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; shot 25h_yt_home_tablet 20
adb shell am start -W -n $PKG/.ui.YtYouActivity >/dev/null; shot 25i_yt_you_tablet 12
adb shell am force-stop $PKG
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; scr reset
key KEYCODE_BACK KEYCODE_BACK; sleep 2

echo "== 5. Плеер: обычный mp4 (https и http)"
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://download.blender.org/peach/bigbuckbunny_movies/BigBuckBunny_320x180.mp4"
shot 30_mp4_https_20s 20
key KEYCODE_BACK KEYCODE_BACK; sleep 2
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "http://download.blender.org/peach/bigbuckbunny_movies/BigBuckBunny_320x180.mp4"
shot 31_mp4_http_20s 20
key KEYCODE_BACK KEYCODE_BACK; sleep 2
echo "== 5b. Плеер: HLS"
adb shell am start -W -n $PKG/.ui.OpenLinkActivity --es url "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
shot 32_hls_20s 20
key KEYCODE_BACK KEYCODE_BACK; sleep 2

echo "== 5c. Сериал на сайте: переключение серий подряд (сайт-заглушка, плеер во вложенном окне)"
mkdir -p /tmp/mockv
for n in 1 2 3 4 5 6; do
  ffmpeg -loglevel error -y -f lavfi -i "color=c=0x$(printf '%02x' $((n*40)))4080:s=320x240:r=15:d=120" \
    -c:v libx264 -pix_fmt yuv420p -movflags +faststart /tmp/mockv/ep$n.mp4 || echo "ffmpeg ep$n failed"
done
nohup python3 tools/mock-site/server.py $OUT/mock.log >/dev/null 2>&1 &
sleep 2
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
adb logcat -c
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep1.mp4?tok=start' --esal names 'Тестовый сериал · Серия 1' --ei index 0 --es referer 'http://10.0.2.2:8000/series.html' --el startAt 0"
shot 34_series_start 25
for n in 2 3 4 5 6; do
  adb shell input keyevent KEYCODE_MEDIA_NEXT
  shot 35_series_next$n 25
  echo "после «дальше» №$n: $(grep -c "VLC" $OUT/mock.log) запросов плеера; последний: $(grep VLC $OUT/mock.log | tail -1)"
done
key KEYCODE_BACK KEYCODE_BACK; sleep 3
echo "== 5d. Как из истории: старая ссылка не отвечает → свежая ссылка + автопоиск серий одновременно"
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/gone.mp4?tok=old' --esal names 'Тестовый сериал · Серия 3' --ei index 0 --es referer 'http://10.0.2.2:8000/series.html' --el startAt 0"
shot 36_history_start 30
adb shell input keyevent KEYCODE_MEDIA_NEXT
shot 37_history_next 25
adb logcat -d | grep -E "KinoEp" > $OUT/kinoep.txt
key KEYCODE_BACK KEYCODE_BACK; sleep 2

echo "== 5d2. Номера серий"
bash tools/e2e-epnum.sh

echo "== 5e. Мини-плеер (телефонный режим): «Назад» — видео дальше в уголке"
adb shell am force-stop $PKG
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; scr phone
adb shell am start -W -n $PKG/.ui.MainActivity >/dev/null; sleep 4
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep2.mp4?tok=mini' --esal names 'Мини тест' --ei index 0"
sleep 12; key KEYCODE_BACK; shot 38_mini 6
p1=$(adb shell dumpsys media_session | grep -m1 -o "position=[0-9]*"); sleep 10
p2=$(adb shell dumpsys media_session | grep -m1 -o "position=[0-9]*"); shot 39_mini_10s 0
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; shot 39b_yt_phone 20
echo "мини-плеер: $p1 → $p2 (должно расти)"; adb logcat -d | grep -E "KinoMini|AndroidRuntime" | tail -20
adb shell am force-stop $PKG; sleep 1
adb shell "am start -n $PKG/.ui.ShortsActivity --esal uris 'http://10.0.2.2:8001/v/ep3.mp4?tok=s1,http://10.0.2.2:8001/v/ep4.mp4?tok=s2' --esal names 'Тестовый шортс про котов #shorts,Второй шортс' --ei index 0"
shot 39c_shorts 12
adb shell input swipe 500 1400 500 300 150; shot 39d_shorts_next 8
adb shell am force-stop $PKG
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; scr reset

echo "== 5g. Загрузки, флешка, пауза и сон"
bash tools/e2e-dl.sh

echo "== 6. Обезьянка (случайные нажатия)"
adb shell monkey -p $PKG --pct-syskeys 0 --pct-appswitch 5 --throttle 200 -s 42 -v 1500 > $OUT/monkey.txt 2>&1
shot 40_after_monkey 2
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; scr phone
# после monkey (чтобы не менять его прогон): экран просмотра YouTube (телефон): видео сверху, лента под ним; ⛶ свайпом вверх и назад
adb shell "am start -n $PKG/.ui.YtWatchActivity --esal uris 'http://10.0.2.2:8001/v/ep3.mp4?tok=w1' --esal names 'Тестовый ролик для экрана просмотра' --ei index 0"
shot 39e_watch 12
adb shell input tap 540 350; shot 39f_watch_ctl 1
adb shell input tap 100 900; sleep 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1   # «System UI не отвечает» на перегруженном эмуляторе
adb shell input swipe 540 520 540 120 120; shot 39g_watch_full 14
adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -3
adb logcat -d | grep -E "KinoWatch|ActivityTaskManager: START.*(Player|YtWatch)" | tail -8
adb shell input keyevent KEYCODE_BACK; shot 39h_watch_back 14
adb logcat -d | grep -E "AndroidRuntime" | tail -10
adb shell am force-stop $PKG
adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; scr reset

adb logcat -d > $OUT/logcat_full.txt
adb logcat -d -b crash > $OUT/logcat_crash.txt
grep -E "KinoYT|AndroidRuntime|FATAL|ANR|VLC|libvlc|kino" $OUT/logcat_full.txt | tail -800 > $OUT/logcat_kino.txt
adb shell "run-as $PKG cat files/crash.txt" > $OUT/crash.txt 2>&1
adb shell "run-as $PKG cat files/crash_last.txt" > $OUT/crash_last.txt 2>&1
echo done
# прогон: 2026-12-08
