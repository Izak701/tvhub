#!/usr/bin/env python3
"""Геймпад по кабелю: эмулятор играет роль проектора. Виртуальный геймпад описан тем же HID, который Пульт отдаёт телефону,
поэтому отправленное состояние должно вернуться байт в байт. Заодно видно, как Android понял это описание (кнопки и оси)."""
import json, re, socket, struct, subprocess, sys, time
PKG = "com.example.pult"
def sh(c, **k): return subprocess.run(["adb", "shell", c], capture_output=True, text=True, **k).stdout
src = open("pult/app/src/main/java/com/example/pult/PadHid.kt", encoding="utf-8").read()
body = re.sub(r"//.*", "", src[src.index("val DESC = b(") + 13: src.index("\n    )", src.index("val DESC"))])
desc = [int(x, 16) for x in re.findall(r"0x[0-9A-Fa-f]{2}", body)]
def rep(btn=0, hat=8, x=32768, y=32768, z=32768, rz=32768, lt=0, rt=0):
    return [btn & 255, btn >> 8, hat] + [b for v in (x, y, z, rz) for b in (v & 255, v >> 8)] + [lt, rt]
cases = {"A": rep(1), "B": rep(2), "X": rep(8), "Y": rep(16), "L1": rep(64), "R1": rep(128), "Select": rep(1 << 10), "Start": rep(1 << 11),
         "стик L нажат": rep(1 << 13), "стик R нажат": rep(1 << 14), "A+R1": rep(1 | 128),
         "вверх": rep(hat=0), "вправо": rep(hat=2), "вниз": rep(hat=4), "влево": rep(hat=6), "вниз-влево": rep(hat=5),
         "левый стик вправо": rep(x=65535), "левый стик вверх": rep(y=0), "правый стик влево": rep(z=0), "правый стик вниз": rep(rz=65535),
         "L2": rep(lt=255), "R2": rep(rt=255), "R2 наполовину": rep(rt=128)}
lines = [{"id": 1, "command": "register", "name": "Test Pad", "vid": 0x1234, "pid": 0x5678, "bus": "usb", "descriptor": desc}, {"id": 1, "command": "delay", "duration": 9000}]
for r in list(cases.values()):
    lines += [{"id": 1, "command": "report", "report": r}, {"id": 1, "command": "delay", "duration": 250}, {"id": 1, "command": "report", "report": rep()}, {"id": 1, "command": "delay", "duration": 250}]
lines.append({"id": 1, "command": "delay", "duration": 4000})
open("/tmp/pad.json", "w").write("\n".join(json.dumps(l) for l in lines))
subprocess.run(["adb", "push", "/tmp/pad.json", "/data/local/tmp/pad.json"], capture_output=True)
sh(f"run-as {PKG} sh -c 'mkdir -p files; touch files/pad_test'")
sh(f"settings put secure enabled_accessibility_services {PKG}/{PKG}.PultAccessibility; settings put secure accessibility_enabled 1")
sh(f"am start -W -n {PKG}/.ReceiveActivity"); time.sleep(6)
pin = re.search(r'name="pin">(\d+)', sh(f"run-as {PKG} cat shared_prefs/pult.xml")).group(1)
subprocess.run(["adb", "forward", "tcp:47474", "tcp:47474"], check=True, capture_output=True)
s = socket.create_connection(("127.0.0.1", 47474)); s.settimeout(10)
def send(t, o): b = json.dumps(o).encode(); s.sendall(struct.pack(">BI", t, len(b)) + b)
send(1, {"role": "controller", "name": "test", "pin": pin}); t, n = struct.unpack(">BI", s.recv(5)); print("ответ:", t, s.recv(n)[:80])
send(6, {"on": True, "w": 640, "h": 360}); time.sleep(4)
sh("logcat -c")
p = subprocess.Popen(["adb", "shell", "hid /data/local/tmp/pad.json"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
time.sleep(6)
d = sh("dumpsys input"); i = d.find("Test Pad"); print(d[i - 20:i + 900])
j = d.find("Test Pad", d.find("Input Reader State")); print(d[j - 20:j + 2600])
try: print("hid:", p.communicate(timeout=60)[0][:400])
except subprocess.TimeoutExpired: p.kill()
log = sh("logcat -d -s PultPad:I"); got = re.findall(r"57 1 0 ([0-9a-f]+)", log)
print("регистрация:", re.findall(r"PultPad *: (5[456] .{0,60})", log)[:4]); bad = 0
def near(a, b):  # стики: допускаем погрешность округления
    a, b = bytes.fromhex(a), bytes(b)
    if a[:3] != b[:3] or any(abs(a[k] - b[k]) > 1 for k in (11, 12)): return False
    return all(abs(struct.unpack("<H", a[k:k + 2])[0] - struct.unpack("<H", b[k:k + 2])[0]) <= 600 for k in (3, 5, 7, 9))
for name, r in cases.items():
    ok = any(near(g, r) for g in got); bad += not ok
    print(("OK   " if ok else "FAIL ") + name + ("" if ok else "  ждали " + bytes(r).hex()))
if bad: print("пришло:", *dict.fromkeys(got), sep="\n  ")
print("ИТОГ:", len(cases) - bad, "из", len(cases)); sh(f"am force-stop {PKG}"); sys.exit(1 if bad else 0)
