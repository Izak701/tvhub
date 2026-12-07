#!/usr/bin/env python3
# Пульт для компьютера: принимает управление с телефона, отдаёт и показывает картинку экрана.
# Нужно: Python 3.8+, pip install pynput ; программа ffmpeg (и ffplay) в PATH.
import json, os, platform, random, socket, struct, subprocess, sys, threading, time, uuid

try:
    from pynput.keyboard import Controller as KC, Key
    from pynput.mouse import Controller as MC, Button
except Exception:
    print("Установите: pip install pynput"); sys.exit(1)

PORT = 47474
HELLO, WELCOME, VIDEO_REQ, VIDEO, VIDEO_INFO, PUSH_REQ, PUSH, KEYFRAME, NOTICE = 1, 2, 3, 4, 5, 6, 7, 8, 9
MOVE, BTN, SCROLL, ABS, TEXT, KEY, PING, PONG, BYE = 10, 11, 12, 13, 14, 15, 20, 21, 30
OS = platform.system()
HOME = os.path.join(os.path.expanduser("~"), ".pult_pc.json")
mouse, kb = MC(), KC()


def load():
    try:
        return json.load(open(HOME))
    except Exception:
        return {}


def save(d):
    try:
        json.dump(d, open(HOME, "w"))
    except Exception:
        pass


cfg = load()
if "pin" not in cfg:
    cfg["pin"] = str(random.SystemRandom().randint(100000, 999999)); cfg["tokens"] = []; save(cfg)
if "id" not in cfg:
    cfg["id"] = uuid.uuid4().hex[:16]; save(cfg)


def screen_size():
    if platform.system() == "Windows":
        try:
            import ctypes
            try:
                ctypes.windll.user32.SetProcessDPIAware()
            except Exception:
                pass
            return ctypes.windll.user32.GetSystemMetrics(0), ctypes.windll.user32.GetSystemMetrics(1)
        except Exception:
            pass
    try:
        import tkinter
        r = tkinter.Tk(); r.withdraw(); w, h = r.winfo_screenwidth(), r.winfo_screenheight(); r.destroy(); return w, h
    except Exception:
        return 1920, 1080


SW, SH = screen_size()


def find_tool(name):
    """ffmpeg/ffplay: сначала рядом со скриптом (папка ffmpeg), потом в PATH."""
    import shutil
    base = os.path.dirname(os.path.abspath(__file__))
    exe = name + (".exe" if platform.system() == "Windows" else "")
    for root, _d, files in os.walk(os.path.join(base, "ffmpeg")):
        if exe in files:
            return os.path.join(root, exe)
    found = shutil.which(name)
    if found:
        return found
    if platform.system() == "Windows":
        la = os.environ.get("LOCALAPPDATA", "")
        for p in (os.path.join(la, "Microsoft", "WinGet", "Links", exe),):
            if os.path.exists(p):
                return p
        pk = os.path.join(la, "Microsoft", "WinGet", "Packages")
        for root, _d, files in os.walk(pk):
            if exe in files:
                return os.path.join(root, exe)
    return name


FFMPEG = find_tool("ffmpeg")
FFPLAY = find_tool("ffplay")


def encoder_works(name):
    """Настоящая проверка: кодируем один пробный кадр. В списке ffmpeg есть кодеры, которых на этом ПК нет (например NVENC без видеокарты NVIDIA)."""
    try:
        r = subprocess.run([FFMPEG, "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=size=640x360:rate=10",
                            "-frames:v", "5", "-pix_fmt", "yuv420p", "-c:v", name, "-f", "null", "-"],
                           capture_output=True, timeout=15)
        return r.returncode == 0
    except Exception:
        return False


def encoders():
    try:
        out = subprocess.run([FFMPEG, "-hide_banner", "-encoders"], capture_output=True, text=True).stdout
    except Exception:
        return None
    for e in ("h264_nvenc", "h264_qsv", "h264_amf", "h264_videotoolbox"):
        if e in out and encoder_works(e):
            return e
    return "libx264"


ENC = encoders()


