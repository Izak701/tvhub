#!/bin/bash
# Номер серии: выбрали на сайте 3-ю (сайт при новом открытии отмечает последнюю) → в плеере 3-я, «дальше» — 4-я, 5-я;
# после перезапуска из истории — снова 5-я, «дальше» — 6-я. Сайт-заглушка уже запущен (tools/e2e.sh).
PKG=com.kino.app; OUT=e2e-out; LOG=$OUT/epnum.txt; : > $LOG
tapt() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; b=$(adb shell cat /sdcard/ui.xml | python3 -c "
import sys,re
for m in re.finditer(r'<node [^>]*>',sys.stdin.read()):
    n=m.group(0); t=re.search(r' text=\"([^\"]*)\"',n)
    if t and t.group(1).strip().lower()==sys.argv[1].lower():
        q=list(map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',n).groups())); print((q[0]+q[2])//2,(q[1]+q[3])//2); break" "$1"); [ -n "$b" ] && adb shell input tap $b; echo "tap '$1' -> $b"; }
top() { adb shell run-as $PKG cat files/recent.json | python3 -c "import sys,json; d=json.load(sys.stdin); r=d[0] if isinstance(d,list) else d['recent'][0]; print(r['n']+' ~ '+r.get('e',''))"; }
last() { grep -o "/v/ep[0-9]*.mp4?tok=[^ ]* VLC" $OUT/mock.log | tail -1 | grep -oE "ep[0-9]+" | head -1; }   # в случайном tok тоже бывает «ep»
want() { local n="$(top)" v="$(last)"; if [ "$v" = "ep$1" ] && echo "$n" | grep -q "ерия $1 "; then echo "OK $2: $v, «$n»"; else echo "FAIL $2: ждали $1, играет $v, подписано «$n»"; fi | tee -a $LOG; }
adb shell am force-stop $PKG
# прослушивание соседней серии — тоже запрос VLC: здесь смотрим, какая серия включилась, поэтому его выключаем
ai() { printf 'f=shared_prefs/settings.xml\nsed -i "/ai_intro/d" $f\n%s\n' "$1" > /tmp/ai.sh; adb push /tmp/ai.sh /data/local/tmp/ai.sh >/dev/null; adb shell "run-as $PKG sh /data/local/tmp/ai.sh"; }
ai "sed -i 's#</map>#\n<boolean name=\"ai_intro\" value=\"false\" />\n</map>#' \$f"
adb shell "am start -n $PKG/.ui.WebPlayerActivity --es url http://10.0.2.2:8000/range.html" >/dev/null; sleep 8
# кнопки внутри страницы uiautomator видит не всегда — нажимаем по месту (доля экрана)
read W H <<< "$(adb exec-out screencap -p | python3 -c "import sys,struct; d=sys.stdin.buffer.read(24); print(*struct.unpack('>II',d[16:24]))")"
adb shell input tap $((W*323/960)) $((H*528/675)); sleep 5; adb exec-out screencap -p > $OUT/45_ep_ask.png; tapt "Открыть"; sleep 14; want 3 "открыли с сайта"
adb exec-out screencap -p > $OUT/46_ep_open.png
adb shell input keyevent KEYCODE_MEDIA_NEXT; sleep 22; want 4 "следующая"
adb shell input keyevent KEYCODE_MEDIA_NEXT; sleep 22; want 5 "ещё следующая"
N="$(top | sed 's/ ~ .*//')"; adb shell am force-stop $PKG; sleep 1
adb shell "am start -n $PKG/.ui.PlayerActivity --esal uris 'http://10.0.2.2:8001/v/gone.mp4?tok=x' --esal names '${N//,/\\,}' --ei index 0 --es referer 'http://10.0.2.2:8000/range.html' --el startAt 0" >/dev/null; sleep 28; want 5 "продолжить из истории"
adb shell input keyevent KEYCODE_MEDIA_NEXT; sleep 22; want 6 "следующая после истории"
adb exec-out screencap -p > $OUT/47_ep_hist.png
adb logcat -d | grep KinoEp | tail -40 > $OUT/epnum_log.txt
adb shell am force-stop $PKG
adb shell am force-stop $PKG; ai ""
