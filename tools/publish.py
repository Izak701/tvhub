#!/usr/bin/env python3
"""Списки версий для обновлений (updates.json, updates-beta.json) и набор APK для релиза.

--art    папка со сборками: X.apk, X.apk.json {apk, code, name, signed, abi}
--base   прошлый список: версия не новее прошлой — берём прошлый APK, а не пересобранный
--out    куда записать полный список (можно несколько раз)
--patch  список, где заменить только собранные сейчас приложения (для отката)
"""
import argparse, glob, hashlib, json, os, sys, urllib.request

PKGS = {"Launcher.apk": "com.example.tvlauncher", "Kino.apk": "com.kino.app",
        "Pult.apk": "com.example.pult", "Peredacha.apk": "com.example.peredacha"}

def load(f): return {a["pkg"]: a for a in json.load(open(f, encoding="utf-8"))["apps"]}
def save(f, apps):
    rows = ",\n".join(" " + json.dumps(a, ensure_ascii=False, separators=(",", ":")) for a in apps)
    open(f, "w", encoding="utf-8").write('{"apps":[\n' + rows + "\n]}\n")
def sha(f): return hashlib.sha256(open(f, "rb").read()).hexdigest()
def die(s): print("::error::" + s); sys.exit(1)

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--art", required=True); p.add_argument("--tag", required=True); p.add_argument("--base", required=True)
    p.add_argument("--out", action="append", default=[]); p.add_argument("--patch", action="append", default=[])
    p.add_argument("--notes", default=os.environ.get("NOTES", ""))
    a = p.parse_args()
    old = load(a.base)
    # ссылка на ЭТОТ релиз, а не «latest»: если два выпуска идут подряд, «latest» мог указывать на файл
    # другой сборки, контрольная сумма не совпадала — и приложение писало «файл битый»
    dl = f"https://github.com/{os.environ['GITHUB_REPOSITORY']}/releases/download/{a.tag}/"
    texts = json.load(open("release-notes.json", encoding="utf-8")) if os.path.exists("release-notes.json") else {}
    metas = {m["apk"]: m for m in (json.load(open(f)) for f in glob.glob(os.path.join(a.art, "*.apk.json")))}
    apps, fresh = [], []

    def keep(prev):
        """Прошлый APK — тот же файл: иначе под одной версией ходили бы разные сборки."""
        e = dict(prev)
        def fetch(url, want):
            name = url.rsplit("/", 1)[1]; to = os.path.join(a.art, name)
            urllib.request.urlretrieve(url, to)
            if want and sha(to) != want: die(f"{name}: прошлый файл не сходится с контрольной суммой")
            return dl + name
        e["url"] = fetch(prev["url"], prev.get("sha256"))
        if prev.get("abi"): e["abi"] = {k: {"url": fetch(v["url"], v.get("sha256")), "sha256": v["sha256"]} for k, v in prev["abi"].items()}
        return e

    for apk, pkg in sorted(PKGS.items()):
        m, prev = metas.get(apk), old.get(pkg)
        if prev and (m is None or m["code"] <= prev["code"]):
            if m:   # свежая сборка той же версии в релиз не идёт
                for f in [apk, *m.get("abi", {}).values()]: os.remove(os.path.join(a.art, f))
            apps.append(keep(prev)); continue
        if m is None: die(f"Не собран {apk} — в релизе должны быть все 4 приложения")
        if not m.get("signed"): die(f"Нет ключа подписи для {apk} — выпуск отменён (иначе обновление не встанет поверх)")
        e = {"pkg": pkg, "code": m["code"], "name": m["name"], "url": dl + apk, "sha256": sha(os.path.join(a.art, apk)),
             "notes": a.notes or texts.get(pkg, "")}
        if m.get("abi"): e["abi"] = {k: {"url": dl + f, "sha256": sha(os.path.join(a.art, f))} for k, f in m["abi"].items()}
        apps.append(e); fresh.append(e)

    for f in a.out: save(f, apps)
    for f in a.patch:
        if os.path.exists(f): save(f, [next((n for n in fresh if n["pkg"] == x["pkg"]), x) for x in load(f).values()])
    print("\n".join(f'{x["pkg"]} {x["name"]} ({x["code"]}){" — новая" if x in fresh else ""}' for x in apps))

main()
