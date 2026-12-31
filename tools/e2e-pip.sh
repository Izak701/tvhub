#!/bin/bash
# Маленькое окно («картинка в картинке») не чёрное: играет, на паузе, после выключения экрана — на паузе и во время игры.
PKG=com.kino.app; OUT=e2e-out; R=$OUT/pip.txt; : > $R
ok() { if [ "$1" = 1 ]; then echo "OK $2"; else echo "FAIL $2"; fi | tee -a $R; }
# look имя → "яркость": среднее по окну; "-" — окна нет
look() { adb exec-out screencap -p > $OUT/$1.png; adb shell am stack list > /tmp/st.txt; python3 - "$OUT/$1.png" <<'P'
import re,sys,subprocess
t=open('/tmp/st.txt').read(); b=None
for s in re.split(r'(?=Stack id=|RootTask id=)',t):
    if 'pinned' in s: b=list(map(int,re.search(r'bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]',s).groups()))
if not b: print('-'); sys.exit()
w,h=b[2]-b[0],b[3]-b[1]
r=subprocess.run(['ffmpeg','-loglevel','error','-i',sys.argv[1],'-vf',f'crop={w*8//10}:{h*8//10}:{b[0]+w//10}:{b[1]+h//10},scale=32:18','-f','rawvideo','-pix_fmt','gray','-'],capture_output=True).stdout
print(sum(r)//max(1,len(r)))
P
}
bright() { [ "$1" != - ] && [ "${1:-0}" -gt 30 ] && echo 1 || echo 0; }
nap() { adb shell input keyevent KEYCODE_SLEEP; sleep 8; adb shell input keyevent KEYCODE_WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep "$1"; }
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh phone"; adb shell wm size 1080x2400; adb shell wm density 420; sleep 2
adb logcat -b crash -c; adb logcat -c
ffmpeg -loglevel error -y -f lavfi -i testsrc=s=640x360:r=25:d=300 -f lavfi -i sine=d=300 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -movflags +faststart /tmp/mockv/ep9.mp4   # остальные ep — сплошной цвет: не видно, идёт ли видео; со звуком: без него VLC считает ролик законченным, когда картинку отвязали
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep9.mp4?tok=pip' --esal names 'Маленькое окно' --ei index 0" >/dev/null; sleep 14
adb shell input keyevent KEYCODE_HOME; sleep 6; v=$(look 70_pip_play); ok $(bright "$v") "окно играет ($v)"
nap 9; v=$(look 71_pip_play_sleep); ok $(bright "$v") "экран гас во время игры: картинка вернулась ($v)"
adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 4; v=$(look 72_pip_pause); ok $(bright "$v") "на паузе видно кадр ($v)"
nap 8; v=$(look 73_pip_pause_sleep); ok $(bright "$v") "экран гас на паузе: не чёрное ($v)"
adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 10; v=$(look 74_pip_again); sleep 3; look 75_pip_again >/dev/null
cmp -s $OUT/74_pip_again.png $OUT/75_pip_again.png && s=1 || s=0; ok $([ "$(bright "$v")" = 1 ] && [ $s = 0 ] && echo 1 || echo 0) "«Играть» — видео пошло ($v, стоит: $s)"
# --- открыли Kino, пока видео в маленьком окне: видео переходит в мини-плеер, второй картинки нет
state() { adb shell dumpsys media_session | grep -A12 "package=$PKG" | grep -m1 -oE "state=PlaybackState \{state=[0-9]+" | grep -oE "[0-9]+$"; }
front() { adb shell dumpsys activity activities | grep -m1 -oE 'ResumedActivity.*' | grep -oE '[a-z.]+/[A-Za-z.]+'; }
# мини-плеер: доля изменившихся точек в его окошке за 2 с (видео идёт)
moves() { adb exec-out screencap -p > /tmp/m1.png; sleep 2; adb exec-out screencap -p > $OUT/$1.png; for i in /tmp/m1.png $OUT/$1.png; do ffmpeg -loglevel error -i $i -vf crop=200:120:60:1960,scale=40:24 -f rawvideo -pix_fmt gray - | md5sum; done | sort -u | wc -l; }
# обычный путь: главная → видео → «Домой» → значок Kino
icon() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $PKG/.ui.MainActivity >/dev/null; }
adb shell am force-stop $PKG; icon; sleep 5
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/ep9.mp4?tok=pip2' --esal names 'Маленькое окно 2' --ei index 0" >/dev/null; sleep 14
adb shell input keyevent KEYCODE_HOME; sleep 6; v=$(look 75b_pip_icon); ok $(bright "$v") "главная → видео → «Домой»: окно играет ($v)"
icon; sleep 6; w=$(look 76_pip_to_mini); m=$(moves 76_pip_to_mini)
ok $([ "$w" = - ] && echo 1 || echo 0) "открыли Kino: маленькое окно закрылось ($w)"
ok $([ "$(state)" = 3 ] && [ "$m" = 2 ] && echo 1 || echo 0) "видео идёт в мини-плеере (состояние $(state), кадров $m)"
# --- «Домой» с мини-плеером: снова маленькое окно, поверх рабочего стола
adb shell input keyevent KEYCODE_HOME; sleep 15; v=$(look 77_mini_home); F=$(front)
ok $([ "$(bright "$v")" = 1 ] && ! echo "$F" | grep -q com.kino && echo 1 || echo 0) "«Домой» с мини-плеером: маленькое окно играет ($v, сверху $F)"
# --- и другой экран Kino снаружи (уведомление, ярлык)
icon; sleep 6
adb shell am start -W -n $PKG/.ui.YouTubeActivity >/dev/null; sleep 9; w=$(look 78_mini_other); m=$(moves 78_mini_other)
ok $([ "$w" = - ] && [ "$(state)" = 3 ] && [ "$m" = 2 ] && echo 1 || echo 0) "другой экран Kino: одна картинка, видео идёт ($w, $(state), $m)"
ok $(adb logcat -d | grep -q "frozen picture" && echo 0 || echo 1) "картинка не застывала"
ok $(adb logcat -d -b crash | grep -q "Process: $PKG" && echo 0 || echo 1) "без вылетов"
adb logcat -d | grep -E "KinoPip|KinoMini|START u0|KinoPlay|screen_toggled|Waking up|Going to sleep" > $OUT/pip_log.txt
adb shell am force-stop $PKG; adb shell "run-as $PKG sh /data/local/tmp/uimode.sh restore"; adb shell wm size reset; adb shell wm density reset
cat $R
