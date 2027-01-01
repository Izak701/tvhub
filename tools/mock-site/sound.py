# Три «серии» для проверки поиска заставок: разный звук, одна и та же заставка в разных местах, одни титры до конца; третья начинается с пересказа второй.
# 1 и 2 — файлы mp4, 3 — поток HLS с двумя качествами. Картинка 480×200: заодно форма маленького окна.
import numpy as np, subprocess, os, wave
R = 16000; OUT = "/tmp/mockv"; os.makedirs(OUT, exist_ok=True)
def tune(sec, seed):   # «музыка»: случайная мелодия из аккордов
    g = np.random.default_rng(seed); o = []
    while sum(map(len, o)) < sec * R:
        n = int(R * g.choice([.18, .25, .36, .5])); t = np.arange(n) / R; f = 220 * 2 ** (g.integers(0, 24) / 12)
        o.append(sum(a * np.sin(2 * np.pi * f * k * t) for k, a in [(1, .3), (1.26, .2), (1.5, .2), (2, .12), (3, .07)]) * np.exp(-3 * t))
    return np.concatenate(o)[:sec * R]
def scene(sec, seed):   # всё остальное: шум и тоны, в каждой серии свои
    g = np.random.default_rng(seed); o = []
    while sum(map(len, o)) < sec * R:
        n = int(R * g.uniform(.1, .9)); t = np.arange(n) / R
        o.append(g.uniform(.01, .15) * (g.normal(0, 1, n) * g.uniform(0, 1) + np.sin(2 * np.pi * g.uniform(150, 3500) * t)))
    return np.concatenate(o)[:sec * R]
op, ed = tune(40, 1), tune(30, 2)
for n, at in [(1, 20), (2, 61), (3, 45), (4, 33)]:
    x = scene(240, 100 + n); x[at * R:(at + 40) * R] = op * .8; x[210 * R:] = ed
    if n == 3:   # «в предыдущих сериях»: восемь кусков второй серии вразнобой, 2…34 с
        for i, k in enumerate([110, 30, 170, 8, 135, 50, 190, 120]): x[(2 + 4 * i) * R:(6 + 4 * i) * R] = prev[k * R:(k + 4) * R]
    if n == 4: x[110 * R:165 * R] = tune(55, 77) * .9   # «клуб»: громкая музыка внутри сцены, в других сериях её нет
    prev = x.copy()
    w = wave.open("/tmp/s.wav", "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(R); w.writeframes((np.clip(x, -1, 1) * 32000).astype("<i2").tobytes()); w.close()
    v = ["-f", "lavfi", "-i", "testsrc2=s=480x200:r=15:d=240", "-i", "/tmp/s.wav", "-ar", "44100", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k", "-g", "30"]
    ff = ["ffmpeg", "-loglevel", "error", "-y"]
    if n != 3: subprocess.run(ff + v + ["-movflags", "+faststart", f"{OUT}/snd{n}.mp4"], check=True)
    else:
        for q in "ab": subprocess.run(ff + v + ["-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", "-hls_segment_filename", f"{OUT}/snd3{q}_%03d.ts", f"{OUT}/snd3{q}.m3u8"], check=True)
        open(f"{OUT}/snd3.m3u8", "w").write("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1920x800\nsnd3a.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=480x200\nsnd3b.m3u8\n")
# 5 и 6 — длинные серии (36 минут), заставка в каждой в своём месте: на 400-й и на 800-й секунде (дальше первых 10 минут)
for n, at in [(5, 400), (6, 800)]:
    x = scene(2160, 200 + n); x[at * R:(at + 40) * R] = op * .8; x[2130 * R:] = ed
    w = wave.open("/tmp/s.wav", "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(R); w.writeframes((np.clip(x, -1, 1) * 32000).astype("<i2").tobytes()); w.close()
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=480x200:r=5:d=2160", "-i", "/tmp/s.wav", "-ar", "44100", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "35", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k", "-g", "10", "-movflags", "+faststart", f"{OUT}/snd{n}.mp4"], check=True)
# 7 и 8 — одна и та же «реклама» (45 с) в середине двух разных сериалов
ad = tune(45, 9)
for n, at in [(7, 205), (8, 212)]:
    x = scene(400, 300 + n); x[at * R:(at + 45) * R] = ad * .9
    w = wave.open("/tmp/s.wav", "wb"); w.setnchannels(1); w.setsampwidth(2); w.setframerate(R); w.writeframes((np.clip(x, -1, 1) * 32000).astype("<i2").tobytes()); w.close()
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=480x200:r=10:d=400", "-i", "/tmp/s.wav", "-ar", "44100", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "35", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", ["96k", "64k"][n - 7], "-g", "10", "-movflags", "+faststart", f"{OUT}/snd{n}.mp4"], check=True)
