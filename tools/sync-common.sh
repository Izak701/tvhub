#!/usr/bin/env bash
# Общий код семейства: common/*.kt.tpl → копии в каждом приложении (с нужным package).
# Править только common/, потом запустить:  bash tools/sync-common.sh
# GitHub Actions делает это сам перед каждой сборкой.
set -e
cd "$(dirname "$0")/.."
put() {
  local app=$1 pkg=$2; shift 2
  local dir="$app/app/src/main/java/${pkg//.//}"
  [ -d "$dir" ] || { echo "пропуск: нет $dir"; return 0; }
  for t in "$@"; do
    sed "s/__PKG__/$pkg/" "common/$t.kt.tpl" > "$dir/$t.kt"
    echo "→ $dir/$t.kt"
  done
}
put launcher  com.example.tvlauncher CloudLite Updater FastDownload CrashLog WhatsNew SafeMode Look
put pult      com.example.pult       CloudLite Updater FastDownload CrashLog WhatsNew Look
put peredacha com.example.peredacha  CloudLite Updater FastDownload CrashLog WhatsNew Look
put kino      com.kino.app           FastDownload CrashLog WhatsNew SafeMode
# общий вид: окна, значки, анимации нажатия (common/res → res каждого приложения)
for a in launcher pult peredacha kino; do
  [ -d "$a/app/src/main/res" ] && cp -r common/res/. "$a/app/src/main/res/" && echo "→ $a/app/src/main/res (family_*, lk_*)"
done
