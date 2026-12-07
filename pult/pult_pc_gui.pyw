# Пульт для ПК с окном: показывает PIN и адрес, может запускаться вместе с Windows.
import os, sys, threading, queue, tkinter as tk
from tkinter import ttk

HERE = os.path.dirname(os.path.abspath(__file__))
os.chdir(HERE)
sys.path.insert(0, HERE)
q = queue.Queue()


class Out:
    def write(self, t):
        if t and t.strip():
            q.put(t.rstrip())

    def flush(self):
        pass


sys.stdout = Out()
sys.stderr = Out()

RUNKEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUNNAME = "PultPC"


def _cmd():
    py = sys.executable
    if py.lower().endswith("python.exe"):
        py = py[:-10] + "pythonw.exe"
    return '"%s" "%s" --minimized' % (py, os.path.join(HERE, "pult_pc_gui.pyw"))


def autostart_on():
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUNKEY) as k:
            winreg.QueryValueEx(k, RUNNAME)
        return True
    except Exception:
        return False


def set_autostart(on):
    """Обычная запись «Автозагрузка» текущего пользователя (как у любой программы в списке автозагрузки)."""
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUNKEY, 0, winreg.KEY_SET_VALUE) as k:
            if on:
                winreg.SetValueEx(k, RUNNAME, 0, winreg.REG_SZ, _cmd())
            else:
                try:
                    winreg.DeleteValue(k, RUNNAME)
                except FileNotFoundError:
                    pass
    except Exception as e:
        q.put("Автозапуск: %s" % e)


root = tk.Tk()
root.title("Пульт для ПК")
root.geometry("460x420")
root.configure(bg="#10131a")
if "--minimized" in sys.argv:
    root.iconify()

FG, DIM, ACC = "#ffffff", "#9aa4b5", "#3ddc84"
tk.Label(root, text="Пульт для ПК", font=("Segoe UI", 18, "bold"), bg="#10131a", fg=FG).pack(pady=(14, 2))
status = tk.Label(root, text="Проверяю видео…", font=("Segoe UI", 10), bg="#10131a", fg=DIM)
status.pack()
pin_l = tk.Label(root, text="PIN: …", font=("Segoe UI", 26, "bold"), bg="#10131a", fg=ACC)
pin_l.pack(pady=(10, 0))
addr_l = tk.Label(root, text="Адрес: …", font=("Segoe UI", 13), bg="#10131a", fg=FG)
addr_l.pack()
codec_l = tk.Label(root, text="Кодек: …", font=("Segoe UI", 10), bg="#10131a", fg=DIM)
codec_l.pack(pady=(0, 6))
tk.Label(root, text="На телефоне: Пульт → Управлять компьютером", font=("Segoe UI", 10), bg="#10131a", fg=DIM).pack()

var = tk.BooleanVar(value=autostart_on())
tk.Checkbutton(root, text="Запускать вместе с Windows", variable=var, command=lambda: set_autostart(var.get()),
               bg="#10131a", fg=FG, selectcolor="#10131a", activebackground="#10131a", activeforeground=FG,
               font=("Segoe UI", 11)).pack(pady=8)

box = tk.Text(root, height=8, bg="#0a0c11", fg=DIM, font=("Consolas", 9), relief="flat", wrap="word")
box.pack(fill="both", expand=True, padx=12, pady=(0, 6))
box.configure(state="disabled")


def new_pin():
    try:
        import random
        pc = sys.modules["pult_pc"]
        pc.cfg["pin"] = str(random.SystemRandom().randint(100000, 999999)); pc.cfg["tokens"] = []; pc.save(pc.cfg)
        pin_l.config(text="PIN: " + pc.cfg["pin"])
    except Exception as e:
        q.put("PIN: %s" % e)


ttk.Button(root, text="Новый PIN", command=new_pin).pack(pady=(0, 10))


def log(t):
    box.configure(state="normal")
    box.insert("end", t + "\n")
    box.see("end")
    box.configure(state="disabled")


def poll():
    try:
        while True:
            log(q.get_nowait())
    except queue.Empty:
        pass
    root.after(300, poll)


def run():
    try:
        import pult_pc as pc
        pin_l.config(text="PIN: " + pc.cfg["pin"])
        addr_l.config(text="Адрес: " + pc.ip())
        codec_l.config(text="Кодек: " + (pc.ENC or "ffmpeg не найден — картинки не будет"))
        status.config(text="Готов к подключению", fg=ACC)
        pc.main()
    except SystemExit:
        status.config(text="Нужна установка pynput: pip install pynput", fg="#ff6b6b")
    except Exception as e:
        status.config(text="Ошибка: %s" % e, fg="#ff6b6b")


threading.Thread(target=run, daemon=True).start()
poll()
root.mainloop()
