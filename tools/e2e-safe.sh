#!/bin/bash
# Безопасный режим: три падения подряд → окно «Безопасный режим»; «Обычный режим» возвращает всё назад.
# Запускать последним: падения здесь нарочные, журнал вылетов к этому времени уже собран.
OUT=e2e-out; R=$OUT/safe.txt; : > $R
adb shell settings put global hide_error_dialogs 1   # системное окно «приложение остановлено» закрывало бы наше
ui() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml; }
start() { adb shell am start -W -n "$1" >/dev/null 2>&1; sleep "$2"; }
check() { # имя пакет экран
  adb shell am force-stop $2
  for i in 1 2 3; do start $2/$3 6; adb shell am crash $2; sleep 3; done
  adb shell am force-stop com.android.settings; start $2/$3 9
  adb exec-out screencap -p > $OUT/60_safe_$1.png
  if ui | grep -q "Безопасный режим"; then echo "OK $1: включился" >> $R; else echo "FAIL $1: не включился" >> $R; ui | grep -o 'text="[^"]*"' | head -20 >> $R; return; fi
  adb shell run-as $2 cat shared_prefs/safe_mode.xml >> $R
  b=$(ui | grep -oiE 'text="Обычный режим"[^>]*bounds="[^"]*"' | grep -oE '[0-9]+' | tail -4 | xargs)
  set -- "$1" "$2" "$3" $b; adb shell input tap $((($4+$6)/2)) $((($5+$7)/2)); sleep 9
  adb exec-out screencap -p > $OUT/61_normal_$1.png
  if ui | grep -q "Безопасный режим"; then echo "FAIL $1: не вышел" >> $R; else echo "OK $1: вышел" >> $R; fi
}
check kino com.kino.app .ui.tv.TvMainActivity
check launcher com.example.tvlauncher .MainActivity
cat $R
