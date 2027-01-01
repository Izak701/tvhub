#!/bin/bash
OUT=e2e-out; mkdir -p $OUT
shot() { sleep "${2:-0}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
k() { for x in "$@"; do adb shell input keyevent KEYCODE_$x; sleep 0.4; done; }
cat > /tmp/tap.py <<'P'
import re,subprocess,sys
long=len(sys.argv)>2
for n in range(6):
    subprocess.run('adb shell uiautomator dump /sdcard/u.xml',shell=True,capture_output=True)
    x=subprocess.run('adb shell cat /sdcard/u.xml',shell=True,capture_output=True,text=True).stdout
    for m in re.findall(r'<node [^>]*>',x):
        if re.search(r'text="[^"]*'+sys.argv[1],m):
            a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',m)[1])))
            X,Y=(a[0]+a[2])//2,(a[1]+a[3])//2
            subprocess.run(f'adb shell input swipe {X} {Y} {X} {Y} 1200' if long else f'adb shell input tap {X} {Y}',shell=True); print('tap',sys.argv[1]); sys.exit()
    subprocess.run('adb shell input swipe 500 1500 500 800 300',shell=True)
print('НЕТ',sys.argv[1])
P
tap() { python3 /tmp/tap.py "$@"; }
for d in launcher pult peredacha kino; do adb install -r -g $(ls $d/app/build/outputs/apk/debug/*.apk | head -1); done
for p in com.example.tvlauncher com.example.pult com.example.peredacha; do
adb shell "run-as $p sh -c 'mkdir -p shared_prefs; echo \"<map><string name=\\\"lang\\\">ru</string></map>\" > shared_prefs/lang_prefs.xml'"; done
adb logcat -c; sleep 60
L=com.example.tvlauncher/.MainActivity
adb shell am start -n $L; sleep 10; k BACK BACK
adb shell input tap 1656 140; shot l1_tune 3
k DPAD_RIGHT DPAD_DOWN; shot l2_tune_focus 1
k DPAD_LEFT DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_RIGHT; shot l3_dev 1
k BACK; sleep 1; adb shell input swipe 510 690 510 690 1300; shot l4_tile 2
k BACK; sleep 1; tap Избранное; shot l5_row 2; tap "Приложения в строке"; shot l6_multi 3; k DPAD_DOWN DPAD_DOWN DPAD_CENTER; shot l7_multi 1
k BACK BACK BACK; adb shell input tap 1392 140; shot l8_settings 3; k BACK BACK
adb shell am force-stop com.example.tvlauncher
echo == телефон; adb shell wm size 1080x2400; adb shell wm density 420; sleep 3
adb shell am start -n com.example.pult/.MainActivity; sleep 5; k BACK; adb shell am start -n com.example.pult/.MainActivity; shot p1_main 4
tap Настройки; shot p2_set 3; tap Режим; shot p3_dlg 2; k BACK; tap "Обратная прокрутка"; shot p4_toggle 2; k BACK
tap "Android-устройство"; shot p5_conn 4; k BACK; adb shell am force-stop com.example.pult
adb shell am start -n com.example.peredacha/.MainActivity; sleep 5; shot r1_main 2; k BACK; adb shell am start -n com.example.peredacha/.MainActivity; shot r1b 3
tap Получить; shot r2_get 2; tap Принятые; shot r3_hist 2; tap "Язык /"; shot r4_lang 2; k BACK; shot r5_bottom 1; adb shell am force-stop com.example.peredacha
K=com.kino.app; adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null; adb shell am start -n $K/.ui.MainActivity; sleep 6; adb shell am force-stop $K
adb shell "run-as $K sh /data/local/tmp/uimode.sh phone"
adb shell am start -n $K/.ui.MainActivity; shot k1_home 8; adb shell am start -n $K/.ui.MainActivity --es tab more; shot k2_more 5
adb shell input swipe 500 1800 500 700 400; shot k3_more 2; tap "ачество"; shot k4_dlg 2; k BACK; adb shell input swipe 500 1800 500 700 400; shot k5_more 2
tap "езервн"; shot k6_dlg 2; k BACK; adb shell am start -n $K/.ui.MainActivity --es tab files; shot k7_files 4
adb shell am force-stop $K; adb shell wm size reset; adb shell wm density reset; sleep 2
adb shell "run-as $K sh /data/local/tmp/uimode.sh tv"; adb shell am start -n $K/.ui.tv.TvMainActivity; shot k8_tv 12
adb shell am start -n $K/.ui.MainActivity --es tab more; sleep 4; k DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; shot k9_tvmore 2; k DPAD_CENTER; shot k10_tvdlg 3; k DPAD_DOWN; shot k11 1
adb logcat -d | grep -E "FATAL|E AndroidRuntime" | head -60