def ram_mb():
    try:
        if OS == "Linux":
            return int(open("/proc/meminfo").readline().split()[1]) // 1024
        if OS == "Windows":
            import ctypes
            class M(ctypes.Structure):
                _fields_ = [("l", ctypes.c_ulong), ("p", ctypes.c_ulong), ("tp", ctypes.c_ulonglong)] + [("x%d" % i, ctypes.c_ulonglong) for i in range(5)]
            m = M(); m.l = ctypes.sizeof(M); ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(m)); return int(m.tp // 1048576)
        if OS == "Darwin":
            return int(subprocess.check_output(["sysctl", "-n", "hw.memsize"])) // 1048576
    except Exception:
        pass
    return 8192


def caps():
    cores = os.cpu_count() or 4
    ram = ram_mb()
    hw = ENC not in (None, "libx264")
    score = min(100, int(min(cores, 16) * 3.5 + min(ram, 32768) / 1024 * 1.2 + (22 if hw else 0) + 8))
    if ENC is None:
        score = min(score, 25)
    return {"name": platform.node() or "Компьютер", "os": "windows" if OS == "Windows" else ("mac" if OS == "Darwin" else "linux"),
            "score": score, "ramMb": ram, "cores": cores, "ghz": 0.0, "hwEnc": hw, "hwDec": True,
            "encW": 3840, "encH": 2160, "encFps": 60 if score > 50 else 30, "decW": 3840, "decH": 2160, "linkMbps": 0,
            "screenW": SW, "screenH": SH, "soc": platform.processor() or platform.machine()}


def read_exact(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b


def read_frame(s):
    h = read_exact(s, 5)
    t, n = struct.unpack(">BI", h)
    return t, (read_exact(s, n) if n else b"")


class Conn:
    def __init__(self, s):
        self.s = s; self.lock = threading.Lock(); self.alive = True
        self.ff = None; self.play = None; self.scx = 0.0; self.scy = 0.0; self.vtype = VIDEO; self.on_video = None

    def send(self, t, p=b""):
        if isinstance(p, str):
            p = p.encode()
        try:
            with self.lock:
                self.s.sendall(struct.pack(">BI", t, len(p)) + p)
        except Exception:
            self.alive = False

    # ---------- картинка экрана компьютера -> телефон ----------
    def start_video(self, o, vtype=VIDEO, force=None):
        self.stop_video()
        self.vtype = vtype
        ENC = force or globals()["ENC"]
        w, h, fps, kbps = int(o.get("w", 1280)) // 2 * 2, int(o.get("h", 720)) // 2 * 2, int(o.get("fps", 30)), int(o.get("kbps", 4000))
        if ENC == "libx264" and w * h > 1280 * 720:
            # процессорное кодирование: меньше картинка — меньше задержка и «мешанины»
            k = (1280 * 720 / float(w * h)) ** 0.5
            w, h = int(w * k) // 2 * 2, int(h * k) // 2 * 2
        if ENC == "libx264":
            fps = min(fps, 30); kbps = min(kbps, 3500)
        if ENC is None:
            self.send(NOTICE, "На компьютере не найден ffmpeg — картинка недоступна."); return
        if OS == "Windows":
            src = ["-f", "gdigrab", "-framerate", str(fps), "-draw_mouse", "1", "-i", "desktop"]
        elif OS == "Darwin":
            src = ["-f", "avfoundation", "-framerate", str(fps), "-capture_cursor", "1", "-i", "1:none"]
        else:
            src = ["-f", "x11grab", "-framerate", str(fps), "-video_size", "%dx%d" % (SW, SH), "-draw_mouse", "1", "-i", os.environ.get("DISPLAY", ":0")]
        enc = ["-c:v", ENC, "-b:v", "%dk" % kbps, "-maxrate", "%dk" % kbps, "-bufsize", "%dk" % max(kbps // fps * 2, 200), "-g", str(fps), "-bf", "0"]
        if ENC == "libx264":
            enc += ["-preset", "ultrafast", "-tune", "zerolatency", "-pix_fmt", "yuv420p",
                    "-x264-params", "sliced-threads=1:rc-lookahead=0:sync-lookahead=0:bframes=0:repeat-headers=1:keyint=%d:min-keyint=%d" % (fps * 2, fps),
                    "-threads", "4"]
        elif ENC == "h264_nvenc":
            enc += ["-preset", "p1", "-tune", "ull", "-rc", "cbr", "-pix_fmt", "yuv420p"]
        elif ENC == "h264_qsv":
            enc += ["-preset", "veryfast", "-pix_fmt", "nv12"]
        else:
            enc += ["-pix_fmt", "yuv420p"]
        cmd = [FFMPEG, "-hide_banner", "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay"] + src + \
              ["-vf", "scale=%d:%d:flags=fast_bilinear" % (w, h)] + enc + ["-bsf:v", "dump_extra=freq=keyframe", "-flush_packets", "1", "-f", "h264", "-"]
        try:
            self.ff = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)
            self.sent = 0
            threading.Thread(target=self.errpump, args=(self.ff,), daemon=True).start()
        except Exception as e:
            self.send(NOTICE, "Не удалось запустить ffmpeg: %s" % e); return
        if vtype == VIDEO:
            self.send(VIDEO_INFO, json.dumps({"w": w, "h": h}))
        threading.Thread(target=self.pump, args=(self.ff, o, vtype, ENC), daemon=True).start()

    def errpump(self, proc):
        try:
            for line in iter(proc.stderr.readline, b""):
                print("ffmpeg:", line.decode("utf-8", "replace").rstrip())
        except Exception:
            pass

    def pump(self, proc, o=None, vtype=VIDEO, enc=None):
        buf = b""; au = b""; has_slice = False; key = False
        while self.alive and proc.poll() is None:
            d = proc.stdout.read(65536)
            if not d:
                break
            buf += d
            idx = []
            i = buf.find(b"\x00\x00\x01")
            while i >= 0:
                idx.append(i); i = buf.find(b"\x00\x00\x01", i + 3)
            if len(idx) < 2:
                continue
            for a, b in zip(idx, idx[1:]):
                nal = buf[a + 3:b]
                while nal.endswith(b"\x00"):
                    nal = nal[:-1]
                if not nal:
                    continue
                t = nal[0] & 31
                first = len(nal) > 1 and (nal[1] & 0x80) != 0
                if (t in (6, 7, 8, 9) or (t in (1, 5) and first)) and has_slice:
                    self.send(self.vtype, bytes([1 if key else 0]) + au)
                    self.sent = getattr(self, "sent", 0) + 1
                    au = b""; has_slice = False; key = False
                au += b"\x00\x00\x00\x01" + nal
                if t in (1, 5):
                    has_slice = True
                    key = key or t == 5
            buf = buf[idx[-1]:]
        if self.alive and getattr(self, "sent", 0) == 0 and enc and enc != "libx264" and self.ff is proc:
            print("Видеокарта (%s) не запустилась, переключаюсь на процессор (libx264)" % enc)
            self.start_video(o, vtype, "libx264")

    def stop_video(self):
        if self.ff:
            try: self.ff.kill()
            except Exception: pass
            self.ff = None

    # ---------- экран телефона -> компьютер ----------
    def start_push(self, o):
        self.stop_push()
        try:
            self.play = subprocess.Popen([FFPLAY, "-hide_banner", "-loglevel", "quiet", "-fflags", "nobuffer", "-flags", "low_delay",
                                          "-framedrop", "-fs", "-window_title", "Экран телефона", "-f", "h264", "-i", "-"],
                                         stdin=subprocess.PIPE)
        except Exception:
            self.send(NOTICE, "На компьютере не найден ffplay.")

    def stop_push(self):
        if self.play:
            try: self.play.stdin.close(); self.play.kill()
            except Exception: pass
            self.play = None

    # ---------- ввод ----------
    def key(self, name):
        special = {"esc": Key.esc, "tab": Key.tab, "enter": Key.enter, "ok": Key.enter, "backspace": Key.backspace, "delete": Key.delete,
                   "up": Key.up, "down": Key.down, "left": Key.left, "right": Key.right, "win": Key.cmd, "home": Key.home,
                   "vol_up": Key.media_volume_up, "vol_down": Key.media_volume_down, "mute": Key.media_volume_mute,
                   "play_pause": Key.media_play_pause, "next": Key.media_next, "prev": Key.media_previous, "f5": Key.f5,
                   "back": Key.esc}
        mods = {"ctrl": Key.ctrl, "alt": Key.alt, "shift": Key.shift, "win": Key.cmd}
        if name.startswith("nav_"):
            name = name[4:]
        parts = name.split("+")
        keys = []
        for p in parts:
            keys.append(mods.get(p) if len(parts) > 1 and p in mods else special.get(p, p if len(p) == 1 else None))
        if None in keys:
            return
        for k in keys: kb.press(k)
        for k in reversed(keys): kb.release(k)

    def handle(self, t, p):
        if t == MOVE:
            dx, dy = struct.unpack(">hh", p[:4]); mouse.move(dx, dy)
        elif t == BTN:
            b = [Button.left, Button.right, Button.middle][min(p[0], 2)]
            (mouse.press if p[1] else mouse.release)(b)
        elif t == SCROLL:
            dx, dy = struct.unpack(">hh", p[:4]); self.scx += dx; self.scy += dy
            sx, sy = int(self.scx / 20), int(self.scy / 20)
            if sx or sy:
                self.scx -= sx * 20; self.scy -= sy * 20; mouse.scroll(sx, -sy)
        elif t == ABS:
            x, y, a = struct.unpack(">ffB", p[:9]); mouse.position = (int(x * SW), int(y * SH))
            if a == 2: mouse.click(Button.left)
        elif t == TEXT:
            kb.type(p.decode("utf-8", "ignore"))
        elif t == KEY:
            self.key(p.decode("utf-8", "ignore"))
        elif t == VIDEO_REQ:
            o = json.loads(p.decode())
            print("Запрос картинки экрана:", o)
            self.start_video(o) if o.get("on") else self.stop_video()
        elif t == PUSH_REQ:
            o = json.loads(p.decode())
            self.start_push(o) if o.get("on") else self.stop_push()
        elif t == PUSH:
            if self.play and len(p) > 1:
                try: self.play.stdin.write(p[1:]); self.play.stdin.flush()
                except Exception: self.stop_push()
        elif t == PING:
            self.send(PONG, p)
        elif t == BYE:
            self.alive = False


def serve_client(s):
    c = Conn(s)
    try:
        s.settimeout(10)
        t, b = read_frame(s)
        if t != HELLO:
            return
        o = json.loads(b.decode())
        if o.get("probe"):
            c.send(WELCOME, json.dumps({"ok": True, "probe": True, "id": cfg["id"], "name": caps()["name"], "os": caps()["os"]})); return
        tok, pin = o.get("token", ""), o.get("pin", "")
        if not ((tok and tok in cfg["tokens"]) or (pin and pin == cfg["pin"])):
            time.sleep(1); c.send(WELCOME, json.dumps({"ok": False, "why": "badpin"})); return
        if not tok or tok not in cfg["tokens"]:
            tok = uuid.uuid4().hex; cfg["tokens"].append(tok); save(cfg)
        cp = caps()
        c.send(WELCOME, json.dumps({"ok": True, "token": tok, "id": cfg["id"], "name": cp["name"], "os": cp["os"], "w": SW, "h": SH, "caps": cp}))
        s.settimeout(None); s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        print("Подключился:", o.get("name"))
        while c.alive:
            t, p = read_frame(s)
            c.handle(t, p)
    except Exception:
        pass
    finally:
        c.alive = False; c.stop_video(); c.stop_push()
        try: s.close()
        except Exception: pass


def ip():
    try:
        x = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); x.connect(("8.8.8.8", 80)); r = x.getsockname()[0]; x.close(); return r
    except Exception:
        return "?"


# ======================= ПК как «управляющий»: показать свой экран / смотреть чужой =======================
def tiers(score):
    t = [(0, 480, 24), (30, 720, 30), (50, 1080, 30), (68, 1080, 60), (82, 1440, 60), (93, 2160, 30)]
    r = t[0]
    for x in t:
        if score >= x[0]:
            r = x
    return r[1], r[2]


def make_plan(enc_score, dec_score, sw, sh, enc_hw=False):
    maxh, fps = tiers(min(enc_score, dec_score))
    f = min(1.0, maxh / float(min(sw, sh)))
    w, h = max(16, int(sw * f) // 16 * 16), max(16, int(sh * f) // 16 * 16)
    bpp = 0.09 if min(enc_score, dec_score) >= 50 else 0.07
    kbps = int(max(600, min(40000, w * h * fps * bpp / 1000)))
    return {"w": w, "h": h, "fps": fps, "kbps": kbps}


def scan_android():
    pre = ip().rsplit(".", 1)[0] + "."
    found = {}
    lock = threading.Lock()
    def probe(i):
        a = pre + str(i)
        try:
            s = socket.create_connection((a, PORT), 0.4)
            s.settimeout(1.5)
            c = Conn(s); c.send(HELLO, json.dumps({"probe": True}))
            t, b = read_frame(s); s.close()
            if t == WELCOME:
                with lock: found[a] = json.loads(b.decode())
        except Exception:
            pass
    th = [threading.Thread(target=probe, args=(i,), daemon=True) for i in range(1, 255)]
    for t in th: t.start()
    for t in th: t.join()
    return found


def run_client(target=None):
    print("Ищу устройства Пульт в сети…" if not target else "Подключаюсь…")
    if not target:
        found = {a: o for a, o in scan_android().items() if o.get("id") != cfg["id"]}
        if not found:
            target = input("Ничего не найдено. Введите IP устройства: ").strip()
        else:
            items = list(found.items())
            for i, (a, o) in enumerate(items, 1):
                print(" %d) %s  %s  (%s)" % (i, o.get("name"), a, o.get("os")))
            k = input("Номер устройства (или IP вручную): ").strip()
            target = items[int(k) - 1][0] if k.isdigit() and 0 < int(k) <= len(items) else k
    peers = cfg.setdefault("peers", {})
    tok = peers.get(target, "")
    pin = "" if tok else input("PIN-код с экрана устройства: ").strip()
    s = socket.create_connection((target, PORT), 5)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    c = Conn(s)
    c.send(HELLO, json.dumps({"role": "controller", "name": platform.node(), "pin": pin, "token": tok}))
    t, b = read_frame(s)
    o = json.loads(b.decode())
    if t != WELCOME or not o.get("ok"):
        print("Отказ: неверный PIN-код."); peers.pop(target, None); save(cfg); return
    peers[target] = o.get("token", ""); save(cfg)
    their = o.get("caps", {}); mine = caps()
    print("\nПодключено: %s" % o.get("name"))
    print("Устройство: оценка %s/100 | Этот ПК: %s/100" % (their.get("score", "?"), mine["score"]))
    print("  1) Показать МОЙ экран на устройстве")
    print("  2) Смотреть экран УСТРОЙСТВА здесь")
    ch = input("Выбор [1/2]: ").strip() or "1"
    c.alive = True
    stop = threading.Event()
    def reader():
        try:
            while c.alive:
                tt, pp = read_frame(s)
                if tt == VIDEO and c.play and len(pp) > 1:
                    try: c.play.stdin.write(pp[1:]); c.play.stdin.flush()
                    except Exception: pass
                elif tt == NOTICE:
                    print("Сообщение от устройства:", pp.decode("utf-8", "ignore"))
        except Exception:
            pass
        c.alive = False; stop.set()
    threading.Thread(target=reader, daemon=True).start()
    if ch == "2":
        plan = make_plan(their.get("score", 50), mine["score"], o.get("w", 1920), o.get("h", 1080))
        print("Параметры: %dx%d, %d к/с, %d кбит/с. Enter — согласен." % (plan["w"], plan["h"], plan["fps"], plan["kbps"])); input()
        c.start_push({})
        c.send(VIDEO_REQ, json.dumps(dict(plan, on=True)))
    else:
        plan = make_plan(mine["score"], their.get("score", 50), SW, SH)
        print("Параметры: %dx%d, %d к/с, %d кбит/с. Enter — согласен." % (plan["w"], plan["h"], plan["fps"], plan["kbps"])); input()
        c.send(PUSH_REQ, json.dumps({"on": True, "w": plan["w"], "h": plan["h"]}))
        c.start_video(dict(plan), PUSH)
    print("Идёт передача. Ctrl+C — остановить.")
    try:
        while c.alive and not stop.is_set():
            c.send(PING, struct.pack(">q", time.time_ns() & 0x7fffffffffffffff)); time.sleep(2)
    except KeyboardInterrupt:
        pass
    c.send(BYE); c.stop_video(); c.stop_push()
    try: s.close()
    except Exception: pass


def main():
    srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); srv.bind(("0.0.0.0", PORT)); srv.listen(5)
    print("=== Пульт для компьютера ===\nPIN-код: %s\nАдрес: %s\nКодек: %s\nВ приложении выберите «Управлять компьютером».\n" % (cfg["pin"], ip(), ENC or "ffmpeg не найден (картинки не будет)"))
    while True:
        s, _ = srv.accept()
        threading.Thread(target=serve_client, args=(s,), daemon=True).start()


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] in ("connect", "send", "to"):
        run_client(sys.argv[2] if len(sys.argv) > 2 else None)
    else:
        main()
