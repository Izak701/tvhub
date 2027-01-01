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
K=com.kino.app; adb push tools/e2e-uimode.sh /data/local/tmp/uimode.sh >/dev/null; adb shell am start -n $K/.ui.MainActivity; sleep 6; adb shell am force-stop $K
adb shell "run-as $K sh /data/local/tmp/uimode.sh tv"
adb shell am start -n $K/.ui.MainActivity --es tab more; sleep 6; tap "Режим интерфейса"; shot k1_tvdlg 3; k DPAD_DOWN; shot k2_tvfocus 1; k DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; shot k3_btn 1; k BACK
tap "Что показывать"; shot k4_multi 3; k DPAD_DOWN DPAD_DOWN; shot k5_multi 1; k DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; shot k6_btn 1; k BACK; tap "Сообщить"; shot k7_rep 2; adb shell am force-stop $K
adb logcat -d | grep -E "FATAL|E AndroidRuntime" | head -60
