# Вход тестового аккаунта YouTube для e2e (секрет YT_TEST_COOKIES). Подключать: source tools/e2e-login.sh; yt_login
# Значение секрета никогда не печатается: GitHub прячет его в журнале, а мы его и не выводим.
yt_login() {
  if [ -z "$YT_COOKIES" ]; then echo "вход YouTube: секрета YT_TEST_COOKIES нет — тест без входа"; return 0; fi
  printf '%s' "$YT_COOKIES" > /tmp/ytc
  adb push /tmp/ytc /data/local/tmp/ytc >/dev/null 2>&1
  adb shell "run-as ${PKG:-com.kino.app} sh -c 'mkdir -p files && cp /data/local/tmp/ytc files/e2e_yt_cookies'"
  adb shell rm -f /data/local/tmp/ytc; rm -f /tmp/ytc
  # куки ставятся при запуске приложения
  adb shell am force-stop ${PKG:-com.kino.app}
  adb shell am start -W -n ${PKG:-com.kino.app}/.ui.MainActivity >/dev/null; sleep 5
  adb logcat -d | grep "test login" | tail -1 | sed 's/.*KinoYT/вход YouTube/'
}
