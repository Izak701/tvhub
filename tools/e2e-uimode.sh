# запускается через run-as внутри приложения: $1 = tv | phone | restore
f=shared_prefs/settings.xml
[ -f $f ] || echo '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map></map>' > $f
case "$1" in
  restore) [ -f $f.bak ] && mv $f.bak $f ;;
  *) cp $f $f.bak
     sed -i 's#<string name="ui_mode">[a-z]*</string>##' $f
     sed -i "s#</map>#<string name=\"ui_mode\">$1</string></map>#" $f ;;
esac
grep -o '<string name="ui_mode">[a-z]*' $f
