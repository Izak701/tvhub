# запускается через run-as внутри приложения: $1 = tv | phone | restore
f=shared_prefs/settings.xml
rm -f $f.bak   # запасной файл SharedPreferences: если он есть, приложение читает его
[ -f $f ] || echo '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map></map>' > $f
case "$1" in
  restore) [ -f uimode.saved ] && mv uimode.saved $f ;;
  *) cp $f uimode.saved
     sed -i 's#<string name="ui_mode">[a-z]*</string>##' $f
     sed -i "s#</map>#<string name=\"ui_mode\">$1</string></map>#" $f ;;
esac
grep -o '<string name="ui_mode">[a-z]*' $f
