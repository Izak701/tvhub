P=com.example.tvlauncher
adb install -r -g $(ls launcher/app/build/outputs/apk/debug/*.apk | head -1) || exit 1
adb shell settings put secure enabled_accessibility_services $P/$P.LauncherAccessibilityService; adb shell settings put secure accessibility_enabled 1
st() { echo "ST $1: $(adb shell dumpsys power | grep -E 'mWakefulness=|tvlauncher:sleep.*(ACQ|LONG)' | tr -s ' \n' ' ')"; }
tap() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null; python3 - <<'X'
import re
m=re.search(r'resource-id="com.example.tvlauncher:id/btnSleep"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',open('/tmp/u.xml').read())
print(*( [(int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2] if m else ['нет']))
X
}
adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 12
for pw in ac battery; do
if [ $pw = battery ]; then adb shell dumpsys battery unplug; else adb shell dumpsys battery set ac 1; fi; sleep 2
for i in 1 2 3 4; do XY=$(tap); echo "XY $XY"; [ "$XY" != нет ] && break; adb shell input keyevent KEYCODE_BACK; sleep 3; done
st $pw-before; adb shell input tap $XY; sleep 6; st $pw-asleep; sleep 20; st $pw-asleep26; adb shell input keyevent KEYCODE_WAKEUP; sleep 3; st $pw-awake
adb shell wm dismiss-keyguard; sleep 2; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 3
done
adb logcat -b crash -d | head -30
